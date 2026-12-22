package com.mahanoriginal.openreel.data

import org.json.JSONArray
import org.json.JSONObject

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
            accentColor = o.optString("accentColor", "#F5A623"),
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
    val updatedAt: Long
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
    }

    companion object {
        fun fromJson(o: JSONObject): BookmarkItem = BookmarkItem(
            id = o.optString("id"),
            url = o.optString("url"),
            title = o.optString("title"),
            customTitle = o.optBoolean("customTitle", false),
            coverUrl = o.optString("coverUrl", ""),
            coverPinned = o.optBoolean("coverPinned", false),
            siteId = o.optString("siteId", ""),
            siteName = o.optString("siteName", ""),
            domain = o.optString("domain", ""),
            categoryId = o.optString("categoryId", ""),
            autoTrack = o.optBoolean("autoTrack", true),
            playbackPosition = o.optDouble("playbackPosition", 0.0),
            createdAt = o.optLong("createdAt", 0L),
            updatedAt = o.optLong("updatedAt", 0L)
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
    val visitedAt: Long
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("url", url)
        put("title", title)
        put("coverUrl", coverUrl)
        put("siteName", siteName)
        put("domain", domain)
        put("visitedAt", visitedAt)
    }

    companion object {
        fun fromJson(o: JSONObject): HistoryItem = HistoryItem(
            id = o.optString("id"),
            url = o.optString("url"),
            title = o.optString("title"),
            coverUrl = o.optString("coverUrl", ""),
            siteName = o.optString("siteName", ""),
            domain = o.optString("domain", ""),
            visitedAt = o.optLong("visitedAt", 0L)
        )
    }
}

data class AppSettings(
    val adBlockGlobal: Boolean = true,
    val adBlockDisabledDomains: List<String> = emptyList(),
    val autoUpdateLists: Boolean = true,
    val desktopModeDefault: Boolean = false,
    val onboardingDone: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("adBlockGlobal", adBlockGlobal)
        put("adBlockDisabledDomains", JSONArray(adBlockDisabledDomains))
        put("autoUpdateLists", autoUpdateLists)
        put("desktopModeDefault", desktopModeDefault)
        put("onboardingDone", onboardingDone)
    }

    companion object {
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
            return AppSettings(
                adBlockGlobal = o.optBoolean("adBlockGlobal", true),
                adBlockDisabledDomains = domains.distinct(),
                autoUpdateLists = o.optBoolean("autoUpdateLists", true),
                desktopModeDefault = o.optBoolean("desktopModeDefault", false),
                onboardingDone = o.optBoolean("onboardingDone", false)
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
    var settings: AppSettings = AppSettings()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("schemaVersion", 2)
        put("sites", JSONArray().apply { sites.forEach { put(it.toJson()) } })
        put("bookmarks", JSONArray().apply { bookmarks.forEach { put(it.toJson()) } })
        put("categories", JSONArray().apply { categories.forEach { put(it.toJson()) } })
        put("history", JSONArray().apply { history.forEach { put(it.toJson()) } })
        put("adReports", JSONArray().apply { adReports.forEach { put(it.toJson()) } })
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
            state.settings = AppSettings.fromJson(o.optJSONObject("settings"))
            return state
        }
    }
}
