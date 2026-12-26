package com.mahanoriginal.openreel.tracker

import android.net.Uri
import com.mahanoriginal.openreel.adblock.DomainUtils
import com.mahanoriginal.openreel.data.LearnedRuleItem
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.pow

object RuleEngine {

    private val ALLOWED_TYPES = setOf("selector", "meta", "jsonld", "regex_url", "regex_title")
    private val ALLOWED_ATTRS = setOf("textContent", "content", "src", "data-src", "href", "title", "alt")
    private val ALLOWED_TRANSFORMS = setOf(
        "trim", "collapseWhitespace", "stripEpisodeSuffix", "toAbsoluteUrl", "firstSrcsetUrl"
    )

    // Catastrophic backtracking guard: nested quantifiers like (.+)+, (a*)*, (\w+)+, or backreferences \1..\9
    private val REDOS_NESTED_QUANT_RE = Regex("""\([^)]*[+*][^)]*\)[+*{]""")
    private val BACKREF_RE = Regex("""\\[1-9]""")

    fun buildRuleKey(url: String): String {
        val host = DomainUtils.extractHost(url)
        val domain = DomainUtils.getRegistrableDomain(host)
        if (domain.isEmpty()) return ""
        val pathPattern = buildPathPattern(url)
        return "$domain|$pathPattern"
    }

    private val SECTION_WORDS = setOf(
        "watch","series","movie","movies","anime","tv","show","shows","video","videos",
        "play","stream","detail","details","episode","episodes","season","title","view"
    )

    fun buildPathPattern(url: String): String {
        return try {
            val uri = Uri.parse(url)
            var path = uri.path.orEmpty()
            val frag = uri.fragment.orEmpty()
            if (frag.startsWith("/")) path += "#" + frag.substringBefore('?')
            val segs = path.split('/').filter { it.isNotEmpty() }
            if (segs.isEmpty()) return "/"
            val out = ArrayList<String>(segs.size)
            for (i in segs.indices) {
                val s = segs[i].removePrefix("#")
                val low = s.lowercase()
                val isDynamic = s.any { it.isDigit() } || s.length >= 25 || s.contains('-') || s.contains('_')
                out.add(
                    when {
                        i == 0 && SECTION_WORDS.contains(low) -> low
                        isDynamic -> "*"
                        else -> low
                    }
                )
            }
            var pattern = "/" + out.joinToString("/")
            // Separate query-episode pages from list pages
            val qNames = uri.queryParameterNames
                ?.map { it.lowercase() }
                ?.filter { it in setOf("ep","episode","season","id","v","part","chapter") }
                ?.sorted()
            if (!qNames.isNullOrEmpty()) pattern += "?" + qNames.joinToString(",")
            pattern.take(200)
        } catch (_: Exception) {
            "/"
        }
    }

    fun effectiveConfidence(rule: LearnedRuleItem, nowMs: Long = System.currentTimeMillis()): Double {
        val base = (rule.successes + 1.0) / (rule.successes + rule.failures + 2.0)
        val refTime = if (rule.lastSuccessAt > 0L) rule.lastSuccessAt else rule.createdAt
        val days = ((nowMs - refTime).coerceAtLeast(0L)).toDouble() / (24.0 * 60.0 * 60.0 * 1000.0)
        val decay = 0.5.pow(days / 180.0)
        return base * decay
    }

    fun isTrusted(rule: LearnedRuleItem, nowMs: Long = System.currentTimeMillis()): Boolean {
        return rule.successes >= 3 && effectiveConfidence(rule, nowMs) >= 0.75
    }

    fun isSafeRegex(pattern: String): Boolean {
        if (pattern.length > PerfBudget.MAX_RULE_REGEX_CHARS) return false
        if (REDOS_NESTED_QUANT_RE.containsMatchIn(pattern)) return false
        if (BACKREF_RE.containsMatchIn(pattern)) return false
        // JS-invalid / dangerous constructs
        if (pattern.contains("(?") || pattern.contains(".*.*") || pattern.contains(".+.+") ||
            pattern.contains(".*.+") || pattern.contains(".+.*")) return false
        // Quantified group containing alternation: (a|aa)+
        if (Regex("\\([^)]*\\|[^)]*\\)[+*{]").containsMatchIn(pattern)) return false
        return try {
            Regex(pattern)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun captureGroupCount(pattern: String): Int {
        var count = 0; var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            if (c == '\\') { i += 2; continue }
            if (c == '[') { while (i < pattern.length && pattern[i] != ']') i++ }
            else if (c == '(') count++
            i++
        }
        return count
    }

    fun isSafeSelector(selector: String): Boolean {
        val s = selector.trim()
        if (s.isEmpty() || s.length > PerfBudget.MAX_RULE_SELECTOR_CHARS) return false
        val low = s.lowercase()
        if (low.contains(":contains") || low.contains("javascript:") || low.contains("{") || low.contains("}")) {
            return false
        }
        if (Regex("(?i)(^|[\\s>+~])(input|form|textarea|select)([\\s.#:\\[>+~]|$)").containsMatchIn(s)) return false
        if (low.contains("password")) return false
        // Balanced brackets/quotes/parens
        var depth = 0; var quote: Char? = null
        for (c in s) {
            if (quote != null) { if (c == quote) quote = null; continue }
            when (c) {
                '"', '\'' -> quote = c
                '[', '(' -> depth++
                ']', ')' -> { depth--; if (depth < 0) return false }
            }
        }
        return depth == 0 && quote == null
    }

    /**
     * Validates and normalizes an untrusted AI-generated rule JSON string.
     * Returns null if any candidate violates security/format constraints.
     */
    fun parseAndSanitizeRule(rawRuleJson: String, url: String): LearnedRuleItem? {
        if (rawRuleJson.isBlank() || rawRuleJson.length > PerfBudget.MAX_RULE_BYTES * 2) return null
        val key = buildRuleKey(url)
        if (key.isEmpty()) return null
        val domain = key.substringBefore('|')
        val pathPattern = key.substringAfter('|')

        return try {
            val root = JSONObject(rawRuleJson)
            val fieldsObj = root.optJSONObject("fields") ?: root
            val cleanFields = JSONObject()
            val fingerprintParts = ArrayList<String>()

            for (fieldName in listOf("title", "season", "episode", "cover")) {
                val arr = fieldsObj.optJSONArray(fieldName) ?: continue
                val cleanArr = JSONArray()
                val limit = minOf(arr.length(), PerfBudget.MAX_RULE_CANDIDATES_PER_FIELD)
                for (i in 0 until limit) {
                    val c = arr.optJSONObject(i) ?: return null
                    val type = c.optString("type", "").trim()
                    if (!ALLOWED_TYPES.contains(type)) return null

                    val cleanCand = JSONObject().put("type", type)
                    when (type) {
                        "selector" -> {
                            val sel = c.optString("selector", "").trim()
                            if (!isSafeSelector(sel)) return null
                            val attr = c.optString("attr", "textContent").trim()
                            if (!ALLOWED_ATTRS.contains(attr)) return null
                            cleanCand.put("selector", sel)
                            cleanCand.put("attr", attr)
                            if (i == 0) fingerprintParts.add(sel)
                        }
                        "meta" -> {
                            val name = c.optString("name", "").trim()
                            if (name.isEmpty() || name.length > 80 ||
                                !Regex("^[A-Za-z0-9:._-]+$").matches(name)) return null
                            cleanCand.put("name", name)
                            if (i == 0) fingerprintParts.add("meta:$name")
                        }
                        "jsonld" -> {
                            val path = c.optString("path", "").trim()
                            if (path.isEmpty() || path.length > 100) return null
                            cleanCand.put("path", path)
                            if (i == 0) fingerprintParts.add("jsonld:$path")
                        }
                        "regex_url", "regex_title" -> {
                            val rx = c.optString("regex", "")
                            if (rx.isEmpty() || !isSafeRegex(rx)) return null
                            cleanCand.put("regex", rx)
                            val g = c.optInt("group", 1)
                            if (g < 1 || g > captureGroupCount(rx)) return null
                            cleanCand.put("group", g)
                        }
                    }

                    if (type != "regex_url" && type != "regex_title") {
                        val rx = c.optString("regex", "")
                        if (rx.isNotEmpty()) {
                            if (!isSafeRegex(rx)) return null
                            cleanCand.put("regex", rx)
                            val g = c.optInt("group", 1)
                            if (g < 1 || g > captureGroupCount(rx)) return null
                            cleanCand.put("group", g)
                        }
                    }

                    val trArr = c.optJSONArray("transforms")
                    if (trArr != null) {
                        val cleanTr = JSONArray()
                        for (t in 0 until minOf(trArr.length(), 5)) {
                            val tr = trArr.optString(t, "").trim()
                            if (ALLOWED_TRANSFORMS.contains(tr)) cleanTr.put(tr)
                        }
                        if (cleanTr.length() > 0) cleanCand.put("transforms", cleanTr)
                    }
                    cleanArr.put(cleanCand)
                }
                if (cleanArr.length() > 0) {
                    cleanFields.put(fieldName, cleanArr)
                }
            }

            if (!cleanFields.has("title")) return null

            val fieldsJsonStr = cleanFields.toString()
            if (fieldsJsonStr.toByteArray(Charsets.UTF_8).size > PerfBudget.MAX_RULE_BYTES) return null

            val now = System.currentTimeMillis()
            LearnedRuleItem(
                schemaVersion = 1,
                key = key,
                domain = domain,
                pathPattern = pathPattern,
                createdAt = now,
                source = "ai",
                fieldsJson = fieldsJsonStr,
                successes = 1,
                failures = 0,
                consecutiveFailures = 0,
                lastSuccessAt = now,
                lastFailureAt = 0L,
                lastTitle = "",
                lastEpisode = 0.0,
                lastUrlKey = "",
                suspiciousRepeats = 0,
                fingerprint = fingerprintParts.joinToString("|").take(240)
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Validates that executing a proposed rule on the current page reproduces the AI result.
     * Returns the rule (possibly with cover candidates stripped for partial pass) or null on failure.
     */
    fun validateRuleAgainstAi(
        proposed: LearnedRuleItem,
        ruleExecResult: JSONObject,
        aiTitle: String,
        aiShow: String,
        aiEpisode: Double,
        aiIsEpisode: Boolean,
        aiCoverUrl: String,
        host: String
    ): LearnedRuleItem? {
        val rawTitle = ruleExecResult.optString("title", "").trim()
        val cleanedRuleTitle = HeuristicExtractor.cleanTitle(rawTitle, "", host)
        if (!HeuristicExtractor.isSaneTitle(cleanedRuleTitle, "", host)) return null

        val targetTitle = aiShow.ifBlank { aiTitle }
        val overlap = HeuristicExtractor.tokenOverlap(cleanedRuleTitle, targetTitle)
        val normRule = cleanedRuleTitle.lowercase()
        val normTarget = targetTitle.lowercase()
        val lenRatio = if (maxOf(normRule.length, normTarget.length) == 0) 0.0
            else minOf(normRule.length, normTarget.length).toDouble() / maxOf(normRule.length, normTarget.length)
        val titleMatches = normRule == normTarget || (overlap >= 0.7 && lenRatio >= 0.6)
        if (!titleMatches) return null
        // Season, when rule returns one, must be sane
        val rawSeason = HeuristicExtractor.normalizeDigits(ruleExecResult.optString("season", "")).trim()
        if (rawSeason.isNotBlank()) {
            val ruleSeason = rawSeason.filter { it.isDigit() }.toIntOrNull() ?: -1
            if (ruleSeason !in 0..50) return null
        }

        if (aiIsEpisode && HeuristicExtractor.isSaneEpisode(aiEpisode)) {
            val rawEp = HeuristicExtractor.normalizeDigits(ruleExecResult.optString("episode", "")).trim()
            val ruleEp = rawEp.toDoubleOrNull()
                ?: HeuristicExtractor.parseEpisodeFromText(rawEp)?.second ?: 0.0
            if (!HeuristicExtractor.isSaneEpisode(ruleEp) || abs(ruleEp - aiEpisode) > 0.001) {
                return null
            }
        }

        // Cover check: if mismatch, drop cover candidates (partial pass saves without cover)
        val ruleCover = ruleExecResult.optString("cover", "").trim()
        var finalFieldsJson = proposed.fieldsJson
        if (aiCoverUrl.isBlank() && ruleCover.isNotBlank()) {
            // AI found no cover: unvalidated rule cover is stripped
            try {
                val obj = JSONObject(finalFieldsJson)
                if (obj.has("cover")) { obj.remove("cover"); finalFieldsJson = obj.toString() }
            } catch (_: Exception) {}
        } else if (aiCoverUrl.isNotBlank() && ruleCover.isNotBlank()) {
            val aiReg = DomainUtils.getRegistrableDomain(DomainUtils.extractHost(aiCoverUrl))
            val ruleReg = DomainUtils.getRegistrableDomain(DomainUtils.extractHost(ruleCover))
            val samePath = try {
                Uri.parse(aiCoverUrl).path == Uri.parse(ruleCover).path
            } catch (_: Exception) { false }
            if (aiReg != ruleReg || !samePath) {
                try {
                    val obj = JSONObject(finalFieldsJson)
                    obj.remove("cover")
                    finalFieldsJson = obj.toString()
                } catch (_: Exception) {
                }
            }
        } else if (ruleCover.isBlank()) {
            try {
                val obj = JSONObject(finalFieldsJson)
                if (obj.has("cover")) {
                    obj.remove("cover")
                    finalFieldsJson = obj.toString()
                }
            } catch (_: Exception) {
            }
        }

        return proposed.copy(
            fieldsJson = finalFieldsJson,
            lastTitle = cleanedRuleTitle,
            lastEpisode = aiEpisode
        )
    }

    fun summarizeFields(fieldsJson: String): String {
        return try {
            val o = JSONObject(fieldsJson)
            val parts = ArrayList<String>(3)
            if (o.has("title")) parts.add("Title")
            if (o.has("cover")) parts.add("cover")
            if (o.has("episode")) parts.add("episode")
            if (parts.isEmpty()) "Metadata" else parts.joinToString(" + ")
        } catch (_: Exception) {
            "Metadata"
        }
    }
}
