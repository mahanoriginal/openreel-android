package com.mahanoriginal.openreel

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import java.util.Locale

/**
 * OpenReel's bundled ad blocker.
 *
 * Layer 1 (this file): network-level domain/path matching used from
 * WebViewClient.shouldInterceptRequest and shouldOverrideUrlLoading.
 * The domain list lives in assets/adblock-domains.txt so it can be
 * extended without touching code: one registrable domain per line,
 * lowercase, no scheme or path. Matching is host-suffix based, so
 * listing "doubleclick.net" blocks "ads.doubleclick.net" but never
 * "notdoubleclick.example.com" or "doubleclick.net.evil.test".
 *
 * Layer 2 (this file): a cosmetic/anti-popup script injected into
 * My Sites pages. It hides ad containers, removes links/iframes to
 * blocked hosts, removes transparent full-screen click-catcher
 * overlays, neutralizes window.open and beforeunload traps, and
 * re-runs on DOM mutations (single-page sites included).
 *
 * Safety rules, in order:
 *  - Video files (.mp4/.m3u8/.ts/.webm/.mpd and friends) are never blocked.
 *  - The current site's own first-party host (same registrable domain
 *    as the page the user opened) is never blocked, even if a path
 *    looks ad-like. Sites must keep loading as themselves.
 *  - Domain matching is suffix-based on whole labels, never substring,
 *    so a legit domain containing "ad" is not collateral damage.
 */
class AdBlocker(context: Context) {

    val domains: Set<String> = loadDomains(context)

    @Volatile
    private var cachedCosmeticScript: String? = null

    private fun loadDomains(context: Context): Set<String> {
        return try {
            context.assets.open(ASSET_NAME).bufferedReader().useLines { lines ->
                lines.map { it.trim().lowercase(Locale.US) }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
                    .map { it.removeSuffix(".") }
                    .filter { it.contains('.') && !it.contains('/') && !it.contains(' ') }
                    .toSet()
            }
        } catch (_: Exception) {
            // A missing/corrupt list must never break browsing.
            emptySet()
        }
    }

    /** True if [host] is a listed domain or a subdomain of one. */
    fun isBlockedHost(rawHost: String?): Boolean {
        var host = normalizeHost(rawHost) ?: return false
        // Walk suffixes: a.b.doubleclick.net -> b.doubleclick.net ->
        // doubleclick.net. Whole-label suffixes only.
        while (host.contains('.')) {
            if (domains.contains(host)) return true
            host = host.substringAfter('.')
        }
        return false
    }

    /**
     * True if this request should be blocked. [firstPartyHost] is the
     * host of the page the user is currently on (browser view) and is
     * always exempt, together with its registrable domain.
     */
    fun shouldBlock(uri: Uri?, firstPartyHost: String?): Boolean {
        if (uri == null) return false
        val scheme = uri.scheme?.lowercase(Locale.US)
        if (scheme != "http" && scheme != "https") return false
        if (isVideoUrl(uri)) return false
        val host = normalizeHost(uri.host) ?: return false
        if (isFirstParty(host, firstPartyHost)) return false
        if (isBlockedHost(host)) return true
        // Path patterns only apply third-party (first-party already
        // returned above), which keeps a site's own /ads/ house pages
        // and player routes working.
        val pathAndQuery = ((uri.path ?: "") + "?" + (uri.query ?: ""))
            .lowercase(Locale.US)
        return PATH_PATTERNS.any { it.containsMatchIn(pathAndQuery) }
    }

    /**
     * True for main-frame navigations that look like ad redirect hops:
     * a blocked host, or a cross-site URL whose path/query is a known
     * redirector/popunder endpoint. Deliberately conservative: normal
     * cross-site links the user taps are not redirectors by this test
     * unless they hit a blocked host or a redirect endpoint pattern.
     */
    fun isRedirector(uri: Uri?, firstPartyHost: String?): Boolean {
        if (uri == null) return false
        val scheme = uri.scheme?.lowercase(Locale.US)
        if (scheme != "http" && scheme != "https") return false
        if (isVideoUrl(uri)) return false
        val host = normalizeHost(uri.host) ?: return false
        if (isFirstParty(host, firstPartyHost)) return false
        if (isBlockedHost(host)) return true
        val pathAndQuery = ((uri.path ?: "") + "?" + (uri.query ?: ""))
            .lowercase(Locale.US)
        return REDIRECT_PATTERNS.any { it.containsMatchIn(pathAndQuery) }
    }

    fun isFirstParty(host: String?, firstPartyHost: String?): Boolean {
        val h = normalizeHost(host) ?: return false
        val first = normalizeHost(firstPartyHost) ?: return false
        if (h == first) return true
        return registrableDomain(h) == registrableDomain(first)
    }

    /** Cosmetic + anti-popup injection script, built once and cached. */
    fun cosmeticScript(): String {
        cachedCosmeticScript?.let { return it }
        val domainsJson = JSONArray(domains.sorted()).toString()
        val script = COSMETIC_SCRIPT.replace("__OPENREEL_BLOCKED_DOMAINS__", domainsJson)
        cachedCosmeticScript = script
        return script
    }

    companion object {
        private const val ASSET_NAME = "adblock-domains.txt"

        private val VIDEO_EXTENSIONS = listOf(
            ".mp4", ".m3u8", ".ts", ".webm", ".mpd", ".mov", ".m4v",
            ".mkv", ".avi", ".flv", ".mp3", ".m4a", ".aac", ".ogg", ".wav"
        )

        // Strong ad path signals. Anchored to path segments/keywords so
        // ordinary words containing "ad" (download, shadow, header)
        // do not match.
        private val PATH_PATTERNS = listOf(
            Regex("""/(popunder|pop-under|popads|popcash|clickunder|click-under|underpop)([/._?=-]|$)"""),
            Regex("""/(ads?|advert|advertisement|advertising|banner|banners|sponsor|sponsored|preroll|pre-roll|vast|vpaid)([/._?=-]|$)"""),
            Regex("""[-_/](ads?|advert|banner|popunder|popup|sponsor)[-_/]"""),
            Regex("""/(adserver|adservice|adnetwork|adexchange|adsystem|admanager|adunit|adslot|adtag|adcall)([/._?=-]|$)"""),
            Regex("""[?&](adid|ad_id|adsid|zoneid|bannerid|popunder|clickunder)="""),
            Regex("""/(showad|show_ad|displayad|display_ad|servead|serve_ad|getad|get_ad)([/._?=-]|$)""")
        )

        private val REDIRECT_PATTERNS = listOf(
            Regex("""/(popunder|pop-under|clickunder|click-under|redirect|redir|out|go|away|exit|leave|hop|jump|bounce)([/._?=-]|$)"""),
            Regex("""[?&](redirect|redir|target|destination|dest|goto|go|out|away|exit|clickid|subid|aff_id|affid)="""),
            Regex("""/(smartlink|smart-link|directlink|direct-link|offer|offers|landing|promo|promote)([/._?=-]|$)""")
        )

        // Common two-part public suffixes, so registrableDomain() does
        // not treat e.g. example.co.uk and other.co.uk as one site.
        private val TWO_PART_SUFFIXES = setOf(
            "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "net.uk",
            "com.au", "net.au", "org.au", "edu.au", "gov.au",
            "co.nz", "net.nz", "org.nz", "ac.nz",
            "co.jp", "ne.jp", "or.jp", "ac.jp", "go.jp",
            "co.kr", "ne.kr", "or.kr", "ac.kr",
            "com.br", "net.br", "org.br", "gov.br",
            "com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn",
            "com.tw", "net.tw", "org.tw", "edu.tw",
            "com.hk", "net.hk", "org.hk", "edu.hk",
            "com.sg", "net.sg", "org.sg", "edu.sg",
            "com.mx", "org.mx", "gob.mx",
            "com.ar", "net.ar", "org.ar", "gob.ar",
            "com.co", "net.co", "org.co", "gov.co",
            "com.pe", "net.pe", "org.pe", "gob.pe",
            "com.ve", "net.ve", "org.ve", "gob.ve",
            "com.pl", "net.pl", "org.pl", "gov.pl",
            "com.tr", "net.tr", "org.tr", "gov.tr",
            "com.ru", "net.ru", "org.ru",
            "com.ua", "net.ua", "org.ua", "gov.ua",
            "com.vn", "net.vn", "org.vn", "gov.vn",
            "com.my", "net.my", "org.my", "gov.my",
            "com.ph", "net.ph", "org.ph", "gov.ph",
            "com.pk", "net.pk", "org.pk", "gov.pk",
            "com.bd", "net.bd", "org.bd", "gov.bd",
            "com.np", "net.np", "org.np", "gov.np",
            "com.lk", "net.lk", "org.lk", "gov.lk",
            "com.eg", "net.eg", "org.eg", "gov.eg",
            "com.sa", "net.sa", "org.sa", "gov.sa",
            "com.ae", "net.ae", "org.ae", "gov.ae",
            "com.qa", "net.qa", "org.qa", "gov.qa",
            "com.kw", "net.kw", "org.kw", "gov.kw",
            "com.ng", "net.ng", "org.ng", "gov.ng",
            "com.gh", "net.gh", "org.gh", "gov.gh",
            "com.ke", "net.ke", "org.ke", "gov.ke",
            "co.za", "net.za", "org.za", "gov.za",
            "co.in", "net.in", "org.in", "ac.in", "gov.in",
            "co.id", "net.id", "or.id", "ac.id", "sch.id", "go.id",
            "co.th", "net.th", "or.th", "ac.th", "go.th",
            "co.il", "net.il", "org.il", "ac.il", "gov.il",
            "com.ir", "net.ir", "org.ir", "ac.ir", "gov.ir"
        )

        fun normalizeHost(rawHost: String?): String? {
            val host = rawHost?.trim()?.lowercase(Locale.US)?.removeSuffix(".")
            return if (host.isNullOrEmpty()) null else host
        }

        fun registrableDomain(rawHost: String?): String {
            val host = normalizeHost(rawHost) ?: return ""
            val labels = host.split('.').filter { it.isNotEmpty() }
            if (labels.size <= 2) return host
            val lastTwo = labels.takeLast(2).joinToString(".")
            return if (TWO_PART_SUFFIXES.contains(lastTwo)) {
                labels.takeLast(3).joinToString(".")
            } else {
                lastTwo
            }
        }

        fun isVideoUrl(uri: Uri): Boolean {
            val path = (uri.path ?: "").lowercase(Locale.US)
            if (VIDEO_EXTENSIONS.any { path.endsWith(it) }) return true
            // Signed CDN URLs often hide the extension mid-path, e.g.
            // /movie.mp4?token=... (path already excludes the query) or
            // /hls/playlist.m3u8/segment. A clear media marker wins.
            return path.contains(".m3u8") || path.contains(".mpd") ||
                path.contains(".mp4") || path.contains(".webm")
        }

        /**
         * Injected into My Sites pages. Idempotent: the first run
         * installs a MutationObserver and anti-popup hooks; later runs
         * just re-run the cleanup pass. Removal count is exposed as
         * window.__openReelBlockedCount for the native counter.
         */
        private val COSMETIC_SCRIPT = """
            (function() {
              var BLOCKED = __OPENREEL_BLOCKED_DOMAINS__;
              var blockedSet = {};
              for (var i = 0; i < BLOCKED.length; i++) blockedSet[BLOCKED[i]] = true;
              window.__openReelBlockedCount = window.__openReelBlockedCount || 0;

              function hostOf(url) {
                try { return new URL(url, location.href).hostname.toLowerCase(); }
                catch (e) { return ''; }
              }
              function isBlockedHost(host) {
                if (!host) return false;
                var parts = host.split('.');
                for (var i = 0; i < parts.length - 1; i++) {
                  if (blockedSet[parts.slice(i).join('.')]) return true;
                }
                return false;
              }
              function isFirstParty(host) {
                if (!host) return true;
                var here = location.hostname.toLowerCase();
                if (host === here) return true;
                var a = host.split('.'), b = here.split('.');
                return a.slice(-2).join('.') === b.slice(-2).join('.');
              }
              function count(n) { window.__openReelBlockedCount += n; }

              // Anti-popup: sites love reassigning window.open; pin a
              // no-op and keep re-pinning on every cleanup pass.
              function pinWindowOpen() {
                try {
                  var noop = function() { count(1); return null; };
                  if (window.open !== noop) {
                    Object.defineProperty(window, 'open', {
                      value: noop, writable: false, configurable: true
                    });
                  }
                } catch (e) {
                  try { window.open = function() { return null; }; } catch (e2) {}
                }
                try { window.onbeforeunload = null; } catch (e) {}
              }

              var AD_NAME = /(^|[-_\s])(ads?|advert|advertisement|banner|popup|popunder|sponsor|sponsored|promo|preroll)([-_\s]|$)/i;
              var KEEP_NAME = /(video|player|menu|nav|header|footer|modal|dialog|search|login|form|comment|chat)/i;

              function hideElement(el) {
                if (!el || el.dataset.openReelHidden) return;
                el.dataset.openReelHidden = '1';
                el.style.setProperty('display', 'none', 'important');
                count(1);
              }
              function removeElement(el) {
                if (!el || !el.parentNode) return;
                el.parentNode.removeChild(el);
                count(1);
              }

              function cleanup() {
                pinWindowOpen();
                try {
                  // Iframes and links pointing at blocked hosts.
                  var frames = document.querySelectorAll('iframe[src]');
                  for (var i = 0; i < frames.length; i++) {
                    var fh = hostOf(frames[i].getAttribute('src'));
                    if (fh && !isFirstParty(fh) && isBlockedHost(fh)) {
                      removeElement(frames[i]);
                    }
                  }
                  var links = document.querySelectorAll('a[href]');
                  for (var j = 0; j < links.length; j++) {
                    var lh = hostOf(links[j].getAttribute('href'));
                    if (lh && !isFirstParty(lh) && isBlockedHost(lh)) {
                      hideElement(links[j]);
                    }
                  }
                  // Ad-named containers. Never hide anything holding a
                  // video, and never hide player/menu/modal chrome.
                  var candidates = document.querySelectorAll(
                    'div,section,aside,ins,span,ul,li,table');
                  for (var k = 0; k < candidates.length; k++) {
                    var el = candidates[k];
                    var name = (el.id || '') + ' ' +
                      (typeof el.className === 'string' ? el.className : '');
                    if (!AD_NAME.test(name)) continue;
                    if (KEEP_NAME.test(name)) continue;
                    if (el.querySelector && el.querySelector('video')) continue;
                    hideElement(el);
                  }
                  // Transparent full-screen click-catchers above the
                  // page/video: fixed, covers most of the viewport,
                  // near-invisible, high z-index, no real content.
                  var vw = window.innerWidth || 0;
                  var vh = window.innerHeight || 0;
                  if (vw > 0 && vh > 0) {
                    var all = document.querySelectorAll('div,a,span');
                    for (var m = 0; m < all.length; m++) {
                      var node = all[m];
                      if (node.dataset.openReelHidden) continue;
                      // Cheap rejects first: click-catchers are
                      // near-empty shells, not real page structure.
                      if (node.childElementCount > 12) continue;
                      var rect = node.getBoundingClientRect();
                      if (rect.width < vw * 0.7 || rect.height < vh * 0.7) continue;
                      var text = (node.textContent || '').trim();
                      if (text.length > 20) continue;
                      if (node.querySelector &&
                          node.querySelector('video,canvas,input,textarea,select,form')) {
                        continue;
                      }
                      var style = window.getComputedStyle(node);
                      if (!style || style.position !== 'fixed') continue;
                      if (style.display === 'none' ||
                          style.visibility === 'hidden' ||
                          style.pointerEvents === 'none') continue;
                      var z = parseInt(style.zIndex, 10);
                      if (isNaN(z) || z < 1000) continue;
                      var opacity = parseFloat(style.opacity);
                      var bg = style.backgroundColor || '';
                      var bgAlpha = 1;
                      var rgba = bg.match(/rgba\([^)]*,\s*([0-9.]+)\)/);
                      if (rgba) bgAlpha = parseFloat(rgba[1]);
                      else if (bg === 'transparent') bgAlpha = 0;
                      var nearInvisible = opacity < 0.05 || bgAlpha < 0.05;
                      if (!nearInvisible) continue;
                      removeElement(node);
                    }
                  }
                } catch (e) {}
              }

              function installStyle() {
                if (document.getElementById('openreel-adblock-style')) return;
                var style = document.createElement('style');
                style.id = 'openreel-adblock-style';
                style.textContent = [
                  '.adsbygoogle', '[id^="google_ads"]', '[id^="div-gpt-ad"]',
                  '[class*="ad-banner"]', '[class*="banner-ad"]',
                  '[class*="ads-banner"]', '[class*="banner-ads"]',
                  '[id*="ad-banner"]', '[id*="banner-ad"]',
                  '[class*="popup-ad"]', '[class*="ad-popup"]',
                  '[class*="popunder"]', '[id*="popunder"]',
                  '[class*="overlay-ad"]', '[class*="ad-overlay"]',
                  '[class*="sponsored-content"]', '[class*="native-ad"]',
                  '[data-ad-slot]', '[data-ad-client]', 'ins.adsbygoogle'
                ].join(',') + '{display:none!important;visibility:hidden!important;}';
                (document.head || document.documentElement).appendChild(style);
              }

              if (window.__openReelAdBlockInstalled) {
                cleanup();
                return window.__openReelBlockedCount;
              }
              window.__openReelAdBlockInstalled = true;
              installStyle();
              cleanup();
              try {
                var pending = false;
                var observer = new MutationObserver(function() {
                  if (pending) return;
                  pending = true;
                  setTimeout(function() { pending = false; cleanup(); }, 350);
                });
                observer.observe(document.documentElement, {
                  childList: true, subtree: true
                });
              } catch (e) {}
              return window.__openReelBlockedCount;
            })()
        """.trimIndent()
    }
}
