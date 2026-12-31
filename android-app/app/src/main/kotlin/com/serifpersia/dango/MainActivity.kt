package com.serifpersia.dango

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.provider.Settings
import android.util.Log
import android.util.Rational
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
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
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    companion object {
        const val TAG = "DangoMain"
        const val CHANNEL_ANIME_ALERTS = "anime_available"
        const val EXTRA_OPEN_PATH = "extra_open_path"
        private val SLEEP_OPTIONS = listOf(0, 15, 30, 45, 60)
    }

    private var devMode = false
    private var startUrl = ""

    private lateinit var webView: WebView
    private lateinit var swipeRefreshLayout: DangoSwipeRefreshLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var statusText: TextView
    private lateinit var bootOverlay: View
    private lateinit var bootActions: View
    private lateinit var bootLogsBtn: Button
    private lateinit var bootRetryBtn: Button

    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var fullscreenHudText: TextView

    private lateinit var verifyOverlay: View
    private lateinit var verifyStatusDot: View
    private lateinit var verifyHostText: TextView
    private lateinit var verifyStatusText: TextView
    private lateinit var verifyUseCookieBtn: Button
    private lateinit var verifyReloadBtn: ImageButton
    private lateinit var verifyOpenBrowserBtn: ImageButton
    private lateinit var verifyCloseBtn: ImageButton
    private lateinit var verifyProgressBar: ProgressBar
    private lateinit var verifyWebView: WebView

    private lateinit var shutdownOverlay: View
    private lateinit var serverPanel: View
    private lateinit var serverQrContainer: View
    private lateinit var serverQrImage: ImageView
    private lateinit var localUrlRow: View
    private lateinit var serverLocalUrlText: TextView
    private lateinit var lanUrlRow: View
    private lateinit var serverLanUrlText: TextView
    private lateinit var webViewSwitch: Switch
    private lateinit var anilistThemeSwitch: Switch
    private lateinit var restartServerBtn: Button
    private lateinit var viewLogsBtn: Button
    private lateinit var stopServerBtn: Button

    private lateinit var logsOverlay: View
    private lateinit var logsCountText: TextView
    private lateinit var logsClearBtn: Button
    private lateinit var logsCopyBtn: ImageButton
    private lateinit var logsCloseBtn: ImageButton
    private lateinit var logsScroll: ScrollView
    private lateinit var logsText: TextView

    private lateinit var shutdownConfirmOverlay: View
    private lateinit var shutdownConfirmText: TextView
    private lateinit var shutdownConfirmSubtext: TextView
    private lateinit var webViewSwitchConfirmRow: View
    private lateinit var webViewSwitchConfirm: Switch
    private lateinit var anilistThemeSwitchConfirm: Switch
    private lateinit var sleepTimerStatusText: TextView
    private lateinit var sleepChips: Map<Int, Button>
    private lateinit var quickLogsBtn: Button
    private lateinit var quickRestartBtn: Button
    private lateinit var shutdownConfirmAccept: Button
    private lateinit var shutdownConfirmCancel: Button

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    @Suppress("DEPRECATION")
    private var savedSystemUiVisibility: Int = 0
    private var savedOrientation: Int = 0
    private var savedScreenBrightness: Float = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE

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
    private var anilistThemeEnabled = false
    private var webViewLoaded = false
    private var edgeSwipeEnabled = false
    private var suppressSwitchCallbacks = false
    private var lastVerifyUrl: String? = null
    private var currentLanUrl: String? = null
    private var currentLocalUrl: String = ""

    private var verifyPollJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var hudHideJob: Job? = null
    private var waitJob: Job? = null
    private var qrJob: Job? = null
    private var sleepTimerMinutes = 0

    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var pendingDownloadUrl: String? = null
    private var pendingDownloadFileName: String = "dango-backup.db"

    private var fileChooserLauncher: ActivityResultLauncher<Intent>? = null
    private var notificationPermissionLauncher: ActivityResultLauncher<String>? = null
    private var pendingOpenPath: String? = null
    private var createDocumentLauncher: ActivityResultLauncher<Intent>? = null

    private val statusChangeListener: (Boolean) -> Unit = { running ->
        if (!running && !devMode && !NodeService.isRestarting) {
            runOnUiThread {
                if (!isFinishing && !shuttingDown && !NodeService.isRestarting) {
                    finish()
                }
            }
        }
    }

    private val logLineListener: (String) -> Unit = { line ->
        if (logsOverlayVisible) {
            runOnUiThread {
                if (logsOverlayVisible) {
                    appendLiveLogLine(line)
                }
            }
        }
    }

    private val edgeSwipeThresholdPx by lazy { resources.displayMetrics.density * 18f }
    private val swipeTriggerDistancePx by lazy {
        maxOf(
            resources.displayMetrics.density * 220f,
            resources.displayMetrics.widthPixels * 0.42f
        )
    }
    private val swipeMaxVerticalDriftPx by lazy { resources.displayMetrics.density * 28f }
    private val refreshTriggerDistancePx by lazy { (resources.displayMetrics.density * 160f).toInt() }

    inner class DangoBridge {
        @JavascriptInterface
        fun isDangoApp(): Boolean = true

        @JavascriptInterface
        fun getNotificationPermission(): String {
            return if (Build.VERSION.SDK_INT >= 33) {
                when {
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                        PackageManager.PERMISSION_GRANTED &&
                        NotificationManagerCompat.from(this@MainActivity).areNotificationsEnabled() -> "granted"
                    shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) -> "default"
                    getSharedPreferences(SetupActivity.PREFS_NAME, MODE_PRIVATE)
                        .getBoolean("notif_perm_requested", false) -> "denied"
                    else -> "default"
                }
            } else {
                if (NotificationManagerCompat.from(this@MainActivity).areNotificationsEnabled()) {
                    "granted"
                } else {
                    "denied"
                }
            }
        }

        @JavascriptInterface
        fun requestNotificationPermission() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= 33) {
                    val granted =
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                            PackageManager.PERMISSION_GRANTED
                    if (granted && NotificationManagerCompat.from(this@MainActivity).areNotificationsEnabled()) {
                        dispatchNotifPermissionResult("granted")
                        return@runOnUiThread
                    }
                    val prefs = getSharedPreferences(SetupActivity.PREFS_NAME, MODE_PRIVATE)
                    val alreadyRequested = prefs.getBoolean("notif_perm_requested", false)
                    val shouldRationale =
                        shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
                    if (!granted && (!alreadyRequested || shouldRationale)) {
                        prefs.edit().putBoolean("notif_perm_requested", true).apply()
                        notificationPermissionLauncher?.launch(Manifest.permission.POST_NOTIFICATIONS)
                        return@runOnUiThread
                    }
                }
                if (!NotificationManagerCompat.from(this@MainActivity).areNotificationsEnabled()) {
                    openAppNotificationSettings()
                } else {
                    dispatchNotifPermissionResult("granted")
                }
            }
        }

        @JavascriptInterface
        fun openNotificationSettings() {
            runOnUiThread { openAppNotificationSettings() }
        }

        @JavascriptInterface
        fun showAnimeNotification(title: String, body: String, openPath: String, tag: String) {
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            if (!NotificationManagerCompat.from(this@MainActivity).areNotificationsEnabled()) {
                return
            }
            createAnimeAlertsChannel()
            val safePath = if (openPath.startsWith("/")) openPath else "/$openPath"
            val intent = Intent(this@MainActivity, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_PATH, safePath)
            }
            val notifId = (tag.ifBlank { "$title|$body" }).hashCode().let {
                if (it == 0 || it == NodeService.NOTIFICATION_ID) 1002 else kotlin.math.abs(it)
            }
            val pendingIntent = PendingIntent.getActivity(
                this@MainActivity,
                notifId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(this@MainActivity, CHANNEL_ANIME_ALERTS)
                .setSmallIcon(R.drawable.ic_notification_dango)
                .setContentTitle(title.ifBlank { "Episode Available" })
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()
            try {
                getSystemService(NotificationManager::class.java).notify(notifId, notification)
            } catch (_: SecurityException) {
            } catch (_: Exception) {
            }
        }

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
        fun downloadWith1DM(url: String, title: String) {
            downloadWith1DM(url, title, "{}")
        }

        @JavascriptInterface
        fun downloadWith1DM(url: String, title: String, headersJson: String) {
            val rawResolved = resolveUrl(url)
            val resolved = unwrapProxyUrl(rawResolved)
            if (resolved.isBlank() || resolved.startsWith("blob:") || resolved.startsWith("data:")) {
                runOnUiThread {
                    Toast.makeText(
                        this@MainActivity,
                        "No direct stream URL found. Try switching server.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                return
            }

            val cleanTitle = title.ifBlank { "anime_video.mp4" }
            val headerMap = mutableMapOf<String, String>()
            try {
                if (headersJson.isNotBlank()) {
                    val obj = JSONObject(headersJson)
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val value = obj.optString(key, "").trim()
                        if (key.isNotBlank() && value.isNotBlank()) {
                            headerMap[key] = value
                        }
                    }
                }
            } catch (_: Exception) {
            }
            if (!headerMap.keys.any { it.equals("User-Agent", ignoreCase = true) }) {
                try {
                    val ua = webView.settings.userAgentString
                    if (!ua.isNullOrBlank()) headerMap["User-Agent"] = ua
                } catch (_: Exception) {
                }
            }
            val headerArray = headerMap.flatMap { (k, v) -> listOf(k, v) }.toTypedArray()
            val headerBundle = Bundle().apply {
                headerMap.forEach { (k, v) -> putString(k, v) }
            }

            runOnUiThread {
                val targetPackages = listOf(
                    "idm.internet.download.manager.plus",
                    "idm.internet.download.manager",
                    "com.dv.adm.pay",
                    "com.dv.adm"
                )
                for (pkg in targetPackages) {
                    try {
                        packageManager.getPackageInfo(pkg, 0)
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(resolved)).apply {
                            setPackage(pkg)
                            putExtra("title", cleanTitle)
                            putExtra("extra_filename", cleanTitle)
                            putExtra("com.android.extra.filename", cleanTitle)
                            putExtra("secure_uri", true)
                            if (headerArray.isNotEmpty()) {
                                putExtra("headers", headerArray)
                                putExtra("extra_headers", headerBundle)
                            }
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(intent)
                        return@runOnUiThread
                    } catch (_: Exception) {
                    }
                }

                try {
                    val fallback = Intent(Intent.ACTION_VIEW, Uri.parse(resolved)).apply {
                        putExtra("title", cleanTitle)
                        putExtra("extra_filename", cleanTitle)
                        putExtra("com.android.extra.filename", cleanTitle)
                        putExtra("secure_uri", true)
                        if (headerArray.isNotEmpty()) {
                            putExtra("headers", headerArray)
                            putExtra("extra_headers", headerBundle)
                        }
                    }
                    startActivity(Intent.createChooser(fallback, "Download with 1DM / App"))
                } catch (_: Exception) {
                    copyToClipboard("Stream URL", resolved)
                    Toast.makeText(
                        this@MainActivity,
                        "1DM+ / 1DM not found. Link copied to clipboard.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        private fun unwrapProxyUrl(candidate: String): String {
            if (candidate.isBlank()) return ""
            return try {
                val uri = Uri.parse(candidate)
                val nested = uri.getQueryParameter("url")
                    ?: uri.getQueryParameter("src")
                    ?: uri.getQueryParameter("target")
                if (!nested.isNullOrBlank() && (nested.startsWith("http://") || nested.startsWith("https://"))) {
                    nested
                } else {
                    candidate
                }
            } catch (_: Exception) {
                candidate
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
            URL(webView.url ?: startUrl)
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

        createAnimeAlertsChannel()
        pendingOpenPath = intent?.getStringExtra(EXTRA_OPEN_PATH)?.takeIf { it.isNotBlank() }

        bindViews()
        setupControls()
        setupActivityResultLaunchers()
        setupSwipeRefresh()
        setupWebView()
        setupBackNavigation()

        devMode = DevConfig.isEnabled(this)
        startUrl = if (devMode) DevConfig.getDevUrl(this) else NodeService.serverUrl(this)
        webView.visibility = View.INVISIBLE

        if (devMode) {
            webViewSwitchConfirmRow.visibility = View.GONE
            quickRestartBtn.visibility = View.GONE
            quickLogsBtn.visibility = View.GONE
            Log.i(TAG, "Dev server mode: loading $startUrl, node install skipped")
            waitForServer(startUrl, "$startUrl/api/health", waitForDrop = false)
        } else {
            NodeService.onStatusChange = statusChangeListener
            NodeService.start(this)
            waitForServer(startUrl, NodeService.healthUrl(this), waitForDrop = false)
        }
    }

    private fun bindViews() {
        webView = findViewById(R.id.webView)
        swipeRefreshLayout = findViewById(R.id.swipeRefreshLayout)
        progressBar = findViewById(R.id.progressBar)
        statusText = findViewById(R.id.statusText)
        bootOverlay = findViewById(R.id.bootOverlay)
        bootActions = findViewById(R.id.bootActions)
        bootLogsBtn = findViewById(R.id.bootLogsBtn)
        bootRetryBtn = findViewById(R.id.bootRetryBtn)

        fullscreenContainer = findViewById(R.id.fullscreenContainer)
        fullscreenHudText = findViewById(R.id.fullscreenHudText)

        verifyOverlay = findViewById(R.id.verifyOverlay)
        verifyStatusDot = findViewById(R.id.verifyStatusDot)
        verifyHostText = findViewById(R.id.verifyHostText)
        verifyStatusText = findViewById(R.id.verifyStatusText)
        verifyUseCookieBtn = findViewById(R.id.verifyUseCookieBtn)
        verifyReloadBtn = findViewById(R.id.verifyReloadBtn)
        verifyOpenBrowserBtn = findViewById(R.id.verifyOpenBrowserBtn)
        verifyCloseBtn = findViewById(R.id.verifyCloseBtn)
        verifyProgressBar = findViewById(R.id.verifyProgressBar)
        verifyWebView = findViewById(R.id.verifyWebView)

        shutdownOverlay = findViewById(R.id.shutdownOverlay)
        shutdownConfirmOverlay = findViewById(R.id.shutdownConfirmOverlay)
        shutdownConfirmText = findViewById(R.id.shutdownConfirmText)
        shutdownConfirmSubtext = findViewById(R.id.shutdownConfirmSubtext)
        webViewSwitchConfirmRow = findViewById(R.id.webViewSwitchConfirmRow)
        webViewSwitchConfirm = findViewById(R.id.webViewSwitchConfirm)
        anilistThemeSwitchConfirm = findViewById(R.id.anilistThemeSwitchConfirm)
        sleepTimerStatusText = findViewById(R.id.sleepTimerStatusText)
        sleepChips = mapOf(
            0 to findViewById(R.id.sleepChipOff),
            15 to findViewById(R.id.sleepChip15),
            30 to findViewById(R.id.sleepChip30),
            45 to findViewById(R.id.sleepChip45),
            60 to findViewById(R.id.sleepChip60),
        )
        quickLogsBtn = findViewById(R.id.quickLogsBtn)
        quickRestartBtn = findViewById(R.id.quickRestartBtn)
        shutdownConfirmAccept = findViewById(R.id.shutdownConfirmAccept)
        shutdownConfirmCancel = findViewById(R.id.shutdownConfirmCancel)

        serverPanel = findViewById(R.id.serverPanel)
        serverQrContainer = findViewById(R.id.serverQrContainer)
        serverQrImage = findViewById(R.id.serverQrImage)
        localUrlRow = findViewById(R.id.localUrlRow)
        serverLocalUrlText = findViewById(R.id.serverLocalUrlText)
        lanUrlRow = findViewById(R.id.lanUrlRow)
        serverLanUrlText = findViewById(R.id.serverLanUrlText)
        webViewSwitch = findViewById(R.id.webViewSwitch)
        anilistThemeSwitch = findViewById(R.id.anilistThemeSwitch)
        restartServerBtn = findViewById(R.id.restartServerBtn)
        viewLogsBtn = findViewById(R.id.viewLogsBtn)
        stopServerBtn = findViewById(R.id.stopServerBtn)

        logsOverlay = findViewById(R.id.logsOverlay)
        logsCountText = findViewById(R.id.logsCountText)
        logsClearBtn = findViewById(R.id.logsClearBtn)
        logsCopyBtn = findViewById(R.id.logsCopyBtn)
        logsCloseBtn = findViewById(R.id.logsCloseBtn)
        logsScroll = findViewById(R.id.logsScroll)
        logsText = findViewById(R.id.logsText)
    }

    private fun setupControls() {
        val prefs = getSharedPreferences(SetupActivity.PREFS_NAME, MODE_PRIVATE)
        webviewEnabled = prefs.getBoolean(SetupActivity.KEY_WEBVIEW_ENABLED, true)
        anilistThemeEnabled = prefs.getBoolean(SetupActivity.KEY_ANILIST_THEME, false)

        syncWebViewSwitches()
        syncAnilistThemeSwitches()
        updateSleepChips()

        webViewSwitch.setOnCheckedChangeListener { _, checked ->
            if (!suppressSwitchCallbacks) setWebViewEnabled(checked)
        }
        webViewSwitchConfirm.setOnCheckedChangeListener { _, checked ->
            if (!suppressSwitchCallbacks) setWebViewEnabled(checked)
        }
        anilistThemeSwitch.setOnCheckedChangeListener { _, checked ->
            if (!suppressSwitchCallbacks) setAnilistThemeEnabled(checked)
        }
        anilistThemeSwitchConfirm.setOnCheckedChangeListener { _, checked ->
            if (!suppressSwitchCallbacks) setAnilistThemeEnabled(checked)
        }

        sleepChips.forEach { (minutes, btn) ->
            btn.setOnClickListener { setSleepTimer(minutes) }
        }

        localUrlRow.setOnClickListener {
            if (currentLocalUrl.isNotBlank()) copyToClipboard("Local URL", currentLocalUrl)
        }
        lanUrlRow.setOnClickListener {
            currentLanUrl?.let { copyToClipboard("LAN URL", it) }
        }

        restartServerBtn.setOnClickListener { restartServer() }
        viewLogsBtn.setOnClickListener { showLogsOverlay() }
        stopServerBtn.setOnClickListener { gracefulShutdown() }

        quickLogsBtn.setOnClickListener {
            hideShutdownConfirm()
            showLogsOverlay()
        }
        quickRestartBtn.setOnClickListener {
            hideShutdownConfirm()
            restartServer()
        }

        bootLogsBtn.setOnClickListener { showLogsOverlay() }
        bootRetryBtn.setOnClickListener {
            if (devMode) {
                waitForServer(startUrl, "$startUrl/api/health", waitForDrop = false)
            } else {
                restartServer()
            }
        }

        logsClearBtn.setOnClickListener {
            NodeService.clearLogs()
            logsText.text = "Logs cleared."
            logsCountText.text = "0 lines"
        }
        logsCopyBtn.setOnClickListener {
            val text = NodeService.recentLogs().joinToString("\n")
            if (text.isBlank()) {
                Toast.makeText(this, "No logs to copy.", Toast.LENGTH_SHORT).show()
            } else {
                copyToClipboard("Server logs", text)
            }
        }
        logsCloseBtn.setOnClickListener { closeLogsOverlay() }

        shutdownConfirmAccept.setOnClickListener {
            if (shutdownConfirmVisible) {
                hideShutdownConfirm()
                gracefulShutdown()
            }
        }
        shutdownConfirmCancel.setOnClickListener { hideShutdownConfirm() }
        shutdownConfirmOverlay.setOnClickListener { hideShutdownConfirm() }
    }

    private fun copyToClipboard(label: String, text: String) {
        try {
            val cm = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText(label, text))
            Toast.makeText(this, "$label copied.", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
        }
    }

    private fun setupActivityResultLaunchers() {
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

        notificationPermissionLauncher =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                dispatchNotifPermissionResult(if (granted) "granted" else "denied")
            }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val openPath = intent.getStringExtra(EXTRA_OPEN_PATH)?.takeIf { it.isNotBlank() } ?: return
        if (serverReady && webViewLoaded) {
            val target = resolveUrl(openPath)
            if (target.isNotBlank()) {
                webView.loadUrl(target)
            }
        } else {
            pendingOpenPath = openPath
        }
    }

    private fun createAnimeAlertsChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ANIME_ALERTS,
            "Anime & Source Alerts",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Notifies when watched or tracked anime episodes have playable sources"
        }
        nm.createNotificationChannel(channel)
    }

    private fun dispatchNotifPermissionResult(status: String) {
        try {
            webView.evaluateJavascript(
                "window.__onDangoNotifPermission && window.__onDangoNotifPermission('$status')",
                null
            )
        } catch (_: Exception) {
        }
    }

    private fun openAppNotificationSettings() {
        try {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(
                this,
                "Enable notifications in Android Settings > Apps.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun setupSwipeRefresh() {
        updateSwipeRefreshColor()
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
    }

    private fun updateSwipeRefreshColor() {
        val color = if (anilistThemeEnabled) {
            ContextCompat.getColor(this, R.color.dango_accent)
        } else {
            0xFF8B5CF6.toInt()
        }
        swipeRefreshLayout.setColorSchemeColors(color)
        swipeRefreshLayout.setProgressBackgroundColorSchemeColor(
            ContextCompat.getColor(this, R.color.dango_surface)
        )
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun setupWebView() {
        webView.setBackgroundColor(ContextCompat.getColor(this, R.color.dango_bg))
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
                if (!serverReady) return
                if (newProgress >= 100) {
                    progressBar.visibility = View.GONE
                } else if (bootOverlay.visibility == View.VISIBLE) {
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
                savedOrientation = requestedOrientation
                savedScreenBrightness = window.attributes.screenBrightness
                updateGestureState()
                enterImmersiveMode()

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
                exitFullscreenView()
            }

            override fun getDefaultVideoPoster(): Bitmap {
                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            }
        }

        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        webView.setOnTouchListener { _, event -> handleEdgeSwipe(event) }
    }

    private fun setupBackNavigation() {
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
                    customView != null -> exitFullscreenView()
                    serverPanel.visibility == View.VISIBLE -> gracefulShutdown()
                    webView.canGoBack() -> webView.goBack()
                    else -> gracefulShutdown()
                }
            }
        })
    }

    private fun enterImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            savedSystemUiVisibility = window.decorView.systemUiVisibility
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                )
        }
    }

    private fun exitImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.show(
                WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
            )
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = savedSystemUiVisibility
        }
    }

    private fun exitFullscreenView() {
        if (customView == null) return

        webView.visibility = View.VISIBLE
        fullscreenContainer.visibility = View.GONE
        fullscreenHudText.visibility = View.GONE
        hudHideJob?.cancel()
        customView?.let { fullscreenContainer.removeView(it) }

        exitImmersiveMode()
        try {
            requestedOrientation = savedOrientation
        } catch (_: Exception) {
        }

        // Restore window brightness adjusted by fullscreen gesture
        val lp = window.attributes
        lp.screenBrightness = savedScreenBrightness
        window.attributes = lp
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val callback = customViewCallback
        customViewCallback = null
        customView = null
        callback?.onCustomViewHidden()
        updateGestureState()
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
            Toast.makeText(this, "Export failed.", Toast.LENGTH_LONG).show()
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
                            check(
                                input.read(header) == header.size &&
                                    header.contentEquals("SQLite format 3\u0000".toByteArray(Charsets.US_ASCII))
                            ) {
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

                if (!swipeActive) {
                    return false
                }

                val driftTooLarge = abs(dy) > swipeMaxVerticalDriftPx
                val directionWrong = horizontalDistance < 0f
                val swipedOutward = horizontalDistance >= swipeTriggerDistancePx

                if (swipedOutward && mostlyHorizontal && !driftTooLarge && !directionWrong) {
                    swipeEdgeTriggered = true
                    showShutdownConfirm()
                    return true
                }

                if (driftTooLarge || directionWrong) {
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
                window.__dangoAnilistEnabled = true;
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
                            border-radius: 10px !important;
                        }
                        ::-webkit-scrollbar {
                            width: 4px;
                            height: 4px;
                        }
                        ::-webkit-scrollbar-thumb {
                            background: #26374d;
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
                    if (!window.__dangoAnilistEnabled) return;
                    var header = document.querySelector('header');
                    if (header) {
                        var imgs = header.querySelectorAll('img');
                        for (var k = 0; k < imgs.length; k++) {
                            var img = imgs[k];
                            var hint = ((img.getAttribute('src') || '') + ' ' + (img.getAttribute('alt') || '')).toLowerCase();
                            if (hint.indexOf('logo') === -1 && hint.indexOf('dango') === -1) continue;
                            var box = img.closest('a, button') || img.parentElement;
                            if (box && !box.getAttribute('data-anilist-brand')) {
                                box.setAttribute('data-anilist-brand', '1');
                                box.style.border = 'none';
                                box.style.background = 'transparent';
                                box.style.width = 'auto';
                                box.style.height = 'auto';
                                box.style.padding = '0 6px';
                                box.innerHTML = '<span style="font-weight:800;font-size:19px;letter-spacing:-0.02em;color:#f1f5f9;">dan<span style="color:#3db4f2;">go</span></span>';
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
                if (document.body && !window.__dangoAnilistObserver) {
                    try {
                        window.__dangoAnilistObserver = true;
                        new MutationObserver(function() { polishDom(); }).observe(document.body, {
                            childList: true,
                            subtree: true
                        });
                    } catch (e) {
                        window.__dangoAnilistObserver = false;
                    }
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
        updateSwipeRefreshColor()

        val url = webView.url
        if (url.isNullOrBlank() || !isDangoServerUrl(url)) return

        if (enabled) {
            injectAnilistTheme()
        } else {
            // Reload cleanly so stylesheet rule replacements & logo swaps revert completely.
            webView.evaluateJavascript(
                "window.__dangoAnilistEnabled = false; var s = document.getElementById('dango-anilist-theme'); if (s) s.remove();",
                null
            )
            if (webviewEnabled && serverReady) {
                webView.reload()
            }
        }
    }

    private fun syncAnilistThemeSwitches() {
        suppressSwitchCallbacks = true
        if (anilistThemeSwitch.isChecked != anilistThemeEnabled) {
            anilistThemeSwitch.isChecked = anilistThemeEnabled
        }
        if (anilistThemeSwitchConfirm.isChecked != anilistThemeEnabled) {
            anilistThemeSwitchConfirm.isChecked = anilistThemeEnabled
        }
        suppressSwitchCallbacks = false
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

        verifyWebView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress in 1..99) {
                    verifyProgressBar.visibility = View.VISIBLE
                    verifyProgressBar.progress = newProgress
                } else {
                    verifyProgressBar.visibility = View.GONE
                }
            }
        }

        verifyWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString().orEmpty()
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    lastVerifyUrl = url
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

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (!url.isNullOrBlank() && url != "about:blank") {
                    lastVerifyUrl = url
                    updateVerifyHeader(url, hasCookie = false)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (!url.isNullOrBlank() && url != "about:blank") {
                    lastVerifyUrl = url
                }
                scope.launch { checkAndUpdateVerifyCookie(url ?: lastVerifyUrl) }
            }
        }

        verifyUseCookieBtn.setOnClickListener {
            val targetUrl = verifyWebView.url ?: lastVerifyUrl
            scope.launch {
                val cf = withContext(Dispatchers.IO) { extractCfClearance(targetUrl) }
                if (cf.isNullOrBlank()) {
                    Toast.makeText(
                        this@MainActivity,
                        "cf_clearance not found yet. Finish verification on the page first.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@launch
                }

                copyToClipboard("cf_clearance", cf)
                closeVerifyOverlay()

                val quoted = JSONObject.quote(cf)
                val js = """
                    (function(val) {
                        function isVisible(el) {
                            return !!(el && (el.offsetWidth || el.offsetHeight || el.getClientRects().length));
                        }
                        var all = Array.prototype.slice.call(document.querySelectorAll('input[type="text"], input:not([type]), textarea')).filter(isVisible);
                        var target = null;
                        for (var i = 0; i < all.length; i++) {
                            var meta = ((all[i].name || '') + ' ' + (all[i].id || '') + ' ' + (all[i].placeholder || '')).toLowerCase();
                            if (/clearance|cf_clearance|cookie/.test(meta)) {
                                target = all[i];
                                break;
                            }
                        }
                        if (!target) {
                            var modalInputs = Array.prototype.slice.call(document.querySelectorAll('[role="dialog"] input[type="text"], .modal input[type="text"], [role="dialog"] textarea')).filter(isVisible);
                            if (modalInputs.length) target = modalInputs[modalInputs.length - 1];
                        }
                        if (!target && all.length) target = all[all.length - 1];
                        if (target) {
                            var proto = target.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                            var setter = Object.getOwnPropertyDescriptor(proto, 'value').set;
                            setter.call(target, val);
                            target.dispatchEvent(new Event('input', { bubbles: true }));
                            target.dispatchEvent(new Event('change', { bubbles: true }));
                        }
                    })($quoted);
                """.trimIndent()
                webView.evaluateJavascript(js, null)

                Toast.makeText(
                    this@MainActivity,
                    "cf_clearance captured & filled! Tap Submit.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        verifyReloadBtn.setOnClickListener {
            val current = verifyWebView.url ?: lastVerifyUrl
            if (!current.isNullOrBlank() && current != "about:blank") {
                verifyWebView.reload()
            }
        }

        verifyOpenBrowserBtn.setOnClickListener {
            val current = verifyWebView.url ?: lastVerifyUrl
            if (!current.isNullOrBlank() && current != "about:blank") {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(current)))
                } catch (_: Exception) {
                    Toast.makeText(this, "No browser available.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        verifyCloseBtn.setOnClickListener { closeVerifyOverlay() }
    }

    private fun showVerifyOverlay() {
        verifyOverlayVisible = true
        lastVerifyUrl = null
        verifyHostText.text = "Verification"
        verifyStatusText.text = "Complete check, then tap Use Cookie"
        verifyStatusText.setTextColor(ContextCompat.getColor(this, R.color.dango_text_secondary))
        verifyStatusDot.setBackgroundResource(R.drawable.dot_pending)
        verifyUseCookieBtn.alpha = 0.72f
        verifyProgressBar.visibility = View.GONE
        verifyOverlay.visibility = View.VISIBLE
        updateGestureState()

        verifyPollJob?.cancel()
        verifyPollJob = scope.launch {
            while (isActive && verifyOverlayVisible) {
                val url = verifyWebView.url ?: lastVerifyUrl
                checkAndUpdateVerifyCookie(url)
                delay(1000)
            }
        }
    }

    private fun openVerifyOverlay(url: String) {
        showVerifyOverlay()
        lastVerifyUrl = url
        updateVerifyHeader(url, hasCookie = false)
        verifyWebView.loadUrl(url)
    }

    private fun closeVerifyOverlay() {
        verifyOverlayVisible = false
        verifyPollJob?.cancel()
        verifyPollJob = null
        lastVerifyUrl = null
        verifyProgressBar.visibility = View.GONE
        verifyOverlay.visibility = View.GONE
        verifyWebView.stopLoading()
        verifyWebView.loadUrl("about:blank")
        updateGestureState()
    }

    private suspend fun checkAndUpdateVerifyCookie(url: String?) {
        if (!verifyOverlayVisible) return
        val hasCookie = withContext(Dispatchers.IO) { !extractCfClearance(url).isNullOrBlank() }
        if (!verifyOverlayVisible) return
        updateVerifyHeader(url, hasCookie)
    }

    private fun updateVerifyHeader(url: String?, hasCookie: Boolean) {
        val host = try {
            if (!url.isNullOrBlank() && url != "about:blank") Uri.parse(url).host else null
        } catch (_: Exception) {
            null
        }
        verifyHostText.text = host?.takeIf { it.isNotBlank() } ?: "Verification"
        if (hasCookie) {
            verifyStatusDot.setBackgroundResource(R.drawable.dot_online)
            verifyStatusText.text = "cf_clearance ready — tap Use Cookie"
            verifyStatusText.setTextColor(ContextCompat.getColor(this, R.color.dango_success))
            verifyUseCookieBtn.alpha = 1.0f
        } else {
            verifyStatusDot.setBackgroundResource(R.drawable.dot_pending)
            verifyStatusText.text = "Complete check, then tap Use Cookie"
            verifyStatusText.setTextColor(ContextCompat.getColor(this, R.color.dango_text_secondary))
            verifyUseCookieBtn.alpha = 0.72f
        }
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
                cm.getCookie("http://$host")?.let { candidates.add(it) }
                val parts = host.split(".")
                if (parts.size > 2) {
                    val parentDomain = parts.takeLast(2).joinToString(".")
                    cm.getCookie("https://$parentDomain")?.let { candidates.add(it) }
                }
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

    private fun showShutdownConfirm() {
        shutdownConfirmVisible = true
        shutdownConfirmText.text = "Quick Controls"
        shutdownConfirmSubtext.text = if (swipeFromLeftEdge) {
            "Opened from left edge — adjust settings or stop dango."
        } else {
            "Opened from right edge — adjust settings or stop dango."
        }
        shutdownConfirmOverlay.alpha = 0f
        shutdownConfirmOverlay.visibility = View.VISIBLE
        shutdownConfirmOverlay.animate().alpha(1f).setDuration(160).start()
        updateGestureState()
    }

    private fun hideShutdownConfirm() {
        shutdownConfirmVisible = false
        shutdownConfirmOverlay.animate().cancel()
        shutdownConfirmOverlay.visibility = View.GONE
        swipeEdgeTriggered = false
        swipeActive = false
        updateGestureState()
    }

    private fun waitForServer(pageUrl: String, healthUrl: String, waitForDrop: Boolean) {
        waitJob?.cancel()
        bootActions.visibility = View.GONE
        statusText.text = when {
            waitForDrop -> "Restarting dango..."
            devMode -> "Connecting to dev server..."
            else -> "Starting dango..."
        }
        bootOverlay.visibility = View.VISIBLE
        statusText.visibility = View.VISIBLE
        progressBar.visibility = View.VISIBLE
        webView.visibility = View.INVISIBLE

        waitJob = scope.launch {
            if (waitForDrop) {
                withContext(Dispatchers.IO) {
                    for (i in 1..20) {
                        if (!isHealthReady(healthUrl)) break
                        delay(500)
                    }
                }
                statusText.text = "Starting dango..."
            }

            val ready = withContext(Dispatchers.IO) {
                for (i in 1..120) {
                    if (!isActive) return@withContext false
                    if (isHealthReady(healthUrl)) {
                        return@withContext true
                    }
                    delay(1000)
                }
                false
            }

            if (!isActive || shuttingDown) return@launch
            if (ready) {
                onServerReady(pageUrl)
            } else {
                progressBar.visibility = View.GONE
                statusText.text = if (devMode) {
                    "Dev server unreachable at $pageUrl"
                } else {
                    "Server failed to start."
                }
                bootActions.visibility = View.VISIBLE
            }
        }
    }

    private fun pollHealthOnce() {
        if (waitJob?.isActive == true) return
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
        bootActions.visibility = View.GONE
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
        suppressSwitchCallbacks = true
        if (webViewSwitch.isChecked != webviewEnabled) {
            webViewSwitch.isChecked = webviewEnabled
        }
        if (webViewSwitchConfirm.isChecked != webviewEnabled) {
            webViewSwitchConfirm.isChecked = webviewEnabled
        }
        suppressSwitchCallbacks = false
    }

    private fun enterWebViewMode(url: String = startUrl) {
        serverPanel.visibility = View.GONE
        webView.visibility = View.VISIBLE
        updateGestureState()
        if (serverReady && !webViewLoaded) {
            webViewLoaded = true
            val deepLink = pendingOpenPath
            pendingOpenPath = null
            val targetUrl = if (!deepLink.isNullOrBlank()) {
                try {
                    val base = URL(url)
                    "${base.protocol}://${base.authority}${if (deepLink.startsWith("/")) deepLink else "/$deepLink"}"
                } catch (_: Exception) {
                    url
                }
            } else {
                url
            }
            webView.loadUrl(targetUrl)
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
        val port = NodeService.serverPort(this)
        currentLocalUrl = "http://localhost:$port"
        serverLocalUrlText.text = currentLocalUrl

        val lanIp = getLanIp()
        if (lanIp != null) {
            val lanUrl = "http://$lanIp:$port"
            currentLanUrl = lanUrl
            serverLanUrlText.text = lanUrl
            lanUrlRow.visibility = View.VISIBLE
            serverQrContainer.visibility = View.VISIBLE
            qrJob?.cancel()
            val sizePx = (resources.displayMetrics.density * 148).toInt()
            qrJob = scope.launch {
                val qr = withContext(Dispatchers.Default) { generateQrBitmap(lanUrl, sizePx) }
                if (qr != null) {
                    serverQrImage.setImageBitmap(qr)
                    serverQrContainer.visibility = View.VISIBLE
                } else {
                    serverQrContainer.visibility = View.GONE
                }
            }
        } else {
            currentLanUrl = null
            lanUrlRow.visibility = View.GONE
            serverQrContainer.visibility = View.GONE
        }
    }

    private fun generateQrBitmap(content: String, sizePx: Int): Bitmap? {
        return try {
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
            val pixels = IntArray(sizePx * sizePx)
            val fg = 0xFF0B1622.toInt()
            val bg = 0xFFFFFFFF.toInt()
            for (y in 0 until sizePx) {
                val offset = y * sizePx
                for (x in 0 until sizePx) {
                    pixels[offset + x] = if (matrix.get(x, y)) fg else bg
                }
            }
            Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.RGB_565)
        } catch (_: Exception) {
            null
        }
    }

    private fun showLogsOverlay() {
        logsOverlayVisible = true
        val lines = NodeService.recentLogs()
        logsText.text = if (lines.isEmpty()) "No logs yet." else lines.joinToString("\n")
        logsCountText.text = "${lines.size} lines • Live"
        logsOverlay.visibility = View.VISIBLE
        NodeService.onLogLine = logLineListener
        updateGestureState()
        logsScroll.post { logsScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun appendLiveLogLine(line: String) {
        val current = logsText.text?.toString().orEmpty()
        if (current == "No logs yet." || current == "Logs cleared.") {
            logsText.text = line
        } else {
            val lines = NodeService.recentLogs()
            logsText.text = lines.joinToString("\n")
        }
        val count = NodeService.recentLogs().size
        logsCountText.text = "$count lines • Live"
        logsScroll.post { logsScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun closeLogsOverlay() {
        logsOverlayVisible = false
        if (NodeService.onLogLine === logLineListener) {
            NodeService.onLogLine = null
        }
        logsOverlay.visibility = View.GONE
        updateGestureState()
    }

    private fun restartServer() {
        if (devMode || shuttingDown) return
        serverReady = false
        webViewLoaded = false
        serverPanel.visibility = View.GONE
        closeLogsOverlay()
        NodeService.restart(this)
        waitForServer(startUrl, NodeService.healthUrl(this), waitForDrop = true)
    }

    private fun setSleepTimer(minutes: Int) {
        sleepTimerMinutes = minutes
        sleepTimerJob?.cancel()
        updateSleepChips()
        if (minutes == 0) {
            sleepTimerStatusText.text = "Sleep timer: Off"
            Toast.makeText(this, "Sleep timer off", Toast.LENGTH_SHORT).show()
            return
        }
        sleepTimerStatusText.text = "Sleep timer: ${minutes}m active"
        Toast.makeText(this, "dango will pause & shut down in ${minutes}m", Toast.LENGTH_SHORT).show()
        val durationMs = minutes * 60_000L
        sleepTimerJob = scope.launch {
            delay(durationMs)
            webView.evaluateJavascript(
                "document.querySelectorAll('video,audio').forEach(function(m){try{m.pause();}catch(e){}});",
                null
            )
            gracefulShutdown()
        }
    }

    private fun updateSleepChips() {
        val activeText = ContextCompat.getColor(this, R.color.dango_accent)
        val inactiveText = ContextCompat.getColor(this, R.color.dango_text_secondary)
        SLEEP_OPTIONS.forEach { minutes ->
            val btn = sleepChips[minutes] ?: return@forEach
            val selected = minutes == sleepTimerMinutes
            btn.setBackgroundResource(if (selected) R.drawable.bg_chip_active else R.drawable.bg_chip)
            btn.setTextColor(if (selected) activeText else inactiveText)
            btn.isSelected = selected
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
        waitJob?.cancel()
        qrJob?.cancel()
        sleepTimerJob?.cancel()
        verifyPollJob?.cancel()
        hudHideJob?.cancel()
        verifyOverlayVisible = false
        logsOverlayVisible = false
        if (NodeService.onLogLine === logLineListener) NodeService.onLogLine = null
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
                } else if (!devMode && !NodeService.isRestarting) {
                    pollHealthOnce()
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (!isInPictureInPictureMode && customView == null) {
            try {
                webView.onPause()
            } catch (_: Exception) {
            }
        }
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
                    showFullscreenHud(if (delta > 0) "Seek +10s" else "Seek -10s")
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
        fullscreenHudText.animate().cancel()
        fullscreenHudText.text = text
        fullscreenHudText.alpha = 1f
        fullscreenHudText.visibility = View.VISIBLE
        hudHideJob?.cancel()
        hudHideJob = scope.launch {
            delay(850)
            fullscreenHudText.animate()
                .alpha(0f)
                .setDuration(180)
                .withEndAction { fullscreenHudText.visibility = View.GONE }
                .start()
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
                        customView != null -> { exitFullscreenView(); return true }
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
        waitJob?.cancel()
        qrJob?.cancel()
        verifyPollJob?.cancel()
        sleepTimerJob?.cancel()
        hudHideJob?.cancel()
        if (NodeService.onStatusChange === statusChangeListener) {
            NodeService.onStatusChange = null
        }
        if (NodeService.onLogLine === logLineListener) {
            NodeService.onLogLine = null
        }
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
