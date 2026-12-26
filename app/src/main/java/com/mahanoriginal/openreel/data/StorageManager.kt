package com.mahanoriginal.openreel.data

import android.content.Context
import com.mahanoriginal.openreel.adblock.DomainUtils
import com.mahanoriginal.openreel.tracker.PerfBudget
import com.mahanoriginal.openreel.tracker.RuleEngine
import org.json.JSONObject
import java.io.File
import java.util.UUID

class StorageManager(private val context: Context) {

    data class StagedImportPreview(
        val ok: Boolean,
        val error: String = "",
        val schemaVersion: Int = 2,
        val sitesCount: Int = 0,
        val bookmarksCount: Int = 0,
        val categoriesCount: Int = 0,
        val historyCount: Int = 0,
        val rulesCount: Int = 0,
        val skippedCount: Int = 0,
        val state: AppState? = null
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("ok", ok)
            put("error", error)
            put("schemaVersion", schemaVersion)
            put("sitesCount", sitesCount)
            put("bookmarksCount", bookmarksCount)
            put("categoriesCount", categoriesCount)
            put("historyCount", historyCount)
            put("rulesCount", rulesCount)
            put("skippedCount", skippedCount)
        }
    }

    private val dataFile = File(context.filesDir, "openreel_data.json")
    private val tempFile = File(context.filesDir, "openreel_data.json.tmp")
    private val preImportSnapshotFile = File(context.filesDir, "openreel_pre_import_backup.json")
    private val lock = Any()

    @Volatile
    private var state: AppState = loadFromDisk()

    @Volatile
    private var pendingImport: StagedImportPreview? = null

    // Lock-free snapshots for shouldInterceptRequest hot path
    @Volatile var adBlockGlobalSnapshot: Boolean = true
        private set
    @Volatile var adBlockDisabledSnapshot: Set<String> = emptySet()
        private set
    @Volatile var userSiteRegsSnapshot: Set<String> = emptySet()
        private set

    private fun refreshSnapshotsLocked() {
        adBlockGlobalSnapshot = state.settings.adBlockGlobal
        adBlockDisabledSnapshot = state.settings.adBlockDisabledDomains.toSet()
        userSiteRegsSnapshot = state.sites.map {
            DomainUtils.getRegistrableDomain(it.domain).ifEmpty { it.domain.lowercase() }
        }.toSet()
    }

    private val palette = listOf(
        "#F5A623", "#2DD4BF", "#A78BFA", "#FB7185",
        "#38BDF8", "#34D399", "#FBBF24", "#F472B6"
    )

    private fun loadFromDisk(): AppState {
        for (f in listOf(dataFile, tempFile)) {
            try {
                if (!f.exists()) continue
                val text = f.readText(Charsets.UTF_8)
                if (text.isBlank()) continue
                val parsed = AppState.fromJson(JSONObject(text))
                // init snapshots after state assignment via refresh in init block below
                return parsed
            } catch (_: Exception) {
                try {
                    if (f == dataFile) f.renameTo(File(context.filesDir, "openreel_data.corrupt-" + System.currentTimeMillis() + ".json"))
                } catch (_: Exception) {}
            }
        }
        return AppState()
    }

    init { synchronized(lock) { refreshSnapshotsLocked() } }

    private fun persistLocked(): Boolean {
        refreshSnapshotsLocked()
        return try {
            val json = state.toJson().toString()
            tempFile.outputStream().use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
                out.flush()
                try { out.fd.sync() } catch (_: Exception) {}
            }
            if (!tempFile.renameTo(dataFile)) {
                // rename replaces atomically on Android/Linux; fallback copy
                tempFile.copyTo(dataFile, overwrite = true)
                tempFile.delete()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun getStateJson(): String = synchronized(lock) {
        state.toJson().toString()
    }

    fun getSettings(): AppSettings = synchronized(lock) {
        state.settings
    }

    fun hasPreImportBackup(): Boolean = preImportSnapshotFile.exists() && preImportSnapshotFile.length() > 0L

    fun isUserAddedDomain(hostOrUrl: String): Boolean {
        val reg = DomainUtils.getRegistrableDomain(DomainUtils.extractHost(hostOrUrl).ifEmpty { hostOrUrl })
        if (reg.isEmpty()) return false
        return userSiteRegsSnapshot.contains(reg)
    }

    fun isAdBlockEnabledForDomain(domainOrHost: String): Boolean {
        if (!adBlockGlobalSnapshot) return false
        val reg = DomainUtils.getRegistrableDomain(domainOrHost)
        if (reg.isEmpty()) return true
        return !adBlockDisabledSnapshot.contains(reg)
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
        if (patch.has("aiEnabled")) s = s.copy(aiEnabled = patch.optBoolean("aiEnabled", s.aiEnabled))
        if (patch.has("aiMode")) {
            val m = patch.optString("aiMode", s.aiMode).trim().lowercase()
            if (m in setOf("heuristics", "fallback", "always")) s = s.copy(aiMode = m)
        }
        if (patch.has("aiHintSeen")) s = s.copy(aiHintSeen = patch.optBoolean("aiHintSeen", s.aiHintSeen))
        if (patch.has("aiUnsureHintSeen")) s = s.copy(aiUnsureHintSeen = patch.optBoolean("aiUnsureHintSeen", s.aiUnsureHintSeen))
        if (patch.has("aiNoticeDate")) s = s.copy(aiNoticeDate = patch.optString("aiNoticeDate", s.aiNoticeDate))
        if (patch.has("backupBannerDismissedAt")) s = s.copy(backupBannerDismissedAt = patch.optLong("backupBannerDismissedAt", s.backupBannerDismissedAt))
        if (patch.has("lastSeenVersionCode")) s = s.copy(lastSeenVersionCode = patch.optInt("lastSeenVersionCode", s.lastSeenVersionCode))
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

    fun recordExportSuccess() = synchronized(lock) {
        state.settings = state.settings.copy(
            lastExportAt = System.currentTimeMillis(),
            lastExportCount = state.sites.size + state.bookmarks.size
        )
        persistLocked()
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

    /**
     * Data-layer guarded tracker update:
     * NEVER overwrites customTitle or coverPinned, and never overwrites good data with blank.
     */
    fun updateBookmarkFromTracker(
        bookmarkId: String,
        newUrl: String,
        newTitle: String,
        showTitle: String,
        season: Int,
        episode: Double,
        episodeLabel: String,
        newCoverUrl: String,
        method: String,
        confidence: Double,
        forceManual: Boolean = false
    ): BookmarkItem? = synchronized(lock) {
        val idx = state.bookmarks.indexOfFirst { it.id == bookmarkId }
        if (idx < 0) return@synchronized null
        val prev = state.bookmarks[idx]
        if (!prev.autoTrack && !forceManual) return@synchronized prev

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
        val showChanged = showTitle.isNotBlank() && prev.showTitle.isNotBlank() &&
            !showTitle.equals(prev.showTitle, ignoreCase = true)
        val resolvedShow = if (prev.customTitle) prev.showTitle else showTitle.ifBlank { prev.showTitle }
        val resolvedSeason = when {
            season in 1..50 -> season
            showChanged -> 0
            else -> prev.season
        }
        val cleanEpisode = sanitizeFinite(episode, 0.0, 9999.0)
        val resolvedEpisode = when {
            cleanEpisode > 0.0 -> cleanEpisode
            showChanged -> 0.0
            else -> prev.episode
        }
        val resolvedLabel = when {
            episodeLabel.isNotBlank() -> episodeLabel
            showChanged -> ""
            else -> prev.episodeLabel
        }

        val updated = prev.copy(
            url = newUrl,
            title = resolvedTitle,
            coverUrl = resolvedCover,
            domain = host,
            showTitle = resolvedShow,
            season = resolvedSeason,
            episode = resolvedEpisode,
            episodeLabel = resolvedLabel,
            lastExtractMethod = method.ifBlank { prev.lastExtractMethod },
            lastConfidence = sanitizeFinite(confidence, 0.0, 1.0),
            updatedAt = System.currentTimeMillis()
        )
        if (updated.copy(updatedAt = prev.updatedAt) == prev && idx == 0) return@synchronized prev
        state.bookmarks.removeAt(idx)
        state.bookmarks.add(0, updated)
        persistLocked()
        updated
    }

    fun updateBookmarkPlaybackPosition(bookmarkId: String, seconds: Double) = synchronized(lock) {
        if (seconds.isNaN() || seconds.isInfinite() || seconds < 3.0 || seconds > 86400.0) return@synchronized
        val idx = state.bookmarks.indexOfFirst { it.id == bookmarkId }
        if (idx >= 0) {
            val prevPos = state.bookmarks[idx].playbackPosition
            if (prevPos > 0.0 && kotlin.math.abs(seconds - prevPos) < 10.0) return@synchronized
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
                val pin = if (patch.has("customTitle")) patch.optBoolean("customTitle", true) else true
                b = b.copy(title = t, customTitle = pin)
            }
        }
        if (patch.has("showTitle")) b = b.copy(showTitle = patch.optString("showTitle", b.showTitle).take(160))
        if (patch.has("season")) b = b.copy(season = patch.optInt("season", b.season).coerceIn(0, 50))
        if (patch.has("episode")) b = b.copy(episode = sanitizeFinite(patch.optDouble("episode", b.episode), 0.0, 9999.0))
        if (patch.has("episodeLabel")) b = b.copy(episodeLabel = patch.optString("episodeLabel", b.episodeLabel).take(32))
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
        if (patch.has("lastExtractMethod")) {
            b = b.copy(lastExtractMethod = patch.optString("lastExtractMethod", b.lastExtractMethod))
        }
        if (patch.has("lastConfidence")) {
            b = b.copy(lastConfidence = sanitizeFinite(patch.optDouble("lastConfidence", b.lastConfidence), 0.0, 1.0))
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

    // --- Learned Rules ---

    fun getLearnedRules(): List<LearnedRuleItem> = synchronized(lock) {
        state.learnedRules.sortedByDescending { maxOf(it.lastSuccessAt, it.createdAt) }
    }

    fun findLearnedRule(key: String): LearnedRuleItem? = synchronized(lock) {
        state.learnedRules.firstOrNull { it.key == key }
    }

    fun upsertLearnedRule(rule: LearnedRuleItem) = synchronized(lock) {
        val idx = state.learnedRules.indexOfFirst { it.key == rule.key }
        if (idx >= 0) {
            state.learnedRules[idx] = rule
        } else {
            state.learnedRules.add(0, rule)
            if (state.learnedRules.size > PerfBudget.MAX_STORED_RULES) {
                val now = System.currentTimeMillis()
                state.learnedRules.sortWith(
                    compareByDescending<LearnedRuleItem> { RuleEngine.effectiveConfidence(it, now) }
                        .thenByDescending { it.lastSuccessAt }
                )
                while (state.learnedRules.size > PerfBudget.MAX_STORED_RULES) {
                    val victim = state.learnedRules.lastOrNull { it.key != rule.key } ?: break
                    state.learnedRules.remove(victim)
                }
            }
        }
        persistLocked()
    }

    fun recordLearnedRuleSuccess(key: String, title: String, episode: Double, urlKey: String) = synchronized(lock) {
        val idx = state.learnedRules.indexOfFirst { it.key == key }
        if (idx < 0) return@synchronized
        val prev = state.learnedRules[idx]
        state.learnedRules[idx] = prev.copy(
            successes = prev.successes + 1,
            consecutiveFailures = 0,
            suspiciousRepeats = 0,
            lastSuccessAt = System.currentTimeMillis(),
            lastTitle = title,
            lastEpisode = episode,
            lastUrlKey = urlKey
        )
        persistLocked()
    }

    fun recordLearnedRuleFailure(key: String, suspiciousRepeat: Boolean, redesignPenalty: Boolean) = synchronized(lock) {
        val idx = state.learnedRules.indexOfFirst { it.key == key }
        if (idx < 0) return@synchronized
        val prev = state.learnedRules[idx]
        val delta = if (redesignPenalty) 2 else 1
        val nextConsec = prev.consecutiveFailures + delta
        val nextRepeats = if (suspiciousRepeat) prev.suspiciousRepeats + 1 else prev.suspiciousRepeats
        if (nextConsec >= 3 || nextRepeats >= 3) {
            state.learnedRules.removeAt(idx)
        } else {
            state.learnedRules[idx] = prev.copy(
                failures = prev.failures + delta,
                consecutiveFailures = nextConsec,
                suspiciousRepeats = nextRepeats,
                lastFailureAt = System.currentTimeMillis()
            )
        }
        persistLocked()
    }

    fun deleteLearnedRuleByKey(key: String): Boolean = synchronized(lock) {
        val removed = state.learnedRules.removeAll { it.key == key }
        if (removed) persistLocked()
        removed
    }

    fun deleteLearnedRulesByDomain(domain: String): Boolean = synchronized(lock) {
        val target = DomainUtils.getRegistrableDomain(domain).ifEmpty { domain.lowercase() }
        val removed = state.learnedRules.removeAll { it.domain.equals(target, ignoreCase = true) }
        if (removed) persistLocked()
        removed
    }

    fun resetAllLearnedRules() = synchronized(lock) {
        state.learnedRules.clear()
        persistLocked()
    }

    // --- Categories, History, Ad Reports ---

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

    fun recordHistory(
        url: String,
        title: String,
        coverUrl: String,
        showTitle: String = "",
        season: Int = 0,
        episode: Double = 0.0,
        episodeLabel: String = ""
    ) = synchronized(lock) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return@synchronized
        val host = DomainUtils.extractHost(url)
        val (_, siteName) = findSiteNameForUrl(url)
        val cleanTitle = title.trim().ifEmpty { siteName.ifEmpty { host } }
        val existingIdx = state.history.indexOfFirst { it.url.equals(url, ignoreCase = true) }
        val prevEntry = if (existingIdx >= 0) state.history[existingIdx] else null
        val prevCover = prevEntry?.coverUrl ?: ""
        if (existingIdx >= 0) {
            state.history.removeAt(existingIdx)
        }
        val entry = HistoryItem(
            id = UUID.randomUUID().toString(),
            url = url,
            title = if (title.isBlank() && prevEntry != null) prevEntry.title else cleanTitle,
            coverUrl = coverUrl.ifBlank { prevCover },
            siteName = siteName,
            domain = host,
            visitedAt = System.currentTimeMillis(),
            showTitle = showTitle.ifBlank { prevEntry?.showTitle ?: "" },
            season = if (season > 0) season.coerceIn(0, 50) else (prevEntry?.season ?: 0),
            episode = sanitizeFinite(episode, 0.0, 9999.0).let { if (it > 0.0) it else (prevEntry?.episode ?: 0.0) },
            episodeLabel = episodeLabel.ifBlank { prevEntry?.episodeLabel ?: "" }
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

    // --- Export / Staged Import ---

    fun exportBackupJson(): String = synchronized(lock) {
        state.toJson().toString(2)
    }

    fun stageBackupImport(rawJson: String, byteSize: Long): StagedImportPreview {
        if (byteSize > PerfBudget.MAX_BACKUP_IMPORT_BYTES) {
            return StagedImportPreview(false, error = "Backup file is too large (max 25 MB).")
        }
        return try {
            val root = JSONObject(rawJson)
            val version = if (root.has("schemaVersion")) root.optInt("schemaVersion", -1) else 2
            if (version < 2 || version > 3) {
                return StagedImportPreview(
                    false,
                    error = "This backup was made by a newer version of OpenReel (schema v$version). Update the app first."
                )
            }

            // Strip any planted secret keys
            val secretKeys = listOf("apiKey", "geminiApiKey", "token", "password", "cookie", "authorization")
            for (sk in secretKeys) {
                root.remove(sk)
                root.optJSONObject("settings")?.remove(sk)
            }

            // Wrong-format guard: v1.1+ always writes sites+bookmarks arrays
            if (root.optJSONArray("sites") == null || root.optJSONArray("bookmarks") == null) {
                pendingImport = null
                return StagedImportPreview(false, error = "Not an OpenReel backup file (missing sites/bookmarks). Nothing was imported.")
            }
            for (k in listOf("categories", "history", "adReports", "learnedRules")) {
                if (root.has(k) && !root.isNull(k) && root.optJSONArray(k) == null) {
                    pendingImport = null
                    return StagedImportPreview(false, error = "Backup file appears corrupted ($k is not a list). Nothing was imported.")
                }
            }
            val imported = AppState()
            var totalRecords = 0
            var skipped = 0
            val seenSiteIds = HashSet<String>()
            val seenBookmarkIds = HashSet<String>()
            val seenCategoryIds = HashSet<String>()
            val seenRuleKeys = HashSet<String>()

            root.optJSONArray("sites")?.let { arr ->
                for (i in 0 until arr.length()) {
                    totalRecords++
                    val o = arr.optJSONObject(i)
                    val s = o?.let { SiteItem.fromJson(it) }
                    if (s != null && s.url.isNotBlank() && s.id.isNotBlank() && seenSiteIds.add(s.id)) {
                        imported.sites.add(s)
                    } else {
                        skipped++
                    }
                }
            }

            root.optJSONArray("bookmarks")?.let { arr ->
                for (i in 0 until arr.length()) {
                    totalRecords++
                    val o = arr.optJSONObject(i)
                    val b = o?.let { BookmarkItem.fromJson(it) }
                    if (b != null && b.url.isNotBlank() && b.id.isNotBlank() && seenBookmarkIds.add(b.id)) {
                        imported.bookmarks.add(b)
                    } else {
                        skipped++
                    }
                }
            }

            root.optJSONArray("categories")?.let { arr ->
                for (i in 0 until arr.length()) {
                    totalRecords++
                    val o = arr.optJSONObject(i)
                    val c = o?.let { CategoryItem.fromJson(it) }
                    if (c != null && c.name.isNotBlank() && c.id.isNotBlank() && seenCategoryIds.add(c.id)) {
                        imported.categories.add(c)
                    } else {
                        skipped++
                    }
                }
            }

            root.optJSONArray("history")?.let { arr ->
                for (i in 0 until arr.length()) {
                    totalRecords++
                    val o = arr.optJSONObject(i)
                    val h = o?.let { HistoryItem.fromJson(it) }
                    if (h != null && h.url.isNotBlank() && h.id.isNotBlank() && imported.history.size < 300) {
                        imported.history.add(h)
                    } else {
                        skipped++
                    }
                }
            }

            root.optJSONArray("adReports")?.let { arr ->
                for (i in 0 until arr.length()) {
                    totalRecords++
                    val o = arr.optJSONObject(i)
                    if (o != null && imported.adReports.size < 50) {
                        imported.adReports.add(AdReportItem.fromJson(o))
                    } else if (o == null) {
                        skipped++
                    }
                }
            }

            // Learned rules: cap 1000, demote to provisional (successes = min(successes, 2))
            root.optJSONArray("learnedRules")?.let { arr ->
                for (i in 0 until arr.length()) {
                    totalRecords++
                    if (imported.learnedRules.size >= PerfBudget.MAX_STORED_RULES) { skipped++; continue }
                    val o = arr.optJSONObject(i)
                    val parsed = o?.let { LearnedRuleItem.fromJson(it) }
                    if (parsed == null ||
                        parsed.key.length > PerfBudget.MAX_IMPORT_FIELD_CHARS ||
                        parsed.fieldsJson.length > PerfBudget.MAX_RULE_BYTES * 2
                    ) {
                        skipped++
                        continue
                    }
                    val sanitized = RuleEngine.parseAndSanitizeRule(
                        JSONObject().put("fields", JSONObject(parsed.fieldsJson)).toString(),
                        "https://${parsed.domain}${parsed.pathPattern}"
                    )
                    if (sanitized == null || !seenRuleKeys.add(sanitized.key)) {
                        skipped++
                        continue
                    }
                    val nowMs = System.currentTimeMillis()
                    imported.learnedRules.add(
                        sanitized.copy(
                            createdAt = parsed.createdAt.coerceIn(0L, nowMs),
                            successes = minOf(parsed.successes, 2).coerceAtLeast(1),
                            failures = 0,
                            consecutiveFailures = 0,
                            suspiciousRepeats = 0,
                            lastSuccessAt = 0L,
                            lastFailureAt = 0L,
                            lastTitle = "",
                            lastEpisode = 0.0,
                            lastUrlKey = ""
                        )
                    )
                }
            }

            if (totalRecords > 0 && skipped * 2 > totalRecords) {
                pendingImport = null
                return StagedImportPreview(
                    false,
                    error = "Backup file appears corrupted ($skipped of $totalRecords records invalid). Nothing was imported."
                )
            }

            val parsedSettings = AppSettings.fromJson(root.optJSONObject("settings"))
            val nowMs2 = System.currentTimeMillis()
            imported.settings = if (version <= 2) {
                synchronized(lock) {
                    parsedSettings.copy(
                        aiEnabled = state.settings.aiEnabled,
                        aiMode = state.settings.aiMode,
                        aiHintSeen = state.settings.aiHintSeen,
                        lastExportAt = state.settings.lastExportAt,
                        backupBannerDismissedAt = state.settings.backupBannerDismissedAt
                    )
                }
            } else {
                parsedSettings.copy(
                    lastExportAt = parsedSettings.lastExportAt.coerceIn(0L, nowMs2),
                    backupBannerDismissedAt = parsedSettings.backupBannerDismissedAt.coerceIn(0L, nowMs2)
                )
            }

            val preview = StagedImportPreview(
                ok = true,
                schemaVersion = version,
                sitesCount = imported.sites.size,
                bookmarksCount = imported.bookmarks.size,
                categoriesCount = imported.categories.size,
                historyCount = imported.history.size,
                rulesCount = imported.learnedRules.size,
                skippedCount = skipped,
                state = imported
            )
            pendingImport = preview
            preview
        } catch (_: Exception) {
            pendingImport = null
            StagedImportPreview(false, error = "Invalid backup JSON file.")
        }
    }

    fun commitStagedImport(): StagedImportPreview? = synchronized(lock) {
        val staged = pendingImport ?: return@synchronized null
        val newState = staged.state ?: return@synchronized null
        // Auto-snapshot current library before overwriting; abort if it fails
        try {
            val currentJson = state.toJson().toString()
            val snapTmp = File(context.filesDir, "openreel_pre_import_backup.json.tmp")
            snapTmp.outputStream().use { out ->
                out.write(currentJson.toByteArray(Charsets.UTF_8)); out.flush()
                try { out.fd.sync() } catch (_: Exception) {}
            }
            if (!snapTmp.renameTo(preImportSnapshotFile)) {
                snapTmp.copyTo(preImportSnapshotFile, overwrite = true)
                snapTmp.delete()
            }
        } catch (_: Exception) {
            return@synchronized null
        }
        // Merge: local trusted rules survive replace-import
        val localTrusted = state.learnedRules.filter { it.successes >= 3 }
        for (rule in localTrusted) {
            val idx = newState.learnedRules.indexOfFirst { it.key == rule.key }
            if (idx >= 0) newState.learnedRules[idx] = rule else newState.learnedRules.add(rule)
        }
        while (newState.learnedRules.size > PerfBudget.MAX_STORED_RULES) {
            newState.learnedRules.removeAt(newState.learnedRules.lastIndex)
        }
        val previous = state
        state = newState
        if (!persistLocked()) {
            state = previous
            refreshSnapshotsLocked()
            return@synchronized null
        }
        pendingImport = null
        staged
    }

    fun cancelStagedImport() {
        pendingImport = null
    }

    fun restorePreImportBackup(): Boolean = synchronized(lock) {
        if (!preImportSnapshotFile.exists()) return@synchronized false
        return try {
            val text = preImportSnapshotFile.readText(Charsets.UTF_8)
            val root = JSONObject(text)
            if (root.optJSONArray("sites") == null || root.optJSONArray("bookmarks") == null) {
                return@synchronized false
            }
            val restored = AppState.fromJson(root)
            // Swap: current library becomes the new snapshot (undoable)
            val currentJson = state.toJson().toString()
            val snapTmp = File(context.filesDir, "openreel_pre_import_backup.json.tmp")
            snapTmp.writeText(currentJson, Charsets.UTF_8)
            if (!snapTmp.renameTo(preImportSnapshotFile)) {
                snapTmp.copyTo(preImportSnapshotFile, overwrite = true); snapTmp.delete()
            }
            val previous = state
            state = restored
            if (!persistLocked()) { state = previous; refreshSnapshotsLocked(); return@synchronized false }
            true
        } catch (_: Exception) {
            false
        }
    }

    // Legacy direct import kept for backward compatibility
    fun importBackupJson(rawJson: String): Boolean {
        val staged = stageBackupImport(rawJson, rawJson.toByteArray(Charsets.UTF_8).size.toLong())
        if (!staged.ok) return false
        return commitStagedImport() != null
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
