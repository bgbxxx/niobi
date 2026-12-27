package com.boogie.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class WebSearchHit(
    val title: String,
    val snippet: String,
    val url: String,
    val engine: String,
    val date: String = ""
)

data class WebSearchResponse(
    val query: String,
    val hits: List<WebSearchHit>,
    val enginesUsed: List<String>
)

object WebSearchEngine {

    private const val UA =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private const val CACHE_TTL_MS = 420_000L

    private data class CachedSearch(val savedAtMs: Long, val resp: WebSearchResponse)
    private val searchCache = ConcurrentHashMap<String, CachedSearch>()
    private val apiKeyCooldownUntilMs = ConcurrentHashMap<String, Long>()

    fun clearApiKeyCooldown(provider: SearchProvider, apiKey: String) {
        apiKeyCooldownUntilMs.remove("${provider.id}|${apiKey.trim()}")
    }

    private val client = GeminiKeyValidator.sharedHttpClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val apiClient = GeminiKeyValidator.sharedHttpClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val pageClient = GeminiKeyValidator.sharedHttpClient.newBuilder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .callTimeout(2500, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val ITEM_REGEX = Regex("""<item\b[^>]*>(.*?)</item>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val DDG_LINK_REGEX = Regex(
        """<a[^>]+class=['"][^'"]*result-link[^'"]*['"][^>]*href=['"]([^'"]+)['"][^>]*>(.*?)</a>|<a[^>]+href=['"]([^'"]+)['"][^>]*class=['"][^'"]*result-link[^'"]*['"][^>]*>(.*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val DDG_SNIPPET_REGEX = Regex(
        """<td[^>]+class=['"][^'"]*result-snippet[^'"]*['"][^>]*>(.*?)</td>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val HTML_TAG_REGEX = Regex("""</?[a-zA-Z!][^>]*>""")
    private val NUM_ENTITY_REGEX = Regex("""&#(\d+);""")
    private val HEX_ENTITY_REGEX = Regex("""&#x([0-9a-fA-F]+);""")
    private val MULTI_WS_REGEX = Regex("""\s+""")
    private val CYRILLIC_REGEX = Regex("""[А-Яа-яЁё]""")
    private val WEATHER_QUERY_REGEX = Regex("""(погод|weather|прогноз\s+погод|температур\w*\s+(?:воздух|на\s+улиц|за\s+окном|в\s+[А-Яа-яЁёA-Za-z]))""", RegexOption.IGNORE_CASE)
    private val NON_WEATHER_TEMP_REGEX = Regex("""(кипен|плавлен|процессор|видеокарт|\bcpu\b|\bgpu\b|цпу|тел[аеу]|болезн|градусник|лихорад|жар\b|ожогов|двигат|охлажден|духовк)""", RegexOption.IGNORE_CASE)
    private val TOMORROW_QUERY_REGEX = Regex("""(?<![А-Яа-яЁёA-Za-z])(?:завтра|tomorrow)(?![А-Яа-яЁёA-Za-z])""", RegexOption.IGNORE_CASE)
    private val TODAY_NOW_QUERY_REGEX = Regex("""(?<![А-Яа-яЁёA-Za-z])(?:сейчас|сегодня|now|today)(?![А-Яа-яЁёA-Za-z])""", RegexOption.IGNORE_CASE)
    private val WEATHER_CITY_AFTER_WORD_REGEX = Regex("""(?:погод\w*|weather|прогноз\w*)\s+(?:(?:на\s+\S+|сейчас|сегодня|завтра|now|today|tomorrow)\s+){0,2}(?:в|во|по|in)\s+([А-Яа-яЁёA-Za-z][А-Яа-яЁёA-Za-z\-]{1,28}(?:\s+[А-Яа-яЁёA-Za-z][А-Яа-яЁёA-Za-z\-]{1,24})?)""", RegexOption.IGNORE_CASE)
    private val WEATHER_CITY_IN_REGEX = Regex("""(?:^|\s)(?:в|во|по|in)\s+([А-Яа-яЁёA-Za-z][А-Яа-яЁёA-Za-z\-]{1,28}(?:\s+[А-Яа-яЁёA-Za-z][А-Яа-яЁёA-Za-z\-]{1,24})?)""", RegexOption.IGNORE_CASE)
    private val CITY_SPLIT_REGEX = Regex("""[\s,?!.;:]+""")
    private val DEDUP_NON_ALNUM_REGEX = Regex("""[^\p{L}\p{N}]+""")
    private val SHORT_DATE_REGEX = Regex("""(\d{1,2}\s+[A-Za-z]{3}\s+\d{4}|\d{4}-\d{2}-\d{2})""")
    private val SCRIPT_STYLE_REGEX = Regex(
        """<(?:script|style|noscript|svg|template|nav|footer)\b[^>]*>.*?</(?:script|style|noscript|svg|template|nav|footer)>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val UNCLOSED_STYLE_SCRIPT_REGEX = Regex(
        """<(?:script|style)\b[^>]*>.*$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val CSS_NOISE_REGEX = Regex(
        """(\{[^{}]{0,260}:[^{}]{0,260}\}|--[a-z0-9-]+\s*:|rgba?\(|@media\b|function\s*\(|display\s*:\s*(?:none|flex|block|grid)|position\s*:\s*(?:absolute|relative|fixed)|\.[a-z0-9_-]{3,}\s*\{)""",
        RegexOption.IGNORE_CASE
    )
    private val NEWS_QUERY_REGEX = Regex(
        """(новост|случил|произош|взлом|атак|(?<![А-Яа-яЁё])матч\w*|(?<![А-Яа-яЁё])сч[её]т\s+(?:матч|игр|встреч)|(?<![А-Яа-яЁё])итог[аи]?\s+(?:дня|недели|матч|турнир|выбор)|победил\w*|выш[её]л|вышла|вышли|анонс|\bnews\b|\blatest\s+news\b|\bbreach\b|\bhack\b)""",
        RegexOption.IGNORE_CASE
    )
    private val NOISE_HOSTS = setOf("ya.ru", "www.ya.ru", "yandex.ru", "www.yandex.ru", "google.com", "www.google.com")
    private val xmlTagRegexCache = ConcurrentHashMap<String, Regex>()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private fun isNoiseUrl(url: String): Boolean {
        val low = url.lowercase()
        if (low.isBlank()) return true
        val host = low.substringAfter("://", "").substringBefore("/").substringBefore(":")
        if (host in NOISE_HOSTS) return true
        val path = low.substringAfter("://", "").substringAfter("/", "")
        return host.endsWith(".ru") && path.isEmpty() && host.count { it == '.' } == 1
    }

    private fun isRedirectJunkUrl(url: String): Boolean {
        val low = url.lowercase()
        return low.contains("news.google.com/rss/articles/") ||
            low.contains("bing.com/news/apiclick") ||
            low.length > 260
    }

    private fun looksLikeCodeOrCss(segment: String): Boolean {
        if (CSS_NOISE_REGEX.containsMatchIn(segment)) return true
        val syntaxChars = segment.count { it == '{' || it == '}' || it == ';' }
        if (syntaxChars >= 4 && syntaxChars * 14 >= segment.length) return true
        return false
    }

    private fun monoNowMs(): Long = android.os.SystemClock.elapsedRealtime()

    private fun markCooldown(provider: SearchProvider, apiKey: String, ms: Long) {
        val slot = "${provider.id}|$apiKey"
        val until = monoNowMs() + ms
        while (true) {
            val prev = apiKeyCooldownUntilMs[slot]
            if (prev == null) {
                if (apiKeyCooldownUntilMs.putIfAbsent(slot, until) == null) break
            } else {
                if (prev >= until) break
                if (apiKeyCooldownUntilMs.replace(slot, prev, until)) break
            }
        }
        if (apiKeyCooldownUntilMs.size > 64) {
            val now = monoNowMs()
            for ((k, v) in apiKeyCooldownUntilMs) {
                if (v <= now) apiKeyCooldownUntilMs.remove(k, v)
            }
        }
    }

    private fun isWeatherQueryText(query: String): Boolean {
        return WEATHER_QUERY_REGEX.containsMatchIn(query) && !NON_WEATHER_TEMP_REGEX.containsMatchIn(query)
    }

    private suspend fun fetchPageExcerpt(url: String, query: String): String {
        if (url.isBlank() || url.contains("news.google.com/rss") || isNoiseUrl(url)) return ""
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", UA)
                .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.7")
                .get()
                .build()
            GeminiKeyValidator.executeCancellable(pageClient, req, timeoutMs = 1550L) { resp ->
                if (!resp.isSuccessful) return@executeCancellable ""
                val ct = resp.header("Content-Type").orEmpty().lowercase()
                if (ct.isNotEmpty() && !ct.contains("text/html") && !ct.contains("text/plain")) return@executeCancellable ""
                val raw = GeminiKeyValidator.readBodyLimited(resp, 160_000)
                if (raw.isBlank()) return@executeCancellable ""
                val stripped = UNCLOSED_STYLE_SCRIPT_REGEX.replace(SCRIPT_STYLE_REGEX.replace(raw, " "), " ")
                val text = cleanHtmlText(stripped)
                if (text.length < 80) return@executeCancellable ""
                val terms = query.lowercase().split(CITY_SPLIT_REGEX).filter { it.length >= 3 }
                val sentences = text.split(Regex("""(?<=[.!?…])\s+|\s+\|\s+"""))
                    .filter { it.length in 25..420 && !looksLikeCodeOrCss(it) }
                if (sentences.isEmpty()) return@executeCancellable ""
                val scored = sentences.sortedByDescending { seg ->
                    val l = seg.lowercase()
                    var score = 0
                    for (t in terms) if (l.contains(t)) score += 2
                    if (l.contains("руб") || l.contains("₽") || l.contains('$') || l.contains("free") || l.contains("api") || l.contains("тариф") || l.contains("бесплат")) score += 2
                    score
                }
                val pick = scored.take(3)
                    .joinToString(" ")
                    .replace(MULTI_WS_REGEX, " ")
                    .trim()
                if (looksLikeCodeOrCss(pick)) "" else pick.take(560)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ""
        }
    }

    private val WEATHER_STOP_WORDS = setOf(
        "погода", "погоду", "погоде", "погоды", "сейчас", "сегодня", "завтра", "послезавтра",
        "прогноз", "температура", "температуру", "ощущается", "осадки", "ветер", "градусов",
        "какая", "какой", "сколько", "будет", "покажи", "скажи", "посмотри", "найди", "узнай",
        "проверь", "подскажи", "напиши", "интернете", "инете", "сети", "гугле", "яндексе",
        "онлайне", "улице", "окном", "воздуха", "weather", "now", "today", "tomorrow",
        "forecast", "what", "check", "internet", "online", "декабря", "января", "февраля",
        "марта", "апреля", "мая", "июня", "июля", "августа", "сентября", "октября", "ноября",
        "неделю", "выходные", "утром", "днём", "днем", "вечером", "ночью"
    )

    private fun trimCityCandidate(raw: String): String {
        val words = raw.trim().split(MULTI_WS_REGEX).filter { it.isNotBlank() }
        val kept = mutableListOf<String>()
        for (w in words) {
            val clean = w.trim(',', '.', '?', '!', ';', ':')
            if (clean.length < 2 || clean.any { it.isDigit() }) break
            if (clean.lowercase() in WEATHER_STOP_WORDS) break
            kept.add(clean)
            if (kept.size >= 2) break
        }
        return kept.joinToString(" ")
    }

    private fun extractWeatherCity(query: String): String {
        WEATHER_CITY_AFTER_WORD_REGEX.find(query)?.groupValues?.getOrNull(1)?.let { m ->
            val cleaned = trimCityCandidate(m)
            if (cleaned.length >= 3) return cleaned
        }
        for (match in WEATHER_CITY_IN_REGEX.findAll(query)) {
            val raw = match.groupValues.getOrNull(1).orEmpty()
            val cleaned = trimCityCandidate(raw)
            if (cleaned.length >= 3) return cleaned
        }
        val tokens = query.split(CITY_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.length >= 4 && it.none { ch -> ch.isDigit() } && it.lowercase() !in WEATHER_STOP_WORDS }
        return tokens.firstOrNull().orEmpty()
    }

    private fun weatherCodeDesc(code: Int): String = when (code) {
        0 -> "ясно"
        1, 2 -> "переменная облачность"
        3 -> "пасмурно"
        45, 48 -> "туман"
        51, 53, 55, 56, 57 -> "морось"
        61, 63, 65, 66, 67, 80, 81, 82 -> "дождь"
        71, 73, 75, 77, 85, 86 -> "снег"
        95, 96, 99 -> "гроза"
        else -> "переменные условия"
    }

    private suspend fun fetchLiveWeatherHit(query: String, budgetMs: Long = 2500L): WebSearchHit? {
        val rawCity = extractWeatherCity(query)
        if (rawCity.isBlank()) return null
        val deadlineMs = monoNowMs() + budgetMs
        val candidates = LinkedHashSet<String>().apply {
            add(rawCity)
            val words = rawCity.split(' ').filter { it.isNotBlank() }
            if (words.size == 2) {
                val w1 = words[0]
                val w2 = words[1]
                val w1Nom = when {
                    w1.lowercase().endsWith("ем") -> w1.dropLast(2) + "ий"
                    w1.lowercase().endsWith("ом") -> w1.dropLast(2) + "ий"
                    w1.lowercase().endsWith("ой") -> w1.dropLast(2) + "ая"
                    else -> w1
                }
                val w2Nom = if (w2.length > 4 && w2.lowercase().endsWith("е")) w2.dropLast(1) else w2
                add("$w1Nom $w2Nom")
                if (w2.length > 4 && w2.lowercase().endsWith("е")) add("$w1 ${w2.dropLast(1)}")
            } else {
                val low = rawCity.lowercase()
                if (rawCity.length > 4 && (low.endsWith("е") || low.endsWith("у") || low.endsWith("а") || low.endsWith("и"))) {
                    val stem = rawCity.dropLast(1)
                    add(stem); add(stem + "а"); add(stem + "ь")
                }
                if (rawCity.length > 5 && (low.endsWith("ой") || low.endsWith("ом") || low.endsWith("ам"))) {
                    add(rawCity.dropLast(2) + "а"); add(rawCity.dropLast(2))
                }
            }
        }
        var place: JSONObject? = null
        for (cand in candidates) {
            val rem = deadlineMs - monoNowMs()
            if (rem < 350L) break
            try {
                val geoUrl = "https://geocoding-api.open-meteo.com/v1/search?name=${URLEncoder.encode(cand, "UTF-8")}&count=1&language=ru&format=json"
                GeminiKeyValidator.executeCancellable(client, Request.Builder().url(geoUrl).header("User-Agent", UA).build(), timeoutMs = minOf(rem, 1200L)) { resp ->
                    if (!resp.isSuccessful) return@executeCancellable
                    val arr = JSONObject(GeminiKeyValidator.readBodyLimited(resp, 32_000)).optJSONArray("results")
                    if (arr != null && arr.length() > 0) place = arr.getJSONObject(0)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
            if (place != null) break
        }
        val pObj = place ?: return null
        val lat = pObj.optDouble("latitude", Double.NaN)
        val lon = pObj.optDouble("longitude", Double.NaN)
        if (!lat.isFinite() || !lon.isFinite()) return null
        val cityName = pObj.optString("name", rawCity)
        val admin = pObj.optString("admin1", "")
        val locLabel = if (admin.isNotBlank() && !admin.equals(cityName, true)) "$cityName ($admin)" else cityName
        val wantsTomorrowOnly = TOMORROW_QUERY_REGEX.containsMatchIn(query) && !TODAY_NOW_QUERY_REGEX.containsMatchIn(query)
        val remForecast = deadlineMs - monoNowMs()
        if (remForecast < 350L) return null
        return try {
            val fUrl = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,apparent_temperature,relative_humidity_2m,precipitation,weather_code,wind_speed_10m,surface_pressure&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum&timezone=auto&forecast_days=2"
            GeminiKeyValidator.executeCancellable(client, Request.Builder().url(fUrl).header("User-Agent", UA).build(), timeoutMs = remForecast) { resp ->
                if (!resp.isSuccessful) return@executeCancellable null
                val root = JSONObject(GeminiKeyValidator.readBodyLimited(resp, 48_000))
                val daily = root.optJSONObject("daily")
                if (wantsTomorrowOnly && daily != null) {
                    val tMinArr = daily.optJSONArray("temperature_2m_min")
                    val tMaxArr = daily.optJSONArray("temperature_2m_max")
                    val timeArr = daily.optJSONArray("time")
                    val tMin1 = if (tMinArr != null && tMinArr.length() > 1 && !tMinArr.isNull(1)) tMinArr.optDouble(1, Double.NaN) else Double.NaN
                    val tMax1 = if (tMaxArr != null && tMaxArr.length() > 1 && !tMaxArr.isNull(1)) tMaxArr.optDouble(1, Double.NaN) else Double.NaN
                    if (tMin1.isFinite() && tMax1.isFinite()) {
                        val dateStr = if (timeArr != null && timeArr.length() > 1) timeArr.optString(1, "") else ""
                        val codeArr = daily.optJSONArray("weather_code")
                        val wCode1 = if (codeArr != null && codeArr.length() > 1 && !codeArr.isNull(1)) codeArr.optInt(1, -1) else -1
                        val pArr = daily.optJSONArray("precipitation_sum")
                        val pSum1 = if (pArr != null && pArr.length() > 1 && !pArr.isNull(1)) pArr.optDouble(1, Double.NaN) else Double.NaN
                        val parts = mutableListOf(
                            "от %.1f°C до %.1f°C".format(java.util.Locale.US, tMin1, tMax1),
                            weatherCodeDesc(wCode1)
                        )
                        if (pSum1.isFinite()) parts.add("осадки %.1f мм".format(java.util.Locale.US, pSum1))
                        val dateTag = if (dateStr.isNotBlank()) " ($dateStr)" else ""
                        return@executeCancellable WebSearchHit(
                            title = "Прогноз погоды на завтра в $locLabel$dateTag (Open-Meteo)",
                            snippet = "Прогноз на завтра$dateTag в $locLabel: ${parts.joinToString(", ")}",
                            url = "https://open-meteo.com/",
                            engine = "OpenMeteo",
                            date = dateStr
                        )
                    }
                }
                val cur = root.optJSONObject("current") ?: return@executeCancellable null
                val temp = if (!cur.isNull("temperature_2m")) cur.optDouble("temperature_2m", Double.NaN) else Double.NaN
                if (!temp.isFinite()) return@executeCancellable null
                val details = mutableListOf<String>()
                val feels = if (!cur.isNull("apparent_temperature")) cur.optDouble("apparent_temperature", Double.NaN) else Double.NaN
                val tempPart = if (feels.isFinite()) {
                    "%.1f°C (ощущается как %.1f°C)".format(java.util.Locale.US, temp, feels)
                } else {
                    "%.1f°C".format(java.util.Locale.US, temp)
                }
                details.add(tempPart)
                if (!cur.isNull("weather_code")) {
                    details.add(weatherCodeDesc(cur.optInt("weather_code", -1)))
                }
                val windKmh = if (!cur.isNull("wind_speed_10m")) cur.optDouble("wind_speed_10m", Double.NaN) else Double.NaN
                if (windKmh.isFinite()) details.add("ветер %.1f м/с".format(java.util.Locale.US, windKmh / 3.6))
                if (!cur.isNull("relative_humidity_2m")) {
                    val hum = cur.optInt("relative_humidity_2m", -1)
                    if (hum in 0..100) details.add("влажность $hum%")
                }
                val precip = if (!cur.isNull("precipitation")) cur.optDouble("precipitation", Double.NaN) else Double.NaN
                if (precip.isFinite()) details.add("осадки %.1f мм".format(java.util.Locale.US, precip))
                val pressHpa = if (!cur.isNull("surface_pressure")) cur.optDouble("surface_pressure", Double.NaN) else Double.NaN
                if (pressHpa.isFinite() && pressHpa > 0.0) {
                    details.add("давление ${(pressHpa * 0.750062).toInt()} мм рт. ст.")
                }
                val tMinArr = daily?.optJSONArray("temperature_2m_min")
                val tMaxArr = daily?.optJSONArray("temperature_2m_max")
                val tMin0 = if (tMinArr != null && tMinArr.length() > 0 && !tMinArr.isNull(0)) tMinArr.optDouble(0, Double.NaN) else Double.NaN
                val tMax0 = if (tMaxArr != null && tMaxArr.length() > 0 && !tMaxArr.isNull(0)) tMaxArr.optDouble(0, Double.NaN) else Double.NaN
                val rangeStr = if (tMin0.isFinite() && tMax0.isFinite()) {
                    " | Сегодня: от %.1f°C до %.1f°C".format(java.util.Locale.US, tMin0, tMax0)
                } else ""
                val tomorrowStr = if (TOMORROW_QUERY_REGEX.containsMatchIn(query) && tMinArr != null && tMaxArr != null && tMinArr.length() > 1 && tMaxArr.length() > 1) {
                    val tMin1 = if (!tMinArr.isNull(1)) tMinArr.optDouble(1, Double.NaN) else Double.NaN
                    val tMax1 = if (!tMaxArr.isNull(1)) tMaxArr.optDouble(1, Double.NaN) else Double.NaN
                    if (tMin1.isFinite() && tMax1.isFinite()) " | Завтра: от %.1f°C до %.1f°C".format(java.util.Locale.US, tMin1, tMax1) else ""
                } else ""
                val snippet = "Сейчас в $locLabel: ${details.joinToString(", ")}$rangeStr$tomorrowStr"
                WebSearchHit(
                    title = "Актуальная погода в $locLabel (Open-Meteo)",
                    snippet = snippet,
                    url = "https://open-meteo.com/",
                    engine = "OpenMeteo",
                    date = cur.optString("time", "")
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
    }

    private suspend fun fetchTavily(
        query: String,
        apiKey: String,
        maxResults: Int,
        timeoutMs: Long,
        log: ((String) -> Unit)?
    ): List<WebSearchHit>? {
        return try {
            val payload = JSONObject().apply {
                put("api_key", apiKey)
                put("query", query)
                put("search_depth", "basic")
                put("max_results", maxResults.coerceIn(3, 10))
                put("include_answer", false)
                put("include_raw_content", false)
            }.toString()
            val req = Request.Builder()
                .url("https://api.tavily.com/search")
                .header("Authorization", "Bearer $apiKey")
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody(jsonMedia))
                .build()
            GeminiKeyValidator.executeCancellable(apiClient, req, timeoutMs = timeoutMs) { resp ->
                val code = resp.code
                val body = resp.body?.string().orEmpty()
                if (code == 429 || code == 432 || code == 433) {
                    markCooldown(SearchProvider.TAVILY, apiKey, 300_000L)
                    log?.invoke("[WEB-SEARCH] Tavily HTTP $code (лимит) — пробую резерв")
                    return@executeCancellable null
                }
                if (code == 401 || code == 402 || code == 403) {
                    markCooldown(SearchProvider.TAVILY, apiKey, 1_800_000L)
                    log?.invoke("[WEB-SEARCH] Tavily HTTP $code (ключ отклонён) — пробую резерв")
                    return@executeCancellable null
                }
                if (!resp.isSuccessful || body.isBlank()) {
                    log?.invoke("[WEB-SEARCH] Tavily HTTP $code — пробую резерв")
                    return@executeCancellable null
                }
                val root = JSONObject(body)
                val hits = mutableListOf<WebSearchHit>()
                val ans = root.optString("answer", "").trim()
                if (ans.length >= 20) {
                    hits.add(
                        WebSearchHit(
                            title = "Краткая сводка (Tavily)",
                            snippet = ans.replace(MULTI_WS_REGEX, " ").take(650),
                            url = "",
                            engine = "Tavily"
                        )
                    )
                }
                val arr = root.optJSONArray("results")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val title = cleanPlainText(o.optString("title", "")).take(160)
                        val content = cleanPlainText(o.optString("content", "")).take(520)
                        val url = o.optString("url", "").trim()
                        val date = formatShortDate(o.optString("published_date", ""))
                        if (title.isEmpty() && content.isEmpty()) continue
                        hits.add(
                            WebSearchHit(
                                title = title.ifEmpty { url.substringAfter("://").substringBefore("/") },
                                snippet = content,
                                url = url,
                                engine = "Tavily",
                                date = date
                            )
                        )
                        if (hits.size >= maxResults) break
                    }
                }
                hits.takeIf { it.isNotEmpty() }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            log?.invoke("[WEB-SEARCH] Tavily err: ${e.javaClass.simpleName} — пробую резерв")
            null
        }
    }

    private suspend fun fetchExa(
        query: String,
        apiKey: String,
        maxResults: Int,
        timeoutMs: Long,
        log: ((String) -> Unit)?
    ): List<WebSearchHit>? {
        return try {
            val payload = JSONObject().apply {
                put("query", query)
                put("numResults", maxResults.coerceIn(3, 10))
                put("type", "auto")
                put("contents", JSONObject().put("text", JSONObject().put("maxCharacters", 520)))
            }.toString()
            val req = Request.Builder()
                .url("https://api.exa.ai/search")
                .header("x-api-key", apiKey)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .post(payload.toRequestBody(jsonMedia))
                .build()
            GeminiKeyValidator.executeCancellable(apiClient, req, timeoutMs = timeoutMs) { resp ->
                val code = resp.code
                val body = resp.body?.string().orEmpty()
                if (code == 429) {
                    markCooldown(SearchProvider.EXA, apiKey, 300_000L)
                    log?.invoke("[WEB-SEARCH] Exa HTTP 429 (лимит) — пробую резерв")
                    return@executeCancellable null
                }
                if (code == 401 || code == 402 || code == 403) {
                    markCooldown(SearchProvider.EXA, apiKey, 1_800_000L)
                    log?.invoke("[WEB-SEARCH] Exa HTTP $code (ключ/кредиты) — пробую резерв")
                    return@executeCancellable null
                }
                if (!resp.isSuccessful || body.isBlank()) {
                    log?.invoke("[WEB-SEARCH] Exa HTTP $code — пробую резерв")
                    return@executeCancellable null
                }
                val arr = JSONObject(body).optJSONArray("results") ?: return@executeCancellable null
                val hits = mutableListOf<WebSearchHit>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val title = cleanPlainText(o.optString("title", "")).take(160)
                    val url = o.optString("url", "").trim()
                    val text = cleanPlainText(o.optString("text", ""))
                    val highlights = buildString {
                        val hArr = o.optJSONArray("highlights")
                        if (hArr != null) {
                            for (j in 0 until minOf(2, hArr.length())) {
                                val hs = cleanPlainText(hArr.optString(j, ""))
                                if (hs.isNotBlank()) {
                                    if (isNotEmpty()) append(" | ")
                                    append(hs)
                                }
                            }
                        }
                    }
                    val snippet = text.ifBlank { highlights }.ifBlank { cleanPlainText(o.optString("summary", "")) }.take(540)
                    val date = formatShortDate(o.optString("publishedDate", ""))
                    if (title.isEmpty() && snippet.isEmpty()) continue
                    hits.add(
                        WebSearchHit(
                            title = title.ifEmpty { url.substringAfter("://").substringBefore("/") },
                            snippet = snippet,
                            url = url,
                            engine = "Exa",
                            date = date
                        )
                    )
                    if (hits.size >= maxResults) break
                }
                hits.takeIf { it.isNotEmpty() }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            log?.invoke("[WEB-SEARCH] Exa err: ${e.javaClass.simpleName} — пробую резерв")
            null
        }
    }

    private suspend fun fetchTinySearch(
        query: String,
        apiKey: String,
        maxResults: Int,
        timeoutMs: Long,
        log: ((String) -> Unit)?
    ): List<WebSearchHit>? {
        return try {
            val q = URLEncoder.encode(query, "UTF-8")
            val req = Request.Builder()
                .url("https://api.search.tinyfish.ai?query=$q")
                .header("X-API-Key", apiKey)
                .header("Accept", "application/json")
                .get()
                .build()
            GeminiKeyValidator.executeCancellable(apiClient, req, timeoutMs = timeoutMs) { resp ->
                val code = resp.code
                val body = resp.body?.string().orEmpty()
                if (code == 429) {
                    markCooldown(SearchProvider.TINYSEARCH, apiKey, 120_000L)
                    log?.invoke("[WEB-SEARCH] TinySearch HTTP 429 (лимит) — пробую резерв")
                    return@executeCancellable null
                }
                if (code == 401 || code == 402 || code == 403) {
                    markCooldown(SearchProvider.TINYSEARCH, apiKey, 1_800_000L)
                    log?.invoke("[WEB-SEARCH] TinySearch HTTP $code (ключ отклонён) — пробую резерв")
                    return@executeCancellable null
                }
                if (!resp.isSuccessful || body.isBlank()) {
                    log?.invoke("[WEB-SEARCH] TinySearch HTTP $code — пробую резерв")
                    return@executeCancellable null
                }
                val trimmed = body.trim()
                val arr: JSONArray? = if (trimmed.startsWith("[")) {
                    JSONArray(trimmed)
                } else {
                    val root = JSONObject(trimmed)
                    root.optJSONArray("results")
                        ?: root.optJSONObject("data")?.optJSONArray("results")
                        ?: root.optJSONArray("data")
                        ?: root.optJSONObject("web")?.optJSONArray("results")
                        ?: root.optJSONArray("items")
                }
                if (arr == null) return@executeCancellable null
                val hits = mutableListOf<WebSearchHit>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val title = cleanPlainText(o.optString("title", "").ifBlank { o.optString("name", "") }).take(160)
                    val url = o.optString("url", "").ifBlank { o.optString("link", "") }.trim()
                    val snippet = cleanPlainText(
                        o.optString("snippet", "")
                            .ifBlank { o.optString("description", "") }
                            .ifBlank { o.optString("content", "") }
                            .ifBlank { o.optString("text", "") }
                            .ifBlank { o.optString("summary", "") }
                    ).take(540)
                    val date = formatShortDate(
                        o.optString("published_date", "")
                            .ifBlank { o.optString("publishedDate", "") }
                            .ifBlank { o.optString("date", "") }
                            .ifBlank { o.optString("age", "") }
                    )
                    if (title.isEmpty() && snippet.isEmpty()) continue
                    hits.add(
                        WebSearchHit(
                            title = title.ifEmpty { url.substringAfter("://").substringBefore("/") },
                            snippet = snippet,
                            url = url,
                            engine = "TinySearch",
                            date = date
                        )
                    )
                    if (hits.size >= maxResults) break
                }
                hits.takeIf { it.isNotEmpty() }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            log?.invoke("[WEB-SEARCH] TinySearch err: ${e.javaClass.simpleName} — пробую резерв")
            null
        }
    }

    private suspend fun fetchLangSearch(
        query: String,
        apiKey: String,
        maxResults: Int,
        timeoutMs: Long,
        log: ((String) -> Unit)?
    ): List<WebSearchHit>? {
        return try {
            val payload = JSONObject().apply {
                put("query", query)
                put("freshness", "noLimit")
                put("summary", true)
                put("count", maxResults.coerceIn(3, 10))
            }.toString()
            val req = Request.Builder()
                .url("https://api.langsearch.com/v1/web-search")
                .header("Authorization", "Bearer $apiKey")
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .post(payload.toRequestBody(jsonMedia))
                .build()
            GeminiKeyValidator.executeCancellable(apiClient, req, timeoutMs = timeoutMs) { resp ->
                val code = resp.code
                val body = resp.body?.string().orEmpty()
                if (code == 429) {
                    markCooldown(SearchProvider.LANGSEARCH, apiKey, 300_000L)
                    log?.invoke("[WEB-SEARCH] LangSearch HTTP 429 (лимит) — пробую резерв")
                    return@executeCancellable null
                }
                if (code == 401 || code == 402 || code == 403) {
                    markCooldown(SearchProvider.LANGSEARCH, apiKey, 1_800_000L)
                    log?.invoke("[WEB-SEARCH] LangSearch HTTP $code (ключ отклонён) — пробую резерв")
                    return@executeCancellable null
                }
                if (!resp.isSuccessful || body.isBlank()) {
                    log?.invoke("[WEB-SEARCH] LangSearch HTTP $code — пробую резерв")
                    return@executeCancellable null
                }
                val root = JSONObject(body)
                val apiCode = root.optInt("code", 200)
                if (apiCode == 429) {
                    markCooldown(SearchProvider.LANGSEARCH, apiKey, 300_000L)
                    log?.invoke("[WEB-SEARCH] LangSearch code 429 (лимит) — пробую резерв")
                    return@executeCancellable null
                }
                if (apiCode == 401 || apiCode == 403) {
                    markCooldown(SearchProvider.LANGSEARCH, apiKey, 1_800_000L)
                    log?.invoke("[WEB-SEARCH] LangSearch code $apiCode (ключ отклонён) — пробую резерв")
                    return@executeCancellable null
                }
                val arr = root.optJSONObject("data")?.optJSONObject("webPages")?.optJSONArray("value")
                    ?: root.optJSONObject("webPages")?.optJSONArray("value")
                    ?: root.optJSONArray("results")
                    ?: return@executeCancellable null
                val hits = mutableListOf<WebSearchHit>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val title = cleanPlainText(o.optString("name", "").ifBlank { o.optString("title", "") }).take(160)
                    val url = o.optString("url", "").trim()
                    val snippet = cleanPlainText(
                        o.optString("summary", "")
                            .ifBlank { o.optString("snippet", "") }
                            .ifBlank { o.optString("description", "") }
                    ).take(540)
                    val date = formatShortDate(
                        o.optString("datePublished", "")
                            .ifBlank { o.optString("dateLastCrawled", "") }
                            .ifBlank { o.optString("date", "") }
                    )
                    if (title.isEmpty() && snippet.isEmpty()) continue
                    hits.add(
                        WebSearchHit(
                            title = title.ifEmpty { url.substringAfter("://").substringBefore("/") },
                            snippet = snippet,
                            url = url,
                            engine = "LangSearch",
                            date = date
                        )
                    )
                    if (hits.size >= maxResults) break
                }
                hits.takeIf { it.isNotEmpty() }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            log?.invoke("[WEB-SEARCH] LangSearch err: ${e.javaClass.simpleName} — пробую резерв")
            null
        }
    }

    private suspend fun fetchSerper(
        query: String,
        apiKey: String,
        maxResults: Int,
        isRu: Boolean,
        timeoutMs: Long,
        log: ((String) -> Unit)?
    ): List<WebSearchHit>? {
        return try {
            val payload = JSONObject().apply {
                put("q", query)
                put("num", maxResults.coerceIn(3, 10))
                put("gl", if (isRu) "ru" else "us")
                put("hl", if (isRu) "ru" else "en")
            }.toString()
            val req = Request.Builder()
                .url("https://google.serper.dev/search")
                .header("X-API-KEY", apiKey)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .post(payload.toRequestBody(jsonMedia))
                .build()
            GeminiKeyValidator.executeCancellable(apiClient, req, timeoutMs = timeoutMs) { resp ->
                val code = resp.code
                val body = resp.body?.string().orEmpty()
                if (code == 429) {
                    markCooldown(SearchProvider.SERPER, apiKey, 300_000L)
                    log?.invoke("[WEB-SEARCH] Serper HTTP 429 (лимит) — пробую резерв")
                    return@executeCancellable null
                }
                val lowErr = body.lowercase()
                val isAuthOrCredit400 = code == 400 && (lowErr.contains("credit") || lowErr.contains("api key") || lowErr.contains("unauthorized") || lowErr.contains("quota"))
                if (code == 401 || code == 402 || code == 403 || isAuthOrCredit400) {
                    markCooldown(SearchProvider.SERPER, apiKey, 1_800_000L)
                    log?.invoke("[WEB-SEARCH] Serper HTTP $code (ключ/кредиты) — пробую резерв")
                    return@executeCancellable null
                }
                if (!resp.isSuccessful || body.isBlank()) {
                    log?.invoke("[WEB-SEARCH] Serper HTTP $code — пробую резерв")
                    return@executeCancellable null
                }
                val root = JSONObject(body)
                val hits = mutableListOf<WebSearchHit>()
                root.optJSONObject("answerBox")?.let { ab ->
                    val ansText = cleanPlainText(ab.optString("answer", "").ifBlank { ab.optString("snippet", "") }).take(520)
                    val abTitle = cleanPlainText(ab.optString("title", "").ifBlank { "Быстрый ответ (Google)" }).take(140)
                    if (ansText.isNotBlank()) {
                        hits.add(
                            WebSearchHit(
                                title = abTitle,
                                snippet = ansText,
                                url = ab.optString("link", "").trim(),
                                engine = "Serper"
                            )
                        )
                    }
                }
                root.optJSONObject("knowledgeGraph")?.let { kg ->
                    val desc = cleanPlainText(kg.optString("description", "")).take(420)
                    val kgTitle = cleanPlainText(kg.optString("title", "")).take(140)
                    if (kgTitle.isNotBlank() && desc.isNotBlank()) {
                        hits.add(
                            WebSearchHit(
                                title = kgTitle,
                                snippet = desc,
                                url = kg.optString("website", "").trim(),
                                engine = "Serper"
                            )
                        )
                    }
                }
                val arr = root.optJSONArray("organic")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val title = cleanPlainText(o.optString("title", "")).take(160)
                        val snippet = cleanPlainText(o.optString("snippet", "")).take(460)
                        val url = o.optString("link", "").trim()
                        val date = formatShortDate(o.optString("date", ""))
                        if (title.isEmpty() && snippet.isEmpty()) continue
                        hits.add(
                            WebSearchHit(
                                title = title.ifEmpty { url.substringAfter("://").substringBefore("/") },
                                snippet = snippet,
                                url = url,
                                engine = "Serper",
                                date = date
                            )
                        )
                        if (hits.size >= maxResults) break
                    }
                }
                hits.takeIf { it.isNotEmpty() }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            log?.invoke("[WEB-SEARCH] Serper err: ${e.javaClass.simpleName} — пробую резерв")
            null
        }
    }

    private fun normalizeUrlForDedup(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        val base = trimmed.substringBefore("#")
        val qIdx = base.indexOf('?')
        if (qIdx < 0) return base.lowercase().trimEnd('/')
        val pathPart = base.substring(0, qIdx).lowercase().trimEnd('/')
        val keptParams = base.substring(qIdx + 1).split('&')
            .filter { p ->
                val k = p.substringBefore('=').lowercase()
                k.isNotEmpty() && !k.startsWith("utm_") && k != "fbclid" && k != "gclid" && k != "yclid" && k != "ref"
            }
            .sorted()
        return if (keptParams.isEmpty()) pathPart else "$pathPart?${keptParams.joinToString("&")}"
    }

    suspend fun search(
        query: String,
        maxResults: Int = 8,
        providerKeys: List<Pair<SearchProvider, String>> = emptyList(),
        log: ((String) -> Unit)? = null
    ): WebSearchResponse = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim().replace(MULTI_WS_REGEX, " ").take(180)
        if (cleanQuery.isEmpty() || maxResults <= 0) {
            return@withContext WebSearchResponse(cleanQuery, emptyList(), emptyList())
        }

        val nowMs = monoNowMs()
        val activePairs = providerKeys.mapNotNull { (prov, rawKey) ->
            val k = rawKey.trim()
            if (k.length < 10) return@mapNotNull null
            val slot = "${prov.id}|$k"
            val until = apiKeyCooldownUntilMs[slot] ?: 0L
            if (until > nowMs) return@mapNotNull null
            if (until > 0L) apiKeyCooldownUntilMs.remove(slot, until)
            prov to k
        }
        val cacheScope = if (activePairs.isNotEmpty()) "api:${activePairs.first().first.id}" else "free"
        val cacheKey = "$cacheScope|$maxResults|${cleanQuery.lowercase()}"
        val cached = searchCache[cacheKey]
        if (cached != null && nowMs - cached.savedAtMs in 0L..CACHE_TTL_MS) {
            log?.invoke("[WEB-SEARCH] \"$cleanQuery\" -> ${cached.resp.hits.size} рез. из кэша (${cached.resp.enginesUsed.joinToString("+")})")
            return@withContext cached.resp
        }

        val startMs = monoNowMs()
        val isRu = CYRILLIC_REGEX.containsMatchIn(cleanQuery)
        val isWeatherQuery = isWeatherQueryText(cleanQuery)
        val combined = mutableListOf<WebSearchHit>()
        var liveWeather: WebSearchHit? = null
        var weatherAttempted = false

        // 1. Быстрый путь через настроенные Search API (в порядке приоритета, с общим бюджетом 10 с)
        if (activePairs.isNotEmpty()) {
            var apiHits: List<WebSearchHit>? = null
            var winningProvider: SearchProvider? = null
            val apiDeadlineMs = monoNowMs() + 10_000L
            coroutineScope {
                val weatherDef = if (isWeatherQuery) {
                    weatherAttempted = true
                    async { withTimeoutOrNull(2600L) { fetchLiveWeatherHit(cleanQuery, 2500L) } }
                } else null
                for ((prov, key) in activePairs) {
                    val remMs = apiDeadlineMs - monoNowMs()
                    if (remMs < 800L) {
                        log?.invoke("[WEB-SEARCH] Общий бюджет API исчерпан — перехожу на бесплатный поиск")
                        break
                    }
                    val reqTimeout = minOf(remMs, 7500L)
                    val res = withTimeoutOrNull(reqTimeout + 250L) {
                        when (prov) {
                            SearchProvider.TAVILY -> fetchTavily(cleanQuery, key, maxResults, reqTimeout, log)
                            SearchProvider.EXA -> fetchExa(cleanQuery, key, maxResults, reqTimeout, log)
                            SearchProvider.TINYSEARCH -> fetchTinySearch(cleanQuery, key, maxResults, reqTimeout, log)
                            SearchProvider.LANGSEARCH -> fetchLangSearch(cleanQuery, key, maxResults, reqTimeout, log)
                            SearchProvider.SERPER -> fetchSerper(cleanQuery, key, maxResults, isRu, reqTimeout, log)
                        }
                    }
                    if (!res.isNullOrEmpty()) {
                        apiHits = res
                        winningProvider = prov
                        break
                    }
                }
                liveWeather = weatherDef?.await()
            }
            if (!apiHits.isNullOrEmpty()) {
                liveWeather?.let { combined.add(it) }
                combined.addAll(apiHits!!)
                val finalHits = combined.take(maxResults)
                val finalEngines = finalHits.map { it.engine }.distinct()
                val durMs = monoNowMs() - startMs
                log?.invoke("[WEB-SEARCH] \"$cleanQuery\" -> ${finalHits.size} рез. за ${durMs}ms (${finalEngines.joinToString("+")})")
                val resp = WebSearchResponse(cleanQuery, finalHits, finalEngines)
                val actualScope = winningProvider?.let { "api:${it.id}" } ?: cacheScope
                putCache("$actualScope|$maxResults|${cleanQuery.lowercase()}", resp)
                return@withContext resp
            }
        }

        // 2. Встроенный бесплатный поиск: гонка движков с кворумом по уникальным валидным результатам
        val resultsMap = ConcurrentHashMap<String, List<WebSearchHit>>()
        val quorumUniqueKeys = ConcurrentHashMap.newKeySet<String>()
        val doneAll = AtomicInteger(0)
        val doneWithHits = AtomicInteger(0)
        val quorumSignal = CompletableDeferred<Unit>()
        val allDoneSignal = CompletableDeferred<Unit>()

        coroutineScope {
            val weatherDef = if (isWeatherQuery && !weatherAttempted) {
                async { withTimeoutOrNull(2600L) { fetchLiveWeatherHit(cleanQuery, 2500L) } }
            } else null

            fun launchEngine(key: String, block: suspend () -> List<WebSearchHit>) = launch {
                val hits = try {
                    withTimeoutOrNull(4000L) { block() } ?: emptyList()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    emptyList()
                }
                resultsMap[key] = hits
                var validCount = 0
                for (h in hits) {
                    if (isNoiseUrl(h.url)) continue
                    val uKey = normalizeUrlForDedup(h.url)
                    val tKey = h.title.lowercase().replace(DEDUP_NON_ALNUM_REGEX, "")
                    val qKey = uKey.ifEmpty { tKey }
                    if (qKey.isNotEmpty()) {
                        quorumUniqueKeys.add(qKey)
                        validCount++
                    }
                }
                if (validCount > 0) {
                    val dh = doneWithHits.incrementAndGet()
                    if (dh >= 2 && quorumUniqueKeys.size >= minOf(6, maxResults)) quorumSignal.complete(Unit)
                }
                if (doneAll.incrementAndGet() >= 4) {
                    quorumSignal.complete(Unit)
                    allDoneSignal.complete(Unit)
                }
            }

            val jDdg = launchEngine("DDG") { fetchDuckDuckGoLite(cleanQuery, isRu) }
            val jBingWeb = launchEngine("Bing") { fetchRss(buildBingWebRssUrl(cleanQuery, isRu), "Bing", isRu) }
            val jBingNews = launchEngine("BingNews") { fetchRss(buildBingNewsRssUrl(cleanQuery, isRu), "BingNews", isRu) }
            val jGNews = launchEngine("GNews") { fetchRss(buildGoogleNewsRssUrl(cleanQuery, isRu), "GNews", isRu) }

            withTimeoutOrNull(4000L) { quorumSignal.await() }
            if (!allDoneSignal.isCompleted) {
                withTimeoutOrNull(650L) { allDoneSignal.await() }
            }
            if (jDdg.isActive) jDdg.cancel()
            if (jBingWeb.isActive) jBingWeb.cancel()
            if (jBingNews.isActive) jBingNews.cancel()
            if (jGNews.isActive) jGNews.cancel()

            if (liveWeather == null) {
                liveWeather = weatherDef?.await()
            }
            liveWeather?.let { combined.add(it) }
        }

        val ddgHits = resultsMap["DDG"].orEmpty()
        val bingWebHits = resultsMap["Bing"].orEmpty()
        val bingNewsHits = resultsMap["BingNews"].orEmpty()
        val gNewsHits = resultsMap["GNews"].orEmpty()

        val isNewsQuery = !isWeatherQuery && NEWS_QUERY_REGEX.containsMatchIn(cleanQuery)
        val hasWebHits = (ddgHits.size + bingWebHits.size) >= 3
        val buckets = if (isNewsQuery) {
            listOf(bingNewsHits, gNewsHits, ddgHits, bingWebHits)
        } else {
            val newsCap = if (hasWebHits) 2 else 4
            listOf(ddgHits, bingWebHits, bingNewsHits.take(newsCap), gNewsHits.take(newsCap))
        }

        val maxRounds = buckets.maxOfOrNull { it.size } ?: 0
        for (round in 0 until maxRounds) {
            for (b in buckets) {
                val hit = b.getOrNull(round) ?: continue
                combined.add(hit)
            }
        }

        val seenUrls = HashSet<String>()
        val seenTitles = HashSet<String>()
        val deduped = mutableListOf<WebSearchHit>()
        var newsCount = 0
        fun appendDeduped(items: List<WebSearchHit>) {
            for (h in items) {
                if (deduped.size >= maxResults) break
                if (h.engine != "OpenMeteo" && isNoiseUrl(h.url)) continue
                if (!isNewsQuery && hasWebHits && (h.engine == "GNews" || h.engine == "BingNews") && newsCount >= 2) continue
                val urlKey = normalizeUrlForDedup(h.url)
                val titleKey = h.title.lowercase().replace(DEDUP_NON_ALNUM_REGEX, "")
                if (urlKey.isEmpty() && titleKey.isEmpty()) continue
                if (urlKey.isNotEmpty() && urlKey in seenUrls) continue
                if (titleKey.length >= 12 && titleKey in seenTitles) continue
                if (urlKey.isNotEmpty()) seenUrls.add(urlKey)
                if (titleKey.length >= 12) seenTitles.add(titleKey)
                if (h.engine == "GNews" || h.engine == "BingNews") newsCount++
                deduped.add(h)
            }
        }
        appendDeduped(combined)

        if (deduped.size < minOf(2, maxResults)) {
            val wikiHits = withTimeoutOrNull(3000L) { fetchWikipedia(cleanQuery, isRu) } ?: emptyList()
            appendDeduped(wikiHits)
        }

        val needEnrich = deduped.withIndex()
            .filter { (_, h) ->
                h.engine != "OpenMeteo" &&
                    h.snippet.length < 180 &&
                    !h.url.contains("news.google.com/rss") &&
                    !isNoiseUrl(h.url)
            }
            .take(2)
        if (needEnrich.isNotEmpty()) {
            coroutineScope {
                val jobs = needEnrich.map { (idx, h) ->
                    idx to async { withTimeoutOrNull(1600L) { fetchPageExcerpt(h.url, cleanQuery) } }
                }
                for ((idx, def) in jobs) {
                    val ex = def.await().orEmpty()
                    if (ex.isNotBlank()) {
                        val cur = deduped[idx]
                        val merged = if (cur.snippet.isBlank()) ex else "${cur.snippet} | $ex"
                        deduped[idx] = cur.copy(snippet = merged.take(760))
                    }
                }
            }
        }

        val finalEngines = deduped.map { it.engine }.distinct()
        val durMs = monoNowMs() - startMs
        log?.invoke("[WEB-SEARCH] \"$cleanQuery\" -> ${deduped.size} рез. за ${durMs}ms (${finalEngines.joinToString("+").ifEmpty { "none" }})")
        val resp = WebSearchResponse(cleanQuery, deduped, finalEngines)
        if (deduped.isNotEmpty()) putCache("free|$maxResults|${cleanQuery.lowercase()}", resp)
        resp
    }

    private fun putCache(key: String, resp: WebSearchResponse) {
        val now = monoNowMs()
        searchCache[key] = CachedSearch(now, resp)
        if (searchCache.size > 40) {
            synchronized(searchCache) {
                for ((k, v) in searchCache) {
                    if (now - v.savedAtMs > CACHE_TTL_MS || now < v.savedAtMs) {
                        searchCache.remove(k, v)
                    }
                }
                if (searchCache.size > 40) {
                    val toEvict = searchCache.entries
                        .sortedBy { it.value.savedAtMs }
                        .take((searchCache.size - 32).coerceAtLeast(1))
                    for (e in toEvict) {
                        searchCache.remove(e.key, e.value)
                    }
                }
            }
        }
    }

    fun formatForPrompt(resp: WebSearchResponse): String {
        if (resp.hits.isEmpty()) {
            return "Поиск в интернете по запросу «${resp.query}» не вернул результатов."
        }
        return buildString {
            appendLine("РЕЗУЛЬТАТЫ ПОИСКА В ИНТЕРНЕТЕ по запросу «${resp.query}»:")
            resp.hits.forEachIndexed { idx, h ->
                val datePart = if (h.date.isNotBlank()) " [${h.date}]" else ""
                appendLine("${idx + 1}. ${h.title}$datePart (${h.engine})")
                if (h.snippet.isNotBlank()) {
                    appendLine("   ${h.snippet}")
                }
                if (h.url.isNotBlank() && !isRedirectJunkUrl(h.url)) {
                    appendLine("   URL: ${h.url}")
                }
            }
        }.trim()
    }

    private fun buildBingWebRssUrl(query: String, isRu: Boolean): String {
        val q = URLEncoder.encode(query, "UTF-8")
        return if (isRu) {
            "https://www.bing.com/search?q=$q&format=rss&cc=RU&setlang=ru"
        } else {
            "https://www.bing.com/search?q=$q&format=rss&cc=US&setlang=en"
        }
    }

    private fun buildBingNewsRssUrl(query: String, isRu: Boolean): String {
        val q = URLEncoder.encode(query, "UTF-8")
        return if (isRu) {
            "https://www.bing.com/news/search?q=$q&format=rss&cc=RU&setlang=ru"
        } else {
            "https://www.bing.com/news/search?q=$q&format=rss&cc=US&setlang=en"
        }
    }

    private fun buildGoogleNewsRssUrl(query: String, isRu: Boolean): String {
        val q = URLEncoder.encode(query, "UTF-8")
        return if (isRu) {
            "https://news.google.com/rss/search?q=$q&hl=ru&gl=RU&ceid=RU:ru"
        } else {
            "https://news.google.com/rss/search?q=$q&hl=en-US&gl=US&ceid=US:en"
        }
    }

    private suspend fun fetchRss(url: String, engine: String, isRu: Boolean): List<WebSearchHit> {
        return try {
            val langHdr = if (isRu) "ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7" else "en-US,en;q=0.9,ru;q=0.5"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", UA)
                .header("Accept", "application/rss+xml, application/xml, text/xml, */*")
                .header("Accept-Language", langHdr)
                .get()
                .build()
            GeminiKeyValidator.executeCancellable(client, req, timeoutMs = 3900L) { resp ->
                if (!resp.isSuccessful) return@executeCancellable emptyList()
                val xml = GeminiKeyValidator.readBodyLimited(resp, 260_000)
                if (xml.isBlank()) return@executeCancellable emptyList()
                val hits = mutableListOf<WebSearchHit>()
                for (m in ITEM_REGEX.findAll(xml)) {
                    val block = m.groupValues[1]
                    val title = cleanHtmlText(extractXmlTag(block, "title")).take(160)
                    if (title.isEmpty()) continue
                    val rawLink = extractXmlTag(block, "link").trim()
                    val link = unwrapRedirectUrl(cleanPlainText(rawLink))
                    val desc = cleanHtmlText(extractXmlTag(block, "description")).take(320)
                    val pubDate = formatShortDate(cleanPlainText(extractXmlTag(block, "pubDate")))
                    hits.add(
                        WebSearchHit(
                            title = title,
                            snippet = if (desc.equals(title, ignoreCase = true)) "" else desc,
                            url = link,
                            engine = engine,
                            date = pubDate
                        )
                    )
                    if (hits.size >= 5) break
                }
                hits
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyList()
        }
    }

    private suspend fun fetchDuckDuckGoLite(query: String, isRu: Boolean): List<WebSearchHit> {
        return try {
            val form = FormBody.Builder()
                .add("q", query)
                .add("kl", if (isRu) "ru-ru" else "wt-wt")
                .build()
            val langHdr = if (isRu) "ru-RU,ru;q=0.9,en;q=0.8" else "en-US,en;q=0.9"
            val req = Request.Builder()
                .url("https://lite.duckduckgo.com/lite/")
                .header("User-Agent", UA)
                .header("Accept-Language", langHdr)
                .header("Referer", "https://lite.duckduckgo.com/")
                .post(form)
                .build()
            GeminiKeyValidator.executeCancellable(client, req, timeoutMs = 3900L) { resp ->
                if (!resp.isSuccessful) return@executeCancellable emptyList()
                val html = GeminiKeyValidator.readBodyLimited(resp, 260_000)
                if (html.isBlank()) return@executeCancellable emptyList()
                val links = DDG_LINK_REGEX.findAll(html).toList()
                val hits = mutableListOf<WebSearchHit>()
                for (i in links.indices) {
                    val m = links[i]
                    val href = m.groupValues[1].ifEmpty { m.groupValues[3] }
                    val rawTitle = m.groupValues[2].ifEmpty { m.groupValues[4] }
                    val title = cleanHtmlText(rawTitle).take(160)
                    if (title.isEmpty()) continue
                    val url = unwrapRedirectUrl(cleanPlainText(href))
                    val blockStart = (m.range.last + 1).coerceAtMost(html.length)
                    val nextLinkStart = links.getOrNull(i + 1)?.range?.first ?: minOf(html.length, blockStart + 1400)
                    val blockEnd = nextLinkStart.coerceIn(blockStart, html.length)
                    val snipMatch = DDG_SNIPPET_REGEX.find(html.substring(blockStart, blockEnd))
                    val snip = snipMatch?.groupValues?.getOrNull(1)?.let { cleanHtmlText(it) }.orEmpty().take(340)
                    hits.add(WebSearchHit(title = title, snippet = snip, url = url, engine = "DDG"))
                    if (hits.size >= 6) break
                }
                hits
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyList()
        }
    }

    private suspend fun fetchWikipedia(query: String, isRu: Boolean): List<WebSearchHit> {
        return try {
            val q = URLEncoder.encode(query, "UTF-8")
            val host = if (isRu) "ru.wikipedia.org" else "en.wikipedia.org"
            val url = "https://$host/w/api.php?action=query&list=search&srsearch=$q&format=json&utf8=1&srlimit=3"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Niobi-Android/1.0")
                .get()
                .build()
            GeminiKeyValidator.executeCancellable(client, req, timeoutMs = 2900L) { resp ->
                if (!resp.isSuccessful) return@executeCancellable emptyList()
                val body = GeminiKeyValidator.readBodyLimited(resp, 96_000)
                val arr = JSONObject(body).optJSONObject("query")?.optJSONArray("search") ?: return@executeCancellable emptyList()
                val hits = mutableListOf<WebSearchHit>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val title = cleanPlainText(obj.optString("title", "")).take(140)
                    val snip = cleanHtmlText(obj.optString("snippet", "")).take(300)
                    if (title.isEmpty()) continue
                    val wikiUrl = "https://$host/wiki/" + URLEncoder.encode(title.replace(" ", "_"), "UTF-8")
                    hits.add(WebSearchHit(title = title, snippet = snip, url = wikiUrl, engine = "Wiki"))
                }
                hits
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyList()
        }
    }

    private fun extractXmlTag(block: String, tag: String): String {
        val r = xmlTagRegexCache.getOrPut(tag.lowercase()) {
            Regex("""<$tag\b[^>]*>(.*?)</$tag>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        }
        return r.find(block)?.groupValues?.getOrNull(1).orEmpty()
    }

    private fun unwrapRedirectUrl(rawUrl: String): String {
        val u = rawUrl.trim()
        if (u.contains("uddg=")) {
            val enc = u.substringAfter("uddg=").substringBefore("&")
            return try { URLDecoder.decode(enc, "UTF-8") } catch (_: Exception) { u }
        }
        if (u.contains("bing.com/news/apiclick") && u.contains("url=")) {
            val enc = u.substringAfter("url=").substringBefore("&")
            return try { URLDecoder.decode(enc, "UTF-8") } catch (_: Exception) { u }
        }
        return if (u.startsWith("//")) "https:$u" else u
    }

    private fun formatShortDate(raw: String): String {
        if (raw.isBlank()) return ""
        val m = SHORT_DATE_REGEX.find(raw)
        return m?.groupValues?.getOrNull(1) ?: raw.take(20)
    }

    private fun cleanHtmlText(raw: String): String {
        if (raw.isBlank()) return ""
        var s = raw.replace("<![CDATA[", "").replace("]]>", "")
        s = HTML_TAG_REGEX.replace(s, " ")
        s = decodeHtmlEntities(s)
        return s.replace(MULTI_WS_REGEX, " ").trim()
    }

    private fun cleanPlainText(raw: String): String {
        if (raw.isBlank()) return ""
        val s = decodeHtmlEntities(raw.replace("<![CDATA[", "").replace("]]>", ""))
        return s.replace(MULTI_WS_REGEX, " ").trim()
    }

    private fun decodeHtmlEntities(input: String): String {
        var s = input
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace("&laquo;", "«")
            .replace("&raquo;", "»")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
        s = NUM_ENTITY_REGEX.replace(s) { m ->
            val cp = m.groupValues[1].toIntOrNull()
            if (cp != null && cp in 32..0x10FFFF) String(Character.toChars(cp)) else " "
        }
        s = HEX_ENTITY_REGEX.replace(s) { m ->
            val cp = m.groupValues[1].toIntOrNull(16)
            if (cp != null && cp in 32..0x10FFFF) String(Character.toChars(cp)) else " "
        }
        return s
    }
}
