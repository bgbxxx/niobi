package com.boogie.agent

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.TextWatcher
import android.view.*
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlin.math.*

/**
 * Единый интерфейс движка голосового ввода (сейчас SystemSpeechEngine,
 * далее бесшовно подключается локальный TinyASR на том же контракте).
 */
interface VoiceDictationEngine {
    fun isAvailable(): Boolean
    fun startListening(
        onRmsNormalized: (Float) -> Unit,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onSilenceTimeout: () -> Unit,
        onError: (code: Int, message: String) -> Unit
    )
    fun stopAndFinalize()
    fun cancel()
    fun release()
}

class SystemSpeechDictationEngine(private val context: Context) : VoiceDictationEngine {
    private val appCtx = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var active = false

    override fun isAvailable(): Boolean = try {
        SpeechRecognizer.isRecognitionAvailable(appCtx)
    } catch (_: Throwable) {
        false
    }

    override fun startListening(
        onRmsNormalized: (Float) -> Unit,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onSilenceTimeout: () -> Unit,
        onError: (code: Int, message: String) -> Unit
    ) {
        destroyInternal()
        val sr = try {
            SpeechRecognizer.createSpeechRecognizer(appCtx)
        } catch (e: Throwable) {
            onError(-1, e.message ?: "SpeechRecognizer init failed")
            return
        }
        recognizer = sr
        active = true
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {
                if (!active) return
                val norm = ((rmsdB + 2f) / 11f).coerceIn(0f, 1f)
                onRmsNormalized(norm)
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                if (!active) return
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> onSilenceTimeout()
                    else -> {
                        active = false
                        val msg = when (error) {
                            SpeechRecognizer.ERROR_AUDIO -> "Ошибка микрофона"
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Нет доступа к микрофону"
                            SpeechRecognizer.ERROR_NETWORK,
                            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Нет сети для распознавания речи"
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Распознаватель занят"
                            else -> "Ошибка распознавания ($error)"
                        }
                        onError(error, msg)
                    }
                }
            }
            override fun onResults(results: Bundle?) {
                if (!active) return
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                onFinal(text)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                if (!active) return
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (text.isNotEmpty()) onPartial(text)
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appCtx.packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3600L)
        }
        try {
            sr.startListening(intent)
        } catch (e: Throwable) {
            active = false
            destroyInternal()
            onError(-2, e.message ?: "startListening failed")
        }
    }

    override fun stopAndFinalize() {
        try {
            recognizer?.stopListening()
        } catch (_: Throwable) {}
    }

    override fun cancel() {
        active = false
        try {
            recognizer?.cancel()
        } catch (_: Throwable) {}
        destroyInternal()
    }

    override fun release() {
        cancel()
    }

    private fun destroyInternal() {
        val sr = recognizer
        recognizer = null
        if (sr != null) {
            try { sr.cancel() } catch (_: Throwable) {}
            try { sr.destroy() } catch (_: Throwable) {}
        }
    }
}

/**
 * MD3E голосовой ввод в поле текста:
 * - Удержание кнопки микрофона -> в поле ввода появляются живые вертикальные полосы (эквалайзер)
 * - Свайп вверх -> фиксация записи: кнопка пружинно возвращается на место и меняет иконку на паузу
 * - Нажатие на паузу -> завершает запись, текст остаётся в поле для правок или новой диктовки
 * - Свайп влево -> плавная отмена с анимацией сворачивания и восстановлением исходного текста
 */
class Md3eVoiceInputController(
    private val activity: AppCompatActivity,
    private val pal: ExpressivePalette,
    private val overlayHost: ViewGroup,
    private val inputSlot: FrameLayout,
    private val editText: EditText,
    private val micBtn: View,
    private val micIcon: ImageView,
    private val onRequestRecordPermission: () -> Unit,
    private val onFallbackSystemVoice: () -> Unit,
    private val onBeforeStartRecording: (() -> Unit)? = null,
    private val onStateChanged: ((active: Boolean) -> Unit)? = null,
    private val engine: VoiceDictationEngine = SmartVoiceDictationEngine(activity, PrefsManager(activity))
) {
    private enum class State { IDLE, HOLDING, LOCKED }
    private enum class DragAxis { NONE, UP, LEFT }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val d get() = activity.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * d).toInt()
    private fun dpF(v: Float): Float = v * d

    private var state: State = State.IDLE
    private var dragAxis: DragAxis = DragAxis.NONE
    private var lockArmed: Boolean = false
    private var cancelArmed: Boolean = false
    private var downRawX: Float = 0f
    private var downRawY: Float = 0f
    private var downTimeMs: Long = 0L
    private var ignoreCurrentGesture: Boolean = false
    private var pendingStartAfterPermission: Boolean = false
    private var pendingStartLockedAfterPermission: Boolean = false

    private var sessionGen: Int = 0
    private var finalizingGen: Int = -1
    private var finalizingSnapshotText: String = ""
    private var baseTextBeforeSession: String = ""
    private val committedChunks = mutableListOf<String>()
    private var currentPartial: String = ""
    private var internalTextUpdate: Boolean = false
    private var silentRestartCount: Int = 0
    private var lastRmsNorm: Float = 0f

    private var micBaseBg: android.graphics.drawable.Drawable? = null
    private val activeMicBg = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(pal.primary)
    }

    private val equalizerView = Md3eVoiceEqualizerView(activity, pal).apply {
        visibility = View.GONE
        alpha = 0f
        isClickable = true
        isFocusable = false
        onCancelClicked = {
            if (state == State.LOCKED) {
                performHaptic(HapticFeedbackConstants.KEYBOARD_TAP)
                finishSession(commit = false, viaSwipeCancel = true)
            }
        }
    }

    private val pulseRingView = Md3eMicPulseRingView(activity, pal).apply {
        visibility = View.GONE
        alpha = 0f
        isClickable = false
        isFocusable = false
    }

    private val lockPillView = Md3eLockPillView(activity, pal).apply {
        visibility = View.GONE
        alpha = 0f
        elevation = dpF(8f)
        isClickable = false
        isFocusable = false
    }

    private val externalClearWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) {
            if (internalTextUpdate) return
            if (state == State.LOCKED && s.isNullOrEmpty()) {
                // Пользователь нажал «Отправить» прямо во время зафиксированной записи
                finishSession(commit = false, viaSwipeCancel = false, restoreBaseText = false)
            } else if (finalizingGen != -1) {
                // Пользователь начал править текст вручную — отменяем позднюю дозапись
                finalizingGen = -1
            }
        }
    }

    private val finalizeTimeoutRunnable = Runnable {
        if (finalizingGen != -1) {
            finalizingGen = -1
            engine.cancel()
        }
    }

    private val restartListeningRunnable = Runnable {
        if (state == State.HOLDING || state == State.LOCKED) {
            startEnginePass(sessionGen)
        }
    }

    val isActive: Boolean
        get() = state != State.IDLE

    init {
        attach()
    }

    private fun attach() {
        micBaseBg = micBtn.background
        // Убираем обрезку у родителей micBtn, чтобы кнопка могла свободно тянуться вверх и влево
        var p: ViewParent? = micBtn.parent
        while (p is ViewGroup) {
            p.clipChildren = false
            p.clipToPadding = false
            if (p === overlayHost) break
            p = p.parent
        }

        if (equalizerView.parent == null) {
            inputSlot.addView(
                equalizerView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    dp(40),
                    Gravity.CENTER_VERTICAL
                )
            )
        }
        val ringSize = dp(76)
        if (pulseRingView.parent == null) {
            overlayHost.addView(pulseRingView, makeOverlayLp(ringSize, ringSize))
        }
        val pillW = dp(40)
        val pillH = dp(64)
        if (lockPillView.parent == null) {
            overlayHost.addView(lockPillView, makeOverlayLp(pillW, pillH))
        }

        editText.addTextChangedListener(externalClearWatcher)
        micBtn.setOnClickListener(null)
        micBtn.setOnTouchListener { _, ev -> handleMicTouch(ev) }
    }

    private fun makeOverlayLp(w: Int, h: Int): ViewGroup.LayoutParams {
        return if (overlayHost is FrameLayout) {
            FrameLayout.LayoutParams(w, h, Gravity.TOP or Gravity.START)
        } else {
            ViewGroup.LayoutParams(w, h)
        }
    }

    private fun hasRecordPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            activity,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun onRecordPermissionResult(granted: Boolean) {
        val wantStart = pendingStartAfterPermission
        val wantLocked = pendingStartLockedAfterPermission
        pendingStartAfterPermission = false
        pendingStartLockedAfterPermission = false
        if (!granted) {
            Toast.makeText(activity, "Нужен доступ к микрофону для голосового ввода", Toast.LENGTH_SHORT).show()
            return
        }
        if (wantLocked) {
            startLocked()
        } else if (wantStart) {
            Toast.makeText(activity, "Доступ выдан — удерживай микрофон для записи", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Запуск сразу в зафиксированном режиме (например, с плитки «Niobi Голос»).
     */
    fun startLocked() {
        if (state != State.IDLE) return
        if (!hasRecordPermission()) {
            pendingStartLockedAfterPermission = true
            onRequestRecordPermission()
            return
        }
        if (!engine.isAvailable()) {
            onFallbackSystemVoice()
            return
        }
        beginRecordingSession(startLockedImmediately = true)
    }

    /**
     * Завершает запись и оставляет распознанный текст в поле ввода.
     */
    fun stopAndCommit(animate: Boolean = true) {
        if (state == State.IDLE) return
        finishSession(commit = true, viaSwipeCancel = false, animateUi = animate)
    }

    /**
     * Отменяет запись и восстанавливает исходный текст (если нужно).
     */
    fun cancelIfActive(restoreBaseText: Boolean = true) {
        if (state == State.IDLE) return
        finishSession(commit = false, viaSwipeCancel = false, restoreBaseText = restoreBaseText, animateUi = false)
    }

    fun release() {
        mainHandler.removeCallbacksAndMessages(null)
        finalizingGen = -1
        sessionGen++
        state = State.IDLE
        equalizerView.setRunning(false)
        pulseRingView.setRunning(false)
        try { editText.removeTextChangedListener(externalClearWatcher) } catch (_: Throwable) {}
        engine.release()
    }

    private fun handleMicTouch(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (state == State.LOCKED) {
                    // В зафиксированном режиме кнопка работает как пауза
                    micBtn.animate().cancel()
                    micBtn.animate()
                        .scaleX(0.88f)
                        .scaleY(0.88f)
                        .setDuration(85L)
                        .setInterpolator(DecelerateInterpolator(1.8f))
                        .start()
                    return true
                }
                if (!hasRecordPermission()) {
                    pendingStartAfterPermission = true
                    ignoreCurrentGesture = true
                    onRequestRecordPermission()
                    return true
                }
                if (!engine.isAvailable()) {
                    ignoreCurrentGesture = true
                    onFallbackSystemVoice()
                    return true
                }
                ignoreCurrentGesture = false
                downRawX = ev.rawX
                downRawY = ev.rawY
                downTimeMs = SystemClock.uptimeMillis()
                dragAxis = DragAxis.NONE
                lockArmed = false
                cancelArmed = false
                micBtn.parent?.requestDisallowInterceptTouchEvent(true)
                beginRecordingSession(startLockedImmediately = false)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (ignoreCurrentGesture) return true
                if (state != State.HOLDING) return true

                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                val absX = abs(dx)
                val absY = abs(dy)
                val axisSlop = dpF(11f)

                if (dragAxis == DragAxis.NONE) {
                    if (absY >= axisSlop && dy < 0f && absY >= absX * 0.9f) {
                        dragAxis = DragAxis.UP
                    } else if (absX >= axisSlop && dx < 0f && absX > absY) {
                        dragAxis = DragAxis.LEFT
                    }
                } else if (absX < dpF(8f) && absY < dpF(8f)) {
                    dragAxis = DragAxis.NONE
                }

                val lockThreshold = dpF(56f)
                val cancelThreshold = dpF(84f)
                val autoCancelDist = dpF(112f)

                when (dragAxis) {
                    DragAxis.UP -> {
                        val upDist = (-dy).coerceAtLeast(0f)
                        val progress = (upDist / lockThreshold).coerceIn(0f, 1f)
                        val dampedY = -rubberBand(upDist, dpF(74f))
                        micBtn.translationY = dampedY
                        micBtn.translationX = 0f
                        micBtn.rotation = 0f
                        equalizerView.setCancelProgress(0f)
                        activeMicBg.setColor(pal.primary)
                        micIcon.setColorFilter(pal.onPrimary)
                        pulseRingView.setCancelProgress(0f)
                        positionPulseRingAtMic()
                        lockPillView.setLockProgress(progress, armed = progress >= 1f)

                        if (progress >= 1f && !lockArmed) {
                            lockArmed = true
                            performHaptic(HapticFeedbackConstants.LONG_PRESS)
                            lockPillView.playLockSnapBounce()
                        } else if (progress < 0.84f && lockArmed) {
                            lockArmed = false
                        }
                        cancelArmed = false
                    }
                    DragAxis.LEFT -> {
                        val leftDist = (-dx).coerceAtLeast(0f)
                        val progress = (leftDist / cancelThreshold).coerceIn(0f, 1f)
                        val dampedX = -rubberBand(leftDist, dpF(108f))
                        micBtn.translationX = dampedX
                        micBtn.translationY = 0f
                        micBtn.rotation = -14f * progress
                        val btnCol = Md3eStyle.blendColors(pal.primary, pal.errorContainer, progress)
                        activeMicBg.setColor(btnCol)
                        micIcon.setColorFilter(Md3eStyle.blendColors(pal.onPrimary, pal.onErrorContainer, progress))
                        equalizerView.setCancelProgress(progress)
                        pulseRingView.setCancelProgress(progress)
                        positionPulseRingAtMic()
                        lockPillView.setLockProgress(0f, armed = false)
                        lockPillView.alpha = (1f - progress * 1.6f).coerceIn(0f, 1f)

                        if (progress >= 1f && !cancelArmed) {
                            cancelArmed = true
                            performHaptic(HapticFeedbackConstants.LONG_PRESS)
                        } else if (progress < 0.82f && cancelArmed) {
                            cancelArmed = false
                        }
                        lockArmed = false

                        if (leftDist >= autoCancelDist) {
                            ignoreCurrentGesture = true
                            performHaptic(HapticFeedbackConstants.LONG_PRESS)
                            finishSession(commit = false, viaSwipeCancel = true)
                        }
                    }
                    DragAxis.NONE -> {
                        micBtn.translationX = (dx * 0.18f).coerceIn(-dpF(8f), dpF(4f))
                        micBtn.translationY = (dy * 0.18f).coerceIn(-dpF(8f), dpF(4f))
                        micBtn.rotation = 0f
                        activeMicBg.setColor(pal.primary)
                        micIcon.setColorFilter(pal.onPrimary)
                        equalizerView.setCancelProgress(0f)
                        pulseRingView.setCancelProgress(0f)
                        lockPillView.setLockProgress(0f, armed = false)
                        lockPillView.alpha = 1f
                        positionPulseRingAtMic()
                        lockArmed = false
                        cancelArmed = false
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                micBtn.parent?.requestDisallowInterceptTouchEvent(false)
                if (ignoreCurrentGesture) {
                    ignoreCurrentGesture = false
                    return true
                }
                if (state == State.LOCKED) {
                    // Нажатие на паузу -> завершаем запись и оставляем текст
                    performHaptic(HapticFeedbackConstants.KEYBOARD_TAP)
                    finishSession(commit = true, viaSwipeCancel = false)
                    return true
                }
                if (state != State.HOLDING) return true

                if (ev.actionMasked == MotionEvent.ACTION_CANCEL || cancelArmed) {
                    performHaptic(HapticFeedbackConstants.KEYBOARD_TAP)
                    finishSession(commit = false, viaSwipeCancel = cancelArmed)
                    return true
                }

                if (lockArmed) {
                    transitionHoldingToLocked()
                    return true
                }

                val heldMs = SystemClock.uptimeMillis() - downTimeMs
                val hasSpeech = currentCombinedSpeech().isNotBlank()
                if (heldMs < 210L && !hasSpeech) {
                    finishSession(commit = false, viaSwipeCancel = false)
                    Toast.makeText(
                        activity,
                        "Удерживай для записи • вверх — фиксация • влево — отмена",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    performHaptic(HapticFeedbackConstants.KEYBOARD_TAP)
                    finishSession(commit = true, viaSwipeCancel = false)
                }
                return true
            }
        }
        return false
    }

    private fun beginRecordingSession(startLockedImmediately: Boolean) {
        onBeforeStartRecording?.invoke()
        mainHandler.removeCallbacks(finalizeTimeoutRunnable)
        mainHandler.removeCallbacks(restartListeningRunnable)
        finalizingGen = -1
        sessionGen++
        val myGen = sessionGen

        state = if (startLockedImmediately) State.LOCKED else State.HOLDING
        dragAxis = DragAxis.NONE
        lockArmed = false
        cancelArmed = false
        silentRestartCount = 0
        lastRmsNorm = 0f
        committedChunks.clear()
        currentPartial = ""
        baseTextBeforeSession = editText.text?.toString().orEmpty()

        performHaptic(HapticFeedbackConstants.LONG_PRESS)
        onStateChanged?.invoke(true)

        // Плавно прячем текст под эквалайзером
        editText.animate().cancel()
        editText.isCursorVisible = false
        editText.animate()
            .alpha(0f)
            .setDuration(130L)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .start()

        // Показываем MD3E-эквалайзер с каскадным появлением полос
        equalizerView.animate().cancel()
        equalizerView.setLockedMode(startLockedImmediately)
        equalizerView.setCancelProgress(0f)
        equalizerView.resetVisualState()
        equalizerView.visibility = View.VISIBLE
        equalizerView.alpha = 0f
        equalizerView.translationX = 0f
        equalizerView.scaleX = 0.94f
        equalizerView.scaleY = 0.78f
        equalizerView.setRunning(true)
        equalizerView.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(220L)
            .setInterpolator(OvershootInterpolator(1.25f))
            .start()

        // Кнопка микрофона
        activeMicBg.setColor(pal.primary)
        micBtn.background = activeMicBg
        micBtn.elevation = dpF(6f)
        micIcon.setColorFilter(pal.onPrimary)
        micBtn.animate().cancel()
        if (startLockedImmediately) {
            micBtn.scaleX = 1f
            micBtn.scaleY = 1f
            micBtn.translationX = 0f
            micBtn.translationY = 0f
            morphMicIcon(R.drawable.ic_pause, pal.onPrimary)
        } else {
            micIcon.setImageResource(R.drawable.ic_mic)
            micBtn.animate()
                .scaleX(1.20f)
                .scaleY(1.20f)
                .setDuration(190L)
                .setInterpolator(OvershootInterpolator(2.0f))
                .start()
            showLockPillAboveMic()
        }

        // Пульсирующее кольцо за микрофоном
        showPulseRingAtMic()

        startEnginePass(myGen)
    }

    private fun transitionHoldingToLocked() {
        state = State.LOCKED
        dragAxis = DragAxis.NONE
        lockArmed = false
        cancelArmed = false

        equalizerView.setCancelProgress(0f)
        equalizerView.setLockedMode(true)
        pulseRingView.setCancelProgress(0f)
        activeMicBg.setColor(pal.primary)

        // Прячем замочек с лёгким подпрыгиванием вверх
        hideLockPill(lockedConfirm = true)

        // Кнопка микрофона пружинно возвращается на своё место
        micBtn.animate().cancel()
        micBtn.animate()
            .translationX(0f)
            .translationY(0f)
            .rotation(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(330L)
            .setInterpolator(OvershootInterpolator(1.85f))
            .setUpdateListener { positionPulseRingAtMic() }
            .withEndAction { positionPulseRingAtMic() }
            .start()

        // Одновременно плавный морф иконки: микрофон -> пауза
        morphMicIcon(R.drawable.ic_pause, pal.onPrimary)
    }

    private fun finishSession(
        commit: Boolean,
        viaSwipeCancel: Boolean,
        restoreBaseText: Boolean = !commit,
        animateUi: Boolean = true
    ) {
        mainHandler.removeCallbacks(restartListeningRunnable)
        val prevState = state
        if (prevState == State.IDLE) return

        val finishedGen = sessionGen
        val combined = currentCombinedSpeech()
        state = State.IDLE
        dragAxis = DragAxis.NONE
        lockArmed = false
        cancelArmed = false
        onStateChanged?.invoke(false)

        if (commit) {
            val merged = mergeBaseAndSpoken(baseTextBeforeSession, combined)
            if (merged != editText.text?.toString().orEmpty()) {
                setEditTextInternal(merged)
            }
            // Даём движку до 950 мс дослать финальную пунктуацию последнего фрагмента
            finalizingGen = finishedGen
            finalizingSnapshotText = merged
            engine.stopAndFinalize()
            mainHandler.removeCallbacks(finalizeTimeoutRunnable)
            mainHandler.postDelayed(finalizeTimeoutRunnable, 3500L)
        } else {
            finalizingGen = -1
            mainHandler.removeCallbacks(finalizeTimeoutRunnable)
            engine.cancel()
            if (restoreBaseText) {
                setEditTextInternal(baseTextBeforeSession)
            }
        }

        // Убираем замочек и пульс-кольцо
        hideLockPill(lockedConfirm = false)
        hidePulseRing()

        // Возвращаем кнопку микрофона в исходное состояние
        micBtn.animate().cancel()
        if (animateUi) {
            micBtn.animate()
                .translationX(0f)
                .translationY(0f)
                .rotation(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(280L)
                .setInterpolator(OvershootInterpolator(1.65f))
                .start()
            if (prevState == State.LOCKED) {
                morphMicIcon(R.drawable.ic_mic, pal.onSurfaceVariant)
            } else {
                micIcon.setImageResource(R.drawable.ic_mic)
                micIcon.setColorFilter(pal.onSurfaceVariant)
            }
        } else {
            micBtn.translationX = 0f
            micBtn.translationY = 0f
            micBtn.rotation = 0f
            micBtn.scaleX = 1f
            micBtn.scaleY = 1f
            micIcon.setImageResource(R.drawable.ic_mic)
            micIcon.setColorFilter(pal.onSurfaceVariant)
        }
        micBtn.background = micBaseBg
        micBtn.elevation = 0f

        // Убираем эквалайзер и возвращаем поле ввода
        equalizerView.animate().cancel()
        if (animateUi) {
            val exitAnim = equalizerView.animate()
                .alpha(0f)
                .scaleY(if (viaSwipeCancel) 0.65f else 0.80f)
                .translationX(if (viaSwipeCancel) -dpF(30f) else 0f)
                .setDuration(if (viaSwipeCancel) 185L else 165L)
                .setInterpolator(if (viaSwipeCancel) AccelerateInterpolator(1.6f) else DecelerateInterpolator(1.8f))
                .withEndAction {
                    equalizerView.setRunning(false)
                    equalizerView.visibility = View.GONE
                    equalizerView.translationX = 0f
                    equalizerView.scaleX = 1f
                    equalizerView.scaleY = 1f
                }
            exitAnim.start()

            editText.animate().cancel()
            editText.isCursorVisible = true
            editText.translationY = dpF(3f)
            editText.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(190L)
                .setInterpolator(DecelerateInterpolator(1.8f))
                .start()
        } else {
            equalizerView.setRunning(false)
            equalizerView.visibility = View.GONE
            equalizerView.alpha = 0f
            equalizerView.translationX = 0f
            editText.animate().cancel()
            editText.alpha = 1f
            editText.translationY = 0f
            editText.isCursorVisible = true
        }
    }

    private fun startEnginePass(gen: Int) {
        if (gen != sessionGen || state == State.IDLE) return
        engine.startListening(
            onRmsNormalized = { norm ->
                if (gen != sessionGen || state == State.IDLE) return@startListening
                lastRmsNorm = norm
                equalizerView.pushRms(norm)
                pulseRingView.pushRms(norm)
                if (state == State.HOLDING && dragAxis == DragAxis.NONE) {
                    val s = 1.18f + norm * 0.11f
                    micBtn.scaleX = micBtn.scaleX + (s - micBtn.scaleX) * 0.25f
                    micBtn.scaleY = micBtn.scaleY + (s - micBtn.scaleY) * 0.25f
                }
            },
            onPartial = { partial ->
                if (gen != sessionGen || state == State.IDLE) return@startListening
                silentRestartCount = 0
                currentPartial = partial
                syncLiveTextToEditText()
            },
            onFinal = { finalChunk ->
                if (gen == finalizingGen && finalizingGen != -1) {
                    finalizingGen = -1
                    mainHandler.removeCallbacks(finalizeTimeoutRunnable)
                    if (finalChunk.isNotBlank() && editText.text?.toString().orEmpty() == finalizingSnapshotText) {
                        val parts = committedChunks.toMutableList()
                        parts.add(finalChunk.trim())
                        val upgraded = mergeBaseAndSpoken(baseTextBeforeSession, parts.joinToString(" "))
                        setEditTextInternal(upgraded)
                    }
                    engine.cancel()
                    return@startListening
                }
                if (gen != sessionGen || state == State.IDLE) return@startListening
                silentRestartCount = 0
                if (finalChunk.isNotBlank()) {
                    committedChunks.add(finalChunk.trim())
                }
                currentPartial = ""
                syncLiveTextToEditText()
                // Продолжаем непрерывно слушать, пока палец удерживает кнопку или включена фиксация
                mainHandler.removeCallbacks(restartListeningRunnable)
                mainHandler.postDelayed(restartListeningRunnable, 130L)
            },
            onSilenceTimeout = {
                if (gen == finalizingGen && finalizingGen != -1) {
                    finalizingGen = -1
                    mainHandler.removeCallbacks(finalizeTimeoutRunnable)
                    engine.cancel()
                    return@startListening
                }
                if (gen != sessionGen || state == State.IDLE) return@startListening
                if (currentPartial.isNotBlank()) {
                    committedChunks.add(currentPartial.trim())
                    currentPartial = ""
                    syncLiveTextToEditText()
                }
                silentRestartCount++
                if (silentRestartCount <= 24) {
                    mainHandler.removeCallbacks(restartListeningRunnable)
                    mainHandler.postDelayed(restartListeningRunnable, 200L)
                } else {
                    finishSession(commit = true, viaSwipeCancel = false)
                }
            },
            onError = { code, msg ->
                if (gen == finalizingGen && finalizingGen != -1) {
                    finalizingGen = -1
                    mainHandler.removeCallbacks(finalizeTimeoutRunnable)
                    engine.cancel()
                    return@startListening
                }
                if (gen != sessionGen || state == State.IDLE) return@startListening
                if (code == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    finishSession(commit = false, viaSwipeCancel = false)
                    pendingStartAfterPermission = true
                    onRequestRecordPermission()
                    return@startListening
                }
                if ((code == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || code == SpeechRecognizer.ERROR_CLIENT) && silentRestartCount < 2) {
                    silentRestartCount++
                    mainHandler.removeCallbacks(restartListeningRunnable)
                    mainHandler.postDelayed(restartListeningRunnable, 240L)
                    return@startListening
                }
                val hasAny = currentCombinedSpeech().isNotBlank()
                finishSession(commit = hasAny, viaSwipeCancel = false)
                if (!hasAny) {
                    Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    private fun currentCombinedSpeech(): String {
        val parts = ArrayList<String>(committedChunks.size + 1)
        for (c in committedChunks) {
            if (c.isNotBlank()) parts.add(c.trim())
        }
        val p = currentPartial.trim()
        if (p.isNotEmpty()) parts.add(p)
        return parts.joinToString(" ").trim()
    }

    private fun mergeBaseAndSpoken(base: String, spoken: String): String {
        val sp = spoken.trim()
        if (sp.isEmpty()) return base
        if (base.isBlank()) return sp
        val sep = if (base.last().isWhitespace()) "" else " "
        return "$base$sep$sp"
    }

    private fun syncLiveTextToEditText() {
        val merged = mergeBaseAndSpoken(baseTextBeforeSession, currentCombinedSpeech())
        if (merged != editText.text?.toString().orEmpty()) {
            setEditTextInternal(merged)
        }
    }

    private fun setEditTextInternal(value: String) {
        internalTextUpdate = true
        try {
            editText.setText(value)
            editText.setSelection(value.length.coerceAtLeast(0))
        } finally {
            internalTextUpdate = false
        }
    }

    private fun morphMicIcon(targetRes: Int, targetTint: Int) {
        micIcon.animate().cancel()
        micIcon.animate()
            .scaleX(0.35f)
            .scaleY(0.35f)
            .rotation(-28f)
            .alpha(0f)
            .setDuration(95L)
            .setInterpolator(AccelerateInterpolator(1.5f))
            .withEndAction {
                micIcon.setImageResource(targetRes)
                micIcon.setColorFilter(targetTint)
                micIcon.rotation = 28f
                micIcon.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .rotation(0f)
                    .alpha(1f)
                    .setDuration(225L)
                    .setInterpolator(OvershootInterpolator(2.15f))
                    .start()
            }
            .start()
    }

    private fun computeViewCenterInHost(v: View): Pair<Float, Float> {
        val hostLoc = IntArray(2)
        val viewLoc = IntArray(2)
        overlayHost.getLocationInWindow(hostLoc)
        v.getLocationInWindow(viewLoc)
        val cx = (viewLoc[0] - hostLoc[0]) + (v.width * 0.5f)
        val cy = (viewLoc[1] - hostLoc[1]) + (v.height * 0.5f)
        return cx to cy
    }

    private fun showLockPillAboveMic() {
        lockPillView.animate().cancel()
        lockPillView.setLockProgress(0f, armed = false)
        val (cx, cy) = computeViewCenterInHost(micBtn)
        val pw = dp(40)
        val ph = dp(64)
        val targetX = cx - pw * 0.5f
        val targetY = (cy - dpF(92f) - ph * 0.5f).coerceAtLeast(dpF(12f))
        lockPillView.translationX = targetX
        lockPillView.translationY = targetY + dpF(26f)
        lockPillView.scaleX = 0.55f
        lockPillView.scaleY = 0.55f
        lockPillView.alpha = 0f
        lockPillView.visibility = View.VISIBLE
        lockPillView.bringToFront()
        lockPillView.animate()
            .translationY(targetY)
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(235L)
            .setInterpolator(OvershootInterpolator(1.55f))
            .start()
    }

    private fun hideLockPill(lockedConfirm: Boolean) {
        if (lockPillView.visibility != View.VISIBLE) return
        lockPillView.animate().cancel()
        val shiftY = if (lockedConfirm) -dpF(18f) else dpF(16f)
        lockPillView.animate()
            .translationYBy(shiftY)
            .scaleX(0.65f)
            .scaleY(0.65f)
            .alpha(0f)
            .setDuration(175L)
            .setInterpolator(AccelerateInterpolator(1.5f))
            .withEndAction {
                lockPillView.visibility = View.GONE
                lockPillView.scaleX = 1f
                lockPillView.scaleY = 1f
            }
            .start()
    }

    private fun showPulseRingAtMic() {
        pulseRingView.animate().cancel()
        pulseRingView.setCancelProgress(0f)
        positionPulseRingAtMic()
        pulseRingView.visibility = View.VISIBLE
        pulseRingView.alpha = 0f
        pulseRingView.scaleX = 0.6f
        pulseRingView.scaleY = 0.6f
        pulseRingView.setRunning(true)
        pulseRingView.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(200L)
            .setInterpolator(DecelerateInterpolator(1.8f))
            .start()
    }

    private fun positionPulseRingAtMic() {
        if (overlayHost.width <= 0 || micBtn.width <= 0) return
        val (cx, cy) = computeViewCenterInHost(micBtn)
        val rw = if (pulseRingView.width > 0) pulseRingView.width.toFloat() else dpF(76f)
        val rh = if (pulseRingView.height > 0) pulseRingView.height.toFloat() else dpF(76f)
        pulseRingView.translationX = cx - rw * 0.5f
        pulseRingView.translationY = cy - rh * 0.5f
    }

    private fun hidePulseRing() {
        pulseRingView.animate().cancel()
        pulseRingView.animate()
            .alpha(0f)
            .scaleX(0.55f)
            .scaleY(0.55f)
            .setDuration(160L)
            .setInterpolator(AccelerateInterpolator(1.4f))
            .withEndAction {
                pulseRingView.setRunning(false)
                pulseRingView.visibility = View.GONE
            }
            .start()
    }

    private fun rubberBand(dist: Float, maxDist: Float): Float {
        if (dist <= 0f) return 0f
        return (maxDist * (1f - exp((-dist / maxDist).toDouble()).toFloat()) * 1.15f).coerceAtMost(maxDist)
    }

    private fun performHaptic(type: Int) {
        try {
            micBtn.performHapticFeedback(
                type,
                HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
            )
        } catch (_: Throwable) {}
    }

    // =========================================================================
    // Живые вертикальные полосы эквалайзера (MD3E, VSync 60–120 FPS, 0 аллокаций)
    // =========================================================================
    private class Md3eVoiceEqualizerView(
        ctx: Context,
        private val pal: ExpressivePalette
    ) : View(ctx) {
        private val d = resources.displayMetrics.density
        private fun dpF(v: Float): Float = v * d

        var onCancelClicked: (() -> Unit)? = null

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1f)
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val timerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = dpF(12.2f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            fontFeatureSettings = "tnum"
        }
        private val cancelHintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = dpF(12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        private val closeCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val closeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.8f)
            strokeCap = Paint.Cap.ROUND
        }

        private val bgRect = RectF()
        private val barRect = RectF()
        private val closeHitRect = RectF()

        private val maxBars = 28
        private val barPos = FloatArray(maxBars) { 0.14f }
        private val barVel = FloatArray(maxBars)
        private val barSeed = FloatArray(maxBars) { i -> ((i * 37 + 13) % 19) / 19f }

        private var running = false
        private var lockedMode = false
        private var lockedAnim = 0f
        private var cancelProgress = 0f
        private var rmsTarget = 0f
        private var rmsSmooth = 0f
        private var enterProgress = 0f
        private var startTimeMs = 0L
        private var lastFrameNs = 0L
        private var phase = 0f
        private var closePressed = false

        private val tickRunnable = Runnable { stepFrame() }

        fun resetVisualState() {
            startTimeMs = SystemClock.uptimeMillis()
            enterProgress = 0f
            rmsTarget = 0f
            rmsSmooth = 0f
            cancelProgress = 0f
            phase = 0f
            for (i in 0 until maxBars) {
                barPos[i] = 0.08f
                barVel[i] = 0f
            }
            invalidate()
        }

        fun setLockedMode(locked: Boolean) {
            lockedMode = locked
            invalidate()
        }

        fun setCancelProgress(p: Float) {
            val c = p.coerceIn(0f, 1f)
            if (abs(c - cancelProgress) > 0.002f) {
                cancelProgress = c
                invalidate()
            }
        }

        fun pushRms(norm: Float) {
            val boosted = norm.coerceIn(0f, 1f).pow(0.62f)
            rmsTarget = maxOf(boosted, rmsTarget * 0.72f)
        }

        fun setRunning(active: Boolean) {
            if (running == active) return
            running = active
            removeCallbacks(tickRunnable)
            if (active) {
                lastFrameNs = System.nanoTime()
                postOnAnimation(tickRunnable)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!lockedMode) return true
            val x = event.x
            val y = event.y
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (closeHitRect.contains(x, y)) {
                        closePressed = true
                        invalidate()
                        return true
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val wasPressed = closePressed
                    closePressed = false
                    invalidate()
                    if (wasPressed && closeHitRect.contains(x, y)) {
                        onCancelClicked?.invoke()
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    closePressed = false
                    invalidate()
                }
            }
            return true
        }

        private fun stepFrame() {
            if (!running) return
            val nowNs = System.nanoTime()
            val dt = ((nowNs - lastFrameNs) / 1_000_000_000f).coerceIn(0.004f, 0.045f)
            lastFrameNs = nowNs

            enterProgress = (enterProgress + dt * 4.4f).coerceAtMost(1f)
            val targetLock = if (lockedMode) 1f else 0f
            lockedAnim += (targetLock - lockedAnim) * (dt * 11f).coerceAtMost(1f)

            // Быстрый подъём, мягкий спад RMS
            val rmsRate = if (rmsTarget > rmsSmooth) 18f else 7.5f
            rmsSmooth += (rmsTarget - rmsSmooth) * (dt * rmsRate).coerceAtMost(1f)
            rmsTarget = (rmsTarget - dt * 2.1f).coerceAtLeast(0f)

            phase += dt * (4.8f + rmsSmooth * 6.5f)

            val stiffness = 190f
            val damping = 16.5f
            for (i in 0 until maxBars) {
                val u = i.toFloat() / (maxBars - 1).coerceAtLeast(1)
                val envelope = 0.36f + 0.64f * sin(u * PI.toFloat())
                val wave1 = 0.5f + 0.5f * sin(phase + i * 0.68f)
                val wave2 = 0.5f + 0.5f * sin(phase * 1.47f - i * 1.15f + barSeed[i] * 6.28f)
                val organic = 0.55f * wave1 + 0.45f * wave2
                val idleBreath = (0.11f + 0.09f * wave1) * envelope
                val voiceBoost = rmsSmooth * (0.34f + 0.78f * organic) * envelope
                // Каскадное раскрытие справа налево (от микрофона к левому краю)
                val stagger = ((enterProgress * 1.35f) - (1f - u) * 0.35f).coerceIn(0f, 1f)
                val target = ((idleBreath + voiceBoost) * stagger).coerceIn(0.08f, 1f)

                val force = (target - barPos[i]) * stiffness
                barVel[i] = (barVel[i] + force * dt) * exp((-damping * dt).toDouble()).toFloat()
                barPos[i] = (barPos[i] + barVel[i] * dt).coerceIn(0.07f, 1.05f)
            }

            invalidate()
            postOnAnimation(tickRunnable)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 4f || h <= 4f) return

            val r = h * 0.5f
            val pad = dpF(1f)
            bgRect.set(pad, pad, w - pad, h - pad)

            val baseFill = Md3eStyle.blendColors(pal.surfaceContainerHigh, pal.primary, 0.09f)
            val fillCol = Md3eStyle.blendColors(baseFill, pal.errorContainer, cancelProgress * 0.85f)
            bgPaint.color = fillCol
            canvas.drawRoundRect(bgRect, r, r, bgPaint)

            val baseStroke = Md3eStyle.blendColors(pal.outlineVariant, pal.primary, 0.38f)
            strokePaint.color = Md3eStyle.blendColors(baseStroke, pal.onErrorContainer, cancelProgress)
            canvas.drawRoundRect(bgRect, r, r, strokePaint)

            val cy = h * 0.5f
            var leftCursor = dpF(10f)

            // Кнопка отмены «✕» в зафиксированном режиме
            if (lockedAnim > 0.02f) {
                val btnR = dpF(12.5f) * lockedAnim * (if (closePressed) 0.88f else 1f)
                val bx = leftCursor + dpF(11f)
                closeHitRect.set(bx - dpF(18f), 0f, bx + dpF(18f), h)
                closeCirclePaint.color = Md3eStyle.blendColors(pal.surfaceContainer, pal.errorContainer, if (closePressed) 0.7f else 0.15f)
                closeCirclePaint.alpha = (lockedAnim * 255f).toInt().coerceIn(0, 255)
                canvas.drawCircle(bx, cy, btnR, closeCirclePaint)

                val cr = dpF(4.2f) * lockedAnim
                closeStrokePaint.color = if (closePressed) pal.onErrorContainer else pal.onSurfaceVariant
                closeStrokePaint.alpha = (lockedAnim * 255f).toInt().coerceIn(0, 255)
                canvas.drawLine(bx - cr, cy - cr, bx + cr, cy + cr, closeStrokePaint)
                canvas.drawLine(bx + cr, cy - cr, bx - cr, cy + cr, closeStrokePaint)
                leftCursor += dpF(28f) * lockedAnim
            } else {
                closeHitRect.setEmpty()
            }

            // Пульсирующая точка записи + таймер
            val elapsedSec = ((SystemClock.uptimeMillis() - startTimeMs) / 1000L).coerceAtLeast(0L)
            val pulse = 0.45f + 0.55f * (0.5f + 0.5f * sin(phase * 1.15f))
            val dotCol = Md3eStyle.blendColors(pal.primary, pal.onErrorContainer, maxOf(0.35f, cancelProgress))
            dotPaint.color = dotCol
            dotPaint.alpha = ((0.45f + 0.55f * pulse) * 255f).toInt().coerceIn(0, 255)
            val dotX = leftCursor + dpF(4f)
            canvas.drawCircle(dotX, cy, dpF(3.8f) + rmsSmooth * dpF(1.1f), dotPaint)

            val mins = elapsedSec / 60L
            val secs = elapsedSec % 60L
            val timeText = "$mins:${if (secs < 10L) "0" else ""}$secs"
            timerPaint.color = Md3eStyle.blendColors(pal.onSurface, pal.onErrorContainer, cancelProgress * 0.7f)
            val fm = timerPaint.fontMetrics
            val textBaseY = cy - (fm.ascent + fm.descent) * 0.5f
            val timeX = dotX + dpF(9f)
            canvas.drawText(timeText, timeX, textBaseY, timerPaint)

            val barsLeft = timeX + timerPaint.measureText("0:00") + dpF(10f)
            val cancelLabel = if (cancelProgress > 0.85f) "Отпустить" else "‹ Отмена"
            val hintAlpha = if (lockedMode) 0f else ((cancelProgress - 0.06f) / 0.35f).coerceIn(0f, 1f)
            val hintW = if (hintAlpha > 0.02f) cancelHintPaint.measureText(cancelLabel) + dpF(10f) else 0f
            val barsRight = (w - dpF(12f) - hintW * hintAlpha).coerceAtLeast(barsLeft + dpF(24f))

            // Вертикальные MD3E полосы эквалайзера
            val availW = (barsRight - barsLeft).coerceAtLeast(0f)
            val barW = dpF(3.1f)
            val barGap = dpF(3.1f)
            val step = barW + barGap
            val count = ((availW + barGap) / step).toInt().coerceIn(6, maxBars)
            val totalBarsW = count * barW + (count - 1) * barGap
            val startX = barsLeft + (availW - totalBarsW) * 0.5f - cancelProgress * dpF(8f)
            val maxBarH = (h - dpF(12f)).coerceAtLeast(dpF(12f))
            val minBarH = dpF(4f)
            val barRadius = barW * 0.5f

            val activeBarCol = Md3eStyle.blendColors(pal.primary, pal.onErrorContainer, cancelProgress)
            val softBarCol = Md3eStyle.blendColors(pal.onSurfaceVariant, pal.onErrorContainer, cancelProgress)

            for (i in 0 until count) {
                val sampleIdx = ((i.toFloat() / (count - 1).coerceAtLeast(1)) * (maxBars - 1)).roundToInt().coerceIn(0, maxBars - 1)
                val amp = barPos[sampleIdx].coerceIn(0.07f, 1f)
                val bh = (minBarH + (maxBarH - minBarH) * amp).coerceIn(minBarH, maxBarH)
                val bx = startX + i * step
                if (bx + barW < barsLeft - dpF(4f) || bx > w - dpF(6f)) continue
                barPaint.color = Md3eStyle.blendColors(softBarCol, activeBarCol, (0.35f + amp * 0.65f).coerceIn(0f, 1f))
                barPaint.alpha = ((1f - cancelProgress * 0.25f) * 255f).toInt().coerceIn(0, 255)
                barRect.set(bx, cy - bh * 0.5f, bx + barW, cy + bh * 0.5f)
                canvas.drawRoundRect(barRect, barRadius, barRadius, barPaint)
            }

            // Плавный слайд-ин подсказки отмены при свайпе влево
            if (hintAlpha > 0.02f) {
                cancelHintPaint.color = Md3eStyle.blendColors(pal.onSurfaceVariant, pal.onErrorContainer, cancelProgress)
                cancelHintPaint.alpha = (hintAlpha * 255f).toInt().coerceIn(0, 255)
                val hx = w - dpF(12f) - cancelHintPaint.measureText(cancelLabel)
                val cfm = cancelHintPaint.fontMetrics
                val hy = cy - (cfm.ascent + cfm.descent) * 0.5f
                canvas.drawText(cancelLabel, hx, hy, cancelHintPaint)
            }
        }
    }

    // =========================================================================
    // Всплывающая MD3E-пилюля фиксации (замочек + анимированная дужка)
    // =========================================================================
    private class Md3eLockPillView(
        ctx: Context,
        private val pal: ExpressivePalette
    ) : View(ctx) {
        private val d = resources.displayMetrics.density
        private fun dpF(v: Float): Float = v * d

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.1f)
        }
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val shacklePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(2.1f)
            strokeCap = Paint.Cap.ROUND
        }
        private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.8f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val pillRect = RectF()
        private val bodyRect = RectF()
        private val arcRect = RectF()

        private var progress = 0f
        private var armed = false

        fun setLockProgress(p: Float, armed: Boolean) {
            val c = p.coerceIn(0f, 1f)
            if (abs(c - progress) > 0.005f || this.armed != armed) {
                progress = c
                this.armed = armed
                invalidate()
            }
        }

        fun playLockSnapBounce() {
            animate().cancel()
            scaleX = 1.18f
            scaleY = 1.18f
            animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(220L)
                .setInterpolator(OvershootInterpolator(2.2f))
                .start()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 4f || h <= 4f) return

            val compress = progress * dpF(12f)
            val topY = dpF(1f) + compress * 0.5f
            val botY = h - dpF(1f) - compress * 0.5f
            val r = (w - dpF(2f)) * 0.5f
            pillRect.set(dpF(1f), topY, w - dpF(1f), botY)

            val fill = if (armed) {
                pal.primary
            } else {
                Md3eStyle.blendColors(pal.surfaceContainerHigh, pal.secondaryContainer, progress)
            }
            bgPaint.color = fill
            canvas.drawRoundRect(pillRect, r, r, bgPaint)

            strokePaint.color = Md3eStyle.blendColors(pal.outlineVariant, pal.primary, if (armed) 1f else progress)
            canvas.drawRoundRect(pillRect, r, r, strokePaint)

            val fg = if (armed) pal.onPrimary else Md3eStyle.blendColors(pal.onSurface, pal.onSecondaryContainer, progress)
            val cx = w * 0.5f
            val lockCy = topY + dpF(24f) - compress * 0.15f

            // Дужка замка: при progress 0->1 плавно опускается и защёлкивается
            val shackleLift = (1f - progress) * dpF(3.5f)
            val shR = dpF(4.4f)
            shacklePaint.color = fg
            arcRect.set(cx - shR, lockCy - dpF(9.5f) - shackleLift, cx + shR, lockCy - dpF(0.7f) - shackleLift)
            canvas.drawArc(arcRect, 180f, 180f, false, shacklePaint)
            // Левая ножка дужки всегда входит в корпус, правая — защёлкивается при закрытии
            canvas.drawLine(cx - shR, lockCy - dpF(5.1f) - shackleLift, cx - shR, lockCy - dpF(2.0f), shacklePaint)
            val rightFootBot = lockCy - dpF(4.8f) - shackleLift + progress * dpF(3.0f)
            canvas.drawLine(cx + shR, lockCy - dpF(5.1f) - shackleLift, cx + shR, rightFootBot, shacklePaint)

            // Корпус замка
            val bw = dpF(13.5f)
            val bh = dpF(10.5f)
            bodyRect.set(cx - bw * 0.5f, lockCy - dpF(2.2f), cx + bw * 0.5f, lockCy - dpF(2.2f) + bh)
            iconPaint.color = fg
            canvas.drawRoundRect(bodyRect, dpF(3.2f), dpF(3.2f), iconPaint)

            // Скважина
            iconPaint.color = fill
            canvas.drawCircle(cx, bodyRect.centerY(), dpF(1.6f), iconPaint)

            // Нижний шеврон вверх (исчезает по мере подтягивания к замку)
            val chevAlpha = (1f - progress * 1.45f).coerceIn(0f, 1f)
            if (chevAlpha > 0.03f) {
                chevronPaint.color = pal.onSurfaceVariant
                chevronPaint.alpha = (chevAlpha * 210f).toInt().coerceIn(0, 255)
                val chy = botY - dpF(12f)
                val chw = dpF(4.5f)
                val chh = dpF(3.2f)
                canvas.drawLine(cx - chw, chy + chh, cx, chy, chevronPaint)
                canvas.drawLine(cx, chy, cx + chw, chy + chh, chevronPaint)
            }
        }
    }

    // =========================================================================
    // Мягкий пульсирующий ореол за кнопкой микрофона (реагирует на голос)
    // =========================================================================
    private class Md3eMicPulseRingView(
        ctx: Context,
        private val pal: ExpressivePalette
    ) : View(ctx) {
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var running = false
        private var rmsTarget = 0f
        private var rmsSmooth = 0f
        private var cancelProgress = 0f
        private var phase = 0f
        private var lastFrameNs = 0L

        private val tickRunnable = Runnable { step() }

        fun pushRms(norm: Float) {
            rmsTarget = maxOf(norm.coerceIn(0f, 1f).pow(0.65f), rmsTarget * 0.7f)
        }

        fun setCancelProgress(p: Float) {
            cancelProgress = p.coerceIn(0f, 1f)
            invalidate()
        }

        fun setRunning(active: Boolean) {
            if (running == active) return
            running = active
            removeCallbacks(tickRunnable)
            if (active) {
                lastFrameNs = System.nanoTime()
                postOnAnimation(tickRunnable)
            }
        }

        private fun step() {
            if (!running) return
            val now = System.nanoTime()
            val dt = ((now - lastFrameNs) / 1_000_000_000f).coerceIn(0.004f, 0.045f)
            lastFrameNs = now
            rmsSmooth += (rmsTarget - rmsSmooth) * (dt * 14f).coerceAtMost(1f)
            rmsTarget = (rmsTarget - dt * 2.4f).coerceAtLeast(0f)
            phase += dt * 4.2f
            invalidate()
            postOnAnimation(tickRunnable)
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width * 0.5f
            val cy = height * 0.5f
            val maxR = minOf(cx, cy)
            if (maxR <= 2f) return
            val breath = 0.5f + 0.5f * sin(phase)
            val rad = maxR * (0.62f + 0.10f * breath + 0.26f * rmsSmooth)
            val col = Md3eStyle.blendColors(pal.primary, pal.onErrorContainer, cancelProgress)
            ringPaint.color = col
            ringPaint.alpha = ((0.18f + 0.16f * rmsSmooth) * 255f).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, rad, ringPaint)
        }
    }
}
