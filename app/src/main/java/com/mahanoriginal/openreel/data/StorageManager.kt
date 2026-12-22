package com.mahanoriginal.openreel.data

import android.content.Context
import com.mahanoriginal.openreel.adblock.DomainUtils
import org.json.JSONObject
import java.io.File
import java.util.UUID

class StorageManager(private val context: Context) {

    private val dataFile = File(context.filesDir, "openreel_data.json")
    private val tempFile = File(context.filesDir, "openreel_data.json.tmp")
    private val lock = Any()

    @Volatile
    private var state: AppState = loadFromDisk()

    private val palette = listOf(
        "#F5A623", "#2DD4BF", "#A78BFA", "#FB7185",
        "#38BDF8", "#34D399", "#FBBF24", "#F472B6"
    )

    private fun loadFromDisk(): AppState {
        return try {
            if (!dataFile.exists()) return AppState()
            val text = dataFile.readText(Charsets.UTF_8)
            if (text.isBlank()) return AppState()
            AppState.fromJson(JSONObject(text))
        } catch (_: Exception) {
            AppState()
        }
    }

    private fun persistLocked() {
        try {
            val json = state.toJson().toString()
            tempFile.writeText(json, Charsets.UTF_8)
            if (dataFile.exists()) dataFile.delete()
            if (!tempFile.renameTo(dataFile)) {
                dataFile.writeText(json, Charsets.UTF_8)
                tempFile.delete()
            }
        } catch (_: Exception) {
        }
    }

    fun getStateJson(): String = synchronized(lock) {
        state.toJson().toString()
    }

    fun getSettings(): AppSettings = synchronized(lock) {
        state.settings
    }

    fun isUserAddedDomain(hostOrUrl: String): Boolean = synchronized(lock) {
        val reg = DomainUtils.getRegistrableDomain(DomainUtils.extractHost(hostOrUrl).ifEmpty { hostOrUrl })
        if (reg.isEmpty()) return@synchronized false
        state.sites.any { DomainUtils.getRegistrableDomain(it.domain) == reg }
    }

    fun isAdBlockEnabledForDomain(domainOrHost: String): Boolean = synchronized(lock) {
        if (!state.settings.adBlockGlobal) return@synchronized false
        val reg = DomainUtils.getRegistrableDomain(domainOrHost)
        if (reg.isEmpty()) return@synchronized true
        !state.settings.adBlockDisabledDomains.contains(reg)
    }

    fun setAdBlockGlobal(enabled: Boolean): AppSettings = synchronized(lock) {
        state.settings = state.settings.copy(adBlockGlobal = enabled)
        persistLocked()
        state.settings
    }

    fun toggleAdBlockForDomain(domainOrHost: String): Boolean = synchronized(lock) {
        val reg = DomainUtils.getRegistrableDomain(domainOrHost)
        if (reg.isEmpty()) return@synchronized true
        val list = state.settings.adBlockDisabledDomains.toMutableList()
        val nowEnabled: Boolean
        if (list.contains(reg)) {
            list.remove(reg)
            nowEnabled = true
        } else {
            list.add(reg)
            nowEnabled = false
        }
        state.settings = state.settings.copy(adBlockDisabledDomains = list.distinct())
        persistLocked()
        nowEnabled
    }

    fun updateSettings(patch: JSONObject): AppSettings = synchronized(lock) {
        var s = state.settings
        if (patch.has("adBlockGlobal")) s = s.copy(adBlockGlobal = patch.optBoolean("adBlockGlobal", s.adBlockGlobal))
        if (patch.has("autoUpdateLists")) s = s.copy(autoUpdateLists = patch.optBoolean("autoUpdateLists", s.autoUpdateLists))
        if (patch.has("desktopModeDefault")) s = s.copy(desktopModeDefault = patch.optBoolean("desktopModeDefault", s.desktopModeDefault))
        if (patch.has("onboardingDone")) s = s.copy(onboardingDone = patch.optBoolean("onboardingDone", s.onboardingDone))
        if (patch.has("adBlockDisabledDomains")) {
            val arr = patch.optJSONArray("adBlockDisabledDomains")
            val domains = mutableListOf<String>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val d = arr.optString(i).trim().lowercase()
                    if (d.isNotEmpty()) domains.add(d)
                }
            }
            s = s.copy(adBlockDisabledDomains = domains.distinct())
        }
        state.settings = s
        persistLocked()
        s
    }

    fun addSite(rawUrl: String, customName: String?): SiteItem = synchronized(lock) {
        val normalized = normalizeUrl(rawUrl)
        val host = DomainUtils.extractHost(normalized)
        val reg = DomainUtils.getRegistrableDomain(host).ifEmpty { host }
        val defaultName = reg.substringBefore(".").replaceFirstChar { it.uppercase() }.ifEmpty { host }
        val name = customName?.trim()?.takeIf { it.isNotEmpty() } ?: defaultName
        val now = System.currentTimeMillis()
        val existingIdx = state.sites.indexOfFirst { it.domain.equals(host, ignoreCase = true) }
        if (existingIdx >= 0) {
            val updated = state.sites[existingIdx].copy(name = name, url = normalized, lastVisitedAt = now)
            state.sites[existingIdx] = updated
            persistLocked()
            return@synchronized updated
        }
        val color = palette[Math.abs(host.hashCode()) % palette.size]
        val item = SiteItem(
            id = UUID.randomUUID().toString(),
            name = name,
            url = normalized,
            domain = host,
            accentColor = color,
            faviconUrl = "https://$host/favicon.ico",
            createdAt = now,
            lastVisitedAt = now
        )
        state.sites.add(0, item)
        persistLocked()
        item
    }

    fun updateSite(id: String, name: String, rawUrl: String?): Boolean = synchronized(lock) {
        val idx = state.sites.indexOfFirst { it.id == id }
        if (idx < 0) return@synchronized false
        val current = state.sites[idx]
        val newUrl = if (!rawUrl.isNullOrBlank()) normalizeUrl(rawUrl) else current.url
        val newHost = DomainUtils.extractHost(newUrl).ifEmpty { current.domain }
        state.sites[idx] = current.copy(
            name = name.trim().ifEmpty { current.name },
            url = newUrl,
            domain = newHost
        )
        persistLocked()
        true
    }

    fun touchSiteVisit(url: String) = synchronized(lock) {
        val host = DomainUtils.extractHost(url)
        val reg = DomainUtils.getRegistrableDomain(host)
        val idx = state.sites.indexOfFirst {
            it.domain.equals(host, ignoreCase = true) || DomainUtils.getRegistrableDomain(it.domain) == reg
        }
        if (idx >= 0) {
            state.sites[idx] = state.sites[idx].copy(lastVisitedAt = System.currentTimeMillis())
            persistLocked()
        }
    }

    fun deleteSite(id: String): Boolean = synchronized(lock) {
        val removed = state.sites.removeAll { it.id == id }
        if (removed) persistLocked()
        removed
    }

    fun findSiteNameForUrl(url: String): Pair<String, String> = synchronized(lock) {
        val host = DomainUtils.extractHost(url)
        val reg = DomainUtils.getRegistrableDomain(host)
        val matched = state.sites.firstOrNull {
            it.domain.equals(host, ignoreCase = true) || DomainUtils.getRegistrableDomain(it.domain) == reg
        }
        if (matched != null) {
            matched.id to matched.name
        } else {
            val fallback = reg.substringBefore(".").replaceFirstChar { it.uppercase() }.ifEmpty { host }
            "" to fallback
        }
    }

    fun addOrUpdateBookmark(
        url: String,
        title: String,
        coverUrl: String,
        siteId: String? = null,
        siteName: String? = null,
        categoryId: String = ""
    ): BookmarkItem = synchronized(lock) {
        val host = DomainUtils.extractHost(url)
        val (resolvedSiteId, resolvedSiteName) = findSiteNameForUrl(url)
        val finalSiteId = siteId?.takeIf { it.isNotEmpty() } ?: resolvedSiteId
        val finalSiteName = siteName?.takeIf { it.isNotEmpty() } ?: resolvedSiteName
        val cleanTitle = title.trim().ifEmpty { finalSiteName.ifEmpty { host } }
        val now = System.currentTimeMillis()

        val existingIdx = state.bookmarks.indexOfFirst {
            it.url.equals(url, ignoreCase = true) && it.domain.equals(host, ignoreCase = true)
        }
        if (existingIdx >= 0) {
            val prev = state.bookmarks[existingIdx]
            val updated = prev.copy(
                title = if (prev.customTitle) prev.title else cleanTitle,
                coverUrl = if (prev.coverPinned || coverUrl.isBlank()) prev.coverUrl else coverUrl,
                updatedAt = now
            )
            state.bookmarks.removeAt(existingIdx)
            state.bookmarks.add(0, updated)
            persistLocked()
            return@synchronized updated
        }

        val item = BookmarkItem(
            id = UUID.randomUUID().toString(),
            url = url,
            title = cleanTitle,
            customTitle = false,
            coverUrl = coverUrl,
            coverPinned = false,
            siteId = finalSiteId,
            siteName = finalSiteName,
            domain = host,
            categoryId = categoryId,
            autoTrack = true,
            playbackPosition = 0.0,
            createdAt = now,
            updatedAt = now
        )
        state.bookmarks.add(0, item)
        persistLocked()
        item
    }

    fun getBookmarkById(id: String): BookmarkItem? = synchronized(lock) {
        state.bookmarks.firstOrNull { it.id == id }
    }

    fun findBookmarkByUrl(url: String): BookmarkItem? = synchronized(lock) {
        state.bookmarks.firstOrNull { it.url.equals(url, ignoreCase = true) }
    }

    fun trackBookmarkNavigation(
        bookmarkId: String,
        newUrl: String,
        newTitle: String,
        newCoverUrl: String,
        forceManual: Boolean
    ): BookmarkItem? = synchronized(lock) {
        val idx = state.bookmarks.indexOfFirst { it.id == bookmarkId }
        if (idx < 0) return@synchronized null
        val prev = state.bookmarks[idx]
        if (!forceManual && !prev.autoTrack) return@synchronized prev

        val host = DomainUtils.extractHost(newUrl).ifEmpty { prev.domain }
        val resolvedTitle = when {
            prev.customTitle -> prev.title
            newTitle.isNotBlank() -> newTitle.trim()
            else -> prev.title
        }
        val resolvedCover = when {
            prev.coverPinned -> prev.coverUrl
            newCoverUrl.isNotBlank() -> newCoverUrl.trim()
            else -> prev.coverUrl
        }
        val updated = prev.copy(
            url = newUrl,
            title = resolvedTitle,
            coverUrl = resolvedCover,
            domain = host,
            updatedAt = System.currentTimeMillis()
        )
        state.bookmarks.removeAt(idx)
        state.bookmarks.add(0, updated)
        persistLocked()
        updated
    }

    fun updateBookmarkPlaybackPosition(bookmarkId: String, seconds: Double) = synchronized(lock) {
        if (seconds < 3.0) return@synchronized
        val idx = state.bookmarks.indexOfFirst { it.id == bookmarkId }
        if (idx >= 0) {
            state.bookmarks[idx] = state.bookmarks[idx].copy(playbackPosition = seconds)
            persistLocked()
        }
    }

    fun editBookmark(id: String, patch: JSONObject): BookmarkItem? = synchronized(lock) {
        val idx = state.bookmarks.indexOfFirst { it.id == id }
        if (idx < 0) return@synchronized null
        var b = state.bookmarks[idx]
        if (patch.has("title")) {
            val t = patch.optString("title").trim()
            if (t.isNotEmpty() && t != b.title) {
                b = b.copy(title = t, customTitle = true)
            }
        }
        if (patch.has("customTitle")) {
            b = b.copy(customTitle = patch.optBoolean("customTitle", b.customTitle))
        }
        if (patch.has("categoryId")) {
            b = b.copy(categoryId = patch.optString("categoryId", ""))
        }
        if (patch.has("autoTrack")) {
            b = b.copy(autoTrack = patch.optBoolean("autoTrack", b.autoTrack))
        }
        if (patch.has("coverUrl")) {
            val c = patch.optString("coverUrl", "")
            val pinned = patch.optBoolean("coverPinned", c.isNotEmpty())
            b = b.copy(coverUrl = c, coverPinned = pinned)
        } else if (patch.has("resetCover") && patch.optBoolean("resetCover", false)) {
            b = b.copy(coverPinned = false)
        }
        b = b.copy(updatedAt = System.currentTimeMillis())
        state.bookmarks[idx] = b
        persistLocked()
        b
    }

    fun deleteBookmark(id: String): Boolean = synchronized(lock) {
        val removed = state.bookmarks.removeAll { it.id == id }
        if (removed) persistLocked()
        removed
    }

    fun addCategory(name: String): CategoryItem = synchronized(lock) {
        val clean = name.trim()
        val existing = state.categories.firstOrNull { it.name.equals(clean, ignoreCase = true) }
        if (existing != null) return@synchronized existing
        val item = CategoryItem(
            id = UUID.randomUUID().toString(),
            name = clean,
            createdAt = System.currentTimeMillis()
        )
        state.categories.add(item)
        persistLocked()
        item
    }

    fun renameCategory(id: String, newName: String): Boolean = synchronized(lock) {
        val idx = state.categories.indexOfFirst { it.id == id }
        if (idx < 0) return@synchronized false
        val clean = newName.trim()
        if (clean.isEmpty()) return@synchronized false
        state.categories[idx] = state.categories[idx].copy(name = clean)
        persistLocked()
        true
    }

    fun deleteCategory(id: String): Boolean = synchronized(lock) {
        val removed = state.categories.removeAll { it.id == id }
        if (removed) {
            for (i in state.bookmarks.indices) {
                if (state.bookmarks[i].categoryId == id) {
                    state.bookmarks[i] = state.bookmarks[i].copy(categoryId = "")
                }
            }
            persistLocked()
        }
        removed
    }

    fun recordHistory(url: String, title: String, coverUrl: String) = synchronized(lock) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return@synchronized
        val host = DomainUtils.extractHost(url)
        val (_, siteName) = findSiteNameForUrl(url)
        val cleanTitle = title.trim().ifEmpty { siteName.ifEmpty { host } }
        val existingIdx = state.history.indexOfFirst { it.url.equals(url, ignoreCase = true) }
        val prevCover = if (existingIdx >= 0) state.history[existingIdx].coverUrl else ""
        if (existingIdx >= 0) {
            state.history.removeAt(existingIdx)
        }
        val entry = HistoryItem(
            id = UUID.randomUUID().toString(),
            url = url,
            title = cleanTitle,
            coverUrl = coverUrl.ifBlank { prevCover },
            siteName = siteName,
            domain = host,
            visitedAt = System.currentTimeMillis()
        )
        state.history.add(0, entry)
        if (state.history.size > 300) {
            state.history.subList(300, state.history.size).clear()
        }
        persistLocked()
    }

    fun deleteHistoryEntry(id: String): Boolean = synchronized(lock) {
        val removed = state.history.removeAll { it.id == id }
        if (removed) persistLocked()
        removed
    }

    fun clearHistory() = synchronized(lock) {
        state.history.clear()
        persistLocked()
    }

    fun addAdReport(url: String, blockedHosts: List<String>, suspiciousElements: List<String>): AdReportItem = synchronized(lock) {
        val report = AdReportItem(
            id = UUID.randomUUID().toString(),
            url = url,
            domain = DomainUtils.extractHost(url),
            timestamp = System.currentTimeMillis(),
            blockedHosts = blockedHosts.distinct().take(40),
            suspiciousElements = suspiciousElements.distinct().take(30)
        )
        state.adReports.add(0, report)
        if (state.adReports.size > 50) {
            state.adReports.subList(50, state.adReports.size).clear()
        }
        persistLocked()
        report
    }

    fun clearAdReports() = synchronized(lock) {
        state.adReports.clear()
        persistLocked()
    }

    fun exportBackupJson(): String = synchronized(lock) {
        state.toJson().toString(2)
    }

    fun importBackupJson(rawJson: String): Boolean = synchronized(lock) {
        return try {
            val parsed = AppState.fromJson(JSONObject(rawJson))
            state = parsed
            persistLocked()
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        fun normalizeUrl(input: String): String {
            val trimmed = input.trim()
            if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                return trimmed
            }
            return "https://$trimmed"
        }
    }
}
