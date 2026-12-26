package com.mahanoriginal.openreel.tracker

import com.mahanoriginal.openreel.adblock.DomainUtils
import org.json.JSONObject
import kotlin.math.ln

object HeuristicExtractor {

    data class CoverCandidate(
        val index: Int,
        val url: String,
        val width: Int,
        val height: Int,
        val alt: String,
        val kind: String,
        val aboveFold: Boolean
    )

    data class ExtractionResult(
        val title: String,
        val showTitle: String,
        val season: Int,
        val episode: Double,
        val episodeLabel: String,
        val coverUrl: String,
        val titleConfidence: Double,
        val episodeConfidence: Double,
        val coverConfidence: Double,
        val overallConfidence: Double,
        val looksEpisodic: Boolean,
        val source: String
    )

    private val GENERIC_TITLES = setOf(
        "home", "watch", "episode", "chapter", "loading", "untitled",
        "movies", "series", "anime", "video", "player", "stream", "streaming",
        "login", "sign in", "register", "search", "index", "page"
    )

    private val BRAND_GENERIC_SEGMENTS = setOf(
        "watch online", "free movies", "hd movies", "streaming", "official site",
        "watch free", "watch hd", "online free", "full hd", "free streaming",
        "تماشای آنلاین", "تماشا آنلاین", "دوبله", "دوبله فارسی", "زیرنویس", "زیرنویس فارسی", "دانلود", "دانلود رایگان"
    )

    private val ROUTE_STOP_WORDS = setOf(
        "watch", "movie", "movies", "series", "tv", "anime", "episode", "episodes",
        "season", "seasons", "play", "stream", "video", "videos", "film", "films", "show", "shows"
    )

    private val QUALITY_TAG_RE = Regex(
        """(?i)(?:[\[(]\s*(?:1080p|720p|480p|2160p|4k|hd|fhd|uhd|sub|dub|eng\s*sub|raw|web-?dl|webrip|bluray|bdrip|dvdrip|hdrip|x264|x265|hevc|h\.?264|aac|10bit)\s*[\])]|\b(?:1080p|720p|2160p|web-?dl|webrip|bluray|x264|x265|hevc)\b)"""
    )

    private val SXXEXX_RE = Regex("""(?i)\bS(\d{1,2})\s*[-._ ]?\s*E(\d{1,3}(?:\.\d)?)\b""")
    private val SEASON_EP_RE = Regex("""(?i)\bSeason\s*[:#-]?\s*(\d{1,2})\b[^0-9]{0,20}\b(?:Episode|Ep\.?)\s*[:#-]?\s*(\d{1,4}(?:\.\d)?)\b""")
    private val NXN_RE = Regex("""(?i)\b(\d{1,2})x(\d{1,3}(?:\.\d)?)\b""")
    private val EP_ONLY_RE = Regex("""(?i)\b(?:Episode|Ep\.?)\s*[-:#]?\s*(\d{1,4}(?:\.\d)?)(?!\d)|\bE(\d{1,3}(?:\.\d)?)(?!\d)""")
    private val PART_RE = Regex("""(?i)\bPart\s*[-:#]?\s*(\d{1,3})\b""")
    private val FA_SEASON_EP_RE = Regex("""(?:فصل|الموسم)\s*[ِ]?\s*(\d{1,2})[^\d]{0,20}(?:قسمت|الحلقة)\s*[ِ]?\s*(\d{1,4}(?:\.\d)?)(?!\d)""")
    private val FA_EP_ONLY_RE = Regex("""(?:قسمت|الحلقة)\s*[ِ]?\s*(\d{1,4}(?:\.\d)?)(?!\d)""")

    private val URL_SEASON_EP_RE = Regex("""(?i)(?:season[-_/](\d{1,2})(?!\d)[/-_]+(?:episode|ep)[-_]?(\d{1,4}(?:\.\d)?)(?!\d)|(?<![a-z0-9])s(\d{1,2})e(\d{1,3}(?:\.\d)?)(?!\d))""")
    private val URL_EP_RE = Regex("""(?i)(?:/(?:episodes?|ep)[/-]?(\d{1,4}(?:\.\d)?)(?!\d)|[?&](?:episode|ep|e)=(\d{1,4}(?:\.\d)?)(?!\d)|#(?:episode|ep)[/-]?(\d{1,4}(?:\.\d)?)(?!\d))""")
    private val URL_SEASON_RE = Regex("""(?i)(?:/season[/-]?(\d{1,2})\b|[?&](?:season|s)=(\d{1,2})\b)""")

    fun normalizeDigits(input: String): String {
        if (input.isEmpty()) return ""
        val sb = StringBuilder(input.length)
        for (c in input) {
            when (c) {
                in '۰'..'۹' -> sb.append(('0'.code + (c.code - '۰'.code)).toChar())
                in '٠'..'٩' -> sb.append(('0'.code + (c.code - '٠'.code)).toChar())
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    fun decodeHtmlEntities(input: String): String {
        if (!input.contains('&')) return input
        return input
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace(Regex("&#x([0-9a-fA-F]+);")) { m ->
                m.groupValues[1].toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: " "
            }
            .replace(Regex("""&#(\d+);""")) { m ->
                m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: " "
            }
    }

    fun cleanTitle(raw: String, siteName: String = "", host: String = ""): String {
        if (raw.isBlank()) return ""
        var text = decodeHtmlEntities(raw)
            .replace(Regex("""[\u0000-\u001F\u007F]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (text.length < 2) return ""

        val hostCore = DomainUtils.getRegistrableDomain(host).substringBefore('.').lowercase()
        val siteNorm = siteName.trim().lowercase()

        // Split on spaced separators only (preserve colons in subtitles)
        val sepRegex = Regex("""\s+(?:\||-|–|—|•|»|«|::)\s+""")
        val parts = text.split(sepRegex).map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        while (parts.size > 1) {
            val lastLow = parts.last().lowercase()
            if (parseEpisodeFromText(parts.last()) == null && isBrandingOrGeneric(lastLow, siteNorm, hostCore)) {
                parts.removeAt(parts.lastIndex)
            } else {
                break
            }
        }
        while (parts.size > 1) {
            val firstLow = parts.first().lowercase()
            if (parseEpisodeFromText(parts.first()) == null && isBrandingOrGeneric(firstLow, siteNorm, hostCore)) {
                parts.removeAt(0)
            } else {
                break
            }
        }
        text = parts.joinToString(" - ")

        // Strip trailing/inline quality tags conservatively
        text = QUALITY_TAG_RE.replace(text, " ")
            .replace(Regex("""\s+"""), " ")
            .trim(' ', '-', '|', '•', '–', '—')

        if (text.length > 200) text = text.substring(0, 200).trim()
        return text
    }

    private fun isBrandingOrGeneric(segmentLower: String, siteNorm: String, hostCore: String): Boolean {
        if (segmentLower.isEmpty()) return true
        val segTokens = tokenize(segmentLower)
        if (siteNorm.isNotEmpty()) {
            val siteTokens = tokenize(siteNorm)
            if (segmentLower == siteNorm) return true
            if (siteTokens.isNotEmpty() && segTokens.containsAll(siteTokens) &&
                segTokens.size <= siteTokens.size + 2) return true
        }
        if (hostCore.length >= 3 && (segmentLower == hostCore || segmentLower == "$hostCore.com" ||
                segTokens == setOf(hostCore))) return true
        if (BRAND_GENERIC_SEGMENTS.any { g ->
                segmentLower == g || segmentLower.startsWith("$g ") || segmentLower.endsWith(" $g")
            }) return true
        return false
    }

    fun isSaneTitle(title: String, siteName: String = "", host: String = ""): Boolean {
        val t = title.trim()
        if (t.length < 2 || t.length > 200) return false
        val low = t.lowercase()
        if (GENERIC_TITLES.contains(low)) return false
        if (low == "null" || low == "undefined" || low == "nan") return false
        if (normalizeDigits(t).all { it.isDigit() || it.isWhitespace() || it in ".-_:/" }) return false
        val reg = DomainUtils.getRegistrableDomain(host).lowercase()
        val hostCore = reg.substringBefore('.')
        if (low == host.lowercase() || low == reg || (hostCore.length >= 3 && low == hostCore)) return false
        if (siteName.isNotBlank() && low == siteName.trim().lowercase()) return false
        if (BRAND_GENERIC_SEGMENTS.contains(low)) return false
        if (Regex("""(?i)^(episode|ep|season|part)\s*[-:#]?\s*\d{1,4}$""").matches(t)) return false
        if (Regex("""(?i)^s\d{1,2}e\d{1,3}$""").matches(t)) return false
        val toks = tokenize(low)
        val genericToks = setOf("watch","online","free","movies","movie","hd","streaming","official","site","full","download")
        if (toks.isNotEmpty() && toks.all { genericToks.contains(it) }) return false
        return true
    }

    fun isSaneEpisode(ep: Double): Boolean = !ep.isNaN() && !ep.isInfinite() && ep > 0.0 && ep < 10000.0

    fun isSaneCoverUrl(url: String): Boolean {
        val u = url.trim().lowercase()
        return (u.startsWith("http://") || u.startsWith("https://")) && u.length <= 2048
    }

    fun stripEpisodeFromTitle(title: String): String {
        val norm = normalizeDigits(title)
        var cleaned = norm
        cleaned = SXXEXX_RE.replace(cleaned, " ")
        cleaned = SEASON_EP_RE.replace(cleaned, " ")
        cleaned = NXN_RE.replace(cleaned, " ")
        cleaned = EP_ONLY_RE.replace(cleaned, " ")
        cleaned = FA_SEASON_EP_RE.replace(cleaned, " ")
        cleaned = FA_EP_ONLY_RE.replace(cleaned, " ")
        cleaned = cleaned.replace(Regex("""\s+"""), " ").trim(' ', '-', '|', ':', '–', '—', '•')
        return cleaned
    }

    fun parseEpisodeFromText(raw: String, allowPart: Boolean = false): Triple<Int, Double, Double>? {
        if (raw.isBlank()) return null
        val norm = normalizeDigits(raw)
        SXXEXX_RE.find(norm)?.let { m ->
            val s = m.groupValues[1].toIntOrNull() ?: 0
            val e = m.groupValues[2].toDoubleOrNull() ?: 0.0
            if (isSaneEpisode(e)) return Triple(s, e, 0.92)
        }
        SEASON_EP_RE.find(norm)?.let { m ->
            val s = m.groupValues[1].toIntOrNull() ?: 0
            val e = m.groupValues[2].toDoubleOrNull() ?: 0.0
            if (isSaneEpisode(e)) return Triple(s, e, 0.90)
        }
        FA_SEASON_EP_RE.find(norm)?.let { m ->
            val s = m.groupValues[1].toIntOrNull() ?: 0
            val e = m.groupValues[2].toDoubleOrNull() ?: 0.0
            if (isSaneEpisode(e)) return Triple(s, e, 0.90)
        }
        NXN_RE.find(norm)?.let { m ->
            val s = m.groupValues[1].toIntOrNull() ?: 0
            val e = m.groupValues[2].toDoubleOrNull() ?: 0.0
            val aspect = (s == 16 && e == 9.0) || (s == 4 && (e == 3.0 || e == 4.0)) || (s == 21 && e == 9.0)
            if (!aspect && s in 1..30 && isSaneEpisode(e)) return Triple(s, e, 0.85)
        }
        EP_ONLY_RE.find(norm)?.let { m ->
            val e = (m.groupValues[1].ifEmpty { m.groupValues.getOrElse(2) { "" } }).toDoubleOrNull() ?: 0.0
            if (isSaneEpisode(e)) return Triple(0, e, 0.78)
        }
        FA_EP_ONLY_RE.find(norm)?.let { m ->
            val e = m.groupValues[1].toDoubleOrNull() ?: 0.0
            if (isSaneEpisode(e)) return Triple(0, e, 0.78)
        }
        if (allowPart) {
            PART_RE.find(norm)?.let { m ->
                val e = m.groupValues[1].toDoubleOrNull() ?: 0.0
                if (isSaneEpisode(e)) return Triple(0, e, 0.55)
            }
        }
        return null
    }

    fun parseEpisodeFromUrl(url: String): Triple<Int, Double, Double>? {
        if (url.isBlank()) return null
        val norm = normalizeDigits(url)
        URL_SEASON_EP_RE.find(norm)?.let { m ->
            val s = (m.groupValues[1].ifEmpty { m.groupValues[3] }).toIntOrNull() ?: 0
            val e = (m.groupValues[2].ifEmpty { m.groupValues[4] }).toDoubleOrNull() ?: 0.0
            if (isSaneEpisode(e)) return Triple(s, e, 0.88)
        }
        val season = URL_SEASON_RE.find(norm)?.let { m ->
            (m.groupValues[1].ifEmpty { m.groupValues[2] }).toIntOrNull() ?: 0
        } ?: 0
        URL_EP_RE.find(norm)?.let { m ->
            val e = (m.groupValues[1].ifEmpty { m.groupValues[2] }.ifEmpty { m.groupValues.getOrElse(3) { "" } }).toDoubleOrNull() ?: 0.0
            if (isSaneEpisode(e)) return Triple(season, e, 0.80)
        }
        return null
    }

    fun formatEpisodeLabel(season: Int, episode: Double): String {
        if (!isSaneEpisode(episode)) return ""
        val epStr = if (episode % 1.0 == 0.0) {
            val iv = episode.toInt()
            if (iv < 10) "0$iv" else "$iv"
        } else {
            episode.toString()
        }
        return if (season > 0) {
            val sStr = if (season < 10) "0$season" else "$season"
            "S${sStr}E$epStr"
        } else {
            "E$epStr"
        }
    }

    fun formatDisplayTitle(showTitle: String, season: Int, episode: Double): String {
        val label = formatEpisodeLabel(season, episode)
        if (label.isEmpty()) return showTitle.trim()
        val base = stripEpisodeFromTitle(showTitle).ifBlank { showTitle.trim() }
        return "$base $label".trim()
    }

    fun extract(snapshot: JSONObject): ExtractionResult {
        val url = snapshot.optString("url", "")
        val host = snapshot.optString("host", "").ifBlank { DomainUtils.extractHost(url) }
        val meta = snapshot.optJSONObject("meta") ?: JSONObject()
        val siteName = meta.optString("ogSiteName", "")

        // --- 1. Title candidates (scored by source strength) ---
        data class TitleCand(val text: String, val score: Double, val source: String)
        val titleCands = ArrayList<TitleCand>()

        fun addTitleCand(raw: String, score: Double, source: String) {
            val cleaned = cleanTitle(raw, siteName, host)
            if (isSaneTitle(cleaned, siteName, host)) {
                titleCands.add(TitleCand(cleaned, score, source))
            }
        }

        // JSON-LD
        val jsonLdArr = snapshot.optJSONArray("jsonLd")
        var ldSeason = 0
        var ldEpisode = 0.0
        var ldShowName = ""
        if (jsonLdArr != null) {
            // Pick ONE object atomically (prefer episodic), never merge across blocks
            var bestObj: JSONObject? = null
            var bestScore = -1
            for (i in 0 until jsonLdArr.length()) {
                val obj = jsonLdArr.optJSONObject(i) ?: continue
                var score = 0
                if (isSaneEpisode(obj.optDouble("episodeNumber", 0.0))) score += 4
                if (obj.optString("seriesName", "").isNotBlank()) score += 2
                if (obj.optString("name", "").isNotBlank()) score += 1
                if (score > bestScore) { bestScore = score; bestObj = obj }
            }
            bestObj?.let { obj ->
                val name = obj.optString("name", "")
                val seriesName = obj.optString("seriesName", "")
                val sNum = obj.optInt("seasonNumber", 0)
                val eNum = obj.optDouble("episodeNumber", 0.0)
                if (sNum in 1..50) ldSeason = sNum
                if (isSaneEpisode(eNum)) ldEpisode = eNum
                if (seriesName.isNotBlank()) {
                    ldShowName = cleanTitle(seriesName, siteName, host)
                    addTitleCand(seriesName, 0.94, "jsonLd")
                }
                if (name.isNotBlank()) addTitleCand(name, 0.90, "jsonLd")
            }
        }

        // MediaSession
        val ms = snapshot.optJSONObject("mediaSession")
        if (ms != null) {
            val msTitle = ms.optString("title", "")
            val msAlbum = ms.optString("album", "")
            val msArtist = ms.optString("artist", "")
            if (msAlbum.isNotBlank() && parseEpisodeFromText(msAlbum) == null) addTitleCand(msAlbum, 0.82, "mediaSession")
            if (msTitle.isNotBlank()) addTitleCand(msTitle, 0.86, "mediaSession")
            if (msArtist.isNotBlank() && msTitle.isBlank()) addTitleCand(msArtist, 0.70, "mediaSession")
        }

        // Meta tags
        addTitleCand(meta.optString("ogTitle", ""), 0.84, "meta")
        addTitleCand(meta.optString("twitterTitle", ""), 0.80, "meta")
        addTitleCand(meta.optString("microdataName", ""), 0.82, "meta")

        // Headings
        val headings = snapshot.optJSONArray("headings")
        if (headings != null) {
            for (i in 0 until headings.length()) {
                val h = headings.optString(i, "")
                val text = h.substringAfter(":", h).trim()
                val score = if (h.startsWith("h1:")) 0.83 else 0.72
                addTitleCand(text, score, "headings")
            }
        }

        // Document title
        addTitleCand(snapshot.optString("title", ""), 0.74, "title")

        // Breadcrumb
        val breadcrumb = snapshot.optString("breadcrumb", "")
        if (breadcrumb.isNotBlank()) {
            val segs = breadcrumb.split("›", ">", "/").map { it.trim() }.filter { it.length >= 2 }
            if (segs.size >= 2) {
                val last = segs.last()
                val cand = segs[segs.size - 2]
                val navWords = setOf("home","drama","movies","series","anime","genre","category","tv shows")
                if ((parseEpisodeFromText(last) != null || segs.size >= 3) &&
                    !navWords.contains(cand.lowercase())) {
                    addTitleCand(cand, 0.62, "breadcrumb")
                }
            }
        }

        // URL slug (weak supporting fallback)
        extractSlugTitle(url)?.let { addTitleCand(it, 0.45, "url") }

        val bestTitleCand = titleCands.maxByOrNull { it.score }
        var chosenTitle = bestTitleCand?.text ?: ""
        var titleConf = bestTitleCand?.score ?: 0.0
        var titleSource = bestTitleCand?.source ?: "none"

        // Cross-source agreement boost
        if (chosenTitle.isNotEmpty()) {
            val bestNorm = stripEpisodeFromTitle(chosenTitle).lowercase()
            val agreeingSources = titleCands
                .filter { it.source != titleSource && tokenOverlap(bestNorm, stripEpisodeFromTitle(it.text).lowercase()) >= 0.6 }
                .map { it.source }
                .distinct()
            if (agreeingSources.isNotEmpty()) {
                titleConf = (titleConf + 0.08).coerceAtMost(0.98)
            }
        }

        // --- 2. Episode / Season extraction ---
        data class EpCand(val season: Int, val episode: Double, val conf: Double, val source: String)
        val epCands = ArrayList<EpCand>()

        if (isSaneEpisode(ldEpisode)) {
            epCands.add(EpCand(ldSeason, ldEpisode, 0.95, "jsonLd"))
        }

        // Active episode markers (highest signal on SPA sites)
        val activeArr = snapshot.optJSONArray("active")
        if (activeArr != null) {
            for (i in 0 until activeArr.length()) {
                val txt = activeArr.optString(i, "")
                parseEpisodeFromText(txt, allowPart = true)?.let { (s, e, c) ->
                    epCands.add(EpCand(s, e, (c + 0.06).coerceAtMost(0.96), "active"))
                } ?: run {
                    // Bare number inside an active episode button (e.g. "12" or "EP 12")
                    val numOnly = normalizeDigits(txt).trim()
                    if (numOnly.matches(Regex("""^\d{1,4}(?:\.\d)?$"""))) {
                        val e = numOnly.toDoubleOrNull() ?: 0.0
                        if (isSaneEpisode(e)) epCands.add(EpCand(0, e, 0.66, "active"))
                    }
                }
            }
        }

        // Harvested signals
        val signalsArr = snapshot.optJSONArray("signals")
        if (signalsArr != null) {
            for (i in 0 until signalsArr.length()) {
                val sig = signalsArr.optString(i, "")
                parseEpisodeFromText(sig)?.let { (s, e, c) ->
                    epCands.add(EpCand(s, e, (c * 0.82).coerceAtMost(0.80), "signals"))
                }
            }
        }

        // MediaSession
        if (ms != null) {
            parseEpisodeFromText(ms.optString("title", ""))?.let { (s, e, c) ->
                epCands.add(EpCand(s, e, c, "mediaSession"))
            }
        }

        // URL & Video filename
        parseEpisodeFromUrl(url)?.let { (s, e, c) -> epCands.add(EpCand(s, e, c, "url")) }
        val videoObj = snapshot.optJSONObject("video")
        if (videoObj != null) {
            parseEpisodeFromText(videoObj.optString("file", ""))?.let { (s, e, c) ->
                epCands.add(EpCand(s, e, c, "video"))
            }
        }

        // Title / Meta / Headings
        parseEpisodeFromText(snapshot.optString("title", ""))?.let { (s, e, c) ->
            epCands.add(EpCand(s, e, c * 0.95, "title"))
        }
        parseEpisodeFromText(meta.optString("ogTitle", ""))?.let { (s, e, c) ->
            epCands.add(EpCand(s, e, c * 0.95, "meta"))
        }
        for (cand in titleCands) {
            parseEpisodeFromText(cand.text)?.let { (s, e, c) ->
                epCands.add(EpCand(s, e, c * 0.92, cand.source))
            }
        }
        if (ms != null) {
            parseEpisodeFromText(ms.optString("album", ""))?.let { (s, e, c) ->
                epCands.add(EpCand(s, e, c * 0.9, "mediaSession"))
            }
        }

        // Pick best episode candidate + agreement boost
        var season = 0
        var episode = 0.0
        var epConf = 0.0
        if (epCands.isNotEmpty()) {
            val bestEp = epCands.maxByOrNull { it.conf }!!
            season = bestEp.season
            episode = bestEp.episode
            epConf = bestEp.conf
            if (season == 0) {
                season = epCands.firstOrNull { it.season > 0 && kotlin.math.abs(it.episode - episode) < 0.001 }?.season ?: 0
            }
            val agreeCount = epCands.count {
                it.source != bestEp.source && kotlin.math.abs(it.episode - episode) < 0.001
            }
            if (agreeCount > 0) {
                epConf = (epConf + 0.07).coerceAtMost(0.98)
            }
        }

        val looksEpisodic = isSaneEpisode(episode) ||
            epCands.isNotEmpty() ||
            url.contains("episode", ignoreCase = true) ||
            meta.optString("ogType", "").contains("episode", ignoreCase = true)

        // --- 3. Cover candidate selection ---
        val covers = parseCoverCandidates(snapshot)
        val (bestCover, coverConf) = pickBestCover(covers, chosenTitle)

        // --- 4. Assemble final showTitle, displayTitle, overallConfidence ---
        val showTitle = when {
            ldShowName.isNotBlank() && isSaneTitle(ldShowName, siteName, host) -> ldShowName
            chosenTitle.isNotBlank() -> stripEpisodeFromTitle(chosenTitle).ifBlank { chosenTitle }
            else -> ""
        }
        val epLabel = formatEpisodeLabel(season, episode)
        val finalDisplayTitle = if (showTitle.isNotBlank() && epLabel.isNotEmpty()) {
            "$showTitle $epLabel"
        } else {
            chosenTitle
        }

        val overall = when {
            finalDisplayTitle.isBlank() -> 0.0
            looksEpisodic && !isSaneEpisode(episode) -> (titleConf * 0.55).coerceAtMost(0.55)
            looksEpisodic -> (titleConf * 0.55 + epConf * 0.45)
            else -> titleConf
        }

        return ExtractionResult(
            title = finalDisplayTitle,
            showTitle = showTitle,
            season = season,
            episode = episode,
            episodeLabel = epLabel,
            coverUrl = bestCover,
            titleConfidence = titleConf,
            episodeConfidence = epConf,
            coverConfidence = coverConf,
            overallConfidence = overall,
            looksEpisodic = looksEpisodic,
            source = titleSource
        )
    }

    fun parseCoverCandidates(snapshot: JSONObject): List<CoverCandidate> {
        val out = ArrayList<CoverCandidate>()
        val arr = snapshot.optJSONArray("images") ?: return out
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("fullUrl", o.optString("src", "")).trim()
            if (!isSaneCoverUrl(url)) continue
            out.add(
                CoverCandidate(
                    index = o.optInt("i", i),
                    url = url,
                    width = o.optInt("w", 0),
                    height = o.optInt("h", 0),
                    alt = o.optString("alt", ""),
                    kind = o.optString("kind", "img"),
                    aboveFold = o.optBoolean("aboveFold", false)
                )
            )
        }
        return out
    }

    private fun pickBestCover(candidates: List<CoverCandidate>, title: String): Pair<String, Double> {
        if (candidates.isEmpty()) return "" to 0.0
        var bestUrl = ""
        var bestScore = -1.0
        var bestConf = 0.0
        val titleTokens = tokenize(title)

        val badImg = Regex("(?i)(logo|favicon|icon|avatar|sprite|placeholder|blank|tracking|pixel)")
        for (c in candidates) {
            val isBad = c.kind == "favicon" || badImg.containsMatchIn(c.url)
            if (isBad && !(c.kind != "favicon" && c.width >= 300 && c.height >= 300)) {
                // Never return favicon/logo as cover; empty is better than wrong
                continue
            }
            var score = when (c.kind) {
                "og" -> 0.86
                "twitter" -> 0.82
                "jsonld" -> 0.84
                "mediasession" -> 0.83
                "poster" -> 0.78
                "bg" -> 0.55
                else -> 0.50
            }
            if (c.width > 0 && c.height > 0) {
                val area = c.width.toDouble() * c.height.toDouble()
                score += (ln(area.coerceAtLeast(1000.0)) / 100.0).coerceAtMost(0.15)
                val aspect = c.width.toDouble() / c.height.toDouble()
                if (aspect in 0.55..0.80) score += 0.12 // Portrait poster bonus
                else if (aspect in 1.40..1.90) score += 0.05 // Backdrop bonus
            }
            if (c.aboveFold) score += 0.04
            if (c.alt.isNotBlank() && titleTokens.isNotEmpty() && tokenOverlap(c.alt.lowercase(), title.lowercase()) >= 0.4) {
                score += 0.08
            }
            if (score > bestScore) {
                bestScore = score
                bestUrl = c.url
                bestConf = score.coerceIn(0.2, 0.96)
            }
        }
        return bestUrl to bestConf
    }

    private fun extractSlugTitle(url: String): String? {
        if (url.isBlank()) return null
        val path = url.substringAfter("://", url).substringAfter("/", "").substringBefore('?').substringBefore('#')
        val segs = path.split('/').filter { it.length >= 3 }
        for (seg in segs.reversed()) {
            val decoded = try { java.net.URLDecoder.decode(seg, "UTF-8") } catch (_: Exception) { seg }
            val low = decoded.lowercase()
            if (ROUTE_STOP_WORDS.contains(low)) continue
            if (low.matches(Regex("^[0-9a-f-]{8,}$"))) continue
            if (Regex("""(?i)^(episode|ep|season|s\d+e\d+|watch-online|watch|online)[-_]?(\d+)?$""").matches(low)) continue
            if (parseEpisodeFromText(decoded.replace('-', ' ')) != null &&
                decoded.count { it == '-' || it == '_' } <= 1) continue
            val words = decoded.replace(Regex("[-_]+"), " ").trim()
            val alphaTokens = words.split(' ').filter { w -> w.any { it.isLetter() } }
            if (words.length >= 3 && alphaTokens.size >= 2 && !ROUTE_STOP_WORDS.contains(words.lowercase())) {
                return words.split(' ').filter { it.isNotBlank() }
                    .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
            }
        }
        return null
    }

    fun tokenize(text: String): Set<String> {
        return normalizeDigits(text).lowercase()
            .split(Regex("""[^\p{L}\p{N}]+"""))
            .filter { it.length >= 2 }
            .toSet()
    }

    fun tokenOverlap(a: String, b: String): Double {
        val ta = tokenize(a)
        val tb = tokenize(b)
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        val inter = ta.intersect(tb).size.toDouble()
        return inter / minOf(ta.size, tb.size).toDouble()
    }
}
