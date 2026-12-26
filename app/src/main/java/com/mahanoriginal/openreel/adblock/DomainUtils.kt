package com.mahanoriginal.openreel.adblock

object DomainUtils {

    private val multiPartSuffixes = setOf(
        "co.uk", "org.uk", "ac.uk", "gov.uk",
        "com.au", "net.au", "org.au",
        "com.br", "net.br", "org.br",
        "co.jp", "ne.jp", "or.jp",
        "co.kr", "or.kr",
        "com.cn", "net.cn", "org.cn",
        "com.tw", "com.hk", "com.sg", "com.my",
        "co.in", "net.in", "org.in",
        "co.id", "co.za", "co.nz", "co.il",
        "com.tr", "com.mx", "com.ar", "com.ua",
        "com.vn", "com.pk", "com.eg", "com.sa",
        "co.ir", "ac.ir", "gov.ir", "org.ir"
    )

    private val adSubdomainLabels = setOf(
        "ad", "ads", "adserver", "adservice", "adservices", "adsystem",
        "adtech", "adx", "adnxs", "advert", "advertising", "adv",
        "pop", "pops", "popunder", "popads", "popcash", "push", "pushads",
        "click", "clicks", "clicktrack", "clk", "track", "tracker", "tracking",
        "metrics", "analytics", "telemetry", "pixel", "pixels", "beacon",
        "banner", "banners", "promo", "promos", "sponsored", "sponsor",
        "aff", "affiliate", "redir", "redirect", "out", "vast", "vpaid",
        "ima", "rtb", "bid", "prebid", "hb", "syndication", "native",
        "monetize", "revcontent", "mgid", "taboola", "outbrain",
        "exoclick", "adsterra", "propeller", "hilltop", "juicy", "magsrv", "realsrv",
        "cdn-ads", "static-ads", "ads-cdn", "ad-cdn", "adimg", "adassets"
    )

    private val essentialFirstPartySubdomains = setOf(
        "www", "m", "mobile", "cdn", "static", "assets", "img", "images",
        "media", "stream", "hls", "vid", "video", "videos", "player",
        "embed", "storage", "files", "api", "auth", "login", "account", "accounts"
    )

    private val videoExtensions = listOf(
        ".mp4", ".m3u8", ".ts", ".webm", ".mpd", ".m4s", ".m4v", ".mkv", ".mov",
        ".aac", ".mp3", ".ogg", ".vtt", ".srt"
    )

    private val externalBlockedSchemes = setOf(
        "intent", "market", "tel", "sms", "smsto", "mms", "mailto",
        "whatsapp", "tg", "telegram", "fb", "fb-messenger", "instagram",
        "twitter", "line", "viber", "skype", "snapchat", "tiktok",
        "app", "itms", "itms-apps", "geo", "upi", "bitcoin", "ethereum"
    )

    private val authSafeDomains = setOf(
        "google.com", "gstatic.com", "googleapis.com", "cloudflare.com",
        "hcaptcha.com", "recaptcha.net", "github.com", "discord.com",
        "apple.com", "microsoftonline.com", "live.com"
    )

    fun extractHost(url: String): String {
        if (url.isEmpty()) return ""
        var start = url.indexOf("://")
        start = if (start >= 0) start + 3 else 0
        if (start >= url.length) return ""
        var end = url.length
        for (i in start until url.length) {
            val c = url[i]
            if (c == '/' || c == '?' || c == '#' || c == ':') {
                end = i
                break
            }
        }
        val raw = url.substring(start, end)
        val atIdx = raw.lastIndexOf('@')
        val host = if (atIdx >= 0) raw.substring(atIdx + 1) else raw
        return host.lowercase().trimEnd('.')
    }

    fun getRegistrableDomain(host: String): String {
        val h = host.lowercase().trimEnd('.')
        if (h.isEmpty() || h.all { it.isDigit() || it == '.' }) return h
        val parts = h.split('.')
        if (parts.size <= 2) return h
        val lastTwo = "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
        return if (multiPartSuffixes.contains(lastTwo) && parts.size >= 3) {
            "${parts[parts.size - 3]}.$lastTwo"
        } else {
            lastTwo
        }
    }

    fun isAdSubdomain(host: String, registrableDomain: String): Boolean {
        if (host.isEmpty() || registrableDomain.isEmpty() || host == registrableDomain) return false
        if (!host.endsWith(".$registrableDomain")) return false
        val sub = host.removeSuffix(".$registrableDomain")
        val labels = sub.split('.')
        for (label in labels) {
            if (adSubdomainLabels.contains(label)) return true
            if (label.startsWith("ads-") || label.endsWith("-ads") ||
                label.startsWith("ad-") || label.endsWith("-ad") ||
                label.startsWith("pop-") || label.startsWith("push-") ||
                label.startsWith("trk") || label.startsWith("adserv")
            ) {
                return true
            }
        }
        return false
    }

    fun isEssentialFirstPartyHost(requestHost: String, pageHost: String): Boolean {
        if (requestHost.isEmpty() || pageHost.isEmpty()) return false
        if (requestHost == pageHost) return true
        val pageReg = getRegistrableDomain(pageHost)
        val reqReg = getRegistrableDomain(requestHost)
        if (reqReg != pageReg) return false
        if (isAdSubdomain(requestHost, reqReg)) return false
        if (requestHost == reqReg) return true
        val sub = requestHost.removeSuffix(".$reqReg")
        val firstLabel = sub.substringBefore('.')
        return essentialFirstPartySubdomains.contains(firstLabel)
    }

    fun isVideoStreamUrl(url: String): Boolean {
        val lower = url.lowercase()
        val pathEnd = lower.indexOfAny(charArrayOf('?', '#')).let { if (it < 0) lower.length else it }
        val path = lower.substring(0, pathEnd)
        for (ext in videoExtensions) {
            if (path.endsWith(ext)) return true
        }
        return false
    }

    fun isBlockedExternalScheme(url: String): Boolean {
        val lower = url.lowercase().trim()
        if (lower.startsWith("http://") || lower.startsWith("https://") ||
            lower.startsWith("about:") || lower.startsWith("blob:") ||
            lower.startsWith("data:") || lower.startsWith("mediastream:")
        ) {
            if (lower.startsWith("https://play.google.com/store/") ||
                lower.startsWith("http://play.google.com/store/")
            ) {
                return true
            }
            return false
        }
        val colon = lower.indexOf(':')
        if (colon <= 0) return false
        val scheme = lower.substring(0, colon)
        return externalBlockedSchemes.contains(scheme) || scheme != "javascript"
    }

    fun isAuthSafeDomain(host: String): Boolean {
        val reg = getRegistrableDomain(host)
        return authSafeDomains.contains(reg)
    }
}
