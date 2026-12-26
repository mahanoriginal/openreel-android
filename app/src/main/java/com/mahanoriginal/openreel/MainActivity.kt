package com.mahanoriginal.openreel

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Message
import android.text.Editable
import android.text.TextWatcher
import android.util.Base64
import android.util.Rational
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.mahanoriginal.openreel.adblock.CosmeticScriptBuilder
import com.mahanoriginal.openreel.adblock.DomainUtils
import com.mahanoriginal.openreel.adblock.FilterEngine
import com.mahanoriginal.openreel.adblock.FilterListManager
import com.mahanoriginal.openreel.browser.BrowserBridge
import com.mahanoriginal.openreel.data.StorageManager
import com.mahanoriginal.openreel.tracker.ExtractionCache
import com.mahanoriginal.openreel.tracker.GeminiClient
import com.mahanoriginal.openreel.tracker.HeuristicExtractor
import com.mahanoriginal.openreel.tracker.PerfBudget
import com.mahanoriginal.openreel.tracker.RuleEngine
import com.mahanoriginal.openreel.tracker.SecretKeyStore
import com.mahanoriginal.openreel.tracker.TrackerCoordinator
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class MainActivity : Activity() {

    companion object {
        private const val REQ_FILE_CHOOSER = 1001
        private const val REQ_EXPORT_BACKUP = 1002
        private const val REQ_IMPORT_BACKUP = 1003
        private const val REQ_PICK_COVER = 1004

        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }

    private lateinit var storage: StorageManager
    private lateinit var filterEngine: FilterEngine
    private lateinit var filterListManager: FilterListManager

    // Lazy v1.2.0 tracker components (zero startup work before first frame)
    private val secretKeyStore: SecretKeyStore by lazy { SecretKeyStore(applicationContext) }
    private val extractionCache: ExtractionCache by lazy { ExtractionCache(applicationContext) }
    private val geminiClient: GeminiClient by lazy { GeminiClient(applicationContext, secretKeyStore) }
    private val trackerCoordinator: TrackerCoordinator by lazy {
        TrackerCoordinator(applicationContext, storage, extractionCache, secretKeyStore, geminiClient)
    }
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private lateinit var uiWebView: WebView
    private lateinit var browserContainer: LinearLayout
    private lateinit var browserToolbar: LinearLayout
    private lateinit var browserWebView: WebView
    private lateinit var browserProgress: ProgressBar
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var errorOverlay: LinearLayout
    private lateinit var txtErrorMessage: TextView
    private lateinit var btnRetryLoad: Button
    private lateinit var txtTrackerStatus: TextView

    private lateinit var btnCloseBrowser: ImageButton
    private lateinit var btnBack: ImageButton
    private lateinit var btnForward: ImageButton
    private lateinit var btnReload: ImageButton
    private lateinit var btnBookmark: ImageButton
    private lateinit var btnUpdateBookmark: ImageButton
    private lateinit var btnOverflow: ImageButton
    private lateinit var btnAdsBadge: LinearLayout
    private lateinit var txtPageTitle: TextView
    private lateinit var txtPageDomain: TextView
    private lateinit var txtAdsBlocked: TextView

    private lateinit var findInPageBar: LinearLayout
    private lateinit var edtFindQuery: EditText
    private lateinit var txtFindMatches: TextView
    private lateinit var btnFindPrev: Button
    private lateinit var btnFindNext: Button
    private lateinit var btnFindClose: ImageButton

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingCoverBookmarkId: String = ""

    @Volatile
    private var currentBrowserUrl: String = ""
    @Volatile
    private var currentPageTitle: String = ""
    @Volatile
    private var currentPageCover: String = ""
    @Volatile
    private var activeBookmarkId: String? = null
    @Volatile
    private var desktopMode: Boolean = false

    @Volatile private var uiStateDirty = false
    @Volatile private var uiAiDirty = false
    private val lastSnapshotAtMs = AtomicLong(0L)
    private val keyOpGeneration = AtomicLong(0L)
    private val lastAdsUiAtMs = AtomicLong(0L)
    @Volatile private var cachedShieldKey: String = ""
    @Volatile private var cachedShieldScript: String = ""

    private val sessionAdsBlocked = AtomicInteger(0)
    private val sessionBlockedHosts: MutableSet<String> =
        Collections.synchronizedSet(LinkedHashSet())
    private var lastToastTime: Long = 0L

    private val trackerHostCallbacks = object : TrackerCoordinator.HostCallbacks {
        override fun onBookmarkMetadataApplied(
            bookmarkId: String,
            title: String,
            episodeLabel: String,
            showToastMsg: String?
        ) {
            runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            if (activeBookmarkId == bookmarkId && title.isNotBlank()) {
                currentPageTitle = title
                updateToolbarState(currentBrowserUrl, title)
            }
            if (!showToastMsg.isNullOrBlank()) {
                Toast.makeText(this@MainActivity, showToastMsg, Toast.LENGTH_SHORT).show()
            }
            notifyUiStateChanged()
            notifyUiAiStatus()
            }
        }

        override fun onShowFloatingStatus(text: String?) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (text.isNullOrBlank()) {
                    txtTrackerStatus.visibility = View.GONE
                } else if (browserContainer.visibility == View.VISIBLE) {
                    txtTrackerStatus.text = text
                    txtTrackerStatus.visibility = View.VISIBLE
                }
            }
        }

        override fun onOneTimeNotice(message: String) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                notifyUiAiStatus()
            }
        }

        override fun onEvaluateRuleInWebView(reqId: String, ruleFieldsJson: String) {
            runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            val quotedId = JSONObject.quote(reqId)
            val quotedFields = JSONObject.quote(ruleFieldsJson)
            val js = "(function(){try{var r=window.__openReelRunRule?window.__openReelRunRule($quotedFields):'{}';if(window.OpenReelBridge&&window.OpenReelBridge.onRuleValidationResult){window.OpenReelBridge.onRuleValidationResult($quotedId,r);}}catch(e){if(window.OpenReelBridge&&window.OpenReelBridge.onRuleValidationResult){window.OpenReelBridge.onRuleValidationResult($quotedId,'{}');}}})();"
            browserWebView.evaluateJavascript(js, null)
            }
        }

        override fun getBrowserUserAgent(): String {
            return if (desktopMode) DESKTOP_UA else MOBILE_UA
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        WebView.setWebContentsDebuggingEnabled(false)

        storage = StorageManager(applicationContext)
        filterEngine = FilterEngine()
        filterListManager = FilterListManager(applicationContext, filterEngine)
        desktopMode = storage.getSettings().desktopModeDefault

        bindViews()
        setupUiWebView()
        setupBrowserWebView()
        setupToolbarListeners()

        filterListManager.initializeAsync(storage.getSettings().autoUpdateLists) {
            runOnUiThread {
                notifyUiFilterStatus()
            }
        }
    }

    private fun bindViews() {
        uiWebView = findViewById(R.id.uiWebView)
        browserContainer = findViewById(R.id.browserContainer)
        browserToolbar = findViewById(R.id.browserToolbar)
        browserWebView = findViewById(R.id.browserWebView)
        browserProgress = findViewById(R.id.browserProgress)
        fullscreenContainer = findViewById(R.id.fullscreenContainer)
        errorOverlay = findViewById(R.id.errorOverlay)
        txtErrorMessage = findViewById(R.id.txtErrorMessage)
        btnRetryLoad = findViewById(R.id.btnRetryLoad)
        txtTrackerStatus = findViewById(R.id.txtTrackerStatus)

        btnCloseBrowser = findViewById(R.id.btnCloseBrowser)
        btnBack = findViewById(R.id.btnBack)
        btnForward = findViewById(R.id.btnForward)
        btnReload = findViewById(R.id.btnReload)
        btnBookmark = findViewById(R.id.btnBookmark)
        btnUpdateBookmark = findViewById(R.id.btnUpdateBookmark)
        btnOverflow = findViewById(R.id.btnOverflow)
        btnAdsBadge = findViewById(R.id.btnAdsBadge)
        txtPageTitle = findViewById(R.id.txtPageTitle)
        txtPageDomain = findViewById(R.id.txtPageDomain)
        txtAdsBlocked = findViewById(R.id.txtAdsBlocked)

        findInPageBar = findViewById(R.id.findInPageBar)
        edtFindQuery = findViewById(R.id.edtFindQuery)
        txtFindMatches = findViewById(R.id.txtFindMatches)
        btnFindPrev = findViewById(R.id.btnFindPrev)
        btnFindNext = findViewById(R.id.btnFindNext)
        btnFindClose = findViewById(R.id.btnFindClose)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupUiWebView() {
        uiWebView.setBackgroundColor(0xFF090A0F.toInt())
        uiWebView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        uiWebView.addJavascriptInterface(AppUiBridge(), "OpenReelNative")
        uiWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                if (url.startsWith("file:///android_asset/")) return false
                openBrowser(url, null)
                return true
            }
        }
        uiWebView.loadUrl("file:///android_asset/www/index.html")
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupBrowserWebView() {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(browserWebView, true)

        browserWebView.setBackgroundColor(0xFF090A0F.toInt())
        browserWebView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
            allowFileAccess = false
            allowContentAccess = true
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
            userAgentString = if (desktopMode) DESKTOP_UA else MOBILE_UA
        }

        browserWebView.addJavascriptInterface(
            BrowserBridge(
                onPopupBlockedCb = { incrementAdsBlocked(1, null) },
                onCosmeticBlockedCb = { count -> incrementAdsBlocked(count, null) },
                onMetadataCb = { url, title, coverUrl ->
                    runOnUiThread {
                        handlePageMetadataUpdate(url, title, coverUrl)
                    }
                },
                onVideoProgressCb = { url, seconds ->
                    val bId = activeBookmarkId
                    if (bId != null && url.equals(currentBrowserUrl, ignoreCase = true)) {
                        storage.updateBookmarkPlaybackPosition(bId, seconds)
                    }
                },
                onTrackerSnapshotCb = { snapshotJson ->
                    if (snapshotJson.length <= PerfBudget.MAX_BRIDGE_PAYLOAD_BYTES) {
                        val nowMs = System.currentTimeMillis()
                        val prevMs = lastSnapshotAtMs.get()
                        if (nowMs - prevMs >= 700L && lastSnapshotAtMs.compareAndSet(prevMs, nowMs)) {
                            val snapUrl = try {
                                JSONObject(snapshotJson).optString("url", "")
                            } catch (_: Exception) { "" }
                            val snapReg = DomainUtils.getRegistrableDomain(DomainUtils.extractHost(snapUrl))
                            val curReg = DomainUtils.getRegistrableDomain(DomainUtils.extractHost(currentBrowserUrl))
                            val bmReg = activeBookmarkId?.let { storage.getBookmarkById(it)?.domain }
                                ?.let { DomainUtils.getRegistrableDomain(it) } ?: ""
                            val domainOk = snapReg.isNotEmpty() &&
                                (snapReg == curReg || (bmReg.isNotEmpty() && snapReg == bmReg))
                            if (domainOk && (snapUrl.startsWith("http://") || snapUrl.startsWith("https://"))) {
                                runOnUiThread {
                                    if (snapUrl != currentBrowserUrl && snapReg == curReg) {
                                        currentBrowserUrl = snapUrl
                                        if (activeBookmarkId != null) {
                                            trackerCoordinator.bumpNavigationGeneration()
                                        }
                                        updateToolbarState(snapUrl, currentPageTitle)
                                    }
                                    val gen = trackerCoordinator.getCurrentGeneration()
                                    trackerCoordinator.handleSnapshotAsync(
                                        snapshotJson = snapshotJson,
                                        activeBookmarkId = activeBookmarkId,
                                        expectedGen = gen,
                                        callbacks = trackerHostCallbacks
                                    )
                                }
                            }
                        }
                    }
                },
                onRuleValidationResultCb = { reqId, resultJson ->
                    trackerCoordinator.onRuleValidationResult(reqId, resultJson)
                }
            ),
            "OpenReelBridge"
        )

        browserWebView.setFindListener { activeMatchOrdinal, numberOfMatches, _ ->
            runOnUiThread {
                val display = if (numberOfMatches > 0) "${activeMatchOrdinal + 1}/$numberOfMatches" else "0/0"
                txtFindMatches.text = display
            }
        }

        browserWebView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            runOnUiThread {
                val filename = URLUtil.guessFileName(url, contentDisposition, mimeType)
                val host = DomainUtils.extractHost(url)
                if (storage.isAdBlockEnabledForDomain(DomainUtils.extractHost(currentBrowserUrl)) &&
                    filterEngine.isHostBlocked(host)
                ) {
                    incrementAdsBlocked(1, host)
                    showThrottledToast("Blocked ad download")
                    return@runOnUiThread
                }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Download File")
                    .setMessage("Download \"$filename\" from $host?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Download") { _, _ ->
                        startSafeDownload(url, userAgent, contentDisposition, mimeType, filename)
                    }
                    .show()
            }
        }

        browserWebView.webViewClient = object : WebViewClient() {

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val reqUrl = request?.url?.toString() ?: return null
                if (!reqUrl.startsWith("http://") && !reqUrl.startsWith("https://")) return null
                val headers = request.requestHeaders
                if (headers != null && (headers.containsKey("Range") || headers.containsKey("range"))) return null
                val accept = headers?.get("Accept") ?: headers?.get("accept") ?: ""
                if (accept.startsWith("video/") || accept.startsWith("audio/") ||
                    accept.contains("text/vtt") || accept.contains("application/x-mpegURL") ||
                    accept.contains("application/vnd.apple.mpegurl")
                ) return null
                val lowerPath = reqUrl.substringBefore('?').lowercase()
                if (lowerPath.endsWith(".mp4") || lowerPath.endsWith(".m4v") ||
                    lowerPath.endsWith(".webm") || lowerPath.endsWith(".mov") ||
                    lowerPath.endsWith(".m3u8") || lowerPath.endsWith(".mpd") ||
                    lowerPath.endsWith(".ts") || lowerPath.endsWith(".m4s") ||
                    lowerPath.endsWith(".mp3") || lowerPath.endsWith(".m4a") ||
                    lowerPath.endsWith(".aac") || lowerPath.endsWith(".ogg") ||
                    lowerPath.endsWith(".vtt") || lowerPath.endsWith(".srt")
                ) return null
                val pageUrl = currentBrowserUrl
                val pageHost = DomainUtils.extractHost(pageUrl)

                if (!storage.isAdBlockEnabledForDomain(pageHost)) {
                    return null
                }

                val isMain = request.isForMainFrame
                val isUserSite = storage.isUserAddedDomain(reqUrl)
                val blocked = filterEngine.shouldBlockRequest(reqUrl, pageUrl, isMain, isUserSite)
                if (blocked) {
                    val host = DomainUtils.extractHost(reqUrl)
                    incrementAdsBlocked(1, host)
                    return empty204Response()
                }
                return null
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val reqUrl = request?.url?.toString() ?: return false

                // 1. Block external app schemes & Play Store escapes
                if (DomainUtils.isBlockedExternalScheme(reqUrl)) {
                    incrementAdsBlocked(1, DomainUtils.extractHost(reqUrl))
                    showThrottledToast("Blocked external app redirect")
                    return true
                }

                val pageHost = DomainUtils.extractHost(currentBrowserUrl)
                val adBlockOn = storage.isAdBlockEnabledForDomain(pageHost)
                if (!adBlockOn) return false

                val targetHost = DomainUtils.extractHost(reqUrl)
                val targetReg = DomainUtils.getRegistrableDomain(targetHost)
                val pageReg = DomainUtils.getRegistrableDomain(pageHost)

                // 2. Always block navigation to known ad/popunder hosts
                if (filterEngine.isHostBlocked(targetHost) && !storage.isUserAddedDomain(reqUrl)) {
                    incrementAdsBlocked(1, targetHost)
                    showThrottledToast("Blocked ad redirect")
                    return true
                }

                // 3. Block ungestured cross-domain redirect chains unless auth-safe or user-added site
                val hasGesture = request.hasGesture()
                if (!hasGesture &&
                    pageReg.isNotEmpty() &&
                    targetReg.isNotEmpty() &&
                    targetReg != pageReg &&
                    !DomainUtils.isAuthSafeDomain(targetHost) &&
                    !storage.isUserAddedDomain(reqUrl)
                ) {
                    incrementAdsBlocked(1, targetHost)
                    showThrottledToast("Blocked cross-domain redirect")
                    return true
                }

                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (url.isNullOrBlank()) return
                errorOverlay.visibility = View.GONE
                txtTrackerStatus.visibility = View.GONE
                currentBrowserUrl = url
                currentPageCover = ""
                trackerCoordinator.bumpNavigationGeneration()
                trackerCoordinator.clearLastSnapshot()
                updateToolbarState(url, view?.title ?: "")
                injectShieldScript(view, url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (url.isNullOrBlank()) return
                currentBrowserUrl = url
                val title = view?.title?.takeIf { it.isNotBlank() && it != url } ?: DomainUtils.extractHost(url)
                currentPageTitle = title
                updateToolbarState(url, title)
                injectShieldScript(view, url)

                // Resume playback position if opened from a bookmark with saved position
                val bId = activeBookmarkId
                if (bId != null) {
                    val bm = storage.getBookmarkById(bId)
                    if (bm != null && bm.url.equals(url, ignoreCase = true) && bm.playbackPosition > 5.0) {
                        view?.evaluateJavascript(
                            "if(window.__openReelSeekVideo){window.__openReelSeekVideo(${bm.playbackPosition});}",
                            null
                        )
                    }
                }

            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    val desc = error?.description?.toString() ?: "Unable to load page"
                    txtErrorMessage.text = desc
                    errorOverlay.visibility = View.VISIBLE
                }
            }
        }

        browserWebView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress in 1..99) {
                    if (browserProgress.visibility != View.VISIBLE) browserProgress.visibility = View.VISIBLE
                    if (kotlin.math.abs(browserProgress.progress - newProgress) >= 2) {
                        browserProgress.progress = newProgress
                    }
                } else if (browserProgress.visibility != View.GONE) {
                    browserProgress.visibility = View.GONE
                }
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) {
                    currentPageTitle = title
                    updateToolbarState(currentBrowserUrl, title)
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                // Always refuse popups / popunders
                incrementAdsBlocked(1, null)
                showThrottledToast("Blocked popup window")
                return false
            }

            override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                result?.cancel()
                return true
            }

            override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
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

            override fun onJsBeforeUnload(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                result?.confirm()
                return true
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                request?.deny()
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                callback?.invoke(origin, false, false)
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback
                return try {
                    val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                    }
                    @Suppress("DEPRECATION")
                    startActivityForResult(intent, REQ_FILE_CHOOSER)
                    true
                } catch (_: Exception) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null) return
                if (customView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback
                fullscreenContainer.removeAllViews()
                fullscreenContainer.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                fullscreenContainer.visibility = View.VISIBLE
                browserContainer.visibility = View.GONE
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                setSystemBarsVisible(false)
            }

            override fun onHideCustomView() {
                exitFullscreenVideo()
            }
        }
    }

    private fun setupToolbarListeners() {
        btnCloseBrowser.setOnClickListener { closeBrowser() }
        btnBack.setOnClickListener {
            if (browserWebView.canGoBack()) browserWebView.goBack()
        }
        btnForward.setOnClickListener {
            if (browserWebView.canGoForward()) browserWebView.goForward()
        }
        btnReload.setOnClickListener {
            errorOverlay.visibility = View.GONE
            browserWebView.reload()
        }
        btnRetryLoad.setOnClickListener {
            errorOverlay.visibility = View.GONE
            browserWebView.reload()
        }

        btnAdsBadge.setOnClickListener {
            val host = DomainUtils.extractHost(currentBrowserUrl)
            val enabled = storage.isAdBlockEnabledForDomain(host)
            val status = if (enabled) "Shield ON" else "Shield OFF"
            Toast.makeText(
                this,
                "$status • Ads blocked this session: ${sessionAdsBlocked.get()}",
                Toast.LENGTH_SHORT
            ).show()
        }

        btnBookmark.setOnClickListener {
            if (currentBrowserUrl.isBlank()) return@setOnClickListener
            val existing = storage.findBookmarkByUrl(currentBrowserUrl)
            if (existing != null) {
                activeBookmarkId = existing.id
                Toast.makeText(this, "Already in Library", Toast.LENGTH_SHORT).show()
                updateToolbarState(currentBrowserUrl, currentPageTitle)
                injectShieldScript(browserWebView, currentBrowserUrl)
            } else {
                val created = storage.addOrUpdateBookmark(
                    url = currentBrowserUrl,
                    title = currentPageTitle,
                    coverUrl = currentPageCover
                )
                activeBookmarkId = created.id
                Toast.makeText(this, "Saved to Library (Auto-track ON)", Toast.LENGTH_SHORT).show()
                updateToolbarState(currentBrowserUrl, currentPageTitle)
                injectShieldScript(browserWebView, currentBrowserUrl)
                notifyUiStateChanged()
            }
        }

        btnUpdateBookmark.setOnClickListener {
            val bId = activeBookmarkId ?: return@setOnClickListener
            if (currentBrowserUrl.isBlank()) return@setOnClickListener
            storage.trackBookmarkNavigation(
                bookmarkId = bId,
                newUrl = currentBrowserUrl,
                newTitle = currentPageTitle,
                newCoverUrl = currentPageCover,
                forceManual = true
            )
            Toast.makeText(this, "Bookmark updated to current page", Toast.LENGTH_SHORT).show()
            notifyUiStateChanged()
        }

        btnOverflow.setOnClickListener { showOverflowMenu(it) }

        btnFindClose.setOnClickListener { closeFindInPage() }
        btnFindNext.setOnClickListener { browserWebView.findNext(true) }
        btnFindPrev.setOnClickListener { browserWebView.findNext(false) }
        edtFindQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val q = s?.toString().orEmpty()
                if (q.isEmpty()) {
                    browserWebView.clearMatches()
                    txtFindMatches.text = "0/0"
                } else {
                    browserWebView.findAllAsync(q)
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        edtFindQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                browserWebView.findNext(true)
                true
            } else false
        }
    }

    private fun showOverflowMenu(anchor: View) {
        val wrapper = ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault)
        val popup = PopupMenu(wrapper, anchor)
        val host = DomainUtils.extractHost(currentBrowserUrl)
        val reg = DomainUtils.getRegistrableDomain(host)
        val siteAdBlockOn = storage.isAdBlockEnabledForDomain(host)

        popup.menu.add(0, 1, 0, if (desktopMode) "Switch to Mobile Site" else "Switch to Desktop Site")
        popup.menu.add(0, 2, 1, "Find in Page")
        popup.menu.add(0, 3, 2, if (siteAdBlockOn) "Disable Ad-Block for $reg" else "Enable Ad-Block for $reg")
        popup.menu.add(0, 4, 3, "Report Ad on This Page")
        val fixItem = popup.menu.add(0, 9, 4, "✦ Fix Tracking with AI")
        fixItem.isEnabled = secretKeyStore.hasKey()
        val hasRule = storage.getLearnedRules().any { it.domain.equals(reg, ignoreCase = true) }
        if (hasRule) {
            popup.menu.add(0, 10, 5, "Forget Rule for $reg")
        }
        popup.menu.add(0, 5, 6, "Share Link")
        popup.menu.add(0, 6, 7, "Copy Link")
        popup.menu.add(0, 7, 8, "Clear Data for $reg")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            popup.menu.add(0, 8, 9, "Picture-in-Picture")
        }

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    desktopMode = !desktopMode
                    browserWebView.settings.userAgentString = if (desktopMode) DESKTOP_UA else MOBILE_UA
                    browserWebView.reload()
                    Toast.makeText(this, if (desktopMode) "Desktop mode ON" else "Mobile mode ON", Toast.LENGTH_SHORT).show()
                }
                2 -> {
                    findInPageBar.visibility = View.VISIBLE
                    edtFindQuery.requestFocus()
                }
                3 -> {
                    val nowEnabled = storage.toggleAdBlockForDomain(host)
                    Toast.makeText(
                        this,
                        if (nowEnabled) "Ad-Block enabled for $reg" else "Ad-Block paused for $reg",
                        Toast.LENGTH_SHORT
                    ).show()
                    notifyUiStateChanged()
                    browserWebView.reload()
                }
                4 -> reportAdOnCurrentPage()
                5 -> shareCurrentLink()
                6 -> copyTextToClipboard("URL", currentBrowserUrl)
                7 -> clearSiteData(currentBrowserUrl)
                8 -> enterPiPModeIfSupported()
                9 -> triggerBrowserFixWithAi()
                10 -> {
                    storage.deleteLearnedRulesByDomain(reg)
                    trackerCoordinator.forgetDomain(reg)
                    Toast.makeText(this, "Forgot rule for $reg", Toast.LENGTH_SHORT).show()
                    notifyUiAiStatus()
                }
            }
            true
        }
        popup.show()
    }

    private fun triggerBrowserFixWithAi() {
        val url = currentBrowserUrl
        if (url.isBlank()) return
        if (!secretKeyStore.hasKey()) {
            Toast.makeText(this, "Add a Gemini API key in Settings → AI Tracker", Toast.LENGTH_SHORT).show()
            return
        }
        // Trigger a fresh snapshot first if needed, then run manual AI fix
        browserWebView.evaluateJavascript(
            "if(window.__openReelCollectAndSend){window.__openReelCollectAndSend('manual');}",
            null
        )
        browserWebView.postDelayed({
            val bId = activeBookmarkId ?: storage.findBookmarkByUrl(url)?.id
            trackerCoordinator.manualFixWithAiAsync(
                bookmarkId = bId,
                url = url,
                snapshotOverride = null,
                commitToBookmark = bId != null,
                callbacks = trackerHostCallbacks
            ) { outcome ->
                if (outcome.ok) {
                    val shortTitle = outcome.title.take(32)
                    val msg = if (outcome.episodeLabel.isNotBlank()) {
                        "✦ Updated: $shortTitle · ${outcome.episodeLabel}"
                    } else {
                        "✦ Updated: $shortTitle"
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    if (outcome.title.isNotBlank()) {
                        currentPageTitle = outcome.title
                        updateToolbarState(url, outcome.title)
                    }
                    notifyUiStateChanged()
                } else {
                    Toast.makeText(this, outcome.message.ifBlank { "Gemini didn't answer — try again" }, Toast.LENGTH_SHORT).show()
                }
                notifyUiAiStatus()
            }
        }, 350L)
    }

    private fun reportAdOnCurrentPage() {
        val url = currentBrowserUrl
        if (url.isBlank()) return
        val hostsSnapshot = synchronized(sessionBlockedHosts) { sessionBlockedHosts.toList() }
        browserWebView.evaluateJavascript(
            "(function(){ return window.__openReelCollectAdSnapshot ? window.__openReelCollectAdSnapshot() : '[]'; })()"
        ) { raw ->
            val elements = mutableListOf<String>()
            try {
                val unquoted = if (raw != null && raw.startsWith("\"") && raw.endsWith("\"")) {
                    JSONObject("{\"v\":$raw}").optString("v", "[]")
                } else {
                    raw ?: "[]"
                }
                val arr = JSONArray(unquoted)
                for (i in 0 until arr.length()) {
                    elements.add(arr.optString(i))
                }
            } catch (_: Exception) {
            }
            storage.addAdReport(url, hostsSnapshot, elements)
            Toast.makeText(this, "Ad report saved to Settings → Ad Reports", Toast.LENGTH_SHORT).show()
            notifyUiStateChanged()
        }
    }

    private fun shareCurrentLink() {
        if (currentBrowserUrl.isBlank()) return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, currentPageTitle)
            putExtra(Intent.EXTRA_TEXT, currentBrowserUrl)
        }
        startActivity(Intent.createChooser(intent, "Share link"))
    }

    private fun copyTextToClipboard(label: String, text: String) {
        if (text.isBlank()) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun readClipboardText(): String {
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip ?: return ""
            if (clip.itemCount > 0) clip.getItemAt(0).coerceToText(this)?.toString()?.trim().orEmpty() else ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun clearSiteData(url: String) {
        val host = DomainUtils.extractHost(url)
        val reg = DomainUtils.getRegistrableDomain(host)
        if (host.isEmpty()) return
        try {
            val origin = if (url.startsWith("http://")) "http://$host" else "https://$host"
            WebStorage.getInstance().deleteOrigin(origin)
            val cm = CookieManager.getInstance()
            val cookies = cm.getCookie(url)
            if (!cookies.isNullOrBlank()) {
                for (part in cookies.split(';')) {
                    val name = part.substringBefore('=').trim()
                    if (name.isNotEmpty()) {
                        cm.setCookie(url, "$name=; Max-Age=0; path=/")
                        cm.setCookie("https://$reg", "$name=; Max-Age=0; domain=.$reg; path=/")
                    }
                }
                cm.flush()
            }
            Toast.makeText(this, "Cleared site data for $reg", Toast.LENGTH_SHORT).show()
            browserWebView.reload()
        } catch (_: Exception) {
        }
    }

    private fun startSafeDownload(
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String,
        filename: String
    ) {
        try {
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val req = DownloadManager.Request(Uri.parse(url)).apply {
                setMimeType(mimeType)
                addRequestHeader("User-Agent", userAgent)
                val cookies = CookieManager.getInstance().getCookie(url)
                if (!cookies.isNullOrBlank()) addRequestHeader("Cookie", cookies)
                setTitle(filename)
                setDescription("Downloading via OpenReel")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)
            }
            dm.enqueue(req)
            Toast.makeText(this, "Downloading $filename...", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, "Download failed to start", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openBrowser(rawUrl: String, bookmarkId: String?) {
        val url = StorageManager.normalizeUrl(rawUrl)
        activeBookmarkId = bookmarkId
        currentBrowserUrl = url
        currentPageTitle = DomainUtils.extractHost(url)
        currentPageCover = ""
        sessionAdsBlocked.set(0)
        sessionBlockedHosts.clear()
        txtAdsBlocked.text = "0"
        errorOverlay.visibility = View.GONE
        txtTrackerStatus.visibility = View.GONE
        closeFindInPage()

        trackerCoordinator.bumpNavigationGeneration()
        trackerCoordinator.clearLastSnapshot()

        desktopMode = storage.getSettings().desktopModeDefault
        browserWebView.settings.userAgentString = if (desktopMode) DESKTOP_UA else MOBILE_UA

        storage.touchSiteVisit(url)
        browserContainer.visibility = View.VISIBLE
        uiWebView.visibility = View.GONE
        updateToolbarState(url, currentPageTitle)
        browserWebView.onResume()
        browserWebView.loadUrl(url)
    }

    private fun closeBrowser() {
        exitFullscreenVideo()
        closeFindInPage()
        txtTrackerStatus.visibility = View.GONE
        trackerCoordinator.bumpNavigationGeneration()
        trackerCoordinator.clearLastSnapshot()
        try { browserWebView.onPause() } catch (_: Exception) {}
        browserWebView.stopLoading()
        browserWebView.loadUrl("about:blank")
        browserWebView.clearHistory()
        browserContainer.visibility = View.GONE
        uiWebView.visibility = View.VISIBLE
        activeBookmarkId = null
        currentBrowserUrl = ""
        CookieManager.getInstance().flush()
        uiStateDirty = false
        uiAiDirty = false
        notifyUiStateChanged(force = true)
        notifyUiAiStatus(force = true)
    }

    private fun closeFindInPage() {
        findInPageBar.visibility = View.GONE
        edtFindQuery.setText("")
        browserWebView.clearMatches()
        txtFindMatches.text = "0/0"
    }

    private fun handlePageMetadataUpdate(url: String, title: String, coverUrl: String) {
        if (url.isBlank() || (!url.startsWith("http://") && !url.startsWith("https://"))) return
        val urlReg = DomainUtils.getRegistrableDomain(DomainUtils.extractHost(url))
        val curReg = DomainUtils.getRegistrableDomain(DomainUtils.extractHost(currentBrowserUrl))
        if (urlReg.isEmpty() || (curReg.isNotEmpty() && urlReg != curReg)) return
        val host = DomainUtils.extractHost(url)
        val cleanTitle = title.trim().take(200)
        val cleanCover = if (HeuristicExtractor.isSaneCoverUrl(coverUrl) &&
            !Regex("(?i)(favicon|apple-touch-icon|/icon|logo)").containsMatchIn(coverUrl)
        ) coverUrl else ""
        if (activeBookmarkId != null) {
            // Tracked pages: coordinator owns bookmark/history writes. Toolbar only.
            currentBrowserUrl = url
            if (cleanTitle.isNotBlank() && HeuristicExtractor.isSaneTitle(cleanTitle, "", host)) {
                currentPageTitle = cleanTitle
            }
            if (cleanCover.isNotBlank()) currentPageCover = cleanCover
            updateToolbarState(url, currentPageTitle)
            return
        }
        currentBrowserUrl = url
        if (cleanTitle.isNotBlank()) currentPageTitle = cleanTitle
        if (cleanCover.isNotBlank()) currentPageCover = cleanCover
        updateToolbarState(url, currentPageTitle)
        val histTitle = if (HeuristicExtractor.isSaneTitle(currentPageTitle, "", host)) currentPageTitle else host
        storage.recordHistory(url, histTitle, currentPageCover)
    }

    private fun updateToolbarState(url: String, title: String) {
        val host = DomainUtils.extractHost(url)
        txtPageTitle.text = title.ifBlank { host }
        txtPageDomain.text = host
        btnBack.alpha = if (browserWebView.canGoBack()) 1.0f else 0.35f
        btnForward.alpha = if (browserWebView.canGoForward()) 1.0f else 0.35f

        val isBookmarked = activeBookmarkId != null || storage.findBookmarkByUrl(url) != null
        btnBookmark.setImageResource(
            if (isBookmarked) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark_outline
        )
        btnUpdateBookmark.visibility = if (activeBookmarkId != null) View.VISIBLE else View.GONE
    }

    private fun injectShieldScript(view: WebView?, url: String) {
        if (view == null || !url.startsWith("http")) return
        val host = DomainUtils.extractHost(url)
        val enabled = storage.isAdBlockEnabledForDomain(host)
        val selectors = if (enabled) filterEngine.getCosmeticSelectorsForHost(host) else emptyList()
        val scriptlets = if (enabled) filterEngine.getScriptletsForHost(host) else emptyList()
        val bm = activeBookmarkId?.let { storage.getBookmarkById(it) }
        val pageReg = DomainUtils.getRegistrableDomain(host)
        val bmReg = bm?.domain?.let { DomainUtils.getRegistrableDomain(it) } ?: ""
        val isTracked = bm != null && bm.autoTrack && (bmReg.isEmpty() || bmReg == pageReg)
        val ruleFieldsJson = if (isTracked) {
            storage.findLearnedRule(RuleEngine.buildRuleKey(url))?.fieldsJson
        } else null
        val cacheKey = host + "|" + enabled + "|" + isTracked + "|" +
            selectors.size + "|" + (selectors.firstOrNull() ?: "") + "|" +
            scriptlets.size + "|" + (ruleFieldsJson?.hashCode() ?: 0)
        val js = if (cacheKey == cachedShieldKey && cachedShieldScript.isNotEmpty()) {
            cachedShieldScript
        } else {
            CosmeticScriptBuilder.buildEarlyShieldScript(
                selectors = selectors,
                scriptlets = scriptlets,
                adBlockEnabled = enabled,
                isTrackedPage = isTracked,
                learnedRuleFieldsJson = ruleFieldsJson
            ).also { cachedShieldKey = cacheKey; cachedShieldScript = it }
        }
        view.evaluateJavascript(js, null)
    }

    private fun incrementAdsBlocked(delta: Int, host: String?) {
        val total = sessionAdsBlocked.addAndGet(delta)
        if (!host.isNullOrBlank()) {
            synchronized(sessionBlockedHosts) {
                if (sessionBlockedHosts.size < 100) sessionBlockedHosts.add(host)
            }
        }
        val nowMs = System.currentTimeMillis()
        val prevMs = lastAdsUiAtMs.get()
        if (nowMs - prevMs >= 500L && lastAdsUiAtMs.compareAndSet(prevMs, nowMs)) {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) txtAdsBlocked.text = sessionAdsBlocked.get().toString()
            }
        }
    }

    private fun showThrottledToast(msg: String) {
        val now = System.currentTimeMillis()
        if (now - lastToastTime < 2200L) return
        lastToastTime = now
        runOnUiThread {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun empty204Response(): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "utf-8",
            204,
            "No Content",
            mapOf("Access-Control-Allow-Origin" to "*"),
            ByteArrayInputStream(ByteArray(0))
        )
    }

    private fun exitFullscreenVideo() {
        if (customView == null) return
        fullscreenContainer.removeAllViews()
        fullscreenContainer.visibility = View.GONE
        if (currentBrowserUrl.isNotEmpty()) {
            browserContainer.visibility = View.VISIBLE
        }
        customViewCallback?.onCustomViewHidden()
        customView = null
        customViewCallback = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        setSystemBarsVisible(true)
    }

    private fun setSystemBarsVisible(visible: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (visible) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun enterPiPModeIfSupported() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && (browserContainer.visibility == View.VISIBLE || customView != null)) {
            try {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .build()
                enterPictureInPictureMode(params)
            } catch (_: Exception) {
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (customView != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            enterPiPModeIfSupported()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            browserToolbar.visibility = View.GONE
            findInPageBar.visibility = View.GONE
            txtTrackerStatus.visibility = View.GONE
        } else if (customView == null) {
            browserToolbar.visibility = View.VISIBLE
            if (txtTrackerStatus.text.isNotBlank() && browserContainer.visibility == View.VISIBLE) {
                txtTrackerStatus.visibility = View.VISIBLE
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (customView != null) {
            exitFullscreenVideo()
            return
        }
        if (browserContainer.visibility == View.VISIBLE) {
            if (findInPageBar.visibility == View.VISIBLE) {
                closeFindInPage()
                return
            }
            if (browserWebView.canGoBack()) {
                browserWebView.goBack()
            } else {
                closeBrowser()
            }
            return
        }
        uiWebView.evaluateJavascript(
            "(function(){ return window.__openReelHandleBack ? window.__openReelHandleBack() : false; })()"
        ) { result ->
            if (result != "true") {
                @Suppress("DEPRECATION")
                super.onBackPressed()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_FILE_CHOOSER -> {
                val results: Array<Uri>? = if (resultCode == RESULT_OK && data != null) {
                    val clip = data.clipData
                    if (clip != null) {
                        Array(clip.itemCount) { i -> clip.getItemAt(i).uri }
                    } else {
                        data.data?.let { arrayOf(it) }
                    }
                } else null
                filePathCallback?.onReceiveValue(results)
                filePathCallback = null
            }
            REQ_EXPORT_BACKUP -> {
                val uri = data?.data
                if (resultCode == RESULT_OK && uri != null) {
                    ioExecutor.execute {
                        try {
                            val payload = storage.exportBackupJson()
                            val payloadBytes = payload.toByteArray(Charsets.UTF_8)
                            val outStream = contentResolver.openOutputStream(uri, "wt")
                                ?: throw IllegalStateException("No output stream")
                            outStream.use { out ->
                                out.write(payloadBytes)
                                out.flush()
                            }
                            val readBack = contentResolver.openInputStream(uri)?.use { input ->
                                val baos = ByteArrayOutputStream()
                                val buf = ByteArray(8192)
                                var total = 0
                                while (true) {
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    total += n
                                    if (total > PerfBudget.MAX_BACKUP_IMPORT_BYTES) break
                                    baos.write(buf, 0, n)
                                }
                                String(baos.toByteArray(), Charsets.UTF_8)
                            }
                            val verified = !readBack.isNullOrBlank() && readBack == payload && try {
                                val parsed = JSONObject(readBack)
                                parsed.has("sites") && parsed.has("bookmarks")
                            } catch (_: Exception) {
                                false
                            }
                            if (verified) {
                                storage.recordExportSuccess()
                                val obj = JSONObject(payload)
                                val sitesN = obj.optJSONArray("sites")?.length() ?: 0
                                val catsN = obj.optJSONArray("categories")?.length() ?: 0
                                runOnUiThread {
                                    Toast.makeText(
                                        this,
                                        "Backup saved: $sitesN sites, $catsN categories",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    notifyUiStateChanged()
                                }
                            } else {
                                runOnUiThread {
                                    Toast.makeText(this, "Backup verification failed — please try exporting again.", Toast.LENGTH_LONG).show()
                                }
                            }
                        } catch (_: Exception) {
                            runOnUiThread {
                                Toast.makeText(this, "Failed to export backup", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
            REQ_IMPORT_BACKUP -> {
                val uri = data?.data
                if (resultCode == RESULT_OK && uri != null) {
                    ioExecutor.execute {
                        try {
                            val inStream = contentResolver.openInputStream(uri)
                            if (inStream == null) {
                                runOnUiThread {
                                    Toast.makeText(this, "Could not open backup file.", Toast.LENGTH_LONG).show()
                                }
                                return@execute
                            }
                            val bytes = inStream.use { input ->
                                val baos = ByteArrayOutputStream()
                                val buf = ByteArray(8192)
                                var total = 0L
                                while (true) {
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    total += n
                                    if (total > PerfBudget.MAX_BACKUP_IMPORT_BYTES) {
                                        return@use null
                                    }
                                    baos.write(buf, 0, n)
                                }
                                baos.toByteArray()
                            }
                            if (bytes == null) {
                                runOnUiThread {
                                    Toast.makeText(this, "Backup file is too large (max 25 MB).", Toast.LENGTH_LONG).show()
                                }
                                return@execute
                            }
                            val json = String(bytes, Charsets.UTF_8)
                            val preview = storage.stageBackupImport(json, bytes.size.toLong())
                            runOnUiThread {
                                val quoted = JSONObject.quote(preview.toJson().toString())
                                uiWebView.evaluateJavascript(
                                    "if(window.onNativeImportPreview){window.onNativeImportPreview($quoted);}",
                                    null
                                )
                            }
                        } catch (_: Exception) {
                            runOnUiThread {
                                Toast.makeText(this, "Failed to read backup file", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
            REQ_PICK_COVER -> {
                val uri = data?.data
                if (resultCode == RESULT_OK && uri != null && pendingCoverBookmarkId.isNotEmpty()) {
                    val targetId = pendingCoverBookmarkId
                    ioExecutor.execute {
                        val dataUri = decodeAndDownscaleCover(uri)
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            if (dataUri != null) {
                                val patch = JSONObject().apply {
                                    put("coverUrl", dataUri)
                                    put("coverPinned", true)
                                }
                                storage.editBookmark(targetId, patch)
                                notifyUiStateChanged(force = true)
                                Toast.makeText(this, "Cover updated", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(this, "Could not load image", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                pendingCoverBookmarkId = ""
            }
        }
    }

    private fun decodeAndDownscaleCover(uri: Uri): String? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val maxDim = 340
            var sample = 1
            while (bounds.outWidth / sample > maxDim * 2 || bounds.outHeight / sample > maxDim * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return null
            val scale = minOf(maxDim.toFloat() / bmp.width, (maxDim * 1.5f) / bmp.height, 1f)
            val targetW = (bmp.width * scale).toInt().coerceAtLeast(1)
            val targetH = (bmp.height * scale).toInt().coerceAtLeast(1)
            val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp, targetW, targetH, true) else bmp
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 78, baos)
            if (scaled !== bmp) scaled.recycle()
            bmp.recycle()
            val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
            "data:image/jpeg;base64,$b64"
        } catch (_: Exception) {
            null
        }
    }

    private fun notifyUiStateChanged(force: Boolean = false) {
        if (!force && browserContainer.visibility == View.VISIBLE) {
            uiStateDirty = true
            return
        }
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            uiWebView.evaluateJavascript(
                "if(window.onNativeStateUpdated){window.onNativeStateUpdated();}",
                null
            )
        }
    }

    private fun notifyUiFilterStatus() {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            uiWebView.evaluateJavascript(
                "if(window.onNativeFilterStatusUpdated){window.onNativeFilterStatusUpdated();}",
                null
            )
        }
    }

    private fun notifyUiAiStatus(force: Boolean = false) {
        if (!force && browserContainer.visibility == View.VISIBLE) {
            uiAiDirty = true
            return
        }
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            uiWebView.evaluateJavascript(
                "if(window.onNativeAiStatusUpdated){window.onNativeAiStatusUpdated();}",
                null
            )
        }
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || !isInPictureInPictureMode) {
            if (browserContainer.visibility == View.VISIBLE || customView != null) {
                try { browserWebView.onPause() } catch (_: Exception) {}
            }
            try { uiWebView.onPause() } catch (_: Exception) {}
        }
    }

    override fun onResume() {
        super.onResume()
        try { uiWebView.onResume() } catch (_: Exception) {}
        if (browserContainer.visibility == View.VISIBLE || customView != null) {
            browserWebView.onResume()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            cachedShieldScript = ""
            cachedShieldKey = ""
        }
    }

    override fun onDestroy() {
        try { ioExecutor.shutdownNow() } catch (_: Exception) {}
        try { trackerCoordinator.shutdown() } catch (_: Exception) {}
        try { geminiClient.shutdown() } catch (_: Exception) {}
        try {
            browserWebView.stopLoading()
            browserWebView.removeJavascriptInterface("OpenReelBridge")
            (browserWebView.parent as? ViewGroup)?.removeView(browserWebView)
            browserWebView.destroy()
        } catch (_: Exception) {}
        try {
            uiWebView.stopLoading()
            uiWebView.removeJavascriptInterface("OpenReelNative")
            (uiWebView.parent as? ViewGroup)?.removeView(uiWebView)
            uiWebView.destroy()
        } catch (_: Exception) {}
        super.onDestroy()
    }

    inner class AppUiBridge {
        @JavascriptInterface
        fun getState(): String = storage.getStateJson()

        @JavascriptInterface
        fun getFilterStatus(): String = filterListManager.getStatusJson().toString()

        @JavascriptInterface
        fun getAiStatus(): String = trackerCoordinator.buildAiStatusJson().toString()

        @JavascriptInterface
        fun openUrl(url: String, bookmarkId: String) {
            runOnUiThread {
                openBrowser(url, bookmarkId.takeIf { it.isNotBlank() })
            }
        }

        @JavascriptInterface
        fun addSite(url: String, name: String): String {
            val item = storage.addSite(url, name)
            return item.toJson().toString()
        }

        @JavascriptInterface
        fun updateSite(id: String, name: String, url: String): Boolean {
            return storage.updateSite(id, name, url)
        }

        @JavascriptInterface
        fun deleteSite(id: String): Boolean {
            return storage.deleteSite(id)
        }

        @JavascriptInterface
        fun editBookmark(id: String, patchJson: String): Boolean {
            return try {
                storage.editBookmark(id, JSONObject(patchJson)) != null
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun deleteBookmark(id: String): Boolean {
            return storage.deleteBookmark(id)
        }

        @JavascriptInterface
        fun pickCoverFromGallery(bookmarkId: String) {
            runOnUiThread {
                pendingCoverBookmarkId = bookmarkId
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                }
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQ_PICK_COVER)
            }
        }

        @JavascriptInterface
        fun addCategory(name: String): String {
            return storage.addCategory(name).toJson().toString()
        }

        @JavascriptInterface
        fun renameCategory(id: String, name: String): Boolean {
            return storage.renameCategory(id, name)
        }

        @JavascriptInterface
        fun deleteCategory(id: String): Boolean {
            return storage.deleteCategory(id)
        }

        @JavascriptInterface
        fun deleteHistory(id: String): Boolean {
            return storage.deleteHistoryEntry(id)
        }

        @JavascriptInterface
        fun clearHistory() {
            storage.clearHistory()
        }

        @JavascriptInterface
        fun updateSettings(patchJson: String): String {
            return try {
                storage.updateSettings(JSONObject(patchJson)).toJson().toString()
            } catch (_: Exception) {
                storage.getSettings().toJson().toString()
            }
        }

        @JavascriptInterface
        fun toggleDomainAdBlock(domain: String): Boolean {
            return storage.toggleAdBlockForDomain(domain)
        }

        @JavascriptInterface
        fun setFilterListEnabled(id: String, enabled: Boolean) {
            filterListManager.setListEnabled(id, enabled) {
                notifyUiFilterStatus()
            }
        }

        @JavascriptInterface
        fun updateFilterLists() {
            filterListManager.updateAllListsAsync { ok ->
                runOnUiThread {
                    Toast.makeText(
                        this@MainActivity,
                        if (ok) "Filter lists updated" else "Could not reach filter list servers",
                        Toast.LENGTH_SHORT
                    ).show()
                    notifyUiFilterStatus()
                }
            }
        }

        @JavascriptInterface
        fun clearAdReports() {
            storage.clearAdReports()
        }

        @JavascriptInterface
        fun copyText(text: String) {
            runOnUiThread { copyTextToClipboard("OpenReel", text) }
        }

        @JavascriptInterface
        fun pasteText(): String = readClipboardText()

        @JavascriptInterface
        fun testAndSaveAiKey(rawKey: String) {
            val opGen = keyOpGeneration.incrementAndGet()
            geminiClient.testKeyAsync(rawKey) { res ->
                if (keyOpGeneration.get() != opGen) return@testKeyAsync
                var effective = res
                if (res.valid) {
                    val saved = try { secretKeyStore.saveKey(rawKey.trim()) } catch (_: Exception) { false }
                    if (saved) {
                        storage.updateSettings(JSONObject().put("aiEnabled", true))
                    } else {
                        effective = res.copy(
                            valid = false,
                            message = "Key is valid but could not be saved securely on this device."
                        )
                    }
                }
                val res = effective
                val payload = JSONObject().apply {
                    put("valid", res.valid)
                    put("quotaExhausted", res.quotaExhausted)
                    put("errorKind", res.errorKind.name)
                    put("message", res.message)
                }
                val quoted = JSONObject.quote(payload.toString())
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    uiWebView.evaluateJavascript(
                        "if(window.onNativeAiKeyTestResult){window.onNativeAiKeyTestResult($quoted);}",
                        null
                    )
                    notifyUiStateChanged()
                    notifyUiAiStatus()
                }
            }
        }

        @JavascriptInterface
        fun removeAiKey() {
            keyOpGeneration.incrementAndGet()
            secretKeyStore.clearKey()
            geminiClient.setKeyState("none")
            storage.updateSettings(JSONObject().put("aiEnabled", false))
            notifyUiStateChanged()
            notifyUiAiStatus()
        }

        @JavascriptInterface
        fun forgetLearnedRule(domain: String) {
            storage.deleteLearnedRulesByDomain(domain)
            trackerCoordinator.forgetDomain(domain)
            notifyUiAiStatus(force = true)
        }

        @JavascriptInterface
        fun resetLearnedRules() {
            storage.resetAllLearnedRules()
            trackerCoordinator.resetAllCaches()
            notifyUiAiStatus(force = true)
        }

        @JavascriptInterface
        fun fixBookmarkWithAi(bookmarkId: String) {
            val bm = storage.getBookmarkById(bookmarkId)
            if (bm == null) {
                val err = JSONObject().put("ok", false).put("bookmarkId", bookmarkId).put("message", "Bookmark not found").toString()
                val q = JSONObject.quote(err)
                runOnUiThread {
                    uiWebView.evaluateJavascript("if(window.onNativeFixBookmarkResult){window.onNativeFixBookmarkResult($q);}", null)
                }
                return
            }
            val snap = trackerCoordinator.getLastSnapshot()?.takeIf {
                ExtractionCache.normalizeUrlKey(it.optString("url", "")) == ExtractionCache.normalizeUrlKey(bm.url)
            }
            trackerCoordinator.manualFixWithAiAsync(
                bookmarkId = bookmarkId,
                url = bm.url,
                snapshotOverride = snap,
                commitToBookmark = false,
                callbacks = trackerHostCallbacks
            ) { outcome ->
                val q = JSONObject.quote(outcome.toJson().toString())
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    uiWebView.evaluateJavascript(
                        "if(window.onNativeFixBookmarkResult){window.onNativeFixBookmarkResult($q);}",
                        null
                    )
                }
                notifyUiAiStatus(force = true)
            }
        }

        @JavascriptInterface
        fun hasPreImportBackup(): Boolean = storage.hasPreImportBackup()

        @JavascriptInterface
        fun restorePreImportBackup(): Boolean {
            val ok = storage.restorePreImportBackup()
            if (ok) {
                trackerCoordinator.resetAllCaches()
                notifyUiStateChanged(force = true)
                notifyUiAiStatus(force = true)
            }
            return ok
        }

        @JavascriptInterface
        fun confirmStagedImport(): String {
            val committed = storage.commitStagedImport()
            if (committed != null) trackerCoordinator.resetAllCaches()
            notifyUiStateChanged(force = true)
            notifyUiAiStatus(force = true)
            return (committed?.toJson() ?: JSONObject().put("ok", false)).toString()
        }

        @JavascriptInterface
        fun cancelStagedImport() {
            storage.cancelStagedImport()
        }

        @JavascriptInterface
        fun exportBackup() {
            runOnUiThread {
                val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, "openreel-backup-$date-v1.2.0.json")
                }
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQ_EXPORT_BACKUP)
            }
        }

        @JavascriptInterface
        fun importBackup() {
            runOnUiThread {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain"))
                }
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQ_IMPORT_BACKUP)
            }
        }
    }
}
