package com.boogie.agent

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * JNI-обёртка над нативным Rust-движком dkaraush/tinyasr (arm64-v8a).
 * Хранится от обфускации R8 в proguard-rules.pro.
 */
object TinyAsrNative {
    @Volatile
    var isLibraryLoaded: Boolean = false
        private set

    @Volatile
    var loadError: String = ""
        private set

    init {
        try {
            System.loadLibrary("tinyasr_jni")
            isLibraryLoaded = true
        } catch (e: Throwable) {
            isLibraryLoaded = false
            loadError = e.message ?: e.javaClass.simpleName
        }
    }

    @JvmStatic
    external fun nativeVersion(): Int

    @JvmStatic
    external fun nativePinBigCores(): Int

    @JvmStatic
    external fun nativeLoadModels(asrPath: String, vadPath: String, threads: Int, errOut: Array<String?>): Long

    @JvmStatic
    external fun nativeFreeModels(modelsPtr: Long)

    @JvmStatic
    external fun nativeSessionNew(modelsPtr: Long, lang: String, beam: Int, lowCpu: Int, errOut: Array<String?>): Long

    @JvmStatic
    external fun nativeSessionPush(sessionPtr: Long, pcm: FloatArray, count: Int): ByteArray?

    @JvmStatic
    external fun nativeSessionFinish(sessionPtr: Long): ByteArray?

    @JvmStatic
    external fun nativeSessionFree(sessionPtr: Long)
}

/**
 * Загрузка, проверка, кэширование и управление моделями TinyASR (en-ru-uk + Silero VAD).
 * Все нативные вызовы выполняются на одном выделенном потоке, привязанном к big-ядрам CPU.
 */
object TinyAsrManager {

    private const val ASR_FILE_NAME = "en-ru-uk.tzf"
    private const val VAD_FILE_NAME = "silero_vad.onnx"
    private const val ASR_GZ_NAME = "en-ru-uk.tzf.gz"
    private const val VAD_GZ_NAME = "silero_vad.onnx.gz"
    private const val MIN_ASR_BYTES = 18L * 1024L * 1024L
    private const val MIN_VAD_BYTES = 400L * 1024L

    sealed class DownloadState {
        data class Idle(val rev: Long = 0L) : DownloadState()
        data class Downloading(val percent: Int, val detail: String) : DownloadState()
        data class Error(val message: String) : DownloadState()
    }

    private val _downloadState = MutableStateFlow<DownloadState>(DownloadState.Idle(0L))
    val downloadState: StateFlow<DownloadState> = _downloadState

    private val downloadCancelled = AtomicBoolean(false)
    private val downloadRunning = AtomicBoolean(false)
    private val downloadExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "niobi-tinyasr-dl").apply { isDaemon = true }
    }

    internal val inferenceExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "niobi-tinyasr-cpu").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY - 1
        }
    }

    private val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(18, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val modelLock = Any()
    @Volatile
    private var cachedModelsPtr: Long = 0L
    @Volatile
    private var pinnedCoresDone: Boolean = false
    @Volatile
    private var cachedBigCores: Int = 2

    fun modelsDir(context: Context): File =
        File(context.applicationContext.filesDir, "tinyasr").apply { mkdirs() }

    fun asrFile(context: Context): File = File(modelsDir(context), ASR_FILE_NAME)

    fun vadFile(context: Context): File = File(modelsDir(context), VAD_FILE_NAME)

    fun isModelDownloaded(context: Context): Boolean {
        val asr = asrFile(context)
        val vad = vadFile(context)
        return asr.isFile && asr.length() >= MIN_ASR_BYTES &&
            vad.isFile && vad.length() >= MIN_VAD_BYTES
    }

    fun isReady(context: Context): Boolean =
        TinyAsrNative.isLibraryLoaded && isModelDownloaded(context)

    fun getInstalledSizeBytes(context: Context): Long {
        var total = 0L
        val asr = asrFile(context)
        val vad = vadFile(context)
        if (asr.isFile) total += asr.length()
        if (vad.isFile) total += vad.length()
        return total
    }

    fun formatMb(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f МБ", mb)
    }

    /**
     * Вызывается строго из inferenceExecutor! Возвращает указатель на загруженные модели или (0L, err).
     */
    internal fun ensureModelsLoadedOnWorker(context: Context): Pair<Long, String> {
        synchronized(modelLock) {
            if (cachedModelsPtr != 0L) return cachedModelsPtr to ""
            if (!TinyAsrNative.isLibraryLoaded) {
                return 0L to "Нативная библиотека TinyASR не загружена (${TinyAsrNative.loadError})"
            }
            val asr = asrFile(context)
            val vad = vadFile(context)
            if (!asr.isFile || asr.length() < MIN_ASR_BYTES || !vad.isFile || vad.length() < MIN_VAD_BYTES) {
                return 0L to "Файлы модели TinyASR не найдены"
            }
            if (!pinnedCoresDone) {
                pinnedCoresDone = true
                val big = try {
                    TinyAsrNative.nativePinBigCores()
                } catch (_: Throwable) {
                    0
                }
                cachedBigCores = if (big > 0) big.coerceIn(1, 4) else 2
            }
            val errOut = arrayOfNulls<String>(1)
            val ptr = TinyAsrNative.nativeLoadModels(
                asr.absolutePath,
                vad.absolutePath,
                cachedBigCores,
                errOut
            )
            if (ptr == 0L) {
                return 0L to (errOut[0]?.takeIf { it.isNotBlank() } ?: "Не удалось загрузить модель TinyASR")
            }
            cachedModelsPtr = ptr
            return ptr to ""
        }
    }

    fun unloadCachedModelsAsync() {
        inferenceExecutor.execute {
            synchronized(modelLock) {
                val ptr = cachedModelsPtr
                cachedModelsPtr = 0L
                if (ptr != 0L && TinyAsrNative.isLibraryLoaded) {
                    try {
                        TinyAsrNative.nativeFreeModels(ptr)
                    } catch (_: Throwable) {}
                }
            }
        }
    }

    fun deleteModels(context: Context) {
        val appCtx = context.applicationContext
        cancelDownload()
        inferenceExecutor.execute {
            synchronized(modelLock) {
                val ptr = cachedModelsPtr
                cachedModelsPtr = 0L
                if (ptr != 0L && TinyAsrNative.isLibraryLoaded) {
                    try {
                        TinyAsrNative.nativeFreeModels(ptr)
                    } catch (_: Throwable) {}
                }
            }
            try {
                asrFile(appCtx).delete()
                vadFile(appCtx).delete()
                File(modelsDir(appCtx), "$ASR_FILE_NAME.tmp").delete()
                File(modelsDir(appCtx), "$VAD_FILE_NAME.tmp").delete()
            } catch (_: Throwable) {}
            _downloadState.value = DownloadState.Idle(System.nanoTime())
        }
    }

    fun cancelDownload() {
        downloadCancelled.set(true)
        if (_downloadState.value is DownloadState.Downloading) {
            _downloadState.value = DownloadState.Idle(System.nanoTime())
        }
    }

    fun startDownload(context: Context) {
        val appCtx = context.applicationContext
        if (!downloadRunning.compareAndSet(false, true)) return
        downloadCancelled.set(false)
        _downloadState.value = DownloadState.Downloading(0, "Подключаюсь к серверу моделей…")

        downloadExecutor.execute {
            try {
                unloadCachedModelsAsync()
                val dir = modelsDir(appCtx)
                val asrDest = File(dir, ASR_FILE_NAME)
                val vadDest = File(dir, VAD_FILE_NAME)
                val asrTmp = File(dir, "$ASR_FILE_NAME.tmp")
                val vadTmp = File(dir, "$VAD_FILE_NAME.tmp")

                downloadAndGunzipWithMirrors(
                    gzName = ASR_GZ_NAME,
                    tmpOut = asrTmp,
                    minBytes = MIN_ASR_BYTES,
                    pctStart = 0,
                    pctEnd = 92,
                    label = "модель en-ru-uk"
                )
                if (downloadCancelled.get()) {
                    asrTmp.delete()
                    _downloadState.value = DownloadState.Idle(System.nanoTime())
                    return@execute
                }

                downloadAndGunzipWithMirrors(
                    gzName = VAD_GZ_NAME,
                    tmpOut = vadTmp,
                    minBytes = MIN_VAD_BYTES,
                    pctStart = 92,
                    pctEnd = 99,
                    label = "Silero VAD"
                )
                if (downloadCancelled.get()) {
                    asrTmp.delete()
                    vadTmp.delete()
                    _downloadState.value = DownloadState.Idle(System.nanoTime())
                    return@execute
                }

                if (asrDest.exists()) asrDest.delete()
                if (vadDest.exists()) vadDest.delete()
                val okAsr = asrTmp.renameTo(asrDest)
                val okVad = vadTmp.renameTo(vadDest)
                if (!okAsr || !okVad || !isModelDownloaded(appCtx)) {
                    asrTmp.delete()
                    vadTmp.delete()
                    throw IllegalStateException("Не удалось сохранить распакованные файлы модели")
                }

                _downloadState.value = DownloadState.Downloading(100, "Проверяю и прогреваю модель…")
                if (TinyAsrNative.isLibraryLoaded) {
                    val future = inferenceExecutor.submit<Pair<Long, String>> {
                        ensureModelsLoadedOnWorker(appCtx)
                    }
                    val (ptr, err) = future.get(30, TimeUnit.SECONDS)
                    if (ptr == 0L) {
                        throw IllegalStateException(err.ifBlank { "Ошибка проверки модели TinyASR" })
                    }
                }
                _downloadState.value = DownloadState.Idle(System.nanoTime())
            } catch (e: Throwable) {
                if (downloadCancelled.get()) {
                    _downloadState.value = DownloadState.Idle(System.nanoTime())
                } else {
                    val msg = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                    _downloadState.value = DownloadState.Error(msg)
                }
            } finally {
                downloadRunning.set(false)
            }
        }
    }

    private fun mirrorUrls(gzName: String): List<String> = listOf(
        "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/$gzName",
        "https://hf-mirror.com/TelegramMessenger/TinyASR/resolve/main/models/$gzName",
        "https://media.githubusercontent.com/media/dkaraush/tinyasr/main/models/$gzName"
    )

    private class CountingInputStream(
        inner: InputStream,
        private val counter: AtomicLong
    ) : FilterInputStream(inner) {
        override fun read(): Int {
            val b = super.read()
            if (b >= 0) counter.incrementAndGet()
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) counter.addAndGet(n.toLong())
            return n
        }
    }

    private fun downloadAndGunzipWithMirrors(
        gzName: String,
        tmpOut: File,
        minBytes: Long,
        pctStart: Int,
        pctEnd: Int,
        label: String
    ) {
        val urls = mirrorUrls(gzName)
        var lastErr: Throwable? = null
        for ((idx, url) in urls.withIndex()) {
            if (downloadCancelled.get()) return
            if (tmpOut.exists()) tmpOut.delete()
            try {
                val mirrorTag = if (idx == 0) "" else " (зеркало ${idx + 1})"
                _downloadState.value = DownloadState.Downloading(pctStart, "Скачиваю $label$mirrorTag…")
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Niobi/${BuildConfig.VERSION_NAME}")
                    .get()
                    .build()
                downloadClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("HTTP ${resp.code}")
                    }
                    val body = resp.body ?: throw IllegalStateException("Пустой ответ сервера")
                    val totalGz = body.contentLength()
                    val readGz = AtomicLong(0L)
                    val counting = CountingInputStream(body.byteStream(), readGz)
                    var written = 0L
                    var lastEmitMs = 0L
                    val buf = ByteArray(32 * 1024)

                    GZIPInputStream(counting, 32 * 1024).use { gzin ->
                        BufferedOutputStream(FileOutputStream(tmpOut), 64 * 1024).use { out ->
                            while (true) {
                                if (downloadCancelled.get()) return
                                val n = gzin.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                written += n
                                val now = System.currentTimeMillis()
                                if (now - lastEmitMs >= 140L) {
                                    lastEmitMs = now
                                    val doneGz = readGz.get()
                                    val frac = if (totalGz > 0L) {
                                        (doneGz.toDouble() / totalGz.toDouble()).coerceIn(0.0, 1.0)
                                    } else {
                                        (written.toDouble() / (minBytes * 1.45).coerceAtLeast(1.0)).coerceIn(0.0, 0.95)
                                    }
                                    val pct = (pctStart + ((pctEnd - pctStart) * frac)).toInt().coerceIn(pctStart, pctEnd)
                                    val detail = if (totalGz > 0L) {
                                        "Скачиваю $label: $pct% (${formatMb(doneGz)} / ${formatMb(totalGz)})"
                                    } else {
                                        "Скачиваю $label: ${formatMb(doneGz)}…"
                                    }
                                    _downloadState.value = DownloadState.Downloading(pct, detail)
                                }
                            }
                            out.flush()
                        }
                    }
                    if (written < minBytes) {
                        throw IllegalStateException("Неполный файл $label (${formatMb(written)})")
                    }
                }
                return
            } catch (e: Throwable) {
                if (tmpOut.exists()) tmpOut.delete()
                lastErr = e
                if (downloadCancelled.get()) return
            }
        }
        throw IllegalStateException(
            "Не удалось скачать $label: ${lastErr?.message ?: "ошибка сети"}"
        )
    }
}

/**
 * Локальный офлайн-движок диктовки на базе dkaraush/tinyasr (Zipformer INT4 + Silero VAD).
 * Пишет 16 кГц PCM с AudioRecord, отдаёт честный RMS в MD3E-эквалайзер и стримит текст на лету,
 * а при остановке прогоняет полноконтекстный second-pass (beam=4) для точной пунктуации.
 */
class TinyAsrDictationEngine(
    private val context: Context,
    private val prefs: PrefsManager
) : VoiceDictationEngine {

    private data class WordToken(val text: String, val join: Boolean)

    private val appCtx = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val genCounter = AtomicInteger(0)

    private val isRecording = AtomicBoolean(false)
    private val isCancelled = AtomicBoolean(false)
    private val audioQueue = LinkedBlockingQueue<FloatArray>()
    private val finalizeSentinel = FloatArray(0)

    @Volatile
    private var audioThread: Thread? = null
    @Volatile
    private var activeRecorder: AudioRecord? = null

    override fun isAvailable(): Boolean = TinyAsrManager.isReady(appCtx)

    @SuppressLint("MissingPermission")
    override fun startListening(
        onRmsNormalized: (Float) -> Unit,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onSilenceTimeout: () -> Unit,
        onError: (code: Int, message: String) -> Unit
    ) {
        cancel()
        if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onError(android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, "Нет доступа к микрофону")
            return
        }
        if (!isAvailable()) {
            onError(-10, "Модель TinyASR не загружена")
            return
        }

        val myGen = genCounter.incrementAndGet()
        isCancelled.set(false)
        isRecording.set(true)
        audioQueue.clear()

        val lang = prefs.tinyAsrLanguage.takeIf { it == "ru" || it == "en" } ?: "ru"

        // Поток захвата микрофона (16 кГц, моно, 50 мс чанки для отзывчивого эквалайзера)
        val recThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val sampleRate = 16_000
            val channelCfg = AudioFormat.CHANNEL_IN_MONO
            val audioFmt = AudioFormat.ENCODING_PCM_16BIT
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelCfg, audioFmt).coerceAtLeast(3200)
            val bufBytes = maxOf(minBuf * 2, sampleRate * 2)

            var recorder: AudioRecord? = null
            for (src in intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
                try {
                    val candidate = AudioRecord(src, sampleRate, channelCfg, audioFmt, bufBytes)
                    if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                        recorder = candidate
                        break
                    }
                    candidate.release()
                } catch (_: Throwable) {}
            }
            if (recorder == null) {
                isRecording.set(false)
                audioQueue.offer(finalizeSentinel)
                if (!isCancelled.get() && genCounter.get() == myGen) {
                    mainHandler.post { onError(-11, "Не удалось открыть микрофон") }
                }
                return@Thread
            }
            activeRecorder = recorder
            val shortBuf = ShortArray(800) // 50 мс при 16 кГц
            try {
                recorder.startRecording()
                while (isRecording.get() && !isCancelled.get() && genCounter.get() == myGen) {
                    val n = recorder.read(shortBuf, 0, shortBuf.size)
                    if (n > 0) {
                        val floats = FloatArray(n)
                        var sumSq = 0.0
                        for (i in 0 until n) {
                            val v = shortBuf[i] / 32768f
                            floats[i] = v
                            sumSq += (v * v).toDouble()
                        }
                        val rms = sqrt(sumSq / n).toFloat()
                        val db = 20f * log10(rms.coerceAtLeast(1e-5f))
                        val norm = ((db + 46f) / 36f).coerceIn(0f, 1f)
                        mainHandler.post {
                            if (genCounter.get() == myGen && !isCancelled.get()) {
                                onRmsNormalized(norm)
                            }
                        }
                        if (audioQueue.size < 200) {
                            audioQueue.offer(floats)
                        }
                    } else if (n < 0) {
                        break
                    }
                }
            } catch (_: Throwable) {
            } finally {
                activeRecorder = null
                try { recorder.stop() } catch (_: Throwable) {}
                try { recorder.release() } catch (_: Throwable) {}
                audioQueue.offer(finalizeSentinel)
            }
        }, "niobi-tinyasr-mic")
        audioThread = recThread
        recThread.start()

        // Поток распознавания (все вызовы TinyASR строго на одном big-core потоке)
        TinyAsrManager.inferenceExecutor.execute {
            if (isCancelled.get() || genCounter.get() != myGen) return@execute
            val (modelsPtr, loadErr) = TinyAsrManager.ensureModelsLoadedOnWorker(appCtx)
            if (modelsPtr == 0L) {
                isRecording.set(false)
                if (!isCancelled.get() && genCounter.get() == myGen) {
                    mainHandler.post { onError(-12, loadErr.ifBlank { "Ошибка загрузки TinyASR" }) }
                }
                return@execute
            }

            val errOut = arrayOfNulls<String>(1)
            val sessPtr = TinyAsrNative.nativeSessionNew(modelsPtr, lang, 4, 0, errOut)
            if (sessPtr == 0L) {
                isRecording.set(false)
                if (!isCancelled.get() && genCounter.get() == myGen) {
                    val msg = errOut[0]?.takeIf { it.isNotBlank() } ?: "Не удалось создать сессию TinyASR"
                    mainHandler.post { onError(-13, msg) }
                }
                return@execute
            }

            val committed = ArrayList<WordToken>()
            var partial = emptyList<WordToken>()
            var lastEmittedLive = ""

            fun applyEvents(jsonBytes: ByteArray?, emitLive: Boolean) {
                if (jsonBytes == null || jsonBytes.isEmpty()) return
                val raw = try {
                    String(jsonBytes, Charsets.UTF_8)
                } catch (_: Throwable) {
                    return
                }
                val arr = try {
                    JSONArray(raw)
                } catch (_: Throwable) {
                    return
                }
                var changed = false
                for (i in 0 until arr.length()) {
                    val ev = arr.optJSONObject(i) ?: continue
                    when (ev.optString("type")) {
                        "commit" -> {
                            val ws = parseWordsArray(ev.optJSONArray("words"))
                            if (ws.isNotEmpty()) {
                                committed.addAll(ws)
                                partial = emptyList()
                                changed = true
                            }
                        }
                        "replace" -> {
                            val ws = parseWordsArray(ev.optJSONArray("words"))
                            committed.clear()
                            committed.addAll(ws)
                            partial = emptyList()
                            changed = true
                        }
                        "partial" -> {
                            val open = parseWordsArray(ev.optJSONArray("open"))
                            val tail = parseWordsArray(ev.optJSONArray("tail"))
                            val nextPartial = ArrayList<WordToken>(open.size + tail.size).apply {
                                addAll(open)
                                addAll(tail)
                            }
                            if (nextPartial != partial) {
                                partial = nextPartial
                                changed = true
                            }
                        }
                    }
                }
                if (changed && emitLive && !isCancelled.get() && genCounter.get() == myGen) {
                    val assembled = formatTokens(committed, partial)
                    if (assembled.isNotEmpty() && assembled != lastEmittedLive) {
                        lastEmittedLive = assembled
                        mainHandler.post {
                            if (genCounter.get() == myGen && !isCancelled.get()) {
                                onPartial(assembled)
                            }
                        }
                    }
                }
            }

            try {
                val batchBuf = ArrayList<FloatArray>(8)
                var gotSentinel = false
                while (!gotSentinel && !isCancelled.get() && genCounter.get() == myGen) {
                    val first = audioQueue.poll(120, TimeUnit.MILLISECONDS) ?: continue
                    if (first === finalizeSentinel || first.isEmpty()) {
                        gotSentinel = true
                        break
                    }
                    batchBuf.clear()
                    batchBuf.add(first)
                    var totalSamples = first.size
                    while (totalSamples < 4800) {
                        val next = audioQueue.poll() ?: break
                        if (next === finalizeSentinel || next.isEmpty()) {
                            gotSentinel = true
                            break
                        }
                        batchBuf.add(next)
                        totalSamples += next.size
                    }
                    val merged = if (batchBuf.size == 1) {
                        batchBuf[0]
                    } else {
                        FloatArray(totalSamples).also { dst ->
                            var pos = 0
                            for (chunk in batchBuf) {
                                System.arraycopy(chunk, 0, dst, pos, chunk.size)
                                pos += chunk.size
                            }
                        }
                    }
                    if (!isCancelled.get() && genCounter.get() == myGen) {
                        val outBytes = TinyAsrNative.nativeSessionPush(sessPtr, merged, merged.size)
                        applyEvents(outBytes, emitLive = true)
                    }
                }

                if (!isCancelled.get() && genCounter.get() == myGen) {
                    val finBytes = TinyAsrNative.nativeSessionFinish(sessPtr)
                    applyEvents(finBytes, emitLive = false)
                    val finalText = formatTokens(committed, partial)
                    mainHandler.post {
                        if (genCounter.get() == myGen && !isCancelled.get()) {
                            onFinal(finalText)
                        }
                    }
                }
            } catch (e: Throwable) {
                if (!isCancelled.get() && genCounter.get() == myGen) {
                    val msg = e.message ?: "Ошибка TinyASR"
                    mainHandler.post { onError(-14, msg) }
                }
            } finally {
                TinyAsrNative.nativeSessionFree(sessPtr)
            }
        }
    }

    override fun stopAndFinalize() {
        isRecording.set(false)
        try { activeRecorder?.stop() } catch (_: Throwable) {}
        audioQueue.offer(finalizeSentinel)
    }

    override fun cancel() {
        isCancelled.set(true)
        isRecording.set(false)
        genCounter.incrementAndGet()
        try { activeRecorder?.stop() } catch (_: Throwable) {}
        audioQueue.clear()
        audioQueue.offer(finalizeSentinel)
        audioThread = null
    }

    override fun release() {
        cancel()
    }

    private fun parseWordsArray(arr: JSONArray?): List<WordToken> {
        if (arr == null || arr.length() == 0) return emptyList()
        val out = ArrayList<WordToken>(arr.length())
        for (i in 0 until arr.length()) {
            val w = arr.optJSONObject(i) ?: continue
            val t = w.optString("text", "")
            if (t.isEmpty()) continue
            out.add(WordToken(t, w.optBoolean("join", false)))
        }
        return out
    }

    private fun formatTokens(committed: List<WordToken>, partial: List<WordToken>): String {
        val sb = StringBuilder()
        fun appendList(list: List<WordToken>) {
            for (tok in list) {
                val t = tok.text
                if (t.isEmpty()) continue
                if (sb.isNotEmpty() && !tok.join && !t.startsWith("\n") && !sb.endsWith("\n") && !sb.endsWith(" ")) {
                    sb.append(' ')
                }
                sb.append(t)
            }
        }
        appendList(committed)
        appendList(partial)
        return sb.toString().trim()
    }
}

/**
 * Автоматически выбирает локальный TinyASR (если включён и модель скачана),
 * иначе бесшовно работает через системный SpeechRecognizer.
 */
class SmartVoiceDictationEngine(
    context: Context,
    private val prefs: PrefsManager
) : VoiceDictationEngine {
    private val appCtx = context.applicationContext
    private val tinyEngine by lazy { TinyAsrDictationEngine(appCtx, prefs) }
    private val systemEngine by lazy { SystemSpeechDictationEngine(appCtx) }

    @Volatile
    private var activeDelegate: VoiceDictationEngine? = null

    override fun isAvailable(): Boolean =
        (prefs.tinyAsrEnabled && TinyAsrManager.isReady(appCtx)) || systemEngine.isAvailable()

    override fun startListening(
        onRmsNormalized: (Float) -> Unit,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onSilenceTimeout: () -> Unit,
        onError: (code: Int, message: String) -> Unit
    ) {
        activeDelegate?.cancel()
        val useTiny = prefs.tinyAsrEnabled && TinyAsrManager.isReady(appCtx)
        val chosen: VoiceDictationEngine = if (useTiny) tinyEngine else systemEngine
        activeDelegate = chosen
        chosen.startListening(
            onRmsNormalized = onRmsNormalized,
            onPartial = onPartial,
            onFinal = onFinal,
            onSilenceTimeout = onSilenceTimeout,
            onError = onError
        )
    }

    override fun stopAndFinalize() {
        activeDelegate?.stopAndFinalize()
    }

    override fun cancel() {
        activeDelegate?.cancel()
        activeDelegate = null
    }

    override fun release() {
        activeDelegate?.release()
        activeDelegate = null
    }
}
