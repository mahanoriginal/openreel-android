package com.mahanoriginal.openreel

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceResponse
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * OpenReel shell.
 *
 * Two WebViews:
 *  - UI WebView: bundled app UI from assets (home, library, my sites,
 *    history). All user data lives in its localStorage.
 *  - Browser WebView: "My Sites" — user-added websites opened inside the
 *    app with a native toolbar (Back / Bookmark / Update / Close). Every
 *    finished page (plus a periodic check for single-page sites) is
 *    reported to the UI, which records history and auto-updates the
 *    bookmark the session was opened from.
 *
 * Both share strict navigation rules so pages can never throw the user
 * into Chrome or another app:
 *  - Only http/https/file/about/data/blob URLs may load.
 *  - intent://, market://, tel:, mailto: and every other scheme is blocked.
 *  - window.open popups are refused (no multiple windows, onCreateWindow
 *    returns false), so ad scripts cannot spawn new windows.
 *
 * On top of that, a layered ad blocker (see AdBlocker.kt) runs in the
 * browser view: network-level domain/path interception, main-frame
 * redirect/popunder defense, JS-dialog auto-dismissal, and injected
 * cosmetic filtering. It can be turned off in My Sites; the choice is
 * persisted natively and mirrored in the UI's localStorage.
 */
class MainActivity : Activity() {

    private lateinit var rootLayout: FrameLayout
    private lateinit var uiWebView: WebView
    private lateinit var browserContainer: LinearLayout
    private lateinit var browserWebView: WebView
    private lateinit var browserTitle: TextView
    private lateinit var blockedCounter: TextView
    private lateinit var updateButton: Button

    private lateinit var adBlocker: AdBlocker
    @Volatile
    private var adBlockEnabled: Boolean = true
    private val blockedCount = AtomicInteger(0)
    private val cosmeticBlockedCount = AtomicInteger(0)
    // Last cumulative cosmetic count reported by the current page, so
    // repeated reports of the same page do not double-count.
    private var lastCosmeticPageCount: Int = 0
    // Host of the page the user opened / is currently on. Its
    // first-party resources are never ad-blocked.
    @Volatile
    private var currentFirstPartyHost: String = ""
    // Recent cross-site main-frame hops, for rapid redirect-chain defense.
    private val recentHops = ArrayDeque<Pair<Long, String>>()

    private var customView: View? = null
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    // Context for the page currently open in the browser view.
    private var currentSiteId: String = ""
    private var currentSiteName: String = ""
    private var currentBookmarkId: String = ""

    // Last page signature reported to the UI, so repeated page-finished /
    // polling callbacks for the same page do not spam history updates.
    private var lastReportedSignature: String = ""
    // Main-frame URL that failed to load; its page-finished is not recorded.
    private var lastErrorUrl: String = ""

    private val pageHandler = Handler(Looper.getMainLooper())
    private val pageMonitor = object : Runnable {
        override fun run() {
            if (browserContainer.visibility == View.VISIBLE) {
                reportCurrentPage()
                pageHandler.postDelayed(this, 3000)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        adBlocker = AdBlocker(this)
        adBlockEnabled = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(PREF_AD_BLOCK, true)

        rootLayout = FrameLayout(this)

        uiWebView = WebView(this)
        configureWebView(uiWebView, isUi = true)
        rootLayout.addView(uiWebView, matchParent())

        browserContainer = buildBrowserContainer()
        browserContainer.visibility = View.GONE
        rootLayout.addView(browserContainer, matchParent())

        setContentView(rootLayout)

        if (savedInstanceState != null) {
            uiWebView.restoreState(savedInstanceState)
        } else {
            uiWebView.loadUrl("file:///android_asset/www/index.html")
        }
    }

    private fun matchParent() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
    )

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(webView: WebView, isUi: Boolean) {
        webView.setBackgroundColor(0xFF0D0A12.toInt())
        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = isUi
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = false
            displayZoomControls = false
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = userAgentString + " OpenReel/1.0.1"
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return true
                val url = uri.toString()
                if (!isAllowedUrl(url)) return true
                if (!isUi && request.isForMainFrame) {
                    return shouldBlockMainFrameNavigation(uri, request.hasGesture())
                }
                return false
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                if (url == null) return true
                if (!isAllowedUrl(url)) return true
                if (!isUi) {
                    return shouldBlockMainFrameNavigation(Uri.parse(url), hasGesture = false)
                }
                return false
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                if (!adBlockEnabled) return null
                val uri = request?.url ?: return null
                val scheme = uri.scheme?.lowercase()
                if (scheme != "http" && scheme != "https") return null
                // Main-frame documents are handled by navigation rules;
                // interception is for subresources (scripts, iframes,
                // images, XHR) that carry the ads.
                if (request.isForMainFrame) return null
                val firstParty = if (isUi) null else currentFirstPartyHost
                return if (adBlocker.shouldBlock(uri, firstParty)) {
                    noteBlocked()
                    emptyBlockedResponse()
                } else {
                    null
                }
            }

            @Deprecated("Deprecated in Java")
            override fun shouldInterceptRequest(
                view: WebView?,
                url: String?
            ): WebResourceResponse? {
                if (!adBlockEnabled || url == null) return null
                val uri = Uri.parse(url)
                val scheme = uri.scheme?.lowercase()
                if (scheme != "http" && scheme != "https") return null
                val firstParty = if (isUi) null else currentFirstPartyHost
                return if (adBlocker.shouldBlock(uri, firstParty)) {
                    noteBlocked()
                    emptyBlockedResponse()
                } else {
                    null
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (!isUi) {
                    // The page the user landed on becomes the exempt
                    // first party for everything it loads.
                    Uri.parse(url ?: "").host?.let { host ->
                        if (host.isNotBlank()) currentFirstPartyHost = host
                    }
                    injectCosmeticFilter()
                    browserTitle.text = view?.title?.takeIf { it.isNotBlank() }
                        ?: currentSiteName
                    if (url != null && url != lastErrorUrl) {
                        reportCurrentPage()
                        // Titles/covers often settle a moment after load on
                        // script-heavy pages; check once more shortly after.
                        pageHandler.postDelayed({
                            if (browserContainer.visibility == View.VISIBLE &&
                                browserWebView.url == url
                            ) {
                                reportCurrentPage()
                            }
                        }, 1200)
                    }
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (!isUi && request?.isForMainFrame == true) {
                    lastErrorUrl = request.url?.toString() ?: ""
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                if (!isUi && request?.isForMainFrame == true &&
                    (errorResponse?.statusCode ?: 0) >= 400
                ) {
                    lastErrorUrl = request.url?.toString() ?: ""
                }
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            // Fake system dialogs are an ad staple: never let a page
            // trap the user in alert/confirm/prompt loops.
            override fun onJsAlert(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?
            ): Boolean {
                result?.confirm()
                return true
            }

            override fun onJsConfirm(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?
            ): Boolean {
                result?.cancel()
                return true
            }

            override fun onJsPrompt(
                view: WebView?,
                url: String?,
                message: String?,
                defaultValue: String?,
                result: JsPromptResult?
            ): Boolean {
                result?.cancel()
                return true
            }

            // Refuse every popup / new-window request.
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?
            ): Boolean = false

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback
                rootLayout.addView(view, matchParent())
                window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback
                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                }
                return try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(
                        Intent.createChooser(intent, "Choose a cover image"),
                        FILE_CHOOSER_REQUEST
                    )
                    true
                } catch (_: Exception) {
                    fileChooserCallback = null
                    false
                }
            }

            override fun onHideCustomView() {
                val view = customView ?: return
                rootLayout.removeView(view)
                customView = null
                customViewCallback?.onCustomViewHidden()
                customViewCallback = null
                window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            }
        }
        // Downloads never leave the app.
        webView.setDownloadListener { _, _, _, _, _ ->
            Toast.makeText(this, "Downloads are blocked in OpenReel", Toast.LENGTH_SHORT)
                .show()
        }
        if (isUi) {
            webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        }
    }

    private fun toolbarButton(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setBackgroundColor(0xFF2E2247.toInt())
            textSize = 13f
            setPadding(24, 8, 24, 8)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(6, 6, 6, 6) }
            setOnClickListener { onClick() }
        }
    }

    private fun buildBrowserContainer(): LinearLayout {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0D0A12.toInt())
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF171126.toInt())
            setPadding(8, 8, 8, 8)
        }
        toolbar.addView(toolbarButton("←") {
            if (browserWebView.canGoBack()) browserWebView.goBack() else closeBrowser()
        })
        browserTitle = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { setMargins(12, 0, 12, 0) }
        }
        toolbar.addView(browserTitle)
        blockedCounter = TextView(this).apply {
            setTextColor(0xFFFFB03A.toInt())
            textSize = 11f
            maxLines = 1
            text = blockedCounterText()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(6, 0, 6, 0) }
        }
        toolbar.addView(blockedCounter)
        toolbar.addView(toolbarButton("Bookmark") { captureBookmark("add") })
        updateButton = toolbarButton("Update") { captureBookmark("update") }
        updateButton.visibility = View.GONE
        toolbar.addView(updateButton)
        toolbar.addView(toolbarButton("✕") { closeBrowser() })

        browserWebView = WebView(this)
        configureWebView(browserWebView, isUi = false)

        container.addView(
            toolbar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        container.addView(
            browserWebView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )
        return container
    }

    private fun openBrowser(url: String, siteId: String, siteName: String, bookmarkId: String) {
        if (!isAllowedUrl(url)) return
        currentSiteId = siteId
        currentSiteName = siteName
        currentBookmarkId = bookmarkId
        browserTitle.text = siteName
        blockedCount.set(0)
        cosmeticBlockedCount.set(0)
        lastCosmeticPageCount = 0
        updateBlockedCounter()
        recentHops.clear()
        currentFirstPartyHost = Uri.parse(url).host ?: ""
        updateButton.visibility = if (bookmarkId.isNotEmpty()) View.VISIBLE else View.GONE
        browserContainer.visibility = View.VISIBLE
        uiWebView.visibility = View.GONE
        lastReportedSignature = ""
        lastErrorUrl = ""
        browserWebView.loadUrl(url)
        pageHandler.removeCallbacks(pageMonitor)
        pageHandler.postDelayed(pageMonitor, 3000)
    }

    private fun closeBrowser() {
        pageHandler.removeCallbacks(pageMonitor)
        browserContainer.visibility = View.GONE
        uiWebView.visibility = View.VISIBLE
        // Refresh the UI so new/updated bookmarks show immediately.
        uiWebView.evaluateJavascript(
            "if (window.render) { render(); }", null
        )
    }

    /**
     * Extract current page metadata (url/title/cover) from the browser
     * WebView and deliver it to [onResult] as a JSONObject. The script
     * returns a JSON string; evaluateJavascript hands it back quoted, so
     * it is unwrapped through JSONArray before parsing.
     */
    private fun extractPageMetadata(onResult: (JSONObject) -> Unit) {
        val script = """
            (function() {
              function meta(sel) {
                var el = document.querySelector(sel);
                return el ? (el.getAttribute('content') || el.getAttribute('href') || '') : '';
              }
              var cover = meta('meta[property="og:image"]') ||
                          meta('meta[name="twitter:image"]') ||
                          meta('link[rel="apple-touch-icon"]') ||
                          meta('link[rel="icon"]') ||
                          meta('link[rel="shortcut icon"]');
              try { if (cover) cover = new URL(cover, location.href).href; } catch (e) {}
              return JSON.stringify({
                url: location.href,
                title: document.title || location.href,
                cover: cover || '',
                adBlocked: window.__openReelBlockedCount || 0
              });
            })()
        """.trimIndent()
        browserWebView.evaluateJavascript(script) { result ->
            try {
                val inner = JSONArray("[$result]").optString(0, "{}")
                onResult(JSONObject(inner))
            } catch (_: Exception) {
                // Page not ready or already gone; the next check retries.
            }
        }
    }

    private fun withContext(payload: JSONObject): JSONObject {
        payload.put("siteId", currentSiteId)
        payload.put("siteName", currentSiteName)
        payload.put("bookmarkId", currentBookmarkId)
        return payload
    }

    /**
     * Report the current browser page to the UI for history recording and
     * bookmark auto-tracking. Identical consecutive reports are dropped.
     */
    private fun reportCurrentPage() {
        if (browserContainer.visibility != View.VISIBLE) return
        // Re-run cosmetic cleanup for single-page sites that swapped
        // content without a reload; the script is idempotent.
        injectCosmeticFilter()
        extractPageMetadata { payload ->
            noteCosmeticBlocked(payload.optInt("adBlocked", 0))
            val url = payload.optString("url")
            if (!isAllowedUrl(url) || url.startsWith("about:") ||
                url.startsWith("data:") || url.startsWith("blob:") ||
                url.startsWith("file:") || url == lastErrorUrl
            ) {
                return@extractPageMetadata
            }
            val signature = url + "|" + payload.optString("title") +
                "|" + payload.optString("cover") + "|" + currentBookmarkId
            if (signature == lastReportedSignature) return@extractPageMetadata
            lastReportedSignature = signature
            browserTitle.text = payload.optString("title")
                .takeIf { it.isNotBlank() } ?: currentSiteName
            uiWebView.evaluateJavascript(
                "window.onNativePage(" +
                    JSONObject.quote(withContext(payload).toString()) + ")",
                null
            )
        }
    }

    /** Toolbar Bookmark / Update: save the current page to the Library. */
    private fun captureBookmark(mode: String) {
        extractPageMetadata { payload ->
            try {
                payload.put("mode", mode)
                uiWebView.evaluateJavascript(
                    "window.onNativeBookmark(" +
                        JSONObject.quote(withContext(payload).toString()) + ")",
                    null
                )
                Toast.makeText(
                    this,
                    if (mode == "update") "Bookmark updated to this page"
                    else "Bookmarked to Library",
                    Toast.LENGTH_SHORT
                ).show()
            } catch (_: Exception) {
                Toast.makeText(this, "Could not bookmark this page", Toast.LENGTH_SHORT)
                    .show()
            }
        }
    }


    // ------------------------------------------------------------------
    // Ad blocker helpers
    // ------------------------------------------------------------------

    private fun emptyBlockedResponse(): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "UTF-8",
            204,
            "No Content",
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(ByteArray(0))
        )
    }

    private fun blockedCounterText(): String {
        if (!adBlockEnabled) return "Ads: off"
        val total = blockedCount.get() + cosmeticBlockedCount.get()
        return "Ads blocked: $total"
    }

    private fun updateBlockedCounter() {
        if (!::blockedCounter.isInitialized) return
        val text = blockedCounterText()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            blockedCounter.text = text
        } else {
            pageHandler.post { blockedCounter.text = text }
        }
    }

    private fun noteBlocked() {
        blockedCount.incrementAndGet()
        updateBlockedCounter()
    }

    /**
     * Fold a page's cumulative cosmetic-removal count into the session
     * total. Same page reporting again adds only the delta; a new page
     * (count restarted lower) adds its full count.
     */
    private fun noteCosmeticBlocked(pageCount: Int) {
        if (pageCount <= 0) return
        val delta = if (pageCount >= lastCosmeticPageCount) {
            pageCount - lastCosmeticPageCount
        } else {
            pageCount
        }
        lastCosmeticPageCount = pageCount
        if (delta > 0) {
            cosmeticBlockedCount.addAndGet(delta)
            updateBlockedCounter()
        }
    }

    private fun injectCosmeticFilter() {
        if (!adBlockEnabled) return
        if (browserContainer.visibility != View.VISIBLE) return
        browserWebView.evaluateJavascript(adBlocker.cosmeticScript()) { result ->
            noteCosmeticBlocked(result?.trim()?.toIntOrNull() ?: 0)
        }
    }

    /**
     * Main-frame redirect/popunder defense. Returns true to block.
     * Conservative by design:
     *  - Blocked hosts and known redirector endpoints are blocked when
     *    they are not the current site's first party.
     *  - A rapid chain of script-initiated hops across different sites
     *    (no user gesture) is blocked after a few hops; normal tapped
     *    links and same-site navigation are never touched.
     *  - Allowed cross-site navigations become the new first party.
     */
    private fun shouldBlockMainFrameNavigation(uri: Uri, hasGesture: Boolean): Boolean {
        if (!adBlockEnabled) {
            uri.host?.let { if (it.isNotBlank()) currentFirstPartyHost = it }
            return false
        }
        val host = uri.host ?: return false
        if (adBlocker.isFirstParty(host, currentFirstPartyHost)) {
            currentFirstPartyHost = host
            return false
        }
        if (adBlocker.isRedirector(uri, currentFirstPartyHost)) {
            noteBlocked()
            return true
        }
        if (!hasGesture) {
            val now = System.currentTimeMillis()
            val registrable = AdBlocker.registrableDomain(host)
            recentHops.addLast(now to registrable)
            while (recentHops.isNotEmpty() && now - recentHops.first().first > 5000) {
                recentHops.removeFirst()
            }
            val distinctSites = recentHops.map { it.second }.toSet()
            if (recentHops.size >= 4 && distinctSites.size >= 4) {
                noteBlocked()
                return true
            }
        } else {
            recentHops.clear()
        }
        currentFirstPartyHost = host
        return false
    }

    private fun isAllowedUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.startsWith("https://") ||
            lower.startsWith("http://") ||
            lower.startsWith("file://") ||
            lower.startsWith("about:") ||
            lower.startsWith("data:") ||
            lower.startsWith("blob:")
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == FILE_CHOOSER_REQUEST) {
            val uri = if (resultCode == RESULT_OK) data?.data else null
            fileChooserCallback?.onReceiveValue(
                if (uri != null) arrayOf(uri) else null
            )
            fileChooserCallback = null
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (customView != null) {
            uiWebView.webChromeClient?.onHideCustomView()
            browserWebView.webChromeClient?.onHideCustomView()
            return
        }
        if (browserContainer.visibility == View.VISIBLE) {
            if (browserWebView.canGoBack()) browserWebView.goBack() else closeBrowser()
            return
        }
        uiWebView.evaluateJavascript(
            "if (window.handleAndroidBack) { window.handleAndroidBack(); } else { 'EXIT'; }"
        ) { result ->
            if (result == "\"EXIT\"" || result == "null") {
                finish()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        uiWebView.saveState(outState)
    }

    override fun onDestroy() {
        pageHandler.removeCallbacks(pageMonitor)
        uiWebView.destroy()
        browserWebView.destroy()
        super.onDestroy()
    }

    companion object {
        private const val FILE_CHOOSER_REQUEST = 4711
        private const val PREFS_NAME = "openreel"
        private const val PREF_AD_BLOCK = "adBlockEnabled"
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun vibrate(ms: Long) {
            try {
                val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                    ?: return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(
                        VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(ms)
                }
            } catch (_: Exception) {
                // Haptics are best-effort only.
            }
        }

        @JavascriptInterface
        fun openSite(url: String, siteId: String, siteName: String, bookmarkId: String) {
            runOnUiThread { openBrowser(url, siteId, siteName, bookmarkId) }
        }

        /** Ad-blocker toggle from My Sites; persisted natively. */
        @JavascriptInterface
        fun setAdBlockEnabled(enabled: Boolean) {
            adBlockEnabled = enabled
            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_AD_BLOCK, enabled).apply()
            runOnUiThread { updateBlockedCounter() }
        }

        @JavascriptInterface
        fun isAdBlockEnabled(): Boolean = adBlockEnabled

        /** After a mid-session bookmark, auto-track that bookmark. */
        @JavascriptInterface
        fun setBookmarkContext(bookmarkId: String) {
            runOnUiThread {
                currentBookmarkId = bookmarkId
                updateButton.visibility =
                    if (bookmarkId.isNotEmpty()) View.VISIBLE else View.GONE
                lastReportedSignature = ""
            }
        }
    }
}
