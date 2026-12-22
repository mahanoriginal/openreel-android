package com.mahanoriginal.openreel.adblock

import java.util.concurrent.atomic.AtomicReference

class FilterEngine {

    data class UrlRule(
        val pattern: String,
        val anchoredDomain: String?,
        val thirdPartyOnly: Boolean,
        val isException: Boolean,
        val domains: Set<String>?,
        val excludedDomains: Set<String>?
    ) {
        fun matches(urlLower: String, reqHost: String, pageReg: String, isThirdParty: Boolean): Boolean {
            if (thirdPartyOnly && !isThirdParty) return false
            if (domains != null && pageReg.isNotEmpty() && !domains.contains(pageReg)) return false
            if (excludedDomains != null && pageReg.isNotEmpty() && excludedDomains.contains(pageReg)) return false
            if (anchoredDomain != null) {
                if (reqHost != anchoredDomain && !reqHost.endsWith(".$anchoredDomain")) return false
            }
            return wildcardMatch(urlLower, pattern)
        }
    }

    data class FilterStats(
        val domainRuleCount: Int = 0,
        val urlRuleCount: Int = 0,
        val cosmeticRuleCount: Int = 0,
        val exceptionRuleCount: Int = 0,
        val scriptletRuleCount: Int = 0
    ) {
        val totalRules: Int
            get() = domainRuleCount + urlRuleCount + cosmeticRuleCount + exceptionRuleCount + scriptletRuleCount
    }

    class FilterSnapshot(
        val blockedDomains: HashSet<String>,
        val thirdPartyBlockedDomains: HashSet<String>,
        val allowedDomains: HashSet<String>,
        val urlTokenIndex: HashMap<String, MutableList<UrlRule>>,
        val fallbackUrlRules: ArrayList<UrlRule>,
        val exceptionUrlRules: ArrayList<UrlRule>,
        val globalCosmeticSelectors: List<String>,
        val domainCosmeticSelectors: HashMap<String, MutableList<String>>,
        val domainCosmeticExceptions: HashMap<String, HashSet<String>>,
        val domainScriptlets: HashMap<String, MutableList<String>>,
        val stats: FilterStats
    )

    private val snapshotRef = AtomicReference(emptySnapshot())

    fun getStats(): FilterStats = snapshotRef.get().stats

    fun shouldBlockRequest(
        url: String,
        pageUrl: String,
        isMainFrame: Boolean,
        isUserAddedSite: Boolean
    ): Boolean {
        if (url.isEmpty() || !url.startsWith("http", ignoreCase = true)) return false

        // Never block actual video streams
        if (DomainUtils.isVideoStreamUrl(url)) return false

        val reqHost = DomainUtils.extractHost(url)
        if (reqHost.isEmpty()) return false

        val pageHost = DomainUtils.extractHost(pageUrl)
        val pageReg = DomainUtils.getRegistrableDomain(pageHost)
        val reqReg = DomainUtils.getRegistrableDomain(reqHost)
        val isThirdParty = pageReg.isNotEmpty() && reqReg.isNotEmpty() && reqReg != pageReg

        // Never block main document of a user-added site or non-ad first-party navigation
        if (isMainFrame && (isUserAddedSite || (!isThirdParty && !DomainUtils.isAdSubdomain(reqHost, reqReg)))) {
            return false
        }

        val snap = snapshotRef.get()

        // 1. Check domain exceptions first
        if (matchesDomainSet(reqHost, snap.allowedDomains)) return false

        // 2. Narrow first-party policy: ad subdomains on the site's own registrable domain ARE blocked
        if (!isMainFrame && DomainUtils.isAdSubdomain(reqHost, reqReg)) {
            if (!matchesExceptionUrlRules(url.lowercase(), reqHost, pageReg, isThirdParty, snap)) {
                return true
            }
        }

        // 3. Fast O(1) domain lookup
        val domainBlocked = matchesDomainSet(reqHost, snap.blockedDomains) ||
            (isThirdParty && matchesDomainSet(reqHost, snap.thirdPartyBlockedDomains))

        if (domainBlocked) {
            if (!matchesExceptionUrlRules(url.lowercase(), reqHost, pageReg, isThirdParty, snap)) {
                return true
            }
            return false
        }

        // 4. Token-indexed URL pattern rules
        val urlLower = url.lowercase()
        val tokens = extractTokens(urlLower)
        val checked = HashSet<UrlRule>(8)
        for (tok in tokens) {
            val bucket = snap.urlTokenIndex[tok] ?: continue
            for (rule in bucket) {
                if (checked.add(rule) && rule.matches(urlLower, reqHost, pageReg, isThirdParty)) {
                    if (!matchesExceptionUrlRules(urlLower, reqHost, pageReg, isThirdParty, snap)) {
                        return true
                    }
                    return false
                }
            }
        }

        for (rule in snap.fallbackUrlRules) {
            if (rule.matches(urlLower, reqHost, pageReg, isThirdParty)) {
                if (!matchesExceptionUrlRules(urlLower, reqHost, pageReg, isThirdParty, snap)) {
                    return true
                }
                return false
            }
        }

        return false
    }

    fun isHostBlocked(host: String): Boolean {
        if (host.isEmpty()) return false
        val snap = snapshotRef.get()
        if (matchesDomainSet(host, snap.allowedDomains)) return false
        return matchesDomainSet(host, snap.blockedDomains) ||
            matchesDomainSet(host, snap.thirdPartyBlockedDomains)
    }

    fun getCosmeticSelectorsForHost(host: String): List<String> {
        val snap = snapshotRef.get()
        val reg = DomainUtils.getRegistrableDomain(host)
        val excluded = HashSet<String>()
        snap.domainCosmeticExceptions[host]?.let { excluded.addAll(it) }
        if (reg.isNotEmpty()) snap.domainCosmeticExceptions[reg]?.let { excluded.addAll(it) }

        val result = ArrayList<String>(snap.globalCosmeticSelectors.size + 32)
        for (sel in snap.globalCosmeticSelectors) {
            if (!excluded.contains(sel)) result.add(sel)
        }
        snap.domainCosmeticSelectors[host]?.forEach { sel ->
            if (!excluded.contains(sel)) result.add(sel)
        }
        if (reg.isNotEmpty() && reg != host) {
            snap.domainCosmeticSelectors[reg]?.forEach { sel ->
                if (!excluded.contains(sel)) result.add(sel)
            }
        }
        return result
    }

    fun getScriptletsForHost(host: String): List<String> {
        val snap = snapshotRef.get()
        val reg = DomainUtils.getRegistrableDomain(host)
        val out = ArrayList<String>()
        snap.domainScriptlets[host]?.let { out.addAll(it) }
        if (reg.isNotEmpty() && reg != host) {
            snap.domainScriptlets[reg]?.let { out.addAll(it) }
        }
        return out
    }

    fun rebuildFromSources(sources: List<Sequence<String>>): FilterStats {
        val blockedDomains = HashSet<String>(16384)
        val thirdPartyBlockedDomains = HashSet<String>(4096)
        val allowedDomains = HashSet<String>(1024)
        val urlTokenIndex = HashMap<String, MutableList<UrlRule>>(4096)
        val fallbackUrlRules = ArrayList<UrlRule>(256)
        val exceptionUrlRules = ArrayList<UrlRule>(512)
        val globalCosmeticSet = LinkedHashSet<String>(512)
        val domainCosmeticSelectors = HashMap<String, MutableList<String>>(2048)
        val domainCosmeticExceptions = HashMap<String, HashSet<String>>(256)
        val domainScriptlets = HashMap<String, MutableList<String>>(256)

        var urlRuleCount = 0
        var exceptionCount = 0
        var cosmeticCount = 0
        var scriptletCount = 0

        for (seq in sources) {
            for (rawLine in seq) {
                val line = rawLine.trim()
                if (line.isEmpty() || line[0] == '!' || line[0] == '[' || line[0] == '#') {
                    if (line.startsWith("##")) {
                        val sel = line.substring(2).trim()
                        if (sel.isNotEmpty() && !sel.startsWith("+js(") && !sel.contains(":has(") &&
                            globalCosmeticSet.size < 450 && isSafeCssSelector(sel)
                        ) {
                            if (globalCosmeticSet.add(sel)) cosmeticCount++
                        }
                    }
                    continue
                }

                val cosmeticExcIdx = line.indexOf("#@#")
                if (cosmeticExcIdx > 0) {
                    val domPart = line.substring(0, cosmeticExcIdx)
                    val sel = line.substring(cosmeticExcIdx + 3).trim()
                    if (sel.isNotEmpty()) {
                        for (d in domPart.split(',')) {
                            val clean = d.trim().lowercase()
                            if (clean.isNotEmpty() && !clean.startsWith("~")) {
                                domainCosmeticExceptions.getOrPut(clean) { HashSet() }.add(sel)
                            }
                        }
                    }
                    continue
                }

                val cosmeticIdx = line.indexOf("##")
                if (cosmeticIdx > 0) {
                    val domPart = line.substring(0, cosmeticIdx)
                    val body = line.substring(cosmeticIdx + 2).trim()
                    if (body.startsWith("+js(") && body.endsWith(")")) {
                        val scriptlet = body.substring(4, body.length - 1).trim()
                        if (scriptlet.isNotEmpty()) {
                            for (d in domPart.split(',')) {
                                val clean = d.trim().lowercase()
                                if (clean.isNotEmpty() && !clean.startsWith("~")) {
                                    domainScriptlets.getOrPut(clean) { ArrayList(2) }.add(scriptlet)
                                    scriptletCount++
                                }
                            }
                        }
                    } else if (body.isNotEmpty() && !body.contains(":has(") && isSafeCssSelector(body)) {
                        for (d in domPart.split(',')) {
                            val clean = d.trim().lowercase()
                            if (clean.isNotEmpty() && !clean.startsWith("~")) {
                                val list = domainCosmeticSelectors.getOrPut(clean) { ArrayList(4) }
                                if (list.size < 40) {
                                    list.add(body)
                                    cosmeticCount++
                                }
                            }
                        }
                    }
                    continue
                }

                if (!line.contains('/') && !line.contains('*') && !line.contains('$') &&
                    !line.contains('|') && !line.contains('^') && line.contains('.')
                ) {
                    val host = line.substringAfterLast(' ').trim().lowercase()
                    if (isValidDomain(host)) {
                        blockedDomains.add(host)
                    }
                    continue
                }

                val isException = line.startsWith("@@")
                val ruleBody = if (isException) line.substring(2) else line
                if (ruleBody.isEmpty()) continue

                val dollarIdx = ruleBody.lastIndexOf('$')
                val patternPart: String
                val optionsPart: String
                if (dollarIdx > 0) {
                    patternPart = ruleBody.substring(0, dollarIdx)
                    optionsPart = ruleBody.substring(dollarIdx + 1).lowercase()
                } else {
                    patternPart = ruleBody
                    optionsPart = ""
                }

                if (patternPart.startsWith("/") && patternPart.endsWith("/") && patternPart.length > 2) continue
                if (optionsPart.contains("elemhide") || optionsPart.contains("generichide") ||
                    optionsPart.contains("csp=") || optionsPart.contains("redirect=")
                ) continue

                var thirdPartyOnly = false
                var includedDomains: MutableSet<String>? = null
                var excludedDomains: MutableSet<String>? = null
                var skipRule = false

                if (optionsPart.isNotEmpty()) {
                    for (opt in optionsPart.split(',')) {
                        when {
                            opt == "third-party" || opt == "3p" -> thirdPartyOnly = true
                            opt.startsWith("domain=") -> {
                                val doms = opt.substring(7).split('|')
                                for (dm in doms) {
                                    if (dm.startsWith("~")) {
                                        if (excludedDomains == null) excludedDomains = HashSet()
                                        excludedDomains.add(dm.substring(1))
                                    } else if (dm.isNotEmpty()) {
                                        if (includedDomains == null) includedDomains = HashSet()
                                        includedDomains.add(dm)
                                    }
                                }
                            }
                            opt == "badfilter" -> skipRule = true
                        }
                    }
                }
                if (skipRule) continue

                if (patternPart.startsWith("||") && includedDomains == null && excludedDomains == null) {
                    val inner = patternPart.substring(2)
                    val trimmedDomain = inner.removeSuffix("^").lowercase()
                    if (isValidDomain(trimmedDomain)) {
                        if (isException) {
                            allowedDomains.add(trimmedDomain)
                            exceptionCount++
                        } else if (thirdPartyOnly) {
                            thirdPartyBlockedDomains.add(trimmedDomain)
                        } else {
                            blockedDomains.add(trimmedDomain)
                        }
                        continue
                    }
                }

                var anchoredDomain: String? = null
                var cleanPattern = patternPart.lowercase()
                if (cleanPattern.startsWith("||")) {
                    cleanPattern = cleanPattern.substring(2)
                    val sepIdx = cleanPattern.indexOfAny(charArrayOf('/', '^', '*'))
                    if (sepIdx > 0) {
                        val maybeDom = cleanPattern.substring(0, sepIdx)
                        if (isValidDomain(maybeDom)) {
                            anchoredDomain = maybeDom
                        }
                    }
                }
                cleanPattern = cleanPattern.trimStart('|').trimEnd('|')
                if (cleanPattern.length < 4) continue

                val urlRule = UrlRule(
                    pattern = cleanPattern,
                    anchoredDomain = anchoredDomain,
                    thirdPartyOnly = thirdPartyOnly,
                    isException = isException,
                    domains = includedDomains,
                    excludedDomains = excludedDomains
                )

                if (isException) {
                    if (exceptionUrlRules.size < 2000) {
                        exceptionUrlRules.add(urlRule)
                        exceptionCount++
                    }
                } else {
                    if (urlRuleCount < 12000) {
                        val token = pickBestToken(cleanPattern)
                        if (token != null) {
                            urlTokenIndex.getOrPut(token) { ArrayList(4) }.add(urlRule)
                        } else if (fallbackUrlRules.size < 300) {
                            fallbackUrlRules.add(urlRule)
                        }
                        urlRuleCount++
                    }
                }
            }
        }

        val stats = FilterStats(
            domainRuleCount = blockedDomains.size + thirdPartyBlockedDomains.size,
            urlRuleCount = urlRuleCount,
            cosmeticRuleCount = cosmeticCount,
            exceptionRuleCount = exceptionCount,
            scriptletRuleCount = scriptletCount
        )

        snapshotRef.set(
            FilterSnapshot(
                blockedDomains = blockedDomains,
                thirdPartyBlockedDomains = thirdPartyBlockedDomains,
                allowedDomains = allowedDomains,
                urlTokenIndex = urlTokenIndex,
                fallbackUrlRules = fallbackUrlRules,
                exceptionUrlRules = exceptionUrlRules,
                globalCosmeticSelectors = globalCosmeticSet.toList(),
                domainCosmeticSelectors = domainCosmeticSelectors,
                domainCosmeticExceptions = domainCosmeticExceptions,
                domainScriptlets = domainScriptlets,
                stats = stats
            )
        )
        return stats
    }

    private fun matchesExceptionUrlRules(
        urlLower: String,
        reqHost: String,
        pageReg: String,
        isThirdParty: Boolean,
        snap: FilterSnapshot
    ): Boolean {
        for (rule in snap.exceptionUrlRules) {
            if (rule.matches(urlLower, reqHost, pageReg, isThirdParty)) return true
        }
        return false
    }

    companion object {
        private fun emptySnapshot(): FilterSnapshot = FilterSnapshot(
            blockedDomains = HashSet(),
            thirdPartyBlockedDomains = HashSet(),
            allowedDomains = HashSet(),
            urlTokenIndex = HashMap(),
            fallbackUrlRules = ArrayList(),
            exceptionUrlRules = ArrayList(),
            globalCosmeticSelectors = emptyList(),
            domainCosmeticSelectors = HashMap(),
            domainCosmeticExceptions = HashMap(),
            domainScriptlets = HashMap(),
            stats = FilterStats()
        )

        private fun matchesDomainSet(host: String, set: HashSet<String>): Boolean {
            if (set.isEmpty()) return false
            var current = host
            while (true) {
                if (set.contains(current)) return true
                val dot = current.indexOf('.')
                if (dot < 0 || dot >= current.length - 1) return false
                current = current.substring(dot + 1)
            }
        }

        private fun isValidDomain(s: String): Boolean {
            if (s.length < 4 || s.length > 253 || !s.contains('.')) return false
            if (s[0] == '.' || s[s.length - 1] == '.') return false
            for (c in s) {
                if (!(c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '.')) return false
            }
            return true
        }

        private fun isSafeCssSelector(sel: String): Boolean {
            if (sel.length > 180) return false
            if (sel.contains('{') || sel.contains('}') || sel.contains(';')) return false
            return true
        }

        private fun pickBestToken(pattern: String): String? {
            var best: String? = null
            var start = -1
            for (i in 0..pattern.length) {
                val c = if (i < pattern.length) pattern[i] else '*'
                val isWord = (c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_')
                if (isWord) {
                    if (start < 0) start = i
                } else if (start >= 0) {
                    val len = i - start
                    if (len >= 4) {
                        val tok = pattern.substring(start, start + 4)
                        if (tok != "http" && tok != "www." && tok != "html") {
                            if (best == null || len > 5) {
                                best = tok
                                if (len >= 6) return best
                            }
                        }
                    }
                    start = -1
                }
            }
            return best
        }

        private fun extractTokens(urlLower: String): List<String> {
            val tokens = ArrayList<String>(12)
            var start = -1
            for (i in 0..urlLower.length) {
                val c = if (i < urlLower.length) urlLower[i] else '/'
                val isWord = (c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_')
                if (isWord) {
                    if (start < 0) start = i
                } else if (start >= 0) {
                    if (i - start >= 4) {
                        tokens.add(urlLower.substring(start, start + 4))
                    }
                    start = -1
                }
            }
            return tokens
        }

        fun wildcardMatch(text: String, pattern: String): Boolean {
            if (!pattern.contains('*') && !pattern.contains('^')) {
                return text.contains(pattern)
            }
            val segments = pattern.split('*').filter { it.isNotEmpty() }
            if (segments.isEmpty()) return true
            var pos = 0
            for (seg in segments) {
                val idx = indexOfWithCaret(text, seg, pos)
                if (idx < 0) return false
                pos = idx + seg.length
            }
            return true
        }

        private fun indexOfWithCaret(text: String, seg: String, fromIndex: Int): Int {
            if (!seg.contains('^')) return text.indexOf(seg, fromIndex)
            val maxStart = text.length - seg.length
            if (maxStart < fromIndex) {
                if (seg.endsWith("^") && text.length == fromIndex + seg.length - 1) {
                    return if (matchesAtWithCaret(text, seg, fromIndex)) fromIndex else -1
                }
                return -1
            }
            val limit = if (seg.endsWith("^")) text.length - seg.length + 1 else maxStart
            for (i in fromIndex..limit) {
                if (matchesAtWithCaret(text, seg, i)) return i
            }
            return -1
        }

        private fun matchesAtWithCaret(text: String, seg: String, offset: Int): Boolean {
            for (j in seg.indices) {
                val p = seg[j]
                val tIdx = offset + j
                if (p == '^') {
                    if (tIdx >= text.length) continue
                    val tc = text[tIdx]
                    val isWord = (tc in 'a'..'z' || tc in '0'..'9' || tc == '_' || tc == '-' || tc == '.' || tc == '%')
                    if (isWord) return false
                } else {
                    if (tIdx >= text.length || text[tIdx] != p) return false
                }
            }
            return true
        }
    }
}
