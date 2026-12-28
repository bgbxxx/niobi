package com.boogie.agent

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

enum class UpdateChannel(val id: String, val label: String, val shortTag: String) {
    STABLE("stable", "Стабильный (latest)", "latest"),
    DEV("dev", "Тестовый (dev)", "dev")
}

object UpdateChecker {
    private const val REPO_SLUG = "bgbxxx/niobi"
    private const val RELEASES_API_LATEST = "https://api.github.com/repos/$REPO_SLUG/releases/latest"
    private const val RELEASES_API_DEV = "https://api.github.com/repos/$REPO_SLUG/releases/tags/dev"
    private const val RELEASES_WEB_LATEST = "https://github.com/$REPO_SLUG/releases/latest"
    private const val RELEASES_WEB_DEV = "https://github.com/$REPO_SLUG/releases/tag/dev"
    private const val RELEASES_WEB_ASSETS_PREFIX = "https://github.com/$REPO_SLUG/releases/expanded_assets/"
    private const val PREFS_NAME = "niobi_updater_prefs"
    private const val KEY_LAST_SEEN_VERSION = "last_seen_version"
    private const val KEY_LAST_AUTO_CHECK_MS = "last_auto_check_ms"
    private const val KEY_CACHED_ETAG_PREFIX = "cached_release_etag_"
    private const val KEY_CACHED_JSON_PREFIX = "cached_release_json_"
    private const val AUTO_CHECK_COOLDOWN_MS = 6L * 60L * 60L * 1000L

    fun getActiveChannel(context: Context): UpdateChannel {
        val prefs = PrefsManager(context.applicationContext)
        return if (prefs.devModeEnabled && prefs.updateChannel == "dev") {
            UpdateChannel.DEV
        } else {
            UpdateChannel.STABLE
        }
    }

    fun clearCache(context: Context) {
        try {
            val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            sp.edit()
                .remove(KEY_LAST_AUTO_CHECK_MS)
                .remove("${KEY_CACHED_ETAG_PREFIX}stable")
                .remove("${KEY_CACHED_JSON_PREFIX}stable")
                .remove("${KEY_CACHED_ETAG_PREFIX}dev")
                .remove("${KEY_CACHED_JSON_PREFIX}dev")
                .apply()
        } catch (_: Exception) {}
    }

    private data class ReleaseInfo(
        val tag: String,
        val title: String,
        val notes: String,
        val htmlUrl: String,
        val apkUrl: String,
        val apkName: String,
        val isEncrypted: Boolean = apkName.endsWith(".enc", ignoreCase = true)
    )

    @Volatile
    private var isDownloading = false

    private val apiClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    private val downloadClient = apiClient.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private fun updatesDir(context: Context): File = File(context.cacheDir, "updates")

    fun cleanupAfterUpdate(context: Context) {
        val appCtx = context.applicationContext
        Thread {
            if (isDownloading) return@Thread
            try {
                val sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val prevVer = sp.getString(KEY_LAST_SEEN_VERSION, null)
                val curVer = BuildConfig.VERSION_NAME.trim()
                val versionChanged = prevVer != null && prevVer != curVer

                val dir = updatesDir(appCtx)
                var freedBytes = 0L
                var removedCount = 0
                if (dir.exists()) {
                    val now = System.currentTimeMillis()
                    dir.listFiles()?.forEach { file ->
                        val isTemp = file.name.endsWith(".part", ignoreCase = true) ||
                            file.name.endsWith(".enc", ignoreCase = true)
                        val isStale = (now - file.lastModified()) > 30 * 60 * 1000L
                        if (versionChanged || isTemp || isStale) {
                            val sz = file.length()
                            if (file.delete()) {
                                freedBytes += sz
                                removedCount++
                            }
                        }
                    }
                    if (dir.listFiles().isNullOrEmpty()) {
                        dir.delete()
                    }
                }
                AttachmentManager.cleanupStaleTempCaches(appCtx)

                if (prevVer != curVer) {
                    sp.edit().putString(KEY_LAST_SEEN_VERSION, curVer).apply()
                }

                if (versionChanged && removedCount > 0) {
                    val mb = String.format(Locale.US, "%.1f", freedBytes / (1024.0 * 1024.0))
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(
                            appCtx,
                            "Обновление установлено • APK удалён ($mb МБ)",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } catch (_: Exception) {}
        }.start()
    }

    fun checkOnLaunchIfDue(activity: AppCompatActivity) {
        if (isDownloading) return
        val appCtx = activity.applicationContext
        val sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val last = sp.getLong(KEY_LAST_AUTO_CHECK_MS, Long.MIN_VALUE)
        if (last != Long.MIN_VALUE && last > 1_600_000_000_000L && now >= last && (now - last) < AUTO_CHECK_COOLDOWN_MS) return
        sp.edit().putLong(KEY_LAST_AUTO_CHECK_MS, now).apply()
        checkAndShow(activity = activity, silent = true, forceRefresh = false, onDone = null)
    }

    fun checkAndShow(activity: AppCompatActivity, onDone: (() -> Unit)? = null) =
        checkAndShow(activity = activity, silent = false, forceRefresh = false, onDone = onDone)

    fun checkAndShow(activity: AppCompatActivity, forceRefresh: Boolean, onDone: (() -> Unit)? = null) =
        checkAndShow(activity = activity, silent = false, forceRefresh = forceRefresh, onDone = onDone)

    private fun isApkAssetName(name: String): Boolean =
        name.endsWith(".apk", ignoreCase = true) || name.endsWith(".apk.enc", ignoreCase = true)

    private fun isDevAliasAssetName(name: String): Boolean =
        name.equals("Niobi_dev.apk", ignoreCase = true) || name.equals("Niobi_dev.apk.enc", ignoreCase = true)

    private fun extractCommitHash(text: String): String {
        return Regex("""(?:коммита\s+|\(|v?\d+\.\d+\.|Niobi_\d+\.\d+\.)([0-9a-f]{7})(?:[#_\-)\s]|$|\.apk(?:\.enc)?)""", RegexOption.IGNORE_CASE)
            .find(text)?.groupValues?.getOrNull(1).orEmpty()
    }

    private fun extractBuildNumber(text: String): Int? {
        val m = Regex("""(?:[0-9a-f]{7}#(\d+)|Niobi_\d+\.\d+\.[0-9a-f]{7}_(\d+)\.apk(?:\.enc)?)""", RegexOption.IGNORE_CASE)
            .find(text) ?: return null
        val raw = m.groupValues.getOrNull(1)?.takeIf { it.isNotEmpty() }
            ?: m.groupValues.getOrNull(2)?.takeIf { it.isNotEmpty() }
            ?: return null
        return raw.toIntOrNull()
    }

    private fun parseApiReleaseJson(bodyStr: String): ReleaseInfo? {
        return try {
            val json = JSONObject(bodyStr)
            if (json.optBoolean("draft", false)) return null
            val tag = json.optString("tag_name", "").trim()
            val title = json.optString("name", "").trim().ifEmpty { tag }
            val notes = json.optString("body", "").trim()
            val htmlUrl = json.optString("html_url", "https://github.com/$REPO_SLUG/releases").trim()

            val titleHash = extractCommitHash(title)
            val apkCandidates = mutableListOf<Triple<String, String, String>>()
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name", "").trim()
                    val url = a.optString("browser_download_url", "").trim()
                    if (isApkAssetName(name) && url.isNotEmpty()) {
                        val updatedAt = a.optString("updated_at", "").trim()
                        apkCandidates.add(Triple(url, name, updatedAt))
                    }
                }
            }
            if (apkCandidates.isEmpty()) return null

            val nonAlias = apkCandidates.filter { !isDevAliasAssetName(it.second) }
            val chosen = (if (titleHash.isNotEmpty()) {
                nonAlias.firstOrNull { it.second.contains(titleHash, ignoreCase = true) }
            } else null)
                ?: nonAlias.maxByOrNull { it.third }
                ?: apkCandidates.maxByOrNull { it.third }
                ?: return null

            val chosenName = chosen.second.ifBlank { "Niobi_update.apk" }
            ReleaseInfo(
                tag = tag,
                title = title,
                notes = notes,
                htmlUrl = htmlUrl,
                apkUrl = chosen.first,
                apkName = chosenName,
                isEncrypted = chosenName.endsWith(".enc", ignoreCase = true)
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun htmlToPlainText(rawHtml: String): String {
        if (rawHtml.isBlank()) return ""
        val pre = rawHtml
            .replace(Regex("<li[^>]*>", RegexOption.IGNORE_CASE), "• ")
            .replace(Regex("</li>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("</(?:p|div|h[1-6]|tr)>", RegexOption.IGNORE_CASE), "\n")
        val spanned = android.text.Html.fromHtml(pre, android.text.Html.FROM_HTML_MODE_LEGACY).toString()
        return spanned
            .replace('\u00A0', ' ')
            .replace(Regex("[ \\t]+\\n"), "\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    private fun extractMarkdownBodyHtml(html: String): String {
        val openMatch = Regex(
            """<div[^>]*class="[^"]*markdown-body[^"]*"[^>]*>""",
            RegexOption.IGNORE_CASE
        ).find(html) ?: return ""
        val divTagRegex = Regex("</?div\\b[^>]*>", RegexOption.IGNORE_CASE)
        var depth = 1
        var cursor = openMatch.range.last + 1
        while (cursor < html.length && depth > 0) {
            val m = divTagRegex.find(html, cursor) ?: break
            if (m.value.startsWith("</", ignoreCase = true)) {
                depth--
                if (depth == 0) {
                    return html.substring(openMatch.range.last + 1, m.range.first)
                }
            } else if (!m.value.trimEnd().endsWith("/>")) {
                depth++
            }
            cursor = m.range.last + 1
        }
        return ""
    }

    private fun htmlToReleaseMarkdown(rawHtml: String): String {
        if (rawHtml.isBlank()) return ""
        val pre = rawHtml
            .replace(Regex("<a[^>]*class=\"[^\"]*anchor[^\"]*\"[^>]*>[\\s\\S]*?</a>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<h[1-3][^>]*>", RegexOption.IGNORE_CASE), "\n### ")
            .replace(Regex("</h[1-3]>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<li[^>]*>", RegexOption.IGNORE_CASE), "• ")
            .replace(Regex("</li>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("</(?:p|div|h[4-6]|tr)>", RegexOption.IGNORE_CASE), "\n")
        val spanned = android.text.Html.fromHtml(pre, android.text.Html.FROM_HTML_MODE_LEGACY).toString()
        return spanned
            .replace('\u00A0', ' ')
            .replace(Regex("[ \\t]+\\n"), "\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    private val RELEASE_SECTION_MD_RE = Regex("^###\\s+(.+)$")
    private val RELEASE_SECTION_PLAIN_RE = Regex(
        """^(?:Niobi(?:\s+Dev)?\s+)?v?\d+\.\d+(?:\.[0-9a-zA-Z]+)*(?:#\d+)?(?:\s*\([0-9a-f]{7}\))?$""",
        RegexOption.IGNORE_CASE
    )

    private fun filterReleaseNotesForCurrentVersion(
        rawNotes: String,
        localBuildNum: Int?,
        localHash: String,
        isUpToDate: Boolean
    ): Pair<String, Int> {
        val text = rawNotes.trim()
        if (text.isEmpty()) return "" to 0

        val sections = mutableListOf<Pair<String, String>>()
        var curHeader: String? = null
        val curBody = mutableListOf<String>()

        for (raw in text.lines()) {
            val trimmed = raw.trim()
            val mdMatch = RELEASE_SECTION_MD_RE.matchEntire(trimmed)
            val isPlainHeader = mdMatch == null &&
                trimmed.isNotEmpty() &&
                !trimmed.startsWith("•") &&
                !trimmed.startsWith("-") &&
                !trimmed.startsWith("*") &&
                (trimmed.contains("#") || trimmed.startsWith("v", ignoreCase = true) || trimmed.startsWith("Niobi", ignoreCase = true)) &&
                RELEASE_SECTION_PLAIN_RE.matches(trimmed)

            if (mdMatch != null || isPlainHeader) {
                if (curHeader != null) {
                    val b = curBody.joinToString("\n").trim()
                    if (b.isNotEmpty()) sections.add(curHeader to b)
                }
                curHeader = (mdMatch?.groupValues?.getOrNull(1) ?: trimmed).trim()
                curBody.clear()
            } else if (curHeader != null) {
                curBody.add(raw.trimEnd())
            }
        }
        if (curHeader != null) {
            val b = curBody.joinToString("\n").trim()
            if (b.isNotEmpty()) sections.add(curHeader to b)
        }

        if (sections.isEmpty()) {
            return text.take(12_000) to (if (isUpToDate) 0 else 1)
        }

        if (isUpToDate) {
            val (h, b) = sections.first()
            return "### $h\n$b" to 0
        }

        val missed = mutableListOf<Pair<String, String>>()
        for ((hdr, body) in sections) {
            val secBuild = extractBuildNumber(hdr)
            val secHash = extractCommitHash(hdr)
            if (localBuildNum != null && secBuild != null) {
                if (secBuild < localBuildNum) break
                if (secBuild == localBuildNum && (localHash.isEmpty() || secHash.isEmpty() || secHash.equals(localHash, ignoreCase = true))) {
                    break
                }
            } else if (localHash.isNotEmpty() && (
                    (secHash.isNotEmpty() && secHash.equals(localHash, ignoreCase = true)) ||
                        hdr.contains(localHash, ignoreCase = true)
                    )
            ) {
                break
            }
            missed.add(hdr to body)
        }

        val chosen = missed.ifEmpty { listOf(sections.first()) }
        val maxChars = 16_000
        val out = StringBuilder()
        var truncated = false
        for ((idx, pair) in chosen.withIndex()) {
            val block = "### ${pair.first}\n${pair.second}"
            val sep = if (out.isNotEmpty()) "\n\n" else ""
            if (idx > 0 && out.length + sep.length + block.length > maxChars) {
                truncated = true
                break
            }
            out.append(sep).append(block)
        }
        if (truncated) {
            out.append("\n\n…полный список изменений доступен на GitHub.")
        }
        return out.toString() to chosen.size
    }

    private fun pluralizeUpdates(count: Int): String {
        val mod100 = count % 100
        val mod10 = count % 10
        return when {
            mod100 in 11..14 -> "обновлений"
            mod10 == 1 -> "обновление"
            mod10 in 2..4 -> "обновления"
            else -> "обновлений"
        }
    }

    private fun extractApkLinkFromHtml(html: String, preferredHash: String = ""): Pair<String, String>? {
        val matches = Regex(
            """href=["'](/[^"']*/releases/download/[^"']+\.apk(?:\.enc)?)["']""",
            RegexOption.IGNORE_CASE
        ).findAll(html).toList()
        if (matches.isEmpty()) return null
        val pairs = matches.map { m ->
            val rel = m.groupValues[1].replace("&amp;", "&")
            val fullUrl = if (rel.startsWith("http", ignoreCase = true)) rel else "https://github.com$rel"
            val fileName = Uri.decode(rel.substringAfterLast('/')).ifBlank { "Niobi_update.apk" }
            fullUrl to fileName
        }
        val nonAlias = pairs.filter { !isDevAliasAssetName(it.second) }
        if (preferredHash.isNotEmpty()) {
            nonAlias.firstOrNull { it.second.contains(preferredHash, ignoreCase = true) }?.let { return it }
        }
        return nonAlias.firstOrNull() ?: pairs.firstOrNull()
    }

    private fun fetchReleaseViaWeb(channel: UpdateChannel): ReleaseInfo? {
        val webUrl = if (channel == UpdateChannel.DEV) RELEASES_WEB_DEV else RELEASES_WEB_LATEST
        val pageReq = Request.Builder()
            .url(webUrl)
            .header("Accept", "text/html,application/xhtml+xml")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
            .get()
            .build()

        val (finalUrl, html) = downloadClient.newCall(pageReq).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string().orEmpty()
            if (body.isBlank()) return null
            resp.request.url.toString() to body
        }

        val tagFromUrl = if (finalUrl.contains("/releases/tag/")) {
            Uri.decode(finalUrl.substringAfter("/releases/tag/").substringBefore('?').substringBefore('#').trim())
        } else {
            ""
        }

        val pageTitleRaw = Regex("""<title>([\s\S]*?)</title>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)?.let { htmlToPlainText(it) }.orEmpty()
        val titleFromHead = if (pageTitleRaw.startsWith("Release ", ignoreCase = true)) {
            pageTitleRaw.removePrefix("Release ").substringBefore(" · ").trim()
        } else {
            ""
        }
        val h1Match = Regex("""<h1[^>]*>([\s\S]*?)</h1>""", RegexOption.IGNORE_CASE).find(html)
        val h1Text = h1Match?.groupValues?.getOrNull(1)?.let { htmlToPlainText(it) }.orEmpty()
        val rawTitle = titleFromHead.ifBlank { h1Text }
        val tag = tagFromUrl.ifEmpty { rawTitle }
        val titleHash = extractCommitHash(rawTitle)

        val notes = htmlToReleaseMarkdown(extractMarkdownBodyHtml(html))

        var apkPair = extractApkLinkFromHtml(html, titleHash)
        if (apkPair == null && tag.isNotEmpty()) {
            val assetsUrl = RELEASES_WEB_ASSETS_PREFIX + Uri.encode(tag)
            val assetsReq = Request.Builder()
                .url(assetsUrl)
                .header("Accept", "text/html")
                .header("X-Requested-With", "XMLHttpRequest")
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                .get()
                .build()
            try {
                downloadClient.newCall(assetsReq).execute().use { aResp ->
                    if (aResp.isSuccessful) {
                        apkPair = extractApkLinkFromHtml(aResp.body?.string().orEmpty(), titleHash)
                    }
                }
            } catch (_: Exception) {}
        }

        // Игнорируем голый тег (например, dev/latest без прикреплённого APK)
        val validApk = apkPair ?: return null
        if (validApk.first.isBlank()) return null

        val derivedTitle = if (rawTitle.isBlank() || rawTitle.equals("dev", ignoreCase = true) || rawTitle.equals("latest", ignoreCase = true)) {
            val fromFile = validApk.second
                .removeSuffix(".enc")
                .removeSuffix(".apk")
                .removePrefix("Niobi_")
                .trim()
                .replace(Regex("""([0-9a-f]{7})_(\d+)$""", RegexOption.IGNORE_CASE), "$1#$2")
            if (fromFile.isNotEmpty() && !fromFile.equals("dev", ignoreCase = true)) {
                val prefix = if (channel == UpdateChannel.DEV) "Niobi Dev v" else "Niobi v"
                "$prefix${fromFile.removePrefix("v")}"
            } else {
                rawTitle.ifBlank { tag }
            }
        } else {
            rawTitle
        }

        return ReleaseInfo(
            tag = tag,
            title = derivedTitle,
            notes = notes,
            htmlUrl = finalUrl.ifBlank { "https://github.com/$REPO_SLUG/releases" },
            apkUrl = validApk.first,
            apkName = validApk.second,
            isEncrypted = validApk.second.endsWith(".enc", ignoreCase = true)
        )
    }

    private fun checkAndShow(
        activity: AppCompatActivity,
        silent: Boolean,
        forceRefresh: Boolean = false,
        onDone: (() -> Unit)? = null
    ) {
        val appCtx = activity.applicationContext
        val channel = getActiveChannel(appCtx)
        val apiUrl = if (channel == UpdateChannel.DEV) RELEASES_API_DEV else RELEASES_API_LATEST
        val etagKey = "$KEY_CACHED_ETAG_PREFIX${channel.id}"
        val jsonKey = "$KEY_CACHED_JSON_PREFIX${channel.id}"
        Thread {
            try {
                val sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val cachedEtag = if (forceRefresh) "" else sp.getString(etagKey, "").orEmpty().trim()
                val cachedJson = if (forceRefresh) "" else sp.getString(jsonKey, "").orEmpty()

                var release: ReleaseInfo? = null
                var lastHttpCode = 0
                var apiException: Exception? = null

                try {
                    val reqBuilder = Request.Builder()
                        .url(apiUrl)
                        .header("Accept", "application/vnd.github+json")
                        .header("X-GitHub-Api-Version", "2022-11-28")
                        .header("User-Agent", "Niobi-Android/${BuildConfig.VERSION_NAME}")
                    if (cachedEtag.isNotEmpty() && cachedJson.isNotBlank()) {
                        reqBuilder.header("If-None-Match", cachedEtag)
                    }
                    apiClient.newCall(reqBuilder.get().build()).execute().use { resp ->
                        lastHttpCode = resp.code
                        when {
                            resp.code == 304 && cachedJson.isNotBlank() -> {
                                release = parseApiReleaseJson(cachedJson)
                            }
                            resp.isSuccessful -> {
                                val bodyStr = resp.body?.string().orEmpty()
                                val parsed = parseApiReleaseJson(bodyStr)
                                if (parsed != null) {
                                    release = parsed
                                    val newEtag = resp.header("ETag").orEmpty().trim()
                                    sp.edit()
                                        .putString(jsonKey, bodyStr)
                                        .putString(etagKey, newEtag)
                                        .apply()
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    apiException = e
                }

                // Фоллбэк на обычный веб-релиз github.com (без API-лимита 60 req/час на общий IP / VPN)
                if (release == null) {
                    release = try {
                        fetchReleaseViaWeb(channel)
                    } catch (e: Exception) {
                        if (apiException == null) apiException = e
                        null
                    }
                }

                val info = release
                if (info == null) {
                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        onDone?.invoke()
                        if (!silent) {
                            val errMsg = when {
                                lastHttpCode == 404 || lastHttpCode == 200 ->
                                    "Сборка канала ${channel.shortTag} сейчас обновляется на GitHub — повтори через минуту"
                                lastHttpCode == 403 || lastHttpCode == 429 ->
                                    "GitHub временно ограничил запросы с этого IP (HTTP $lastHttpCode) — попробуй сменить узел VPN"
                                lastHttpCode > 0 ->
                                    "Не удалось проверить обновления (HTTP $lastHttpCode)"
                                else ->
                                    "Ошибка сети: ${apiException?.message ?: "нет связи с GitHub"}"
                            }
                            Toast.makeText(activity, errMsg, Toast.LENGTH_LONG).show()
                        }
                    }
                    return@Thread
                }

                val currentVer = BuildConfig.VERSION_NAME.trim()
                val currentNorm = currentVer.removePrefix("v")
                val currentCore = currentNorm.substringBefore("-").substringBefore("#")
                val commitHash = extractCommitHash(currentNorm)
                val localBuildNum = extractBuildNumber(currentNorm) ?: BuildConfig.VERSION_CODE.takeIf { it > 1 }
                val primaryRemote = "${info.apkName} ${info.title} ${info.tag}"
                val remoteHash = extractCommitHash(info.apkName)
                    .ifEmpty { extractCommitHash(info.title) }
                    .ifEmpty { extractCommitHash(info.tag) }
                    .ifEmpty { extractCommitHash(info.notes) }
                val remoteBuildNum = extractBuildNumber(info.apkName)
                    ?: extractBuildNumber(info.title)
                    ?: extractBuildNumber(info.tag)
                val isSame = when {
                    localBuildNum != null && remoteBuildNum != null -> when {
                        remoteBuildNum > localBuildNum -> false
                        remoteBuildNum < localBuildNum -> true
                        commitHash.isNotEmpty() && remoteHash.isNotEmpty() ->
                            commitHash.equals(remoteHash, ignoreCase = true)
                        else -> true
                    }
                    commitHash.isNotEmpty() && remoteHash.isNotEmpty() ->
                        commitHash.equals(remoteHash, ignoreCase = true)
                    commitHash.isNotEmpty() ->
                        primaryRemote.contains(commitHash, ignoreCase = true)
                    else ->
                        (currentCore.isNotEmpty() && primaryRemote.contains(currentCore, ignoreCase = true)) ||
                            (info.tag.isNotEmpty() && !info.tag.equals("latest", ignoreCase = true) && !info.tag.equals("dev", ignoreCase = true) && currentVer.contains(info.tag.removePrefix("v"), ignoreCase = true))
                }

                val (displayNotes, missedCount) = filterReleaseNotesForCurrentVersion(
                    rawNotes = info.notes,
                    localBuildNum = localBuildNum,
                    localHash = commitHash,
                    isUpToDate = isSame
                )

                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    onDone?.invoke()
                    if (silent && isSame) return@runOnUiThread
                    showResultDialog(
                        activity = activity,
                        channel = channel,
                        currentVer = currentVer,
                        latestTitle = info.title.ifEmpty { "Последний релиз" },
                        notes = displayNotes,
                        apkUrl = info.apkUrl,
                        apkFileName = info.apkName,
                        htmlUrl = info.htmlUrl,
                        isUpToDate = isSame,
                        isEncrypted = info.isEncrypted,
                        missedCount = missedCount
                    )
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    onDone?.invoke()
                    if (!silent) {
                        Toast.makeText(activity, "Ошибка сети: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }.start()
    }

    private fun showResultDialog(
        activity: AppCompatActivity,
        channel: UpdateChannel,
        currentVer: String,
        latestTitle: String,
        notes: String,
        apkUrl: String,
        apkFileName: String,
        htmlUrl: String,
        isUpToDate: Boolean,
        isEncrypted: Boolean = false,
        missedCount: Int = 0
    ) {
        val pal = DynamicTheme.getPalette(activity)
        val d = activity.resources.displayMetrics.density
        val dp: (Int) -> Int = { (it * d).toInt() }

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
            background = GradientDrawable().apply {
                setColor(pal.bgSurface)
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), pal.outlineVariant)
            }
        }
        val titleTv = TextView(activity).apply {
            text = if (isUpToDate) "Установлена актуальная версия" else "Доступно обновление"
            textSize = 17.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(pal.primary)
        }
        card.addView(titleTv)
        val prefs = PrefsManager(activity)
        val chanLine = if (channel == UpdateChannel.DEV) "Канал: ${channel.label}\n" else ""
        val metaInfoTv = TextView(activity).apply {
            textSize = 13f
            setTextColor(pal.onSurfaceVariant)
            setPadding(0, dp(6), 0, dp(10))
        }
        fun refreshMetaInfo() {
            val encLine = if (isEncrypted) {
                if (prefs.devApkSecretKey.isNotBlank()) "\nЗащита: AES-256-GCM (ключ задан)"
                else "\nЗащита: AES-256-GCM (нужен ключ из dev settings)"
            } else ""
            metaInfoTv.text = "${chanLine}Текущая: v$currentVer\nНа GitHub: $latestTitle$encLine"
        }
        refreshMetaInfo()
        card.addView(metaInfoTv)

        if (notes.isNotBlank()) {
            if (!isUpToDate && missedCount > 1) {
                card.addView(TextView(activity).apply {
                    text = "Изменения за $missedCount ${pluralizeUpdates(missedCount)}:"
                    textSize = 12f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(pal.primary)
                    setPadding(dp(2), 0, 0, dp(6))
                })
            }
            val sv = object : ScrollView(activity) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val maxH = (activity.resources.displayMetrics.heightPixels * 0.36f).toInt().coerceIn(dp(150), dp(290))
                    val capped = MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST)
                    super.onMeasure(widthMeasureSpec, capped)
                }
            }.apply {
                isVerticalScrollBarEnabled = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                background = GradientDrawable().apply {
                    setColor(pal.surfaceContainer)
                    cornerRadius = dp(16).toFloat()
                }
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            val notesBox = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            try {
                MarkdownRenderer.renderInto(activity, notesBox, notes, pal, isSelectable = true)
            } catch (_: Throwable) {
                notesBox.removeAllViews()
                notesBox.addView(TextView(activity).apply {
                    text = notes
                    textSize = 12.5f
                    setTextColor(pal.onSurface)
                    setTextIsSelectable(true)
                })
            }
            sv.addView(notesBox)
            card.addView(sv)
        }

        // Блок прогресса загрузки (скрыт до старта)
        val progressBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(12), 0, 0)
        }
        val progressTv = TextView(activity).apply {
            text = "Подготовка загрузки..."
            textSize = 12.5f
            setTextColor(pal.onSurfaceVariant)
            setPadding(0, 0, 0, dp(6))
        }
        val progressBar = Md3eWavyProgressView(activity, pal).apply {
            max = 100
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(16)
            )
        }
        progressBox.addView(progressTv)
        progressBox.addView(progressBar)
        card.addView(progressBox)

        var dlg: AlertDialog? = null
        val activeCall = AtomicReference<Call?>(null)
        var readyApkFile: File? = null
        var needKeyPrompt = false

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(14), 0, 0)
        }

        fun pill(label: String, bg: Int, fg: Int): TextView {
            return TextView(activity).apply {
                text = label
                textSize = 13.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(fg)
                setPadding(dp(14), dp(9), dp(14), dp(9))
                background = GradientDrawable().apply {
                    setColor(bg)
                    cornerRadius = dp(20).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                Md3eStyle.applySpringPress(this, 0.95f)
            }
        }

        val cancelBtn = pill("Закрыть", pal.secondaryContainer, pal.onSecondaryContainer).apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(8)
        }
        val canInstallInApp = apkUrl.isNotEmpty() && (!isUpToDate || channel == UpdateChannel.DEV)
        val primaryLabel = when {
            !isUpToDate && apkUrl.isNotEmpty() -> "Обновить"
            isUpToDate && channel == UpdateChannel.DEV && apkUrl.isNotEmpty() -> "Переустановить"
            else -> "Открыть релиз"
        }
        val primaryBtn = pill(primaryLabel, pal.primary, pal.onPrimary)

        fun launchInstaller(apkFile: File) {
            if (!activity.packageManager.canRequestPackageInstalls()) {
                Toast.makeText(
                    activity,
                    "Разреши установку для Niobi и нажми «Установить APK»",
                    Toast.LENGTH_LONG
                ).show()
                try {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}")
                    )
                    activity.startActivity(intent)
                } catch (_: Exception) {
                    Toast.makeText(activity, "Открой настройки неизвестных источников вручную", Toast.LENGTH_SHORT).show()
                }
                primaryBtn.text = "Установить APK"
                primaryBtn.isEnabled = true
                primaryBtn.alpha = 1f
                return
            }

            try {
                val contentUri = FileProvider.getUriForFile(
                    activity,
                    "${activity.packageName}.fileprovider",
                    apkFile
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(contentUri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                dlg?.dismiss()
                activity.startActivity(installIntent)
            } catch (e: Exception) {
                Toast.makeText(activity, "Не удалось запустить установщик: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }

        val safeApkName = apkFileName
            .removeSuffix(".enc")
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .ifBlank { "Niobi_update.apk" }
            .let { if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk" }
        val updateDir = updatesDir(activity)
        val finalApkFile = File(updateDir, safeApkName)
        val tempApkFile = File(updateDir, "$safeApkName.part")
        val tempDecApkFile = File(updateDir, "$safeApkName.dec.part")
        val cachedEncApkFile = File(updateDir, "$safeApkName.enc")

        fun startInAppDownload() {
            if (isDownloading) return
            val decryptKey = if (isEncrypted) prefs.devApkSecretKey.trim() else ""
            updateDir.mkdirs()
            val reuseCachedEnc = isEncrypted && cachedEncApkFile.isFile && cachedEncApkFile.length() > 0L

            isDownloading = true
            needKeyPrompt = false
            progressBox.visibility = View.VISIBLE
            progressBar.isIndeterminate = true
            progressTv.text = if (reuseCachedEnc) "Расшифровка скачанного dev APK..." else "Подключение к GitHub..."
            primaryBtn.text = if (reuseCachedEnc) "Расшифровка..." else "Загрузка..."
            primaryBtn.isEnabled = false
            primaryBtn.alpha = 0.55f
            cancelBtn.text = "Отмена"
            dlg?.setCancelable(false)

            Thread {
                try {
                    if (!reuseCachedEnc) {
                        val req = Request.Builder()
                            .url(apkUrl)
                            .header("User-Agent", "Niobi-Android/${BuildConfig.VERSION_NAME}")
                            .get()
                            .build()
                        val call = downloadClient.newCall(req)
                        activeCall.set(call)

                        call.execute().use { resp ->
                            val body = resp.body
                            if (!resp.isSuccessful || body == null) {
                                throw Exception("HTTP ${resp.code}")
                            }
                            val totalBytes = body.contentLength()
                            var downloaded = 0L
                            var lastUiMs = 0L

                            if (tempApkFile.exists()) tempApkFile.delete()
                            if (tempDecApkFile.exists()) tempDecApkFile.delete()
                            body.byteStream().use { inp ->
                                FileOutputStream(tempApkFile).use { out ->
                                    val buf = ByteArray(16 * 1024)
                                    while (true) {
                                        val read = inp.read(buf)
                                        if (read == -1) break
                                        out.write(buf, 0, read)
                                        downloaded += read

                                        val now = android.os.SystemClock.uptimeMillis()
                                        if (now - lastUiMs >= 120L) {
                                            lastUiMs = now
                                            val dlMb = String.format(Locale.US, "%.1f", downloaded / (1024.0 * 1024.0))
                                            activity.runOnUiThread {
                                                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                                                if (totalBytes > 0L) {
                                                    val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                                    val totMb = String.format(Locale.US, "%.1f", totalBytes / (1024.0 * 1024.0))
                                                    progressBar.isIndeterminate = false
                                                    progressBar.progress = pct
                                                    progressTv.text = "Скачивание: $pct% ($dlMb / $totMb МБ)"
                                                } else {
                                                    progressBar.isIndeterminate = true
                                                    progressTv.text = "Скачано: $dlMb МБ"
                                                }
                                            }
                                        }
                                    }
                                    out.flush()
                                }
                            }

                            if (downloaded <= 0L || (totalBytes > 0L && downloaded < totalBytes)) {
                                throw java.io.IOException("Неполная загрузка APK ($downloaded / $totalBytes Б)")
                            }
                        }
                    }

                    val encSource = if (reuseCachedEnc) cachedEncApkFile else tempApkFile
                    val readySource = if (isEncrypted) {
                        if (tempDecApkFile.exists()) tempDecApkFile.delete()
                        activity.runOnUiThread {
                            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                            progressBar.isIndeterminate = true
                            progressTv.text = "Расшифровка dev APK..."
                        }
                        DevApkCrypto.decryptFile(encSource, tempDecApkFile, decryptKey)
                        tempDecApkFile
                    } else {
                        tempApkFile
                    }

                    if (finalApkFile.exists()) finalApkFile.delete()
                    if (!readySource.renameTo(finalApkFile)) {
                        readySource.copyTo(finalApkFile, overwrite = true)
                        readySource.delete()
                    }
                    if (isEncrypted) {
                        tempApkFile.delete()
                        cachedEncApkFile.delete()
                    }

                    isDownloading = false
                    activeCall.set(null)
                    readyApkFile = finalApkFile

                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        dlg?.setCancelable(true)
                        progressBar.isIndeterminate = false
                        progressBar.progress = 100
                        val totMb = String.format(Locale.US, "%.1f", finalApkFile.length() / (1024.0 * 1024.0))
                        progressTv.text = if (isEncrypted) {
                            "Расшифровано ($totMb МБ) — запуск установки..."
                        } else {
                            "Загружено ($totMb МБ) — запуск установки..."
                        }
                        cancelBtn.text = "Закрыть"
                        primaryBtn.text = "Установить APK"
                        primaryBtn.isEnabled = true
                        primaryBtn.alpha = 1f
                        launchInstaller(finalApkFile)
                    }
                } catch (e: Exception) {
                    val canceled = activeCall.get()?.isCanceled() == true
                    val badKey = e is DevApkCrypto.InvalidKeyException
                    isDownloading = false
                    activeCall.set(null)
                    tempDecApkFile.delete()
                    if (isEncrypted && badKey) {
                        if (!reuseCachedEnc && tempApkFile.isFile && tempApkFile.length() > 0L) {
                            if (cachedEncApkFile.exists()) cachedEncApkFile.delete()
                            if (!tempApkFile.renameTo(cachedEncApkFile)) {
                                try { tempApkFile.copyTo(cachedEncApkFile, overwrite = true) } catch (_: Exception) {}
                                tempApkFile.delete()
                            }
                        }
                    } else {
                        tempApkFile.delete()
                        if (reuseCachedEnc) cachedEncApkFile.delete()
                    }
                    val savedForRetry = isEncrypted && badKey && cachedEncApkFile.isFile && cachedEncApkFile.length() > 0L
                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        dlg?.setCancelable(true)
                        cancelBtn.text = "Закрыть"
                        needKeyPrompt = badKey
                        primaryBtn.text = if (badKey) "Ввести ключ" else "Повторить"
                        primaryBtn.isEnabled = true
                        primaryBtn.alpha = 1f
                        if (canceled) {
                            progressTv.text = "Загрузка отменена"
                            progressBar.isIndeterminate = false
                            progressBar.progress = 0
                        } else if (badKey) {
                            progressTv.text = if (savedForRetry) {
                                "Неверный ключ — файл сохранён, введи другой ключ без перекачивания"
                            } else {
                                "Неверный ключ расшифровки — проверь NIOBI_DEV_APK_KEY"
                            }
                            progressBar.isIndeterminate = false
                            progressBar.progress = 0
                        } else {
                            progressTv.text = "Ошибка загрузки: ${e.message}"
                            progressBar.isIndeterminate = false
                            progressBar.progress = 0
                        }
                    }
                }
            }.start()
        }

        fun promptDevKeyAndDownload() {
            val kCard = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(18), dp(20), dp(16))
                background = GradientDrawable().apply {
                    setColor(pal.bgSurface)
                    cornerRadius = dp(26).toFloat()
                    setStroke(dp(1), pal.outlineVariant)
                }
            }
            kCard.addView(TextView(activity).apply {
                text = "Ключ для dev APK"
                textSize = 17f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(pal.primary)
            })
            kCard.addView(TextView(activity).apply {
                text = "Этот dev-файл зашифрован (AES-256-GCM). Введи ключ из GitHub Secret NIOBI_DEV_APK_KEY — он сохранится в dev settings."
                textSize = 12.5f
                setTextColor(pal.onSurfaceVariant)
                setPadding(0, dp(6), 0, dp(10))
            })
            val keyEt = EditText(activity).apply {
                hint = "Вставь ключ..."
                setText(prefs.devApkSecretKey)
                setTextColor(pal.onSurface)
                setHintTextColor(pal.onSurfaceVariant)
                textSize = 13.5f
                typeface = Typeface.MONOSPACE
                isSingleLine = true
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply {
                    setColor(pal.surfaceContainerHigh)
                    cornerRadius = dp(14).toFloat()
                }
            }
            kCard.addView(keyEt)
            var kDlg: AlertDialog? = null
            val kRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, dp(14), 0, 0)
            }
            kRow.addView(pill("Отмена", pal.secondaryContainer, pal.onSecondaryContainer).apply {
                (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(8)
                setOnClickListener { kDlg?.dismiss() }
            })
            val hasCachedEncNow = isEncrypted && cachedEncApkFile.isFile && cachedEncApkFile.length() > 0L
            kRow.addView(pill(if (hasCachedEncNow) "Расшифровать" else "Сохранить и скачать", pal.primary, pal.onPrimary).apply {
                setOnClickListener {
                    val entered = keyEt.text?.toString().orEmpty().trim()
                    if (entered.isEmpty()) {
                        Toast.makeText(activity, "Введи ключ расшифровки", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    prefs.devApkSecretKey = entered
                    refreshMetaInfo()
                    needKeyPrompt = false
                    kDlg?.dismiss()
                    startInAppDownload()
                }
            })
            kCard.addView(kRow)
            kDlg = AlertDialog.Builder(activity).setView(kCard).create()
            kDlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            kDlg.show()
        }

        cancelBtn.setOnClickListener {
            if (isDownloading) {
                activeCall.get()?.cancel()
            } else {
                dlg?.dismiss()
            }
        }

        primaryBtn.setOnClickListener {
            val ready = readyApkFile
            when {
                ready != null && ready.exists() -> launchInstaller(ready)
                canInstallInApp -> {
                    if (isEncrypted && (needKeyPrompt || prefs.devApkSecretKey.isBlank())) {
                        promptDevKeyAndDownload()
                    } else {
                        startInAppDownload()
                    }
                }
                else -> {
                    dlg?.dismiss()
                    try {
                        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(htmlUrl)))
                    } catch (_: Exception) {
                        Toast.makeText(activity, "Не удалось открыть ссылку", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        btnRow.addView(cancelBtn)
        btnRow.addView(primaryBtn)
        card.addView(btnRow)

        dlg = AlertDialog.Builder(activity).setView(card).create()
        dlg.setOnDismissListener { activeCall.get()?.cancel() }
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dlg.show()
    }
}
