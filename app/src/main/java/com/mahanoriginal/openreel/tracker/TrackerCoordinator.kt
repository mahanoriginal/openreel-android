package com.mahanoriginal.openreel.tracker

import android.app.ActivityManager
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import com.mahanoriginal.openreel.adblock.DomainUtils
import com.mahanoriginal.openreel.data.StorageManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class TrackerCoordinator(
    private val context: Context,
    private val storage: StorageManager,
    private val cache: ExtractionCache,
    private val keyStore: SecretKeyStore,
    val geminiClient: GeminiClient
) {

    data class LastExtractionDebug(
        val domain: String,
        val timestamp: Long,
        val method: String,
        val title: String,
        val episodeLabel: String,
        val hasCover: Boolean,
        val confidence: Double,
        val errorCode: String
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("domain", domain)
            put("timestamp", timestamp)
            put("method", method)
            put("title", title)
            put("episodeLabel", episodeLabel)
            put("hasCover", hasCover)
            put("confidence", confidence)
            put("errorCode", errorCode)
        }
    }

    data class ManualFixOutcome(
        val ok: Boolean,
        val bookmarkId: String = "",
        val title: String = "",
        val showTitle: String = "",
        val season: Int = 0,
        val episode: Double = 0.0,
        val episodeLabel: String = "",
        val coverUrl: String = "",
        val confidence: Double = 0.0,
        val method: String = "",
        val message: String = ""
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("ok", ok)
            put("bookmarkId", bookmarkId)
            put("title", title)
            put("showTitle", showTitle)
            put("season", season)
            put("episode", episode)
            put("episodeLabel", episodeLabel)
            put("coverUrl", coverUrl)
            put("confidence", confidence)
            put("method", method)
            put("message", message)
        }
    }

    interface HostCallbacks {
        fun onBookmarkMetadataApplied(bookmarkId: String, title: String, episodeLabel: String, showToastMsg: String?)
        fun onShowFloatingStatus(text: String?)
        fun onOneTimeNotice(message: String)
        fun onEvaluateRuleInWebView(reqId: String, ruleFieldsJson: String)
        fun getBrowserUserAgent(): String
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val navGeneration = AtomicLong(0L)
    private val ruleReqSeq = AtomicInteger(0)
    private val inFlightUrls = ConcurrentHashMap<String, Boolean>()
    private val patternLocks = ConcurrentHashMap<String, Any>()
    private val pendingRuleValidations = ConcurrentHashMap<String, Pair<CountDownLatch, AtomicReferenceString>>()
    private val domainLastAiLearnMs = ConcurrentHashMap<String, Long>()

    @Volatile
    private var lastDebug: LastExtractionDebug? = null

    @Volatile
    private var lastSnapshotForCurrentPage: JSONObject? = null

    private class AtomicReferenceString {
        @Volatile
        var value: String = "{}"
    }

    fun bumpNavigationGeneration(): Long {
        lastSnapshotForCurrentPage = null
        return navGeneration.incrementAndGet()
    }

    fun getCurrentGeneration(): Long = navGeneration.get()

    fun getLastDebug(): LastExtractionDebug? = lastDebug

    fun getLastSnapshot(): JSONObject? = lastSnapshotForCurrentPage

    fun onRuleValidationResult(reqId: String, resultJson: String) {
        val pair = pendingRuleValidations.remove(reqId) ?: return
        pair.second.value = resultJson
        pair.first.countDown()
    }

    @Volatile private var lowMemCacheAt = 0L
    @Volatile private var lowMemCacheVal = false
    fun isLowMemoryDeviceNow(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lowMemCacheAt < 30_000L) return lowMemCacheVal
        val v = try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            mi.availMem < PerfBudget.LOW_AVAIL_MEM_BYTES
        } catch (_: Exception) { false }
        lowMemCacheAt = now; lowMemCacheVal = v
        return v
    }

    fun shutdown() {
        try { worker.shutdownNow() } catch (_: Exception) {}
        try { cache.shutdown() } catch (_: Exception) {}
    }

    fun clearLastSnapshot() { lastSnapshotForCurrentPage = null }

    fun forgetDomain(domain: String) {
        try { cache.clearForDomain(domain) } catch (_: Exception) {}
        coverValidationCache.clear()
    }

    fun resetAllCaches() {
        try { cache.clearAll() } catch (_: Exception) {}
        coverValidationCache.clear()
        lastSnapshotForCurrentPage = null
    }

    fun handleSnapshotAsync(
        snapshotJson: String,
        activeBookmarkId: String?,
        expectedGen: Long,
        callbacks: HostCallbacks
    ) {
        if (snapshotJson.length > PerfBudget.MAX_BRIDGE_PAYLOAD_BYTES) return
        if (isLowMemoryDeviceNow()) return

        worker.execute {
            try {
                if (!activeBookmarkId.isNullOrBlank() && navGeneration.get() != expectedGen) return@execute
                val snapshot = JSONObject(snapshotJson)
                val url = snapshot.optString("url", "").trim()
                if (!url.startsWith("http://") && !url.startsWith("https://")) return@execute
                lastSnapshotForCurrentPage = snapshot

                val urlKey = ExtractionCache.normalizeUrlKey(url)
                val host = DomainUtils.extractHost(url)
                val domain = DomainUtils.getRegistrableDomain(host)
                val patternKey = RuleEngine.buildRuleKey(url)
                val settings = storage.getSettings()

                // 0. Always run heuristics cheaply so we have a baseline and cover candidates
                val heuristic = HeuristicExtractor.extract(snapshot)

                // If untracked page, record history with improved heuristic title/cover and stop
                if (activeBookmarkId.isNullOrBlank()) {
                    val hTitle = if (HeuristicExtractor.isSaneTitle(heuristic.title, "", host)) heuristic.title
                        else snapshot.optString("title", host).take(200)
                    storage.recordHistory(url, hTitle, heuristic.coverUrl,
                        heuristic.showTitle, heuristic.season, heuristic.episode, heuristic.episodeLabel)
                    return@execute
                }
                val activeBookmark = storage.getBookmarkById(activeBookmarkId)
                if (activeBookmark != null && !activeBookmark.autoTrack) return@execute

                // Layer 1: Result cache (by normalized URL)
                val cached = cache.getResult(url)
                val cacheDisagrees = cached != null && heuristic.overallConfidence >= 0.75 &&
                    ((HeuristicExtractor.isSaneEpisode(heuristic.episode) &&
                        kotlin.math.abs(heuristic.episode - cached.episode) > 0.001) ||
                     (heuristic.showTitle.isNotBlank() && cached.showTitle.isNotBlank() &&
                        HeuristicExtractor.tokenOverlap(heuristic.showTitle, cached.showTitle) < 0.4))
                if (cached != null && !cacheDisagrees) {
                    applyAndRecord(
                        bookmarkId = activeBookmarkId,
                        url = url,
                        title = cached.title,
                        showTitle = cached.showTitle,
                        season = cached.season,
                        episode = cached.episode,
                        episodeLabel = cached.episodeLabel,
                        coverUrl = cached.coverUrl,
                        method = cached.source,
                        confidence = cached.confidence,
                        expectedGen = expectedGen,
                        callbacks = callbacks,
                        debugLabel = "Cached (${cached.source})",
                        errorCode = ""
                    )
                    return@execute
                }

                // Layer 2: Learned per-domain rule (already evaluated in JS if present on snapshot)
                val existingRule = if (patternKey.isNotEmpty()) storage.findLearnedRule(patternKey) else null
                val ruleExec = snapshot.optJSONObject("ruleResult")
                if (existingRule != null && ruleExec != null && settings.aiMode != "always") {
                    val ruleTitleRaw = ruleExec.optString("title", "").trim()
                    val ruleTitle = HeuristicExtractor.cleanTitle(ruleTitleRaw, "", host)
                    val ruleEpRaw = HeuristicExtractor.normalizeDigits(ruleExec.optString("episode", ""))
                    val ruleEp = ruleEpRaw.toDoubleOrNull()
                        ?: HeuristicExtractor.parseEpisodeFromText(ruleEpRaw)?.second ?: 0.0
                    val ruleSeason = (HeuristicExtractor.normalizeDigits(ruleExec.optString("season", ""))
                        .filter { it.isDigit() }.toIntOrNull() ?: 0).let { if (it in 0..50) it else 0 }
                    val ruleCover = ruleExec.optString("cover", "").trim()
                    val matchedCount = ruleExec.optInt("matchedSelectors", 0)
                    val totalSelectors = ruleExec.optInt("totalSelectors", 0)

                    val siteNameForRule = snapshot.optJSONObject("meta")?.optString("ogSiteName", "") ?: ""
                    val titleOk = HeuristicExtractor.isSaneTitle(ruleTitle, siteNameForRule, host)
                    val epOk = !heuristic.looksEpisodic || HeuristicExtractor.isSaneEpisode(ruleEp)
                    val heuristicDisagrees = heuristic.overallConfidence >= 0.80 &&
                        heuristic.showTitle.isNotBlank() &&
                        HeuristicExtractor.tokenOverlap(ruleTitle, heuristic.showTitle) < 0.4
                    val isSuspiciousRepeat = titleOk &&
                        existingRule.lastUrlKey.isNotEmpty() &&
                        existingRule.lastUrlKey != urlKey &&
                        existingRule.lastTitle.equals(ruleTitle, ignoreCase = true) &&
                        kotlin.math.abs(existingRule.lastEpisode - ruleEp) < 0.001

                    if (titleOk && epOk && !isSuspiciousRepeat && !heuristicDisagrees) {
                        val finalCover = when {
                            HeuristicExtractor.isSaneCoverUrl(ruleCover) &&
                                !Regex("(?i)(logo|favicon|icon|avatar)").containsMatchIn(ruleCover) ->
                                validateCoverIfNeeded(ruleCover, url, callbacks.getBrowserUserAgent(), snapshot)
                            heuristic.coverUrl.isNotBlank() ->
                                validateCoverIfNeeded(heuristic.coverUrl, url, callbacks.getBrowserUserAgent(), snapshot)
                            else -> ""
                        }
                        val epLabel = HeuristicExtractor.formatEpisodeLabel(ruleSeason, ruleEp)
                        val displayTitle = if (epLabel.isNotEmpty()) "$ruleTitle $epLabel" else ruleTitle
                        val effConf = RuleEngine.effectiveConfidence(existingRule).coerceIn(0.55, 0.95)

                        storage.recordLearnedRuleSuccess(existingRule.key, ruleTitle, ruleEp, urlKey)
                        if (finalCover.isNotBlank() || ruleEp <= 0.0) cache.putResult(
                            ExtractionCache.CachedResult(
                                urlKey = urlKey,
                                title = displayTitle,
                                showTitle = ruleTitle,
                                season = ruleSeason,
                                episode = ruleEp,
                                episodeLabel = epLabel,
                                coverUrl = finalCover,
                                source = "rule",
                                confidence = effConf,
                                storedAt = System.currentTimeMillis()
                            )
                        )
                        applyAndRecord(
                            bookmarkId = activeBookmarkId,
                            url = url,
                            title = displayTitle,
                            showTitle = ruleTitle,
                            season = ruleSeason,
                            episode = ruleEp,
                            episodeLabel = epLabel,
                            coverUrl = finalCover,
                            method = "rule",
                            confidence = effConf,
                            expectedGen = expectedGen,
                            callbacks = callbacks,
                            debugLabel = "Learned rule",
                            errorCode = ""
                        )
                        return@execute
                    } else if (heuristic.overallConfidence >= 0.60 || isSuspiciousRepeat) {
                        // Only blame rule when another layer can read the page (or repeat)
                        val redesignPenalty = totalSelectors >= 1 && matchedCount * 2 <= totalSelectors
                        storage.recordLearnedRuleFailure(existingRule.key, isSuspiciousRepeat, redesignPenalty)
                    }
                }

                // Layer 3: Strong heuristics
                val heuristicsStrong = HeuristicExtractor.isSaneTitle(heuristic.title, "", host) &&
                    (!heuristic.looksEpisodic || HeuristicExtractor.isSaneEpisode(heuristic.episode)) &&
                    heuristic.titleConfidence >= 0.68 &&
                    heuristic.overallConfidence >= 0.60

                val shouldCallAi = settings.aiEnabled &&
                    keyStore.hasKey() &&
                    settings.aiMode != "heuristics" &&
                    (settings.aiMode == "always" || !heuristicsStrong)

                if (!shouldCallAi) {
                    val coverOk = validateCoverIfNeeded(heuristic.coverUrl, url, callbacks.getBrowserUserAgent(), snapshot)
                    val finalTitle = if (HeuristicExtractor.isSaneTitle(heuristic.title, "", host)) heuristic.title else ""
                    if (heuristicsStrong && finalTitle.isNotBlank()) {
                        cache.putResult(
                            ExtractionCache.CachedResult(
                                urlKey = urlKey,
                                title = finalTitle,
                                showTitle = heuristic.showTitle,
                                season = heuristic.season,
                                episode = heuristic.episode,
                                episodeLabel = heuristic.episodeLabel,
                                coverUrl = coverOk,
                                source = "builtin",
                                confidence = heuristic.overallConfidence,
                                storedAt = System.currentTimeMillis()
                            )
                        )
                    }
                    applyAndRecord(
                        bookmarkId = activeBookmarkId,
                        url = url,
                        title = finalTitle,
                        showTitle = heuristic.showTitle,
                        season = heuristic.season,
                        episode = heuristic.episode,
                        episodeLabel = heuristic.episodeLabel,
                        coverUrl = coverOk,
                        method = "builtin",
                        confidence = heuristic.overallConfidence,
                        expectedGen = expectedGen,
                        callbacks = callbacks,
                        debugLabel = "Built-in",
                        errorCode = ""
                    )
                    return@execute
                }

                // Layer 4: Gemini AI fallback (deduped per URL and locked per pattern)
                if (settings.aiMode != "always" && cache.isNegativeCached(patternKey)) {
                    applyHeuristicFallback(activeBookmarkId, url, host, heuristic, snapshot, expectedGen, callbacks, "cooldown")
                    return@execute
                }
                val lastLearn = domainLastAiLearnMs[domain] ?: 0L
                if (existingRule != null && System.currentTimeMillis() - lastLearn < PerfBudget.AI_DOMAIN_RULE_COOLDOWN_MS && settings.aiMode != "always") {
                    applyHeuristicFallback(activeBookmarkId, url, host, heuristic, snapshot, expectedGen, callbacks, "domain_cooldown")
                    return@execute
                }
                if (inFlightUrls.putIfAbsent(urlKey, true) != null) return@execute

                try {
                    val pLock = patternLocks.getOrPut(patternKey.ifEmpty { domain }) { Any() }
                    synchronized(pLock) {
                        // Double-check if another call just learned a rule for this pattern
                        val freshRule = if (patternKey.isNotEmpty()) storage.findLearnedRule(patternKey) else null
                        if (freshRule != null && freshRule !== existingRule && settings.aiMode != "always") {
                            applyHeuristicFallback(activeBookmarkId, url, host, heuristic, snapshot, expectedGen, callbacks, "")
                            return@synchronized
                        }

                        // Show subtle floating pill only if AI takes > 800ms
                        val pillShown = AtomicInteger(0)
                        val pillTask = Runnable {
                            if (navGeneration.get() == expectedGen) {
                                pillShown.set(1)
                                callbacks.onShowFloatingStatus("✦ Reading page…")
                            }
                        }
                        mainHandler.postDelayed(pillTask, 800L)

                        val aiOut = geminiClient.extractMetadataSync(snapshot, isManual = false)
                        mainHandler.removeCallbacks(pillTask)
                        if (pillShown.get() == 1) {
                            callbacks.onShowFloatingStatus(null)
                        }

                        if (!aiOut.ok) {
                            val transient = aiOut.errorKind in setOf(
                                GeminiClient.ErrorKind.OFFLINE,
                                GeminiClient.ErrorKind.NO_KEY,
                                GeminiClient.ErrorKind.QUOTA_DAILY,
                                GeminiClient.ErrorKind.QUOTA_MINUTE,
                                GeminiClient.ErrorKind.METERED_DEFERRED,
                                GeminiClient.ErrorKind.RATE_LIMITED_AUTO,
                                GeminiClient.ErrorKind.CIRCUIT_OPEN,
                                GeminiClient.ErrorKind.NETWORK_OR_SERVER,
                                GeminiClient.ErrorKind.BAD_RESPONSE
                            )
                            cache.recordNegative(patternKey, aiOut.errorKind.name, flatTransient = transient)
                            maybeEmitDailyNotice(aiOut.errorKind, callbacks)
                            applyHeuristicFallback(activeBookmarkId, url, host, heuristic, snapshot, expectedGen, callbacks, aiOut.errorKind.name)
                            return@synchronized
                        }

                        val validated = validateAndMergeAiOutput(aiOut, heuristic, snapshot, url, host, callbacks.getBrowserUserAgent())
                        if (validated == null) {
                            cache.recordNegative(patternKey, "low_confidence", flatTransient = false)
                            applyHeuristicFallback(activeBookmarkId, url, host, heuristic, snapshot, expectedGen, callbacks, "low_confidence")
                            return@synchronized
                        }

                        var ruleSaved = false
                        // Try to validate & save learned rule if AI provided one
                        if (aiOut.ruleJson.isNotBlank() && aiOut.isEpisodePage && validated.confidence >= 0.60 && navGeneration.get() == expectedGen) {
                            ruleSaved = tryValidateAndSaveRule(
                                rawRuleJson = aiOut.ruleJson,
                                url = url,
                                host = host,
                                urlKey = urlKey,
                                aiTitle = validated.title,
                                aiShow = validated.showTitle,
                                aiEpisode = validated.episode,
                                aiIsEpisode = aiOut.isEpisodePage,
                                aiCoverUrl = validated.coverUrl,
                                callbacks = callbacks
                            )
                        }
                        if (!aiOut.isEpisodePage) {
                            cache.recordNegative(patternKey, "not_episode", flatTransient = false)
                        } else if (aiOut.ruleJson.isNotBlank() && !ruleSaved) {
                            cache.recordNegative(patternKey, "rule_validation_failed", flatTransient = false)
                        } else {
                            cache.clearNegative(patternKey)
                        }
                        if (validated.coverUrl.isNotBlank() || !aiOut.isEpisodePage) cache.putResult(
                            ExtractionCache.CachedResult(
                                urlKey = urlKey,
                                title = validated.title,
                                showTitle = validated.showTitle,
                                season = validated.season,
                                episode = validated.episode,
                                episodeLabel = validated.episodeLabel,
                                coverUrl = validated.coverUrl,
                                source = "ai",
                                confidence = validated.confidence,
                                storedAt = System.currentTimeMillis()
                            )
                        )
                        val debugMethod = if (settings.aiMode == "always") "Gemini always" else "Gemini fallback"
                        applyAndRecord(
                            bookmarkId = activeBookmarkId,
                            url = url,
                            title = validated.title,
                            showTitle = validated.showTitle,
                            season = validated.season,
                            episode = validated.episode,
                            episodeLabel = validated.episodeLabel,
                            coverUrl = validated.coverUrl,
                            method = "ai",
                            confidence = validated.confidence,
                            expectedGen = expectedGen,
                            callbacks = callbacks,
                            debugLabel = debugMethod,
                            errorCode = ""
                        )
                    }
                } finally {
                    inFlightUrls.remove(urlKey)
                }
            } catch (_: Exception) {
            }
        }
    }

    fun manualFixWithAiAsync(
        bookmarkId: String?,
        url: String,
        snapshotOverride: JSONObject?,
        commitToBookmark: Boolean,
        callbacks: HostCallbacks,
        onDone: (ManualFixOutcome) -> Unit
    ) {
        worker.execute {
            val snap = snapshotOverride ?: lastSnapshotForCurrentPage?.takeIf {
                ExtractionCache.normalizeUrlKey(it.optString("url", "")) ==
                    ExtractionCache.normalizeUrlKey(url)
            }
            if (snap == null ||
                ExtractionCache.normalizeUrlKey(snap.optString("url", "")) !=
                    ExtractionCache.normalizeUrlKey(url)) {
                mainHandler.post {
                    onDone(ManualFixOutcome(false, bookmarkId = bookmarkId ?: "", message = "Open this page in the browser first so Gemini can read it."))
                }
                return@execute
            }

            val host = DomainUtils.extractHost(url)
            val patternKey = RuleEngine.buildRuleKey(url)
            val urlKey = ExtractionCache.normalizeUrlKey(url)

            // Force bypass: clear result cache, negative cache, and delete existing rule before re-learning
            cache.removeResult(url)
            cache.clearNegative(patternKey)
            if (patternKey.isNotEmpty()) {
                storage.deleteLearnedRuleByKey(patternKey)
            }

            if (commitToBookmark) {
                callbacks.onShowFloatingStatus("✦ Reading page…")
            }

            val heuristic = HeuristicExtractor.extract(snap)
            val aiOut = geminiClient.extractMetadataSync(snap, isManual = true)

            if (commitToBookmark) {
                callbacks.onShowFloatingStatus(null)
            }

            if (!aiOut.ok) {
                lastDebug = LastExtractionDebug(
                    domain = DomainUtils.getRegistrableDomain(host),
                    timestamp = System.currentTimeMillis(),
                    method = "Gemini failed → built-in",
                    title = heuristic.title,
                    episodeLabel = heuristic.episodeLabel,
                    hasCover = heuristic.coverUrl.isNotBlank(),
                    confidence = heuristic.overallConfidence,
                    errorCode = aiOut.errorKind.name
                )
                mainHandler.post { onDone(ManualFixOutcome(false, bookmarkId = bookmarkId ?: "", message = aiOut.errorMessage)) }
                return@execute
            }

            val validated = validateAndMergeAiOutput(
                aiOut, heuristic, snap, url, host, callbacks.getBrowserUserAgent(), allowLowConfidence = !commitToBookmark
            )
            if (validated == null) {
                mainHandler.post { onDone(ManualFixOutcome(false, bookmarkId = bookmarkId ?: "", message = "Gemini couldn't read this page confidently.")) }
                return@execute
            }

            if (aiOut.ruleJson.isNotBlank() && aiOut.isEpisodePage && validated.confidence >= 0.60) {
                tryValidateAndSaveRule(
                    rawRuleJson = aiOut.ruleJson,
                    url = url,
                    host = host,
                    urlKey = urlKey,
                    aiTitle = validated.title,
                    aiShow = validated.showTitle,
                    aiEpisode = validated.episode,
                    aiIsEpisode = aiOut.isEpisodePage,
                    aiCoverUrl = validated.coverUrl,
                    callbacks = callbacks
                )
            }

            cache.putResult(
                ExtractionCache.CachedResult(
                    urlKey = urlKey,
                    title = validated.title,
                    showTitle = validated.showTitle,
                    season = validated.season,
                    episode = validated.episode,
                    episodeLabel = validated.episodeLabel,
                    coverUrl = validated.coverUrl,
                    source = "ai",
                    confidence = validated.confidence,
                    storedAt = System.currentTimeMillis()
                )
            )

            if (commitToBookmark && !bookmarkId.isNullOrBlank()) {
                storage.updateBookmarkFromTracker(
                    bookmarkId = bookmarkId,
                    newUrl = url,
                    newTitle = validated.title,
                    showTitle = validated.showTitle,
                    season = validated.season,
                    episode = validated.episode,
                    episodeLabel = validated.episodeLabel,
                    newCoverUrl = validated.coverUrl,
                    method = "ai",
                    confidence = validated.confidence,
                    forceManual = true
                )
            }

            lastDebug = LastExtractionDebug(
                domain = DomainUtils.getRegistrableDomain(host),
                timestamp = System.currentTimeMillis(),
                method = "Gemini manual",
                title = validated.title,
                episodeLabel = validated.episodeLabel,
                hasCover = validated.coverUrl.isNotBlank(),
                confidence = validated.confidence,
                errorCode = ""
            )

            val outcome = ManualFixOutcome(
                ok = true,
                bookmarkId = bookmarkId ?: "",
                title = validated.title,
                showTitle = validated.showTitle,
                season = validated.season,
                episode = validated.episode,
                episodeLabel = validated.episodeLabel,
                coverUrl = validated.coverUrl,
                confidence = validated.confidence,
                method = "ai",
                message = if (validated.confidence < 0.60) {
                    "Low confidence (${String.format(java.util.Locale.US, "%.2f", validated.confidence)}) — check before saving"
                } else {
                    "Fixed with AI — review and Save"
                }
            )
            mainHandler.post { onDone(outcome) }
        }
    }

    private data class ValidatedMeta(
        val title: String,
        val showTitle: String,
        val season: Int,
        val episode: Double,
        val episodeLabel: String,
        val coverUrl: String,
        val confidence: Double
    )

    private fun validateAndMergeAiOutput(
        ai: GeminiClient.AiExtractOutput,
        heuristic: HeuristicExtractor.ExtractionResult,
        snapshot: JSONObject,
        url: String,
        host: String,
        ua: String,
        allowLowConfidence: Boolean = false
    ): ValidatedMeta? {
        val cleanTitle = ai.cleanTitle.ifBlank {
            if (ai.show.isNotBlank()) HeuristicExtractor.formatDisplayTitle(ai.show, ai.season, ai.episode) else ""
        }
        if (!HeuristicExtractor.isSaneTitle(cleanTitle, "", host)) return null

        var conf = ai.confidence
        var season = ai.season
        var episode = ai.episode

        // Episode > 200 only if strong source
        if (episode > 200.0 && ai.source !in setOf("signals", "active", "url")) {
            episode = 0.0
            season = 0
        }

        // Cross-check explicit SxxExx in heuristic vs AI
        if (heuristic.episodeConfidence >= 0.88 && HeuristicExtractor.isSaneEpisode(heuristic.episode)) {
            if (kotlin.math.abs(heuristic.episode - episode) > 0.001) {
                episode = heuristic.episode
                if (heuristic.season > 0) season = heuristic.season
                conf = conf.coerceAtMost(0.80)
            }
        }

        // Token overlap sanity check against page title/headings/jsonLd
        val pageContextText = buildString {
            append(snapshot.optString("title", "")).append(' ')
            append(snapshot.optJSONObject("meta")?.optString("ogTitle", "").orEmpty()).append(' ')
            snapshot.optJSONArray("headings")?.let { h ->
                for (i in 0 until h.length()) append(h.optString(i, "")).append(' ')
            }
        }
        val showCheck = ai.show.ifBlank { cleanTitle }
        if (pageContextText.isNotBlank() && HeuristicExtractor.tokenOverlap(showCheck, pageContextText) == 0.0) {
            conf = conf.coerceAtMost(0.40)
        }

        if (!allowLowConfidence && conf < 0.60) return null

        // Cover resolution strictly by index into local candidates
        val candidates = HeuristicExtractor.parseCoverCandidates(snapshot)
        val pickedCandidate = if (ai.coverIndex >= 0) {
            candidates.firstOrNull { it.index == ai.coverIndex }
        } else null
        var coverUrl = pickedCandidate?.url.orEmpty()
        if (coverUrl.isNotBlank()) {
            coverUrl = validateCoverIfNeeded(coverUrl, url, ua, snapshot)
        }
        if (coverUrl.isBlank() && heuristic.coverUrl.isNotBlank()) {
            coverUrl = heuristic.coverUrl
        }

        val epLabel = HeuristicExtractor.formatEpisodeLabel(season, episode)
        val showTitle = ai.show.ifBlank { HeuristicExtractor.stripEpisodeFromTitle(cleanTitle) }
        return ValidatedMeta(
            title = cleanTitle,
            showTitle = showTitle,
            season = season,
            episode = episode,
            episodeLabel = epLabel,
            coverUrl = coverUrl,
            confidence = conf
        )
    }

    private fun tryValidateAndSaveRule(
        rawRuleJson: String,
        url: String,
        host: String,
        urlKey: String,
        aiTitle: String,
        aiShow: String,
        aiEpisode: Double,
        aiIsEpisode: Boolean,
        aiCoverUrl: String,
        callbacks: HostCallbacks
    ): Boolean {
        val proposed = RuleEngine.parseAndSanitizeRule(rawRuleJson, url) ?: return false
        val reqId = "r_" + java.util.UUID.randomUUID().toString()
        val latch = CountDownLatch(1)
        val holder = AtomicReferenceString()
        pendingRuleValidations[reqId] = latch to holder

        mainHandler.post {
            callbacks.onEvaluateRuleInWebView(reqId, proposed.fieldsJson)
        }

        val completed = try {
            latch.await(2500L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            false
        }
        pendingRuleValidations.remove(reqId)
        if (!completed) return false

        val execObj = try {
            JSONObject(holder.value)
        } catch (_: Exception) {
            return false
        }

        val validated = RuleEngine.validateRuleAgainstAi(
            proposed = proposed,
            ruleExecResult = execObj,
            aiTitle = aiTitle,
            aiShow = aiShow,
            aiEpisode = aiEpisode,
            aiIsEpisode = aiIsEpisode,
            aiCoverUrl = aiCoverUrl,
            host = host
        ) ?: return false

        storage.upsertLearnedRule(validated.copy(lastUrlKey = urlKey))
        domainLastAiLearnMs[validated.domain] = System.currentTimeMillis()
        if (domainLastAiLearnMs.size > 200) domainLastAiLearnMs.clear()
        if (patternLocks.size > 200) patternLocks.clear()
        return true
    }

    private fun applyHeuristicFallback(
        bookmarkId: String,
        url: String,
        host: String,
        heuristic: HeuristicExtractor.ExtractionResult,
        snapshot: JSONObject,
        expectedGen: Long,
        callbacks: HostCallbacks,
        errorCode: String
    ) {
        val title = if (HeuristicExtractor.isSaneTitle(heuristic.title, "", host)) heuristic.title else ""
        val cover = validateCoverIfNeeded(heuristic.coverUrl, url, callbacks.getBrowserUserAgent(), snapshot)
        applyAndRecord(
            bookmarkId = bookmarkId,
            url = url,
            title = title,
            showTitle = heuristic.showTitle,
            season = heuristic.season,
            episode = heuristic.episode,
            episodeLabel = heuristic.episodeLabel,
            coverUrl = cover,
            method = "builtin",
            confidence = heuristic.overallConfidence,
            expectedGen = expectedGen,
            callbacks = callbacks,
            debugLabel = if (errorCode.isNotEmpty()) "Gemini failed → built-in" else "Built-in",
            errorCode = errorCode
        )
    }

    private fun applyAndRecord(
        bookmarkId: String,
        url: String,
        title: String,
        showTitle: String,
        season: Int,
        episode: Double,
        episodeLabel: String,
        coverUrl: String,
        method: String,
        confidence: Double,
        expectedGen: Long,
        callbacks: HostCallbacks,
        debugLabel: String,
        errorCode: String
    ) {
        if (navGeneration.get() != expectedGen) return
        val domain = DomainUtils.getRegistrableDomain(DomainUtils.extractHost(url))
        val prevBookmark = storage.getBookmarkById(bookmarkId)
        val hostForTitle = DomainUtils.extractHost(url)
        val safeTitle = when {
            HeuristicExtractor.isSaneTitle(title, "", hostForTitle) -> title
            prevBookmark != null && prevBookmark.title.isNotBlank() -> prevBookmark.title
            else -> title
        }
        val safeCover = if (coverUrl.isNotBlank()) coverUrl else (prevBookmark?.coverUrl ?: "")
        lastDebug = LastExtractionDebug(
            domain = domain,
            timestamp = System.currentTimeMillis(),
            method = debugLabel,
            title = safeTitle,
            episodeLabel = episodeLabel,
            hasCover = safeCover.isNotBlank(),
            confidence = confidence,
            errorCode = errorCode
        )

        storage.recordHistory(url, safeTitle, safeCover, showTitle, season, episode, episodeLabel)
        storage.updateBookmarkFromTracker(
            bookmarkId = bookmarkId,
            newUrl = url,
            newTitle = safeTitle,
            showTitle = showTitle,
            season = season,
            episode = episode,
            episodeLabel = episodeLabel,
            newCoverUrl = safeCover,
            method = method,
            confidence = confidence
        )

        // Check one-time unsure hint toast
        val settings = storage.getSettings()
        if (confidence < 0.60 && !settings.aiUnsureHintSeen && !keyStore.hasKey()) {
            storage.updateSettings(JSONObject().put("aiUnsureHintSeen", true))
            mainHandler.post {
                callbacks.onOneTimeNotice("Couldn't read that page well — AI Tracker in Settings can fix it")
            }
        }

        if (navGeneration.get() == expectedGen) {
            mainHandler.post {
                callbacks.onBookmarkMetadataApplied(bookmarkId, safeTitle, episodeLabel, null)
            }
        }
    }

    private fun maybeEmitDailyNotice(kind: GeminiClient.ErrorKind, callbacks: HostCallbacks) {
        val msg = when (kind) {
            GeminiClient.ErrorKind.QUOTA_DAILY -> "Gemini quota used up — built-in tracking until tomorrow"
            GeminiClient.ErrorKind.KEY_REJECTED -> "Gemini key rejected — check Settings → AI Tracker"
            else -> return
        }
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        if (storage.getSettings().aiNoticeDate == today) return
        storage.updateSettings(JSONObject().put("aiNoticeDate", today))
        mainHandler.post { callbacks.onOneTimeNotice(msg) }
    }

    private val coverValidationCache = ConcurrentHashMap<String, Boolean>()

    private fun validateCoverIfNeeded(
        candidateUrl: String,
        pageUrl: String,
        userAgent: String,
        snapshot: JSONObject
    ): String {
        if (candidateUrl.isBlank()) return ""
        if (!HeuristicExtractor.isSaneCoverUrl(candidateUrl)) return ""
        if (isValidImageHttp(candidateUrl, pageUrl, userAgent)) return candidateUrl
        val all = HeuristicExtractor.parseCoverCandidates(snapshot)
        var tried = 0
        for (c in all) {
            if (tried >= 2) break
            if (c.url == candidateUrl || c.kind == "favicon") continue
            tried++
            if (isValidImageHttp(c.url, pageUrl, userAgent)) return c.url
        }
        return ""
    }

    private fun isPrivateHost(host: String): Boolean {
        val h = host.lowercase().trim('[', ']')
        if (h == "localhost" || h.endsWith(".local") || h == "::1") return true
        val parts = h.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size == 4) {
            return parts[0] == 10 || parts[0] == 127 ||
                (parts[0] == 192 && parts[1] == 168) ||
                (parts[0] == 172 && parts[1] in 16..31) ||
                (parts[0] == 169 && parts[1] == 254) || parts[0] == 0
        }
        return h.startsWith("fc") || h.startsWith("fd") || h.startsWith("fe80")
    }

    private fun isValidImageHttp(imgUrl: String, referer: String, userAgent: String): Boolean {
        coverValidationCache[imgUrl]?.let { return it }
        val result = isValidImageHttpInner(imgUrl, referer, userAgent)
        if (coverValidationCache.size > 200) coverValidationCache.clear()
        coverValidationCache[imgUrl] = result
        return result
    }

    private fun isValidImageHttpInner(imgUrl: String, referer: String, userAgent: String): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            val imgHost = DomainUtils.extractHost(imgUrl)
            if (imgHost.isEmpty() || isPrivateHost(imgHost)) return false
            if (referer.startsWith("https://") && imgUrl.startsWith("http://")) return false
            conn = (URL(imgUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = PerfBudget.COVER_VALIDATE_TIMEOUT_MS
                readTimeout = PerfBudget.COVER_VALIDATE_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Range", "bytes=0-131071")
                val pageHost = DomainUtils.extractHost(referer)
                if (pageHost.isNotEmpty()) {
                    val scheme = if (referer.startsWith("https://")) "https" else "http"
                    setRequestProperty("Referer", "$scheme://$pageHost/")
                }
                // Cookies only to same registrable domain as page
                if (DomainUtils.getRegistrableDomain(imgHost) ==
                    DomainUtils.getRegistrableDomain(pageHost)) {
                    val cookies = CookieManager.getInstance().getCookie(imgUrl)
                    if (!cookies.isNullOrBlank()) setRequestProperty("Cookie", cookies)
                }
            }
            if (conn.responseCode in 300..399) {
                val loc = conn.getHeaderField("Location").orEmpty()
                return loc.isNotBlank() && isValidImageHttpInner(
                    try { URL(URL(imgUrl), loc).toString() } catch (_: Exception) { "" },
                    referer, userAgent
                )
            }
            if (conn.responseCode !in 200..299) return false
            val ct = conn.contentType?.lowercase().orEmpty()
            if (ct.isNotEmpty() && !ct.startsWith("image/") && !ct.contains("octet-stream")) return false

            val baos = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            val deadline = System.currentTimeMillis() + 6000L
            conn.inputStream.use { s ->
                while (total < 131072 && System.currentTimeMillis() < deadline) {
                    val n = s.read(buf)
                    if (n <= 0) break
                    baos.write(buf, 0, n)
                    total += n
                }
            }
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val bytes = baos.toByteArray()
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            val w = opts.outWidth
            val h = opts.outHeight
            if (w <= 0 || h <= 0) return false
            val aspect = w.toDouble() / h.toDouble()
            if (aspect < 0.45 || aspect > 2.4) return false
            (w >= 200 && h >= 200) || (w >= 300 && h >= 169) || (w >= 200 && h >= 300) || (w * h >= 50_000)
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    fun buildAiStatusJson(): JSONObject {
        val rules = storage.getLearnedRules()
        val rulesArr = JSONArray()
        for (r in rules) {
            rulesArr.put(JSONObject().apply {
                put("key", r.key)
                put("domain", r.domain)
                put("pathPattern", r.pathPattern)
                put("fields", RuleEngine.summarizeFields(r.fieldsJson))
                put("learnedAt", r.createdAt)
                put("lastSuccessAt", r.lastSuccessAt)
                put("uses", r.successes)
                put("trusted", RuleEngine.isTrusted(r))
            })
        }
        return JSONObject().apply {
            put("hasKey", keyStore.hasKey())
            put("keyLast4", keyStore.getKeyLast4())
            put("keyState", geminiClient.getKeyState())
            put("quotaUsedToday", geminiClient.getQuotaUsedToday())
            put("quotaLimit", PerfBudget.AI_QUOTA_DAILY_LIMIT)
            put("learnedRules", rulesArr)
            put("lastExtraction", lastDebug?.toJson() ?: JSONObject.NULL)
        }
    }
}
