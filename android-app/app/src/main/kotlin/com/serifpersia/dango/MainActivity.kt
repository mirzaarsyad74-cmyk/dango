package com.serifpersia.dango

import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.util.Log
import android.util.Rational
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.ValueCallback
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.URLUtil
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.io.File
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    companion object {
        const val TAG = "DangoMain"
    }

    private var devMode = false
    private var startUrl = ""

    private lateinit var webView: WebView
    private lateinit var swipeRefreshLayout: DangoSwipeRefreshLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var statusText: TextView
    private lateinit var bootOverlay: View
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var fullscreenHudText: TextView
    private lateinit var verifyOverlay: View
    private lateinit var verifyStatusText: TextView
    private lateinit var verifyUseCookieBtn: Button
    private lateinit var verifyOpenBrowserBtn: Button
    private lateinit var verifyCloseBtn: Button
    private lateinit var verifyWebView: WebView
    private lateinit var shutdownOverlay: View
    private lateinit var serverPanel: View
    private lateinit var serverUrlText: TextView
    private lateinit var serverQrImage: ImageView
    private lateinit var webViewSwitch: android.widget.Switch
    private lateinit var webViewSwitchConfirm: android.widget.Switch
    private lateinit var anilistThemeSwitch: android.widget.Switch
    private lateinit var anilistThemeSwitchConfirm: android.widget.Switch
    private lateinit var sleepTimerBtn: Button
    private lateinit var restartServerBtn: Button
    private lateinit var viewLogsBtn: Button
    private lateinit var stopServerBtn: Button
    private lateinit var logsOverlay: View
    private lateinit var logsScroll: ScrollView
    private lateinit var logsText: TextView
    private lateinit var logsCloseBtn: Button
    private lateinit var shutdownConfirmOverlay: View
    private lateinit var shutdownConfirmArrow: TextView
    private lateinit var shutdownConfirmText: TextView
    private lateinit var shutdownConfirmSubtext: TextView
    private lateinit var shutdownConfirmAccept: Button
    private lateinit var shutdownConfirmCancel: Button

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var savedSystemUiVisibility: Int = 0
    private var savedOrientation: Int = 0
    private var swipeEdgeTriggered = false
    private var swipeStartX = 0f
    private var swipeStartY = 0f
    private var swipeActive = false
    private var swipeFromLeftEdge = true
    private var shutdownConfirmVisible = false
    private var verifyOverlayVisible = false
    private var logsOverlayVisible = false
    private var serverReady = false
    private var shuttingDown = false
    private var webviewEnabled = true
    private var anilistThemeEnabled = true
    private var webViewLoaded = false
    private var edgeSwipeEnabled = false
    private var verifyPollJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var hudHideJob: Job? = null
    private var sleepTimerMinutes = 0
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var pendingDownloadUrl: String? = null
    private var pendingDownloadFileName: String = "dango-backup.db"

    private var fileChooserLauncher: ActivityResultLauncher<Intent>? = null
    private var createDocumentLauncher: ActivityResultLauncher<Intent>? = null

    private val edgeSwipeThresholdPx by lazy { resources.displayMetrics.density * 18f }
    private val swipeTriggerDistancePx by lazy {
        maxOf(
            resources.displayMetrics.density * 260f,
            resources.displayMetrics.widthPixels * 0.45f
        )
    }
    private val swipeMaxVerticalDriftPx by lazy { resources.displayMetrics.density * 24f }
    private val refreshTriggerDistancePx by lazy { (resources.displayMetrics.density * 160f).toInt() }

    inner class DangoBridge {
        @JavascriptInterface
        fun isDangoApp(): Boolean = true

        @JavascriptInterface
        fun openExternalPlayer(url: String) {
            val resolved = resolveUrl(url)
            if (resolved.isBlank()) return
            runOnUiThread {
                try {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(Uri.parse(resolved), "video/*")
                    }
                    startActivity(Intent.createChooser(intent, "Open with player"))
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "No external player found.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun downloadFile(url: String, fileName: String) {
            runOnUiThread {
                val resolved = resolveUrl(url)
                if (resolved.isBlank()) {
                    Toast.makeText(this@MainActivity, "Export failed.", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                startDownloadSave(
                    resolved,
                    fileName.ifBlank { "dango-backup.db" },
                    guessMimeType(fileName.ifBlank { "dango-backup.db" })
                )
            }
        }
    }

    private fun resolveUrl(url: String): String {
        if (url.isBlank()) return ""
        if (url.startsWith("http://") || url.startsWith("https://")) return url
        val base = try {
            val current = webView.url ?: startUrl
            URL(current)
        } catch (_: Exception) {
            return startUrl.trimEnd('/') + "/" + url.trimStart('/')
        }
        return try {
            URL(base, url).toString()
        } catch (_: Exception) {
            ""
        }
    }

    private fun guessMimeType(fileName: String): String {
        val lower = fileName.lowercase()
        return when {
            lower.endsWith(".db") -> "application/octet-stream"
            lower.endsWith(".xml") -> "application/xml"
            lower.endsWith(".json") -> "application/json"
            else -> "application/octet-stream"
        }
    }

    private fun concreteCreateMimeType(mimeType: String?, fileName: String): String {
        if (!mimeType.isNullOrBlank() && mimeType != "*/*") return mimeType
        return guessMimeType(fileName)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val debuggable =
            (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (debuggable) {
            try {
                WebView.setWebContentsDebuggingEnabled(true)
            } catch (_: Exception) {
            }
        }

        webView = findViewById(R.id.webView)
        swipeRefreshLayout = findViewById(R.id.swipeRefreshLayout)
        progressBar = findViewById(R.id.progressBar)
        statusText = findViewById(R.id.statusText)
        bootOverlay = findViewById(R.id.bootOverlay)
        fullscreenContainer = findViewById(R.id.fullscreenContainer)
        fullscreenHudText = findViewById(R.id.fullscreenHudText)
        verifyOverlay = findViewById(R.id.verifyOverlay)
        verifyStatusText = findViewById(R.id.verifyStatusText)
        verifyUseCookieBtn = findViewById(R.id.verifyUseCookieBtn)
        verifyOpenBrowserBtn = findViewById(R.id.verifyOpenBrowserBtn)
        verifyCloseBtn = findViewById(R.id.verifyCloseBtn)
        verifyWebView = findViewById(R.id.verifyWebView)
        shutdownOverlay = findViewById(R.id.shutdownOverlay)
        shutdownConfirmOverlay = findViewById(R.id.shutdownConfirmOverlay)
        shutdownConfirmArrow = findViewById(R.id.shutdownConfirmArrow)
        shutdownConfirmText = findViewById(R.id.shutdownConfirmText)
        shutdownConfirmSubtext = findViewById(R.id.shutdownConfirmSubtext)
        shutdownConfirmAccept = findViewById(R.id.shutdownConfirmAccept)
        shutdownConfirmCancel = findViewById(R.id.shutdownConfirmCancel)
        serverPanel = findViewById(R.id.serverPanel)
        serverUrlText = findViewById(R.id.serverUrlText)
        serverQrImage = findViewById(R.id.serverQrImage)
        webViewSwitch = findViewById(R.id.webViewSwitch)
        webViewSwitchConfirm = findViewById(R.id.webViewSwitchConfirm)
        anilistThemeSwitch = findViewById(R.id.anilistThemeSwitch)
        anilistThemeSwitchConfirm = findViewById(R.id.anilistThemeSwitchConfirm)
        sleepTimerBtn = findViewById(R.id.sleepTimerBtn)
        restartServerBtn = findViewById(R.id.restartServerBtn)
        viewLogsBtn = findViewById(R.id.viewLogsBtn)
        stopServerBtn = findViewById(R.id.stopServerBtn)
        logsOverlay = findViewById(R.id.logsOverlay)
        logsScroll = findViewById(R.id.logsScroll)
        logsText = findViewById(R.id.logsText)
        logsCloseBtn = findViewById(R.id.logsCloseBtn)

        val prefs = getSharedPreferences(SetupActivity.PREFS_NAME, MODE_PRIVATE)
        webviewEnabled = prefs.getBoolean(SetupActivity.KEY_WEBVIEW_ENABLED, true)
        anilistThemeEnabled = prefs.getBoolean(SetupActivity.KEY_ANILIST_THEME, true)
        webViewSwitch.isChecked = webviewEnabled
        webViewSwitchConfirm.isChecked = webviewEnabled
        anilistThemeSwitch.isChecked = anilistThemeEnabled
        anilistThemeSwitchConfirm.isChecked = anilistThemeEnabled
        webViewSwitch.setOnCheckedChangeListener { _, checked ->
            setWebViewEnabled(checked)
        }
        webViewSwitchConfirm.setOnCheckedChangeListener { _, checked ->
            setWebViewEnabled(checked)
        }
        anilistThemeSwitch.setOnCheckedChangeListener { _, checked ->
            setAnilistThemeEnabled(checked)
        }
        anilistThemeSwitchConfirm.setOnCheckedChangeListener { _, checked ->
            setAnilistThemeEnabled(checked)
        }
        sleepTimerBtn.setOnClickListener {
            cycleSleepTimer()
        }
        restartServerBtn.setOnClickListener {
            restartServer()
        }
        viewLogsBtn.setOnClickListener {
            showLogsOverlay()
        }
        logsCloseBtn.setOnClickListener {
            closeLogsOverlay()
        }
        stopServerBtn.setOnClickListener {
            gracefulShutdown()
        }

        fileChooserLauncher =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                val callback = fileChooserCallback ?: return@registerForActivityResult
                fileChooserCallback = null
                if (result.resultCode != RESULT_OK || result.data == null) {
                    callback.onReceiveValue(null)
                    return@registerForActivityResult
                }
                val data = result.data!!
                val uris = mutableListOf<Uri>()
                val clipData = data.clipData
                if (clipData != null) {
                    for (i in 0 until clipData.itemCount) {
                        clipData.getItemAt(i)?.uri?.let { uris.add(it) }
                    }
                } else {
                    data.data?.let { uris.add(it) }
                }
                for (uri in uris) {
                    try {
                        contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    } catch (_: Exception) {
                    }
                }
                callback.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
            }

        createDocumentLauncher =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                val downloadUrl = pendingDownloadUrl
                pendingDownloadUrl = null
                if (result.resultCode != RESULT_OK || result.data?.data == null || downloadUrl == null) {
                    return@registerForActivityResult
                }
                saveDownloadToUri(downloadUrl, result.data!!.data!!, pendingDownloadFileName)
            }

        swipeRefreshLayout.setColorSchemeColors(0xFF8B5CF6.toInt())
        swipeRefreshLayout.setDistanceToTriggerSync(refreshTriggerDistancePx)
        swipeRefreshLayout.setOnChildScrollUpCallback { _, _ ->
            customView != null || webView.canScrollVertically(-1)
        }
        swipeRefreshLayout.setOnRefreshListener {
            if (customView == null && webviewEnabled) {
                webView.reload()
            } else {
                swipeRefreshLayout.isRefreshing = false
            }
        }
        updateGestureState()

        shutdownConfirmAccept.setOnClickListener {
            if (shutdownConfirmVisible) {
                hideShutdownConfirm()
                gracefulShutdown()
            }
        }

        shutdownConfirmCancel.setOnClickListener {
            hideShutdownConfirm()
        }

        webView.setBackgroundColor(0xFF0B1622.toInt())
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            javaScriptCanOpenWindowsAutomatically = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            setSupportMultipleWindows(true)
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        setupVerifyWebView()
        webView.addJavascriptInterface(DangoBridge(), "DangoBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString().orEmpty()
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    if (!isDangoServerUrl(url)) {
                        openVerifyOverlay(url)
                        return true
                    }
                    return false
                }
                if (url.isNotBlank()) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (_: Exception) {
                    }
                    return true
                }
                return false
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                if (!url.isNullOrBlank() && isDangoServerUrl(url) && anilistThemeEnabled) {
                    injectAnilistTheme()
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                swipeRefreshLayout.isRefreshing = false
                if (!url.isNullOrBlank() && isDangoServerUrl(url) && anilistThemeEnabled) {
                    injectAnilistTheme()
                }
                if (serverReady && webviewEnabled) {
                    bootOverlay.visibility = View.GONE
                    progressBar.visibility = View.GONE
                    statusText.visibility = View.GONE
                    webView.visibility = View.VISIBLE
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    swipeRefreshLayout.isRefreshing = false
                    if (!serverReady) {
                        scope.launch {
                            delay(2000)
                            if (!serverReady && !shuttingDown) pollHealthOnce()
                        }
                    } else if (!shuttingDown) {
                        progressBar.visibility = View.GONE
                        Toast.makeText(
                            this@MainActivity,
                            "Failed to load page. Pull down to retry.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }

        webView.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            if (url.isNullOrBlank()) return@setDownloadListener
            if (url.startsWith("blob:") || url.startsWith("data:")) {
                Toast.makeText(
                    this,
                    "Use the in-page backup button for downloads.",
                    Toast.LENGTH_LONG
                ).show()
                return@setDownloadListener
            }

            val fileName = URLUtil.guessFileName(
                url,
                contentDisposition,
                mimeType
            ).ifBlank { "dango-backup.db" }
            startDownloadSave(url, fileName, mimeType)
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                showVerifyOverlay()
                transport.webView = verifyWebView
                resultMsg.sendToTarget()
                return true
            }

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (!serverReady) {
                    return
                }
                if (newProgress >= 100) {
                    progressBar.visibility = View.GONE
                } else {
                    statusText.visibility = View.GONE
                    progressBar.visibility = View.VISIBLE
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = null

                if (filePathCallback == null || fileChooserParams == null) {
                    return false
                }
                fileChooserCallback = filePathCallback

                val intent = try {
                    buildFileChooserIntent(fileChooserParams)
                } catch (_: Exception) {
                    Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        type = "*/*"
                    }
                }

                return try {
                    fileChooserLauncher?.launch(intent)
                    true
                } catch (_: Exception) {
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = null
                    false
                }
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback
                updateGestureState()

                savedSystemUiVisibility = window.decorView.systemUiVisibility
                savedOrientation = requestedOrientation

                window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                )

                fullscreenContainer.addView(
                    view,
                    0,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                attachFullscreenGestures(view)
                fullscreenContainer.visibility = View.VISIBLE
                webView.visibility = View.GONE

                try {
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } catch (_: Exception) {
                }

                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }

            override fun onHideCustomView() {
                if (customView == null) return

                webView.visibility = View.VISIBLE
                fullscreenContainer.visibility = View.GONE
                fullscreenHudText.visibility = View.GONE
                customView?.let { fullscreenContainer.removeView(it) }

                window.decorView.systemUiVisibility = savedSystemUiVisibility
                try {
                    requestedOrientation = savedOrientation
                } catch (_: Exception) {
                }

                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                swipeRefreshLayout.isEnabled = true

                customViewCallback?.onCustomViewHidden()
                customViewCallback = null
                customView = null
                updateGestureState()
            }

            override fun getDefaultVideoPoster(): android.graphics.Bitmap? {
                return android.graphics.Bitmap.createBitmap(
                    1,
                    1,
                    android.graphics.Bitmap.Config.ARGB_8888
                )
            }
        }

        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        webView.setOnTouchListener { _, event -> handleEdgeSwipe(event) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    logsOverlayVisible -> closeLogsOverlay()
                    verifyOverlayVisible -> {
                        if (verifyWebView.canGoBack()) {
                            verifyWebView.goBack()
                        } else {
                            closeVerifyOverlay()
                        }
                    }
                    shutdownConfirmVisible -> hideShutdownConfirm()
                    customView != null -> hideFullscreen()
                    serverPanel.visibility == View.VISIBLE -> gracefulShutdown()
                    webView.canGoBack() -> webView.goBack()
                    else -> gracefulShutdown()
                }
            }
        })

        devMode = DevConfig.isEnabled(this)
        startUrl = if (devMode) DevConfig.getDevUrl(this) else NodeService.serverUrl(this)
        webView.visibility = View.INVISIBLE
        if (devMode) {
            webViewSwitchConfirm.visibility = View.GONE
            Log.i(TAG, "Dev server mode: loading $startUrl, node install skipped")
            waitForServer(startUrl, "$startUrl/api/health")
        } else {
            NodeService.onStatusChange = { running ->
                if (!running && !devMode) {
                    runOnUiThread {
                        if (!isFinishing && !shuttingDown) finish()
                    }
                }
            }
            NodeService.start(this)
            waitForServer(startUrl, NodeService.healthUrl(this))
        }
    }

    private fun buildFileChooserIntent(params: WebChromeClient.FileChooserParams): Intent {
        val base = try {
            params.createIntent()
        } catch (_: Exception) {
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
        }
        base.addCategory(Intent.CATEGORY_OPENABLE)
        base.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

        val acceptTypes = params.acceptTypes ?: emptyArray()
        val extensionOnly = acceptTypes.isEmpty() || acceptTypes.any { it.startsWith(".") }
        if (extensionOnly) {
            base.type = "*/*"
            val hints = mutableListOf<String>()
            for (accept in acceptTypes) {
                when {
                    accept.equals(".db", ignoreCase = true) -> {
                        hints.add("application/octet-stream")
                        hints.add("application/x-sqlite3")
                    }
                    accept.equals(".xml", ignoreCase = true) -> {
                        hints.add("text/xml")
                        hints.add("application/xml")
                    }
                    accept.isNotBlank() -> hints.add(accept)
                }
            }
            if (hints.isNotEmpty()) {
                base.putExtra(Intent.EXTRA_MIME_TYPES, hints.distinct().toTypedArray())
            }
        } else if (base.type.isNullOrBlank()) {
            base.type = "*/*"
        }

        if (params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
            base.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        return base
    }

    private fun startDownloadSave(url: String, fileName: String, mimeType: String?) {
        pendingDownloadUrl = url
        pendingDownloadFileName = fileName.ifBlank { "dango-backup.db" }

        val saveIntent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = concreteCreateMimeType(mimeType, pendingDownloadFileName)
            putExtra(Intent.EXTRA_TITLE, pendingDownloadFileName)
        }

        try {
            createDocumentLauncher?.launch(saveIntent)
        } catch (_: Exception) {
            pendingDownloadUrl = null
            Toast.makeText(
                this,
                "Export failed.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun saveDownloadToUri(downloadUrl: String, destinationUri: Uri, fileName: String) {
        val userAgent = try {
            webView.settings.userAgentString
        } catch (_: Exception) {
            ""
        }
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                var conn: HttpURLConnection? = null
                var tempFile: File? = null
                try {
                    conn = URL(downloadUrl).openConnection() as HttpURLConnection
                    conn.connectTimeout = 15000
                    conn.readTimeout = 30000
                    conn.instanceFollowRedirects = true
                    try {
                        val cookie = CookieManager.getInstance().getCookie(downloadUrl)
                        if (!cookie.isNullOrBlank()) {
                            conn.setRequestProperty("Cookie", cookie)
                        }
                    } catch (_: Exception) {
                    }
                    if (userAgent.isNotBlank()) {
                        try {
                            conn.setRequestProperty("User-Agent", userAgent)
                        } catch (_: Exception) {
                        }
                    }
                    conn.connect()
                    if (conn.responseCode !in 200..299) {
                        Log.w(TAG, "Download failed: HTTP ${conn.responseCode} for $downloadUrl")
                        return@withContext false
                    }
                    val download = File.createTempFile("dango-export-", ".tmp", cacheDir)
                    tempFile = download
                    val downloadedBytes = conn.inputStream.use { input ->
                        download.outputStream().use { output -> input.copyTo(output) }
                    }
                    check(downloadedBytes > 0) { "Empty export" }
                    val expectedBytes = conn.contentLengthLong
                    check(expectedBytes < 0 || downloadedBytes == expectedBytes) { "Incomplete export" }
                    if (fileName.endsWith(".db", ignoreCase = true)) {
                        val header = ByteArray(16)
                        download.inputStream().use { input ->
                            check(input.read(header) == header.size &&
                                header.contentEquals("SQLite format 3\u0000".toByteArray(Charsets.US_ASCII))) {
                                "Invalid SQLite export"
                            }
                        }
                    }
                    download.inputStream().use { input ->
                        contentResolver.openOutputStream(destinationUri, "wt")?.use { output ->
                            check(input.copyTo(output) == downloadedBytes) { "Incomplete export copy" }
                            true
                        } ?: false
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Download failed for $downloadUrl: ${e.message}")
                    false
                } finally {
                    tempFile?.delete()
                    try {
                        conn?.disconnect()
                    } catch (_: Exception) {
                    }
                }
            }
            Toast.makeText(
                this@MainActivity,
                if (saved) "Exported successfully." else "Export failed.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun handleEdgeSwipe(event: MotionEvent): Boolean {
        if (!edgeSwipeEnabled) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeEdgeTriggered = false
                swipeFromLeftEdge = event.x <= edgeSwipeThresholdPx
                swipeActive = swipeFromLeftEdge || event.x >= webView.width - edgeSwipeThresholdPx
                swipeStartX = event.x
                swipeStartY = event.y
            }

            MotionEvent.ACTION_MOVE -> {
                if (swipeEdgeTriggered) return true

                val dx = event.x - swipeStartX
                val dy = event.y - swipeStartY
                val horizontalDistance = if (swipeFromLeftEdge) dx else -dx
                val mostlyHorizontal = abs(dx) > abs(dy) * 1.5f
                val movingOutward = horizontalDistance > resources.displayMetrics.density * 20f
                val movingWrongWay = horizontalDistance < 0f

                if (!swipeActive) {
                    if (mostlyHorizontal && movingOutward && !movingWrongWay) {
                        swipeActive = true
                    } else {
                        return false
                    }
                }

                val driftTooLarge = abs(dy) > swipeMaxVerticalDriftPx
                val directionWrong = horizontalDistance < 0f
                val swipedOutward = horizontalDistance >= swipeTriggerDistancePx

                if (swipedOutward && mostlyHorizontal && !driftTooLarge && !directionWrong) {
                    swipeEdgeTriggered = true
                    showShutdownConfirm()
                    return true
                }

                if (driftTooLarge || !mostlyHorizontal) {
                    swipeActive = false
                    return false
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                swipeActive = false
                swipeEdgeTriggered = false
            }
        }

        return false
    }

    private fun injectAnilistTheme() {
        val js = """
            (function() {
                if (!document.getElementById('dango-anilist-theme')) {
                    var style = document.createElement('style');
                    style.id = 'dango-anilist-theme';
                    style.textContent = `
                        :root {
                            --bg: #0b1622 !important;
                            --bg-primary: #0b1622 !important;
                            --bg-secondary: #151f2e !important;
                            --surface: #151f2e !important;
                            --card: #151f2e !important;
                            --accent: #3db4f2 !important;
                            --primary: #3db4f2 !important;
                            --text: #edf1f5 !important;
                            --text-muted: #9fadbd !important;
                        }
                        html, body, #root {
                            background-color: #0b1622 !important;
                            color: #edf1f5 !important;
                            background-image: none !important;
                        }
                        footer, [class*="footer" i] {
                            display: none !important;
                        }
                        img[src*="mascot" i], img[alt*="mascot" i], [class*="mascot" i] {
                            display: none !important;
                        }
                        header, nav {
                            background-color: rgba(21, 31, 46, 0.96) !important;
                            border-bottom: 1px solid rgba(255, 255, 255, 0.06) !important;
                            backdrop-filter: blur(10px) !important;
                        }
                        [class*="card" i], [class*="modal" i] {
                            border-radius: 6px !important;
                        }
                        ::-webkit-scrollbar {
                            width: 4px;
                            height: 4px;
                        }
                        ::-webkit-scrollbar-thumb {
                            background: #1e2c3e;
                            border-radius: 4px;
                        }
                    `;
                    (document.head || document.documentElement).appendChild(style);
                }

                function replaceColors(str) {
                    return str
                        .replace(/#8b5cf6|139,\s*92,\s*246|139\s+92\s+246/gi, function(m) {
                            return m.indexOf(',') > -1 ? '61, 180, 242' : (m.indexOf(' ') > -1 ? '61 180 242' : '#3db4f2');
                        })
                        .replace(/#7c3aed|124,\s*58,\s*237|124\s+58\s+237/gi, function(m) {
                            return m.indexOf(',') > -1 ? '2, 169, 255' : (m.indexOf(' ') > -1 ? '2 169 255' : '#02a9ff');
                        })
                        .replace(/#6d28d9|109,\s*40,\s*217|109\s+40\s+217/gi, function(m) {
                            return m.indexOf(',') > -1 ? '43, 156, 216' : (m.indexOf(' ') > -1 ? '43 156 216' : '#2b9cd8');
                        })
                        .replace(/#a78bfa|#c084fc|#a855f7|#9333ea|#818cf8|#6366f1/gi, '#3db4f2')
                        .replace(/167,\s*139,\s*250|168,\s*85,\s*247|147,\s*51,\s*234|99,\s*102,\s*241/gi, '61, 180, 242')
                        .replace(/#0f0f0f|#0a0a0f|#09090b|rgb\(15,\s*15,\s*15\)|rgb\(9,\s*9,\s*11\)/gi, '#0b1622')
                        .replace(/#141414|#18181b|#1a1a2e|#111116|#16161d|rgb\(24,\s*24,\s*27\)|rgb\(20,\s*20,\s*20\)/gi, '#151f2e');
                }

                if (!window.__dangoAnilistSheetsPatched) {
                    window.__dangoAnilistSheetsPatched = true;
                    try {
                        for (var i = 0; i < document.styleSheets.length; i++) {
                            var sheet = document.styleSheets[i];
                            var rules;
                            try { rules = sheet.cssRules; } catch (e) { continue; }
                            if (!rules) continue;
                            for (var j = 0; j < rules.length; j++) {
                                var r = rules[j];
                                if (!r.style) continue;
                                var txt = r.style.cssText;
                                if (!txt) continue;
                                var updated = replaceColors(txt);
                                if (updated.indexOf('radial-gradient') > -1 && updated.indexOf('1px') > -1) {
                                    updated = updated.replace(/background-image\s*:[^;]+;?/gi, 'background-image: none;');
                                }
                                if (updated !== txt) {
                                    r.style.cssText = updated;
                                }
                            }
                        }
                    } catch (e) {}
                }

                function polishDom() {
                    var header = document.querySelector('header');
                    if (header) {
                        var imgs = header.querySelectorAll('img');
                        for (var k = 0; k < imgs.length; k++) {
                            var img = imgs[k];
                            var box = img.closest('a, button') || img.parentElement;
                            if (box && !box.getAttribute('data-anilist-brand')) {
                                box.setAttribute('data-anilist-brand', '1');
                                box.style.border = 'none';
                                box.style.background = 'transparent';
                                box.style.width = 'auto';
                                box.style.height = 'auto';
                                box.style.padding = '0 6px';
                                box.innerHTML = '<span style="font-weight:800;font-size:19px;letter-spacing:-0.02em;color:#edf1f5;">dan<span style="color:#3db4f2;">go</span></span>';
                            }
                        }
                    }
                    var svgs = document.querySelectorAll('svg [fill], svg [stroke]');
                    for (var s = 0; s < svgs.length; s++) {
                        var el = svgs[s];
                        var f = el.getAttribute('fill');
                        if (f && /#8b5cf6|#7c3aed|#6d28d9|#a855f7/i.test(f)) el.setAttribute('fill', '#3db4f2');
                        var st = el.getAttribute('stroke');
                        if (st && /#8b5cf6|#7c3aed|#6d28d9|#a855f7/i.test(st)) el.setAttribute('stroke', '#3db4f2');
                    }
                }

                polishDom();
                if (!window.__dangoAnilistObserver) {
                    window.__dangoAnilistObserver = true;
                    new MutationObserver(function() { polishDom(); }).observe(document.body || document.documentElement, {
                        childList: true,
                        subtree: true
                    });
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun setAnilistThemeEnabled(enabled: Boolean) {
        if (enabled == anilistThemeEnabled) {
            syncAnilistThemeSwitches()
            return
        }
        anilistThemeEnabled = enabled
        getSharedPreferences(SetupActivity.PREFS_NAME, MODE_PRIVATE).edit()
            .putBoolean(SetupActivity.KEY_ANILIST_THEME, enabled).apply()
        syncAnilistThemeSwitches()
        if (enabled) {
            val url = webView.url
            if (!url.isNullOrBlank() && isDangoServerUrl(url)) {
                injectAnilistTheme()
            }
        } else {
            webView.evaluateJavascript(
                "var s = document.getElementById('dango-anilist-theme'); if (s) s.remove();",
                null
            )
        }
    }

    private fun syncAnilistThemeSwitches() {
        if (anilistThemeSwitch.isChecked != anilistThemeEnabled) {
            anilistThemeSwitch.isChecked = anilistThemeEnabled
        }
        if (anilistThemeSwitchConfirm.isChecked != anilistThemeEnabled) {
            anilistThemeSwitchConfirm.isChecked = anilistThemeEnabled
        }
    }

    private fun updateGestureState() {
        val active = webviewEnabled && customView == null &&
            !verifyOverlayVisible && !shutdownConfirmVisible && !logsOverlayVisible && !shuttingDown
        swipeRefreshLayout.isEnabled = active
        edgeSwipeEnabled = active
    }

    private fun isDangoServerUrl(url: String): Boolean {
        val host = try {
            Uri.parse(url).host?.lowercase()
        } catch (_: Exception) {
            null
        } ?: return false
        if (host == "localhost" || host == "127.0.0.1") return true
        val startHost = try {
            Uri.parse(startUrl).host?.lowercase()
        } catch (_: Exception) {
            null
        }
        return startHost != null && host == startHost
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupVerifyWebView() {
        verifyWebView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = webView.settings.userAgentString
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(verifyWebView, true)

        verifyWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString().orEmpty()
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    return false
                }
                if (url.isNotBlank()) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (_: Exception) {
                    }
                    return true
                }
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                updateVerifyCookieStatus(url)
            }
        }

        verifyUseCookieBtn.setOnClickListener {
            val cf = extractCfClearance(verifyWebView.url)
            if (cf.isNullOrBlank()) {
                Toast.makeText(
                    this,
                    "cf_clearance cookie not found yet. Finish verification on the page first.",
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }

            try {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("cf_clearance", cf))
            } catch (_: Exception) {
            }

            closeVerifyOverlay()

            val quoted = org.json.JSONObject.quote(cf)
            val js = """
                (function(val) {
                    function isVisible(el) {
                        return !!(el && (el.offsetWidth || el.offsetHeight || el.getClientRects().length));
                    }
                    var all = Array.prototype.slice.call(document.querySelectorAll('input[type="text"], input:not([type])')).filter(isVisible);
                    var target = null;
                    for (var i = 0; i < all.length; i++) {
                        var meta = ((all[i].name || '') + ' ' + (all[i].id || '') + ' ' + (all[i].placeholder || '')).toLowerCase();
                        if (/clearance|cf_clearance|cookie/.test(meta)) {
                            target = all[i];
                            break;
                        }
                    }
                    if (!target) {
                        var modalInputs = Array.prototype.slice.call(document.querySelectorAll('[role="dialog"] input[type="text"], .modal input[type="text"]')).filter(isVisible);
                        if (modalInputs.length) target = modalInputs[modalInputs.length - 1];
                    }
                    if (!target && all.length) target = all[all.length - 1];
                    if (target) {
                        var setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
                        setter.call(target, val);
                        target.dispatchEvent(new Event('input', { bubbles: true }));
                        target.dispatchEvent(new Event('change', { bubbles: true }));
                    }
                })($quoted);
            """.trimIndent()
            webView.evaluateJavascript(js, null)

            Toast.makeText(
                this,
                "cf_clearance captured & filled! Tap Submit.",
                Toast.LENGTH_LONG
            ).show()
        }

        verifyOpenBrowserBtn.setOnClickListener {
            val current = verifyWebView.url
            if (!current.isNullOrBlank() && current != "about:blank") {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(current)))
                } catch (_: Exception) {
                    Toast.makeText(this, "No browser available.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        verifyCloseBtn.setOnClickListener {
            closeVerifyOverlay()
        }
    }

    private fun showVerifyOverlay() {
        verifyOverlayVisible = true
        verifyStatusText.text = "Complete verification, then tap Use Cookie"
        verifyStatusText.setTextColor(0xFFF3F4F6.toInt())
        verifyOverlay.visibility = View.VISIBLE
        updateGestureState()
        verifyPollJob?.cancel()
        verifyPollJob = scope.launch {
            while (isActive && verifyOverlayVisible) {
                updateVerifyCookieStatus(verifyWebView.url)
                delay(1000)
            }
        }
    }

    private fun openVerifyOverlay(url: String) {
        showVerifyOverlay()
        verifyWebView.loadUrl(url)
    }

    private fun closeVerifyOverlay() {
        verifyOverlayVisible = false
        verifyPollJob?.cancel()
        verifyPollJob = null
        verifyOverlay.visibility = View.GONE
        verifyWebView.stopLoading()
        verifyWebView.loadUrl("about:blank")
        updateGestureState()
    }

    private fun extractCfClearance(url: String?): String? {
        if (url.isNullOrBlank() || url == "about:blank") return null
        val cm = CookieManager.getInstance()
        try {
            cm.flush()
        } catch (_: Exception) {
        }
        val candidates = mutableListOf<String>()
        cm.getCookie(url)?.let { candidates.add(it) }
        try {
            val host = Uri.parse(url).host
            if (!host.isNullOrBlank()) {
                cm.getCookie("https://$host")?.let { candidates.add(it) }
            }
        } catch (_: Exception) {
        }
        val regex = Regex("""(?:^|;\s*)cf_clearance=([^;]+)""")
        for (raw in candidates) {
            val match = regex.find(raw)
            val value = match?.groupValues?.getOrNull(1)?.trim()
            if (!value.isNullOrBlank()) return value
        }
        return null
    }

    private fun updateVerifyCookieStatus(url: String?) {
        if (!verifyOverlayVisible) return
        val cf = extractCfClearance(url)
        if (!cf.isNullOrBlank()) {
            verifyStatusText.text = "cf_clearance ready! Tap Use Cookie"
            verifyStatusText.setTextColor(0xFF4ADE80.toInt())
        } else {
            val host = try {
                url?.let { Uri.parse(it).host }
            } catch (_: Exception) {
                null
            }
            verifyStatusText.text = if (!host.isNullOrBlank() && url != "about:blank") {
                "Verify on $host, then tap Use Cookie"
            } else {
                "Complete verification, then tap Use Cookie"
            }
            verifyStatusText.setTextColor(0xFFF3F4F6.toInt())
        }
    }

    private fun showShutdownConfirm() {
        shutdownConfirmVisible = true
        shutdownConfirmOverlay.visibility = View.VISIBLE
        shutdownConfirmArrow.text = if (swipeFromLeftEdge) ">" else "<"
        shutdownConfirmArrow.gravity = if (swipeFromLeftEdge) Gravity.START else Gravity.END
        shutdownConfirmText.text = "Shut down dango?"
        shutdownConfirmSubtext.text = if (swipeFromLeftEdge) {
            "You swiped in from the left edge."
        } else {
            "You swiped in from the right edge."
        }
        updateGestureState()
    }

    private fun hideShutdownConfirm() {
        shutdownConfirmVisible = false
        shutdownConfirmOverlay.visibility = View.GONE
        swipeEdgeTriggered = false
        swipeActive = false
        updateGestureState()
    }

    private fun waitForServer(pageUrl: String, healthUrl: String) {
        statusText.text = if (devMode) "Connecting to dev server..." else "Starting dango..."
        bootOverlay.visibility = View.VISIBLE
        statusText.visibility = View.VISIBLE
        progressBar.visibility = View.VISIBLE
        webView.visibility = View.INVISIBLE

        scope.launch {
            val ready = withContext(Dispatchers.IO) {
                for (i in 1..120) {
                    if (isHealthReady(healthUrl)) {
                        return@withContext true
                    }
                    delay(1000)
                }
                false
            }

            if (ready) {
                onServerReady(pageUrl)
            } else {
                statusText.text = if (devMode) {
                    "Dev server unreachable at $pageUrl"
                } else {
                    "Server failed to start."
                }
            }
        }
    }

    private fun pollHealthOnce() {
        scope.launch {
            val ready = withContext(Dispatchers.IO) {
                isHealthReady(NodeService.healthUrl(this@MainActivity))
            }
            if (ready) {
                onServerReady(startUrl)
            }
        }
    }

    private fun isHealthReady(healthUrl: String): Boolean = NodeService.isHealthy(healthUrl)

    private fun onServerReady(pageUrl: String) {
        if (serverReady || shuttingDown) return
        serverReady = true
        bootOverlay.visibility = View.GONE
        statusText.visibility = View.GONE
        progressBar.visibility = View.GONE
        if (webviewEnabled) {
            enterWebViewMode(pageUrl)
        } else {
            enterServerMode()
        }
    }

    private fun setWebViewEnabled(enabled: Boolean) {
        if (devMode) return
        if (enabled == webviewEnabled) {
            syncWebViewSwitches()
            return
        }
        webviewEnabled = enabled
        getSharedPreferences(SetupActivity.PREFS_NAME, MODE_PRIVATE).edit()
            .putBoolean(SetupActivity.KEY_WEBVIEW_ENABLED, enabled).apply()
        syncWebViewSwitches()
        if (shuttingDown) return
        if (enabled) {
            hideShutdownConfirm()
            enterWebViewMode()
        } else {
            hideShutdownConfirm()
            enterServerMode()
        }
    }

    private fun syncWebViewSwitches() {
        if (webViewSwitch.isChecked != webviewEnabled) {
            webViewSwitch.isChecked = webviewEnabled
        }
        if (webViewSwitchConfirm.isChecked != webviewEnabled) {
            webViewSwitchConfirm.isChecked = webviewEnabled
        }
    }

    private fun enterWebViewMode(url: String = startUrl) {
        serverPanel.visibility = View.GONE
        webView.visibility = View.VISIBLE
        updateGestureState()
        if (serverReady && !webViewLoaded) {
            webViewLoaded = true
            webView.loadUrl(url)
        }
    }

    private fun enterServerMode() {
        webView.stopLoading()
        webView.visibility = View.GONE
        bootOverlay.visibility = View.GONE
        updateServerUrlText()
        serverPanel.visibility = View.VISIBLE
        updateGestureState()
    }

    private fun updateServerUrlText() {
        val lanIp = getLanIp()
        val port = NodeService.serverPort(this)
        if (lanIp != null) {
            val lanUrl = "http://$lanIp:$port"
            serverUrlText.text = "On this device:\nhttp://localhost:$port\n\nOn your network:\n$lanUrl"
            val qr = generateQrBitmap(lanUrl, (resources.displayMetrics.density * 140).toInt())
            if (qr != null) {
                serverQrImage.setImageBitmap(qr)
                serverQrImage.visibility = View.VISIBLE
            } else {
                serverQrImage.visibility = View.GONE
            }
        } else {
            serverUrlText.text = "On this device:\nhttp://localhost:$port"
            serverQrImage.visibility = View.GONE
        }
    }

    private fun generateQrBitmap(content: String, sizePx: Int): Bitmap? {
        return try {
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
            val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565)
            for (x in 0 until sizePx) {
                for (y in 0 until sizePx) {
                    bmp.setPixel(x, y, if (matrix.get(x, y)) 0xFF0B1622.toInt() else 0xFFFFFFFF.toInt())
                }
            }
            bmp
        } catch (_: Exception) {
            null
        }
    }

    private fun showLogsOverlay() {
        logsOverlayVisible = true
        val lines = NodeService.recentLogs()
        logsText.text = if (lines.isEmpty()) "No logs yet." else lines.joinToString("\n")
        logsOverlay.visibility = View.VISIBLE
        updateGestureState()
        logsScroll.post { logsScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun closeLogsOverlay() {
        logsOverlayVisible = false
        logsOverlay.visibility = View.GONE
        updateGestureState()
    }

    private fun restartServer() {
        if (devMode || shuttingDown) return
        serverReady = false
        webViewLoaded = false
        serverPanel.visibility = View.GONE
        bootOverlay.visibility = View.VISIBLE
        statusText.text = "Restarting dango..."
        statusText.visibility = View.VISIBLE
        progressBar.visibility = View.VISIBLE
        NodeService.restart(this)
        waitForServer(startUrl, NodeService.healthUrl(this))
    }

    private fun cycleSleepTimer() {
        val options = listOf(0, 15, 30, 45, 60)
        val idx = options.indexOf(sleepTimerMinutes)
        sleepTimerMinutes = options[(idx + 1) % options.size]
        sleepTimerJob?.cancel()
        if (sleepTimerMinutes == 0) {
            sleepTimerBtn.text = "Sleep timer: Off"
            Toast.makeText(this, "Sleep timer off", Toast.LENGTH_SHORT).show()
            return
        }
        sleepTimerBtn.text = "Sleep timer: ${sleepTimerMinutes}m"
        Toast.makeText(this, "Sleep timer set for ${sleepTimerMinutes}m", Toast.LENGTH_SHORT).show()
        val durationMs = sleepTimerMinutes * 60_000L
        sleepTimerJob = scope.launch {
            delay(durationMs)
            webView.evaluateJavascript(
                "document.querySelectorAll('video,audio').forEach(function(m){try{m.pause();}catch(e){}});",
                null
            )
            gracefulShutdown()
        }
    }

    private fun getLanIp(): String? {
        try {
            val interfaces = java.util.Collections.list(
                java.net.NetworkInterface.getNetworkInterfaces()
            )
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                for (addr in java.util.Collections.list(intf.inetAddresses)) {
                    if (addr is java.net.Inet4Address &&
                        !addr.isLoopbackAddress &&
                        addr.isSiteLocalAddress
                    ) {
                        return addr.hostAddress
                    }
                }
            }
        } catch (_: Exception) {
        }
        return null
    }

    private fun gracefulShutdown() {
        if (devMode) {
            finishAndRemoveTask()
            return
        }
        if (shuttingDown) return
        shuttingDown = true
        sleepTimerJob?.cancel()
        verifyPollJob?.cancel()
        verifyOverlayVisible = false
        logsOverlayVisible = false
        verifyOverlay.visibility = View.GONE
        logsOverlay.visibility = View.GONE
        webView.stopLoading()
        webView.visibility = View.GONE
        bootOverlay.visibility = View.GONE
        serverPanel.visibility = View.GONE
        shutdownOverlay.visibility = View.VISIBLE
        updateGestureState()
        NodeService.stop(this)
        finishAndRemoveTask()
    }

    private fun hideFullscreen() {
        if (customView == null) return

        webView.visibility = View.VISIBLE
        fullscreenContainer.visibility = View.GONE
        fullscreenHudText.visibility = View.GONE
        customView?.let { fullscreenContainer.removeView(it) }

        window.decorView.systemUiVisibility = savedSystemUiVisibility
        try {
            requestedOrientation = savedOrientation
        } catch (_: Exception) {
        }

        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updateGestureState()

        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        customView = null
    }

    override fun onResume() {
        super.onResume()
        try {
            webView.onResume()
        } catch (_: Exception) {
        }
        if (serverReady && webviewEnabled && !shuttingDown) {
            scope.launch {
                val healthUrl =
                    if (devMode) "${startUrl.trimEnd('/')}/api/health"
                    else NodeService.healthUrl(this@MainActivity)
                val ready = withContext(Dispatchers.IO) { isHealthReady(healthUrl) }
                if (ready) {
                    try {
                        webView.evaluateJavascript(
                            "window.dispatchEvent(new Event('online'));",
                            null
                        )
                    } catch (_: Exception) {
                    }
                } else if (!devMode) {
                    pollHealthOnce()
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachFullscreenGestures(targetView: View) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)

        var startX = 0f
        var startY = 0f
        var dragging = false
        var startBrightness = window.attributes.screenBrightness.let { if (it < 0f) 0.5f else it }
        var startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)

        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val width = fullscreenContainer.width.coerceAtLeast(1)
                val delta = when {
                    e.x < width * 0.35f -> -10
                    e.x > width * 0.65f -> 10
                    else -> 0
                }
                if (delta != 0) {
                    webView.evaluateJavascript(
                        "var v = document.querySelector('video'); if (v) { v.currentTime = Math.max(0, v.currentTime + ($delta)); }",
                        null
                    )
                    showFullscreenHud(if (delta > 0) "+10s" else "-10s")
                    return true
                }
                return false
            }
        })

        targetView.setOnTouchListener { v, event ->
            detector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x
                    startY = event.y
                    dragging = false
                    startBrightness = window.attributes.screenBrightness.let { if (it < 0f) 0.5f else it }
                    startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = startY - event.y
                    val dx = event.x - startX
                    if (!dragging && abs(dy) > touchSlop && abs(dy) > abs(dx)) {
                        dragging = true
                    }
                    if (dragging) {
                        val height = v.height.coerceAtLeast(1).toFloat()
                        val fraction = dy / (height * 0.6f)
                        if (startX < v.width * 0.5f) {
                            val next = (startBrightness + fraction).coerceIn(0.05f, 1.0f)
                            val lp = window.attributes
                            lp.screenBrightness = next
                            window.attributes = lp
                            showFullscreenHud("Brightness ${(next * 100).toInt()}%")
                        } else {
                            val nextVol = (startVolume + (fraction * maxVol)).toInt().coerceIn(0, maxVol)
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, 0)
                            showFullscreenHud("Volume ${(nextVol * 100 / maxVol)}%")
                        }
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val consumed = dragging
                    dragging = false
                    consumed
                }
                else -> false
            }
        }
    }

    private fun showFullscreenHud(text: String) {
        fullscreenHudText.text = text
        fullscreenHudText.visibility = View.VISIBLE
        hudHideJob?.cancel()
        hudHideJob = scope.launch {
            delay(900)
            fullscreenHudText.visibility = View.GONE
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (customView != null && !isInPictureInPictureMode && !shuttingDown) {
            try {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .build()
                enterPictureInPictureMode(params)
            } catch (_: Exception) {
            }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            fullscreenHudText.visibility = View.GONE
        }
        updateGestureState()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_UP) {
            when {
                event.keyCode == KeyEvent.KEYCODE_ESCAPE -> {
                    when {
                        logsOverlayVisible -> { closeLogsOverlay(); return true }
                        verifyOverlayVisible -> { closeVerifyOverlay(); return true }
                        shutdownConfirmVisible -> { hideShutdownConfirm(); return true }
                        customView != null -> { hideFullscreen(); return true }
                    }
                }
                event.keyCode == KeyEvent.KEYCODE_F5 ||
                    (event.keyCode == KeyEvent.KEYCODE_R && event.isCtrlPressed) -> {
                    if (webviewEnabled && !verifyOverlayVisible && customView == null) {
                        webView.reload()
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null
        verifyPollJob?.cancel()
        sleepTimerJob?.cancel()
        hudHideJob?.cancel()
        NodeService.onStatusChange = null
        scope.cancel()
        try {
            verifyWebView.stopLoading()
            (verifyWebView.parent as? ViewGroup)?.removeView(verifyWebView)
            verifyWebView.destroy()
        } catch (_: Exception) {
        }
        try {
            webView.stopLoading()
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }
}
