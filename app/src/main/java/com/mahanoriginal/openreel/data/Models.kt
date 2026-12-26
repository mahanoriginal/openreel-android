package com.mahanoriginal.openreel.data

import org.json.JSONArray
import org.json.JSONObject

internal fun sanitizeFinite(v: Double, min: Double, max: Double, fallback: Double = 0.0): Double =
    if (v.isNaN() || v.isInfinite()) fallback else v.coerceIn(min, max)

internal fun JSONObject.optCleanString(key: String, fallback: String = ""): String {
    if (isNull(key)) return fallback
    val v = optString(key, fallback)
    return if (v == "null") fallback else v
}

data class SiteItem(
    val id: String,
    val name: String,
    val url: String,
    val domain: String,
    val accentColor: String,
    val faviconUrl: String,
    val createdAt: Long,
    val lastVisitedAt: Long
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("url", url)
        put("domain", domain)
        put("accentColor", accentColor)
        put("faviconUrl", faviconUrl)
        put("createdAt", createdAt)
        put("lastVisitedAt", lastVisitedAt)
    }

    companion object {
        fun fromJson(o: JSONObject): SiteItem = SiteItem(
            id = o.optString("id"),
            name = o.optString("name"),
            url = o.optString("url"),
            domain = o.optString("domain"),
            accentColor = o.optCleanString("accentColor", "#F5A623").let { if (Regex("^#[0-9a-fA-F]{3,8}$").matches(it)) it else "#F5A623" },
            faviconUrl = o.optString("faviconUrl", ""),
            createdAt = o.optLong("createdAt", 0L),
            lastVisitedAt = o.optLong("lastVisitedAt", 0L)
        )
    }
}

data class BookmarkItem(
    val id: String,
    val url: String,
    val title: String,
    val customTitle: Boolean,
    val coverUrl: String,
    val coverPinned: Boolean,
    val siteId: String,
    val siteName: String,
    val domain: String,
    val categoryId: String,
    val autoTrack: Boolean,
    val playbackPosition: Double,
    val createdAt: Long,
    val updatedAt: Long,
    val showTitle: String = "",
    val season: Int = 0,
    val episode: Double = 0.0,
    val episodeLabel: String = "",
    val lastExtractMethod: String = "",
    val lastConfidence: Double = 0.0
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("url", url)
        put("title", title)
        put("customTitle", customTitle)
        put("coverUrl", coverUrl)
        put("coverPinned", coverPinned)
        put("siteId", siteId)
        put("siteName", siteName)
        put("domain", domain)
        put("categoryId", categoryId)
        put("autoTrack", autoTrack)
        put("playbackPosition", playbackPosition)
        put("createdAt", createdAt)
        put("updatedAt", updatedAt)
        put("showTitle", showTitle)
        put("season", season)
        put("episode", episode)
        put("episodeLabel", episodeLabel)
        put("lastExtractMethod", lastExtractMethod)
        put("lastConfidence", lastConfidence)
    }

    companion object {
        fun fromJson(o: JSONObject): BookmarkItem = BookmarkItem(
            id = o.optString("id"),
            url = o.optString("url"),
            title = o.optString("title"),
            customTitle = o.optBoolean("customTitle", false),
            coverUrl = o.optCleanString("coverUrl", ""),
            coverPinned = o.optBoolean("coverPinned", false),
            siteId = o.optString("siteId", ""),
            siteName = o.optString("siteName", ""),
            domain = o.optString("domain", ""),
            categoryId = o.optString("categoryId", ""),
            autoTrack = o.optBoolean("autoTrack", true),
            playbackPosition = sanitizeFinite(o.optDouble("playbackPosition", 0.0), 0.0, 86400.0),
            createdAt = o.optLong("createdAt", 0L),
            updatedAt = o.optLong("updatedAt", 0L),
            showTitle = o.optString("showTitle", ""),
            season = o.optInt("season", 0).coerceIn(0, 50),
            episode = sanitizeFinite(o.optDouble("episode", 0.0), 0.0, 9999.0),
            episodeLabel = o.optString("episodeLabel", ""),
            lastExtractMethod = o.optString("lastExtractMethod", ""),
            lastConfidence = sanitizeFinite(o.optDouble("lastConfidence", 0.0), 0.0, 1.0)
        )
    }
}

data class CategoryItem(
    val id: String,
    val name: String,
    val createdAt: Long
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("createdAt", createdAt)
    }

    companion object {
        fun fromJson(o: JSONObject): CategoryItem = CategoryItem(
            id = o.optString("id"),
            name = o.optString("name"),
            createdAt = o.optLong("createdAt", 0L)
        )
    }
}

data class HistoryItem(
    val id: String,
    val url: String,
    val title: String,
    val coverUrl: String,
    val siteName: String,
    val domain: String,
    val visitedAt: Long,
    val showTitle: String = "",
    val season: Int = 0,
    val episode: Double = 0.0,
    val episodeLabel: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("url", url)
        put("title", title)
        put("coverUrl", coverUrl)
        put("siteName", siteName)
        put("domain", domain)
        put("visitedAt", visitedAt)
        if (showTitle.isNotEmpty()) put("showTitle", showTitle)
        if (season > 0) put("season", season)
        if (episode > 0.0) put("episode", episode)
        if (episodeLabel.isNotEmpty()) put("episodeLabel", episodeLabel)
    }

    companion object {
        fun fromJson(o: JSONObject): HistoryItem = HistoryItem(
            id = o.optString("id"),
            url = o.optString("url"),
            title = o.optString("title"),
            coverUrl = o.optCleanString("coverUrl", ""),
            siteName = o.optString("siteName", ""),
            domain = o.optString("domain", ""),
            visitedAt = o.optLong("visitedAt", 0L),
            showTitle = o.optString("showTitle", ""),
            season = o.optInt("season", 0).coerceIn(0, 50),
            episode = sanitizeFinite(o.optDouble("episode", 0.0), 0.0, 9999.0),
            episodeLabel = o.optString("episodeLabel", "")
        )
    }
}

data class LearnedRuleItem(
    val schemaVersion: Int = 1,
    val key: String,
    val domain: String,
    val pathPattern: String,
    val createdAt: Long = 0L,
    val source: String = "ai",
    val fieldsJson: String = "{}",
    val successes: Int = 1,
    val failures: Int = 0,
    val consecutiveFailures: Int = 0,
    val lastSuccessAt: Long = 0L,
    val lastFailureAt: Long = 0L,
    val lastTitle: String = "",
    val lastEpisode: Double = 0.0,
    val lastUrlKey: String = "",
    val suspiciousRepeats: Int = 0,
    val fingerprint: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("schemaVersion", schemaVersion)
        put("key", key)
        put("domain", domain)
        put("pathPattern", pathPattern)
        put("createdAt", createdAt)
        put("source", source)
        put("fields", try { JSONObject(fieldsJson) } catch (_: Exception) { JSONObject() })
        put("stats", JSONObject().apply {
            put("successes", successes)
            put("failures", failures)
            put("consecutiveFailures", consecutiveFailures)
            put("lastSuccessAt", lastSuccessAt)
            put("lastFailureAt", lastFailureAt)
            put("lastTitle", lastTitle)
            put("lastEpisode", lastEpisode)
            put("lastUrlKey", lastUrlKey)
            put("suspiciousRepeats", suspiciousRepeats)
        })
        put("fingerprint", fingerprint)
    }

    companion object {
        fun fromJson(o: JSONObject): LearnedRuleItem? {
            val key = o.optString("key").trim()
            val domain = o.optString("domain").trim().lowercase()
            val pathPattern = o.optString("pathPattern", "/").trim()
            if (key.isEmpty() || domain.isEmpty()) return null
            val fieldsObj = o.optJSONObject("fields") ?: return null
            val stats = o.optJSONObject("stats")
            return LearnedRuleItem(
                schemaVersion = o.optInt("schemaVersion", 1),
                key = key,
                domain = domain,
                pathPattern = pathPattern,
                createdAt = o.optLong("createdAt", 0L),
                source = o.optString("source", "ai"),
                fieldsJson = fieldsObj.toString(),
                successes = (stats?.optInt("successes", 1) ?: o.optInt("successes", 1)).coerceIn(0, 100000),
                failures = (stats?.optInt("failures", 0) ?: o.optInt("failures", 0)).coerceIn(0, 100000),
                consecutiveFailures = (stats?.optInt("consecutiveFailures", 0) ?: 0).coerceIn(0, 1000),
                lastSuccessAt = stats?.optLong("lastSuccessAt", 0L) ?: 0L,
                lastFailureAt = stats?.optLong("lastFailureAt", 0L) ?: 0L,
                lastTitle = stats?.optString("lastTitle", "").orEmpty(),
                lastEpisode = sanitizeFinite(stats?.optDouble("lastEpisode", 0.0) ?: 0.0, 0.0, 9999.0),
                lastUrlKey = stats?.optString("lastUrlKey", "").orEmpty(),
                suspiciousRepeats = (stats?.optInt("suspiciousRepeats", 0) ?: 0).coerceIn(0, 1000),
                fingerprint = o.optString("fingerprint", "")
            )
        }
    }
}

data class AppSettings(
    val adBlockGlobal: Boolean = true,
    val adBlockDisabledDomains: List<String> = emptyList(),
    val autoUpdateLists: Boolean = true,
    val desktopModeDefault: Boolean = false,
    val onboardingDone: Boolean = false,
    val aiEnabled: Boolean = false,
    val aiMode: String = "fallback",
    val aiHintSeen: Boolean = false,
    val aiUnsureHintSeen: Boolean = false,
    val aiNoticeDate: String = "",
    val lastExportAt: Long = 0L,
    val lastExportCount: Int = 0,
    val backupBannerDismissedAt: Long = 0L,
    val lastSeenVersionCode: Int = 0
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("adBlockGlobal", adBlockGlobal)
        put("adBlockDisabledDomains", JSONArray(adBlockDisabledDomains))
        put("autoUpdateLists", autoUpdateLists)
        put("desktopModeDefault", desktopModeDefault)
        put("onboardingDone", onboardingDone)
        put("aiEnabled", aiEnabled)
        put("aiMode", aiMode)
        put("aiHintSeen", aiHintSeen)
        put("aiUnsureHintSeen", aiUnsureHintSeen)
        put("aiNoticeDate", aiNoticeDate)
        put("lastExportAt", lastExportAt)
        put("lastExportCount", lastExportCount)
        put("backupBannerDismissedAt", backupBannerDismissedAt)
        put("lastSeenVersionCode", lastSeenVersionCode)
    }

    companion object {
        private val VALID_AI_MODES = setOf("heuristics", "fallback", "always")

        fun fromJson(o: JSONObject?): AppSettings {
            if (o == null) return AppSettings()
            val arr = o.optJSONArray("adBlockDisabledDomains")
            val domains = mutableListOf<String>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val d = arr.optString(i).trim().lowercase()
                    if (d.isNotEmpty()) domains.add(d)
                }
            }
            val rawMode = o.optString("aiMode", "fallback").trim().lowercase()
            val safeMode = if (VALID_AI_MODES.contains(rawMode)) rawMode else "fallback"
            return AppSettings(
                adBlockGlobal = o.optBoolean("adBlockGlobal", true),
                adBlockDisabledDomains = domains.distinct(),
                autoUpdateLists = o.optBoolean("autoUpdateLists", true),
                desktopModeDefault = o.optBoolean("desktopModeDefault", false),
                onboardingDone = o.optBoolean("onboardingDone", false),
                aiEnabled = o.optBoolean("aiEnabled", false),
                aiMode = safeMode,
                aiHintSeen = o.optBoolean("aiHintSeen", false),
                aiUnsureHintSeen = o.optBoolean("aiUnsureHintSeen", false),
                aiNoticeDate = o.optString("aiNoticeDate", ""),
                lastExportAt = o.optLong("lastExportAt", 0L),
                lastExportCount = o.optInt("lastExportCount", 0),
                backupBannerDismissedAt = o.optLong("backupBannerDismissedAt", 0L),
                lastSeenVersionCode = o.optInt("lastSeenVersionCode", 0)
            )
        }
    }
}

data class AdReportItem(
    val id: String,
    val url: String,
    val domain: String,
    val timestamp: Long,
    val blockedHosts: List<String>,
    val suspiciousElements: List<String>
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("url", url)
        put("domain", domain)
        put("timestamp", timestamp)
        put("blockedHosts", JSONArray(blockedHosts))
        put("suspiciousElements", JSONArray(suspiciousElements))
    }

    companion object {
        fun fromJson(o: JSONObject): AdReportItem {
            val hosts = mutableListOf<String>()
            val hArr = o.optJSONArray("blockedHosts")
            if (hArr != null) {
                for (i in 0 until hArr.length()) hosts.add(hArr.optString(i))
            }
            val elems = mutableListOf<String>()
            val eArr = o.optJSONArray("suspiciousElements")
            if (eArr != null) {
                for (i in 0 until eArr.length()) elems.add(eArr.optString(i))
            }
            return AdReportItem(
                id = o.optString("id"),
                url = o.optString("url"),
                domain = o.optString("domain"),
                timestamp = o.optLong("timestamp", 0L),
                blockedHosts = hosts,
                suspiciousElements = elems
            )
        }
    }
}

data class AppState(
    val sites: MutableList<SiteItem> = mutableListOf(),
    val bookmarks: MutableList<BookmarkItem> = mutableListOf(),
    val categories: MutableList<CategoryItem> = mutableListOf(),
    val history: MutableList<HistoryItem> = mutableListOf(),
    val adReports: MutableList<AdReportItem> = mutableListOf(),
    val learnedRules: MutableList<LearnedRuleItem> = mutableListOf(),
    var settings: AppSettings = AppSettings()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("schemaVersion", 3)
        put("sites", JSONArray().apply { sites.forEach { put(it.toJson()) } })
        put("bookmarks", JSONArray().apply { bookmarks.forEach { put(it.toJson()) } })
        put("categories", JSONArray().apply { categories.forEach { put(it.toJson()) } })
        put("history", JSONArray().apply { history.forEach { put(it.toJson()) } })
        put("adReports", JSONArray().apply { adReports.forEach { put(it.toJson()) } })
        put("learnedRules", JSONArray().apply { learnedRules.forEach { put(it.toJson()) } })
        put("settings", settings.toJson())
    }

    companion object {
        fun fromJson(o: JSONObject): AppState {
            val state = AppState()
            o.optJSONArray("sites")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { state.sites.add(SiteItem.fromJson(it)) }
                }
            }
            o.optJSONArray("bookmarks")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { state.bookmarks.add(BookmarkItem.fromJson(it)) }
                }
            }
            o.optJSONArray("categories")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { state.categories.add(CategoryItem.fromJson(it)) }
                }
            }
            o.optJSONArray("history")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { state.history.add(HistoryItem.fromJson(it)) }
                }
            }
            o.optJSONArray("adReports")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { state.adReports.add(AdReportItem.fromJson(it)) }
                }
            }
            o.optJSONArray("learnedRules")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { obj ->
                        LearnedRuleItem.fromJson(obj)?.let { state.learnedRules.add(it) }
                    }
                }
            }
            state.settings = AppSettings.fromJson(o.optJSONObject("settings"))
            return state
        }
    }
}
