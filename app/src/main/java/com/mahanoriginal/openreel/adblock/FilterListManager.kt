package com.mahanoriginal.openreel.adblock

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class FilterListManager(
    private val context: Context,
    val engine: FilterEngine
) {

    data class FilterListMeta(
        val id: String,
        val name: String,
        val url: String,
        var enabled: Boolean,
        var lastUpdated: Long,
        var ruleCount: Int,
        var status: String
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("id", id)
            put("name", name)
            put("url", url)
            put("enabled", enabled)
            put("lastUpdated", lastUpdated)
            put("ruleCount", ruleCount)
            put("status", status)
        }
    }

    private val listsDir = File(context.filesDir, "filter_lists").apply { mkdirs() }
    private val metaFile = File(listsDir, "meta.json")
    private val executor = Executors.newSingleThreadExecutor()

    private val defaultLists = listOf(
        FilterListMeta(
            id = "easylist",
            name = "EasyList",
            url = "https://easylist.to/easylist/easylist.txt",
            enabled = true,
            lastUpdated = 0L,
            ruleCount = 0,
            status = "Not downloaded yet"
        ),
        FilterListMeta(
            id = "easyprivacy",
            name = "EasyPrivacy",
            url = "https://easylist.to/easylist/easyprivacy.txt",
            enabled = true,
            lastUpdated = 0L,
            ruleCount = 0,
            status = "Not downloaded yet"
        ),
        FilterListMeta(
            id = "ublock_filters",
            name = "uBlock Origin Filters",
            url = "https://ublockorigin.github.io/uAssets/filters/filters.txt",
            enabled = true,
            lastUpdated = 0L,
            ruleCount = 0,
            status = "Not downloaded yet"
        ),
        FilterListMeta(
            id = "peter_lowe",
            name = "Peter Lowe's Ad & Tracking List",
            url = "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=adblockplus&showintro=0&mimetype=plaintext",
            enabled = true,
            lastUpdated = 0L,
            ruleCount = 0,
            status = "Not downloaded yet"
        )
    )

    private val lists: MutableList<FilterListMeta> = loadMeta()

    @Volatile
    private var isUpdating = false

    private fun loadMeta(): MutableList<FilterListMeta> {
        val map = defaultLists.associateBy { it.id }.toMutableMap()
        try {
            if (metaFile.exists()) {
                val arr = JSONArray(metaFile.readText(Charsets.UTF_8))
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    val base = map[id] ?: continue
                    map[id] = base.copy(
                        enabled = o.optBoolean("enabled", base.enabled),
                        lastUpdated = o.optLong("lastUpdated", 0L),
                        ruleCount = o.optInt("ruleCount", 0),
                        status = o.optString("status", base.status)
                    )
                }
            }
        } catch (_: Exception) {
        }
        return defaultLists.map { map[it.id]!! }.toMutableList()
    }

    private fun saveMeta() {
        try {
            val arr = JSONArray()
            synchronized(lists) {
                lists.forEach { arr.put(it.toJson()) }
            }
            metaFile.writeText(arr.toString(), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    fun initializeAsync(autoUpdate: Boolean, onReady: (() -> Unit)? = null) {
        executor.execute {
            reloadEngineLocked()
            onReady?.invoke()
            if (autoUpdate) {
                val now = System.currentTimeMillis()
                val stale = synchronized(lists) {
                    lists.any { it.enabled && (now - it.lastUpdated > 24L * 60L * 60L * 1000L) }
                }
                if (stale) {
                    updateAllListsSync()
                    onReady?.invoke()
                }
            }
        }
    }

    fun setListEnabled(id: String, enabled: Boolean, onDone: () -> Unit) {
        executor.execute {
            synchronized(lists) {
                lists.firstOrNull { it.id == id }?.enabled = enabled
            }
            saveMeta()
            reloadEngineLocked()
            onDone()
        }
    }

    fun updateAllListsAsync(onDone: (Boolean) -> Unit) {
        if (isUpdating) {
            onDone(false)
            return
        }
        executor.execute {
            val ok = updateAllListsSync()
            onDone(ok)
        }
    }

    private fun updateAllListsSync(): Boolean {
        isUpdating = true
        var anySuccess = false
        try {
            val snapshot = synchronized(lists) { lists.map { it.copy() } }
            for (item in snapshot) {
                if (!item.enabled) continue
                try {
                    val conn = (URL(item.url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 12000
                        readTimeout = 20000
                        requestMethod = "GET"
                        setRequestProperty("User-Agent", "OpenReel/1.2.0 (Android)")
                    }
                    val code = conn.responseCode
                    if (code in 200..299) {
                        val dest = File(listsDir, "${item.id}.txt")
                        val tmp = File(listsDir, "${item.id}.txt.tmp")
                        var count = 0
                        BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                            tmp.bufferedWriter(Charsets.UTF_8).use { writer ->
                                var line = reader.readLine()
                                while (line != null) {
                                    writer.write(line)
                                    writer.newLine()
                                    val t = line.trim()
                                    if (t.isNotEmpty() && !t.startsWith("!") && !t.startsWith("[")) {
                                        count++
                                    }
                                    line = reader.readLine()
                                }
                            }
                        }
                        if (dest.exists()) dest.delete()
                        tmp.renameTo(dest)
                        synchronized(lists) {
                            lists.firstOrNull { it.id == item.id }?.apply {
                                lastUpdated = System.currentTimeMillis()
                                ruleCount = count
                                status = "Up to date"
                            }
                        }
                        anySuccess = true
                    } else {
                        synchronized(lists) {
                            lists.firstOrNull { it.id == item.id }?.status = "HTTP $code"
                        }
                    }
                    conn.disconnect()
                } catch (_: Exception) {
                    synchronized(lists) {
                        lists.firstOrNull { it.id == item.id }?.status = "Update failed"
                    }
                }
            }
            saveMeta()
            reloadEngineLocked()
        } finally {
            isUpdating = false
        }
        return anySuccess
    }

    private fun reloadEngineLocked() {
        val sources = mutableListOf<Sequence<String>>()

        val assetFiles = listOf(
            "adblock/builtin_domains.txt",
            "adblock/builtin_rules.txt",
            "adblock/builtin_cosmetic.txt"
        )
        for (asset in assetFiles) {
            try {
                val lines = context.assets.open(asset).bufferedReader(Charsets.UTF_8).use { it.readLines() }
                sources.add(lines.asSequence())
            } catch (_: Exception) {
            }
        }

        val enabledIds = synchronized(lists) { lists.filter { it.enabled }.map { it.id } }
        for (id in enabledIds) {
            val file = File(listsDir, "$id.txt")
            if (file.exists() && file.length() > 0L) {
                try {
                    val lines = file.readLines(Charsets.UTF_8)
                    sources.add(lines.asSequence())
                } catch (_: Exception) {
                }
            }
        }

        engine.rebuildFromSources(sources)
    }

    fun getStatusJson(): JSONObject {
        val stats = engine.getStats()
        val arr = JSONArray()
        synchronized(lists) {
            lists.forEach { arr.put(it.toJson()) }
        }
        return JSONObject().apply {
            put("isUpdating", isUpdating)
            put("totalRules", stats.totalRules)
            put("domainRules", stats.domainRuleCount)
            put("urlRules", stats.urlRuleCount)
            put("cosmeticRules", stats.cosmeticRuleCount)
            put("exceptionRules", stats.exceptionRuleCount)
            put("lists", arr)
        }
    }
}

