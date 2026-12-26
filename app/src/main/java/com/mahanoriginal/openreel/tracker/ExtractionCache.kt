package com.mahanoriginal.openreel.tracker

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.LinkedHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class ExtractionCache(context: Context) {

    data class CachedResult(
        val urlKey: String,
        val title: String,
        val showTitle: String,
        val season: Int,
        val episode: Double,
        val episodeLabel: String,
        val coverUrl: String,
        val source: String,
        val confidence: Double,
        val storedAt: Long
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("urlKey", urlKey)
            put("title", title)
            put("showTitle", showTitle)
            put("season", season)
            put("episode", episode)
            put("episodeLabel", episodeLabel)
            put("coverUrl", coverUrl)
            put("source", source)
            put("confidence", confidence)
            put("storedAt", storedAt)
        }

        companion object {
            fun fromJson(o: JSONObject): CachedResult? {
                val key = o.optString("urlKey").trim()
                val title = o.optString("title").trim()
                if (key.isEmpty() || title.isEmpty()) return null
                return CachedResult(
                    urlKey = key,
                    title = title,
                    showTitle = o.optString("showTitle", ""),
                    season = o.optInt("season", 0).coerceIn(0,50),
                    episode = o.optDouble("episode", 0.0).let { if (it.isNaN()||it.isInfinite()) 0.0 else it.coerceIn(0.0,9999.0) },
                    episodeLabel = o.optString("episodeLabel", ""),
                    coverUrl = o.optString("coverUrl", ""),
                    source = o.optString("source", "builtin"),
                    confidence = o.optDouble("confidence", 0.0).let { if (it.isNaN()||it.isInfinite()) 0.0 else it.coerceIn(0.0,1.0) },
                    storedAt = o.optLong("storedAt", 0L)
                )
            }
        }
    }

    data class NegativeEntry(
        val patternKey: String,
        val consecutiveCount: Int,
        val expiresAt: Long,
        val reason: String
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("patternKey", patternKey)
            put("consecutiveCount", consecutiveCount)
            put("expiresAt", expiresAt)
            put("reason", reason)
        }

        companion object {
            fun fromJson(o: JSONObject): NegativeEntry? {
                val key = o.optString("patternKey").trim()
                if (key.isEmpty()) return null
                return NegativeEntry(
                    patternKey = key,
                    consecutiveCount = o.optInt("consecutiveCount", 1).coerceAtLeast(0),
                    expiresAt = o.optLong("expiresAt", 0L),
                    reason = o.optString("reason", "")
                )
            }
        }
    }

    private val cacheFile = File(context.filesDir, "extraction_cache.json")
    private val tempFile = File(context.filesDir, "extraction_cache.json.tmp")
    private val lock = Any()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var flushFuture: ScheduledFuture<*>? = null

    @Volatile
    private var loaded = false

    private val memResults = object : LinkedHashMap<String, CachedResult>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedResult>?): Boolean {
            return size > PerfBudget.RESULT_CACHE_MAX_MEM
        }
    }

    private val diskResults = LinkedHashMap<String, CachedResult>(128, 0.75f, true)
    private val negativeCache = HashMap<String, NegativeEntry>(64)

    fun ensureLoaded() {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            loadFromDiskLocked()
            loaded = true
        }
    }

    private fun loadFromDiskLocked() {
        try {
            if (!cacheFile.exists() || cacheFile.length() == 0L) return
            val root = JSONObject(cacheFile.readText(Charsets.UTF_8))
            val now = System.currentTimeMillis()
            root.optJSONArray("results")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i)?.let { CachedResult.fromJson(it) } ?: continue
                    if (now - item.storedAt <= PerfBudget.RESULT_CACHE_TTL_MS) {
                        diskResults[item.urlKey] = item
                        if (memResults.size < PerfBudget.RESULT_CACHE_MAX_MEM) {
                            memResults[item.urlKey] = item
                        }
                    }
                }
            }
            root.optJSONArray("negatives")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val neg = arr.optJSONObject(i)?.let { NegativeEntry.fromJson(it) } ?: continue
                    // Keep expired tombstones (30d) so escalation tiers work
                    if (neg.expiresAt > now - 30L*24*60*60*1000 && negativeCache.size < 500) {
                        negativeCache[neg.patternKey] = neg
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    fun getResult(url: String): CachedResult? {
        ensureLoaded()
        val key = normalizeUrlKey(url)
        if (key.isEmpty()) return null
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val hit = memResults[key] ?: diskResults[key]?.also { memResults[key] = it } ?: return null
            if (now - hit.storedAt > PerfBudget.RESULT_CACHE_TTL_MS) {
                memResults.remove(key)
                diskResults.remove(key)
                scheduleFlushLocked()
                return null
            }
            return hit
        }
    }

    fun putResult(result: CachedResult) {
        ensureLoaded()
        val key = normalizeUrlKey(result.urlKey)
        if (key.isEmpty()) return
        val normalized = result.copy(urlKey = key, storedAt = System.currentTimeMillis())
        synchronized(lock) {
            memResults[key] = normalized
            diskResults[key] = normalized
            while (diskResults.size > PerfBudget.RESULT_CACHE_MAX_DISK) {
                val eldest = diskResults.keys.firstOrNull() ?: break
                diskResults.remove(eldest)
            }
            scheduleFlushLocked()
        }
    }

    fun removeResult(url: String) {
        ensureLoaded()
        val key = normalizeUrlKey(url)
        if (key.isEmpty()) return
        synchronized(lock) {
            memResults.remove(key)
            if (diskResults.remove(key) != null) {
                scheduleFlushLocked()
            }
        }
    }

    fun isNegativeCached(patternKey: String): Boolean {
        ensureLoaded()
        if (patternKey.isEmpty()) return false
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val entry = negativeCache[patternKey] ?: return false
            // Expired = not blocked, but keep tombstone for escalation counting
            return entry.expiresAt > now
        }
    }

    fun recordNegative(patternKey: String, reason: String, flatTransient: Boolean) {
        ensureLoaded()
        if (patternKey.isEmpty()) return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val prev = negativeCache[patternKey]
            val nextCount = if (flatTransient) (prev?.consecutiveCount ?: 0) else (prev?.consecutiveCount ?: 0) + 1
            val cooldownMs = if (flatTransient) {
                PerfBudget.AI_FAILURE_COOLDOWN_MS
            } else {
                when (nextCount) {
                    1 -> 60L * 60L * 1000L          // 1h
                    2 -> 6L * 60L * 60L * 1000L     // 6h
                    3 -> 24L * 60L * 60L * 1000L    // 24h
                    else -> 7L * 24L * 60L * 60L * 1000L // 7d cap
                }
            }
            if (negativeCache.size >= 500 && !negativeCache.containsKey(patternKey)) {
                negativeCache.keys.firstOrNull()?.let { negativeCache.remove(it) }
            }
            negativeCache[patternKey] = NegativeEntry(
                patternKey = patternKey,
                consecutiveCount = nextCount,
                expiresAt = now + cooldownMs,
                reason = reason
            )
            scheduleFlushLocked()
        }
    }

    fun clearNegative(patternKey: String) {
        ensureLoaded()
        if (patternKey.isEmpty()) return
        synchronized(lock) {
            if (negativeCache.remove(patternKey) != null) {
                scheduleFlushLocked()
            }
        }
    }

    fun clearForDomain(domain: String) {
        ensureLoaded()
        val d = domain.lowercase()
        synchronized(lock) {
            val rk = diskResults.keys.filter { it.contains("://$d/") || it.contains(".$d/") }
            rk.forEach { diskResults.remove(it); memResults.remove(it) }
            val nk = negativeCache.keys.filter { it.startsWith("$d|") || it.contains(".$d|") }
            nk.forEach { negativeCache.remove(it) }
            scheduleFlushLocked()
        }
    }

    fun clearAll() {
        ensureLoaded()
        synchronized(lock) {
            memResults.clear(); diskResults.clear(); negativeCache.clear()
            scheduleFlushLocked()
        }
    }

    fun shutdown() {
        try { flushNow() } catch (_: Exception) {}
        try { scheduler.shutdownNow() } catch (_: Exception) {}
    }

    fun clearMemory() {
        synchronized(lock) {
            memResults.clear()
        }
    }

    fun flushNow() {
        ensureLoaded()
        synchronized(lock) {
            flushFuture?.cancel(false)
            flushFuture = null
            persistLocked()
        }
    }

    private fun scheduleFlushLocked() {
        flushFuture?.cancel(false)
        flushFuture = scheduler.schedule({
            synchronized(lock) {
                persistLocked()
            }
        }, PerfBudget.CACHE_FLUSH_DEBOUNCE_MS, TimeUnit.MILLISECONDS)
    }

    private fun persistLocked() {
        try {
            val now = System.currentTimeMillis()
            val resultsArr = JSONArray()
            for (item in diskResults.values) {
                if (now - item.storedAt <= PerfBudget.RESULT_CACHE_TTL_MS) {
                    resultsArr.put(item.toJson())
                }
            }
            val negArr = JSONArray()
            for (neg in negativeCache.values) {
                if (neg.expiresAt > now - 30L*24*60*60*1000) {
                    negArr.put(neg.toJson())
                }
            }
            val root = JSONObject().apply {
                put("results", resultsArr)
                put("negatives", negArr)
            }
            val json = root.toString()
            tempFile.writeText(json, Charsets.UTF_8)
            if (!tempFile.renameTo(cacheFile)) {
                tempFile.copyTo(cacheFile, overwrite = true)
                tempFile.delete()
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        private val QUERY_ALLOWLIST = setOf("id","ep","episode","season","s","e","v","slug","page","part","chapter")
        private val TOKEN_VALUE = Regex("^[A-Za-z0-9_-]{24,}$")

        fun normalizeUrlKey(rawUrl: String): String {
            if (rawUrl.isBlank()) return ""
            return try {
                val uri = Uri.parse(rawUrl.trim())
                val scheme = (uri.scheme ?: "https").lowercase()
                val host = (uri.host ?: "").lowercase().trimEnd('.')
                if (host.isEmpty()) return ""
                val path = (uri.encodedPath ?: "/").ifEmpty { "/" }
                val sb = StringBuilder()
                sb.append(scheme).append("://").append(host)
                val port = uri.port
                if (port > 0 && !((scheme == "https" && port == 443) || (scheme == "http" && port == 80))) {
                    sb.append(':').append(port)
                }
                sb.append(path)
                val queryNames = uri.queryParameterNames
                if (!queryNames.isNullOrEmpty()) {
                    val kept = queryNames
                        .filter { name -> QUERY_ALLOWLIST.contains(name.lowercase()) }
                        .sorted()
                    if (kept.isNotEmpty()) {
                        sb.append('?')
                        var first = true
                        for (name in kept) {
                            for (v in uri.getQueryParameters(name).sorted()) {
                                if (TOKEN_VALUE.matches(v)) continue
                                if (!first) sb.append('&')
                                first = false
                                sb.append(Uri.encode(name)).append('=').append(Uri.encode(v.take(64)))
                            }
                        }
                        if (first) sb.setLength(sb.length - 1)
                    }
                }
                // Hash routes identify episodes on SPA players; keep route, drop its query
                val frag = uri.fragment.orEmpty()
                if (frag.startsWith("/")) {
                    sb.append('#').append(frag.substringBefore('?').take(200))
                }
                sb.toString()
            } catch (_: Exception) {
                rawUrl.substringBefore('#').trim().lowercase()
            }
        }
    }
}
