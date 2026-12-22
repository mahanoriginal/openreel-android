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
 */
class MainActivity : Activity() {

    private lateinit var rootLayout: FrameLayout
    private lateinit var uiWebView: WebView
    private lateinit var browserContainer: LinearLayout
    private lateinit var browserWebView: WebView
    private lateinit var browserTitle: TextView
    private lateinit var updateButton: Button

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
            userAgentString = userAgentString + " OpenReel/1.0"
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return true
                return !isAllowedUrl(url)
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                if (url == null) return true
                return !isAllowedUrl(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (!isUi) {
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
                cover: cover || ''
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
        extractPageMetadata { payload ->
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
