package com.serifpersia.dango

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

class SetupActivity : AppCompatActivity() {

    companion object {
        const val TAG = "DangoSetup"
        const val PREFS_NAME = "dango_prefs"
        const val KEY_INSTALLED_VERSION = "installed_version"
        const val KEY_BUNDLED_VERSION = "bundled_custom_version"
        const val BUNDLED_ASSET_NAME = "dango-custom.tgz"
        const val BUNDLED_CUSTOM_VERSION = "4.2.0-animereborn-10"
        const val KEY_WEBVIEW_ENABLED = "webview_enabled"
        const val KEY_ANILIST_THEME = "anilist_theme"
        const val NPM_REGISTRY = "https://registry.npmjs.org/@serifpersia/dango/latest"
        const val DANGO_PACKAGE = "@serifpersia/dango"
        const val RELEASE_API = "https://api.github.com/repos/serifpersia/dango/releases/latest"
        const val RELEASE_DOWNLOADS =
            "https://github.com/serifpersia/dango/releases/latest/download"
        val APK_ASSET =
            Regex("com\\.serifpersia\\.dango-v(\\d+)\\.(\\d+)\\.(\\d+)-(?:universal|arm64-v8a|armeabi-v7a)\\.apk")
        private const val MAX_LOG_LINES = 300
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var statusTitle: TextView
    private lateinit var statusSubtitle: TextView
    private lateinit var versionText: TextView
    private lateinit var actionCard: View
    private lateinit var devServerLabel: TextView
    private lateinit var devServerUrlInput: EditText
    private lateinit var updateBtn: Button
    private lateinit var appUpdateBtn: Button
    private lateinit var launchBtn: Button
    private lateinit var retryBtn: Button
    private lateinit var prefsCard: View
    private lateinit var browserSwitch: Switch
    private lateinit var setupAnilistSwitch: Switch
    private lateinit var swipeHintContainer: View
    private lateinit var progressCard: View
    private lateinit var progressBar: ProgressBar
    private lateinit var progressText: TextView
    private lateinit var logCard: View
    private lateinit var copySetupLogBtn: ImageButton
    private lateinit var logScroll: ScrollView
    private lateinit var logOutputText: TextView

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var latestVersion: String? = null
    private var latestAppVersion: String? = null
    private var installedServerVersion: String? = null
    private var pendingInstall: File? = null
    @Volatile
    private var nodeProcess: Process? = null
    private var lastFailedWasUpdate = false
    private val logLines = ArrayDeque<String>(MAX_LOG_LINES)
    private val logLock = Any()
    private var logFlushJob: Job? = null

    @SuppressLint("SetTextI18n")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)

        Log.i(TAG, "=== SetupActivity onCreate ===")

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        cleanupStaleApkDownloads()

        statusTitle = findViewById(R.id.statusTitle)
        statusSubtitle = findViewById(R.id.statusSubtitle)
        versionText = findViewById(R.id.versionText)
        actionCard = findViewById(R.id.actionCard)
        devServerLabel = findViewById(R.id.devServerLabel)
        devServerUrlInput = findViewById(R.id.devServerUrlInput)
        updateBtn = findViewById(R.id.updateBtn)
        appUpdateBtn = findViewById(R.id.appUpdateBtn)
        launchBtn = findViewById(R.id.launchBtn)
        retryBtn = findViewById(R.id.retryBtn)
        prefsCard = findViewById(R.id.prefsCard)
        browserSwitch = findViewById(R.id.browserSwitch)
        setupAnilistSwitch = findViewById(R.id.setupAnilistSwitch)
        swipeHintContainer = findViewById(R.id.swipeHintContainer)
        progressCard = findViewById(R.id.progressCard)
        progressBar = findViewById(R.id.progressBar)
        progressText = findViewById(R.id.progressText)
        logCard = findViewById(R.id.logCard)
        copySetupLogBtn = findViewById(R.id.copySetupLogBtn)
        logScroll = findViewById(R.id.logScroll)
        logOutputText = findViewById(R.id.logOutputText)

        browserSwitch.isChecked = prefs.getBoolean(KEY_WEBVIEW_ENABLED, true)
        browserSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(KEY_WEBVIEW_ENABLED, checked).apply()
        }

        setupAnilistSwitch.isChecked = prefs.getBoolean(KEY_ANILIST_THEME, false)
        setupAnilistSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(KEY_ANILIST_THEME, checked).apply()
        }

        updateBtn.setOnClickListener {
            Log.i(TAG, "Update button clicked")
            startInstall(true)
        }
        appUpdateBtn.setOnClickListener {
            latestAppVersion?.let(::startAppUpdate)
        }
        retryBtn.setOnClickListener {
            if (installedServerVersion == null) {
                scope.launch { checkState() }
            } else {
                startInstall(lastFailedWasUpdate)
            }
        }
        copySetupLogBtn.setOnClickListener {
            val text = synchronized(logLock) { logLines.joinToString("\n") }
            if (text.isBlank()) {
                Toast.makeText(this, "No logs to copy.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val cm = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("dango-install-log", text))
            Toast.makeText(this, "Install log copied.", Toast.LENGTH_SHORT).show()
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        launchBtn.setOnClickListener {
            Log.i(TAG, "Launch button clicked")
            if (DevConfig.isEnabled(this)) {
                DevConfig.setDevUrl(this, devServerUrlInput.text.toString())
            } else {
                requestBatteryExemption()
            }
            startActivity(Intent(this, MainActivity::class.java))
        }

        scope.launch {
            Log.i(TAG, "Starting checkState coroutine")
            if (DevConfig.isEnabled(this@SetupActivity)) {
                showDevServerMode()
                return@launch
            }
            checkState()
        }
    }

    override fun onResume() {
        super.onResume()
        val file = pendingInstall ?: return
        if (!file.exists()) {
            pendingInstall = null
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !packageManager.canRequestPackageInstalls()
        ) {
            return
        }
        launchInstaller(file)
    }

    private fun showDevServerMode() {
        statusTitle.text = "dango"
        statusSubtitle.text = "Dev server mode"
        versionText.visibility = View.GONE
        actionCard.visibility = View.VISIBLE
        devServerLabel.visibility = View.VISIBLE
        devServerUrlInput.setText(DevConfig.getDevUrl(this))
        devServerUrlInput.visibility = View.VISIBLE
        updateBtn.visibility = View.GONE
        appUpdateBtn.visibility = View.GONE
        retryBtn.visibility = View.GONE
        launchBtn.text = "Launch dev server"
        launchBtn.visibility = View.VISIBLE
        prefsCard.visibility = View.VISIBLE
        browserSwitch.visibility = View.GONE
        swipeHintContainer.visibility = View.GONE
        progressCard.visibility = View.GONE
        logCard.visibility = View.GONE
    }

    private suspend fun checkState() {
        Log.i(TAG, "checkState: showing loading")
        showLoading("Checking setup...")

        val installedVersion = prefs.getString(KEY_INSTALLED_VERSION, null)
        val installedBundled = prefs.getString(KEY_BUNDLED_VERSION, null)
        val hasBundledAsset = hasBundledTarball()
        val needsInstall = installedVersion == null || (hasBundledAsset && installedBundled != BUNDLED_CUSTOM_VERSION)
        installedServerVersion = installedVersion
        Log.i(TAG, "checkState: installedVersion=$installedVersion bundled=$installedBundled hasAsset=$hasBundledAsset")

        if (needsInstall) {
            lastFailedWasUpdate = false
            showProgress("Extracting runtime payload...")
            val payloadDir = File(filesDir, "payload")
            val payloadOk = File(payloadDir, ".payload_ok").exists()
            val extractedOk = withContext(Dispatchers.IO) {
                if (!File(payloadDir, "npm/bin/npm-cli.js").exists() ||
                    !File(payloadDir, "etc/tls/cert.pem").exists() ||
                    !payloadOk
                ) {
                    appendLog("Extracting files to device...")
                    extractPayload(payloadDir)
                } else {
                    true
                }
            }

            if (!extractedOk) {
                showFailure("Payload extraction failed. Tap Retry to try again.")
                return
            }

            val label = if (hasBundledAsset) "Installing bundled custom dango..." else "Installing dango via npm..."
            showProgress(label)
            val success = runNpmInstall(false)
            if (success) {
                val version = withContext(Dispatchers.IO) { readInstalledVersion() }
                    ?: BUNDLED_CUSTOM_VERSION
                installedServerVersion = version
                prefs.edit().apply {
                    putString(KEY_INSTALLED_VERSION, version)
                    if (hasBundledAsset) {
                        putString(KEY_BUNDLED_VERSION, BUNDLED_CUSTOM_VERSION)
                    }
                    apply()
                }
                Log.i(TAG, "Install successful, version=$version")
                showInstalled(version)
                if (!hasBundledAsset) {
                    checkForUpdate(version)
                }
                checkForAppUpdate()
            } else {
                Log.e(TAG, "Install failed")
                showFailure("Installation failed. Check the output below.")
            }
            return
        }

        showInstalled(installedVersion!!)
        if (!hasBundledAsset) {
            checkForUpdate(installedVersion)
        }
        checkForAppUpdate()
    }

    private fun hasBundledTarball(): Boolean = try {
        assets.open(BUNDLED_ASSET_NAME).use { true }
    } catch (_: Exception) {
        false
    }

    private fun extractBundledTarball(dataDir: File): File? = try {
        val outFile = File(dataDir, BUNDLED_ASSET_NAME)
        assets.open(BUNDLED_ASSET_NAME).use { input ->
            outFile.outputStream().use { output -> input.copyTo(output) }
        }
        appendLog("Using bundled custom server: ${outFile.name} (${outFile.length() / 1024} KB)")
        outFile
    } catch (_: Exception) {
        null
    }

    private fun getDangoDir(): File {
        val prefix = File(filesDir, "payload")
        return File(prefix, "lib/node_modules/$DANGO_PACKAGE")
    }

    @SuppressLint("SetTextI18n")
    private suspend fun runNpmInstall(isUpdate: Boolean): Boolean {
        Log.i(TAG, "runNpmInstall: isUpdate=$isUpdate")

        try {
            val payloadDir = File(filesDir, "payload")
            val dataDir = File(filesDir, "data")
            dataDir.mkdirs()

            val nativeLibDir = applicationInfo.nativeLibraryDir
            val nodeBin = File(nativeLibDir, "libnode.so")
            val npmCli = File(payloadDir, "npm/bin/npm-cli.js")
            val libDir = File(payloadDir, "lib")

            if (!nodeBin.exists()) {
                appendLog("ERROR: node binary not found in nativeLibraryDir")
                return false
            }

            if (!npmCli.exists()) {
                appendLog("ERROR: npm not found at ${npmCli.absolutePath}")
                return false
            }

            val prefixDir = payloadDir
            File(prefixDir, "lib/node_modules").mkdirs()
            File(prefixDir, "bin").mkdirs()

            val bundledFile = if (!isUpdate) withContext(Dispatchers.IO) { extractBundledTarball(dataDir) } else null
            val cmd = when {
                bundledFile != null -> arrayOf("install", "-g", "--ignore-scripts", bundledFile.absolutePath)
                isUpdate -> arrayOf("install", "-g", "--ignore-scripts", "$DANGO_PACKAGE@latest")
                else -> arrayOf("install", "-g", "--ignore-scripts", DANGO_PACKAGE)
            }

            appendLog("Running: node npm-cli.js ${cmd.joinToString(" ")}")

            val pb = ProcessBuilder(
                nodeBin.absolutePath,
                npmCli.absolutePath,
                *cmd
            )
            pb.directory(dataDir)
            pb.environment().apply {
                put("HOME", dataDir.absolutePath)
                put("PATH", "$nativeLibDir:${payloadDir.absolutePath}/bin:/system/bin")
                put("LD_LIBRARY_PATH", libDir.absolutePath)
                val certFile = File(payloadDir, "etc/tls/cert.pem").absolutePath
                put("OPENSSL_CONF", File(payloadDir, "etc/tls/openssl.cnf").absolutePath)
                put("SSL_CERT_FILE", certFile)
                put("NODE_EXTRA_CA_CERTS", certFile)
                put("PREFIX", prefixDir.absolutePath)
                put("npm_config_prefix", prefixDir.absolutePath)
                put("npm_config_cache", File(dataDir, ".npm").absolutePath)
                put("npm_config_tmp", File(dataDir, "tmp").absolutePath)
                put("NODE_PATH", File(prefixDir, "lib/node_modules").absolutePath)
            }
            pb.redirectErrorStream(true)

            val proc = withContext(Dispatchers.IO) { pb.start() }
            nodeProcess = proc

            withContext(Dispatchers.IO) {
                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        appendLog(line)
                    }
                }
            }
            flushLogBuffer()

            val exitCode = withContext(Dispatchers.IO) { proc.waitFor() }
            if (nodeProcess === proc) nodeProcess = null
            appendLog("npm exited with code $exitCode")

            if (exitCode != 0) {
                Log.e(TAG, "npm install failed with exit code $exitCode")
                return false
            }

            val serverDist = File(payloadDir, "lib/node_modules/$DANGO_PACKAGE/server/dist/server.js")
            if (serverDist.exists()) {
                appendLog("dango installed successfully!")
                return true
            } else {
                appendLog("ERROR: dango server not found after install")
                return false
            }
        } catch (e: Exception) {
            Log.e(TAG, "runNpmInstall exception", e)
            appendLog("ERROR: ${e.javaClass.simpleName}: ${e.message}")
            flushLogBuffer()
            return false
        }
    }

    private fun getDeviceAbi(): String {
        for (abi in Build.SUPPORTED_ABIS) {
            if (abi == "arm64-v8a" || abi == "armeabi-v7a") {
                return abi
            }
        }
        return "arm64-v8a"
    }

    private fun extractPayload(targetDir: File): Boolean {
        targetDir.mkdirs()

        val deviceAbi = getDeviceAbi()
        Log.i(TAG, "extractPayload: device ABI is $deviceAbi")

        val files = mutableListOf<String>()

        try {
            assets.open("payload/manifest.txt").use { stream ->
                stream.bufferedReader().readLines().filter { it.isNotBlank() }.toCollection(files)
            }
        } catch (_: Exception) {
            try {
                assets.list("payload")?.forEach { top ->
                    scanAssets("payload/$top", files)
                }
            } catch (_: Exception) {
            }
        }

        if (files.isEmpty()) {
            appendLog("ERROR: No payload assets found in APK.")
            return false
        }

        var extracted = 0
        var failed = 0
        val abis = listOf("arm64-v8a", "armeabi-v7a")

        for (assetPath in files) {
            try {
                val rel = when {
                    assetPath.startsWith("payload/common/") ->
                        assetPath.removePrefix("payload/common/")
                    assetPath.startsWith("payload/$deviceAbi/lib/") ->
                        "lib/" + assetPath.removePrefix("payload/$deviceAbi/lib/")
                    abis.any { assetPath.startsWith("payload/$it/") } ->
                        continue
                    else ->
                        assetPath.removePrefix("payload/")
                }

                val outFile = File(targetDir, rel)
                outFile.parentFile?.mkdirs()
                assets.open(assetPath).use { input ->
                    outFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                extracted++
            } catch (e: Exception) {
                failed++
                Log.w(TAG, "extractPayload: failed to extract $assetPath: ${e.message}")
            }
        }
        val symlinksOk = recreateLibSymlinks(targetDir, deviceAbi)
        Log.i(TAG, "extractPayload: extracted=$extracted failed=$failed symlinksOk=$symlinksOk")
        if (failed > 0) {
            appendLog("WARNING: $failed payload files failed to extract.")
        }
        return extracted > 0 && symlinksOk
    }

    private fun recreateLibSymlinks(targetDir: File, deviceAbi: String): Boolean {
        val lines = try {
            assets.open("payload/aliases.txt").bufferedReader().readLines()
        } catch (_: Exception) {
            return true
        }
        val prefix = "$deviceAbi/"
        var ok = true
        for (line in lines) {
            val parts = line.trim().split(" ")
            if (parts.size != 2 || parts.any { it.isEmpty() }) continue
            if (!parts[0].startsWith(prefix) || !parts[1].startsWith(prefix)) continue
            val linkFile = File(targetDir, parts[0].removePrefix(prefix))
            val targetFile = File(targetDir, parts[1].removePrefix(prefix))
            if (!targetFile.exists()) {
                ok = false
                continue
            }
            try {
                linkFile.delete()
                android.system.Os.symlink(targetFile.absolutePath, linkFile.absolutePath)
            } catch (_: Exception) {
                try {
                    targetFile.copyTo(linkFile, overwrite = true)
                } catch (_: Exception) {
                    ok = false
                }
            }
        }
        if (ok) {
            try {
                File(targetDir, ".payload_ok").createNewFile()
            } catch (_: Exception) {
            }
        }
        return ok
    }

    private fun scanAssets(path: String, out: MutableList<String>) {
        val children = assets.list(path) ?: emptyArray()
        if (children.isEmpty()) out.add(path)
        else for (child in children) scanAssets("$path/$child", out)
    }

    private fun fetchLatestVersion() {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(NPM_REGISTRY).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                connect()
            }
            if (conn.responseCode !in 200..299) {
                Log.w(TAG, "NPM registry returned HTTP ${conn.responseCode}")
                return
            }
            val body = conn.inputStream.bufferedReader().readText()
            val version = JSONObject(body).optString("version").ifBlank { null }
            if (version != null) {
                latestVersion = version
                Log.i(TAG, "fetchLatestVersion: $latestVersion")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to fetch latest version: ${e.message}")
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun readInstalledVersion(): String? {
        return try {
            val pkgJson = File(getDangoDir(), "package.json")
            if (pkgJson.exists()) {
                JSONObject(pkgJson.readText()).optString("version").ifBlank { null }
            } else null
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read installed version: ${e.message}")
            null
        }
    }

    private suspend fun checkForUpdate(currentVersion: String) {
        withContext(Dispatchers.IO) { fetchLatestVersion() }

        val candidate = latestVersion
        if (candidate != null && candidate != currentVersion) {
            showUpdateAvailable(currentVersion, candidate)
        }
    }

    private suspend fun checkForAppUpdate() {
        val installed = installedAppVersion() ?: return
        val latest = withContext(Dispatchers.IO) { fetchLatestAppVersion() } ?: return
        if (isNewerVersion(latest, installed)) {
            showAppUpdateAvailable(latest)
        }
    }

    private fun installedAppVersion(): String? {
        return try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read app version: ${e.message}")
            null
        }
    }

    private fun isNewerVersion(candidate: String, current: String): Boolean {
        val a = candidate.split(".").map { it.toIntOrNull() ?: 0 }
        val b = current.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until 3) {
            val diff = (a.getOrNull(i) ?: 0) - (b.getOrNull(i) ?: 0)
            if (diff != 0) return diff > 0
        }
        return false
    }

    private fun fetchLatestAppVersion(): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(RELEASE_API).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("Accept", "application/vnd.github+json")
                connect()
            }
            if (conn.responseCode !in 200..299) {
                Log.w(TAG, "GitHub API returned HTTP ${conn.responseCode}")
                return null
            }
            val body = conn.inputStream.bufferedReader().readText()
            val assets = JSONObject(body).getJSONArray("assets")
            var version: String? = null
            for (i in 0 until assets.length()) {
                val match = APK_ASSET.find(assets.getJSONObject(i).optString("name")) ?: continue
                val candidate =
                    "${match.groupValues[1]}.${match.groupValues[2]}.${match.groupValues[3]}"
                val current = version
                if (current == null || isNewerVersion(candidate, current)) {
                    version = candidate
                }
            }
            Log.i(TAG, "fetchLatestAppVersion: $version")
            version
        } catch (e: Exception) {
            Log.w(TAG, "Failed to fetch latest app version: ${e.message}")
            null
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    @SuppressLint("SetTextI18n")
    private fun showAppUpdateAvailable(version: String) {
        latestAppVersion = version
        actionCard.visibility = View.VISIBLE
        appUpdateBtn.text = "Update app to v$version"
        appUpdateBtn.visibility = View.VISIBLE
        appendLog("App v$version is available.")
    }

    private fun startAppUpdate(version: String) {
        appUpdateBtn.isEnabled = false
        showProgress("Downloading app v$version...")
        scope.launch {
            val file = withContext(Dispatchers.IO) { downloadApk(version) }
            val current = installedServerVersion
            if (file == null) {
                appendLog("App download failed. Try again.")
                if (current != null) {
                    showInstalled(current)
                    val remote = latestVersion
                    if (remote != null && remote != current) {
                        showUpdateAvailable(current, remote)
                    }
                }
                showAppUpdateAvailable(version)
                appUpdateBtn.isEnabled = true
                logCard.visibility = View.VISIBLE
                return@launch
            }
            appendLog("Download complete, opening installer...")
            launchInstaller(file)
            appUpdateBtn.isEnabled = true
            if (current != null) {
                showInstalled(current)
                val remote = latestVersion
                if (remote != null && remote != current) {
                    showUpdateAvailable(current, remote)
                }
            }
            showAppUpdateAvailable(version)
        }
    }

    private fun downloadApk(version: String): File? {
        val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return null
        val finalFile = File(dir, "dango-app-v$version.apk")
        val tmpFile = File(dir, "dango-app-v$version.apk.tmp")
        val assets = listOf(
            "com.serifpersia.dango-v$version-${getDeviceAbi()}.apk",
            "com.serifpersia.dango-v$version-universal.apk",
        )
        for (asset in assets) {
            tmpFile.delete()
            val conn = try {
                (URL("$RELEASE_DOWNLOADS/$asset").openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15000
                    readTimeout = 30000
                    connect()
                }
            } catch (e: Exception) {
                Log.w(TAG, "APK download failed for $asset: ${e.message}")
                continue
            }
            try {
                if (conn.responseCode !in 200..299) {
                    Log.w(TAG, "APK download $asset returned HTTP ${conn.responseCode}")
                    continue
                }
                val expectedBytes = conn.contentLengthLong
                val copied = conn.inputStream.use { input ->
                    tmpFile.outputStream().use { output -> input.copyTo(output) }
                }
                if (copied > 0 && (expectedBytes < 0 || copied == expectedBytes)) {
                    finalFile.delete()
                    if (tmpFile.renameTo(finalFile)) {
                        return finalFile
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "APK download failed for $asset: ${e.message}")
            } finally {
                conn.disconnect()
            }
            tmpFile.delete()
        }
        return null
    }

    private fun cleanupStaleApkDownloads() {
        val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return
        val stale = dir.listFiles { file -> file.name.startsWith("dango-app-v") } ?: return
        stale.forEach { file ->
            Log.i(TAG, "Removing leftover APK ${file.name}")
            runCatching { file.delete() }
        }
    }

    private fun launchInstaller(file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !packageManager.canRequestPackageInstalls()
        ) {
            pendingInstall = file
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }
        pendingInstall = null
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            startActivity(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open installer: ${e.message}")
            Toast.makeText(this, "Couldn't open the installer", Toast.LENGTH_LONG).show()
        }
    }

    @SuppressLint("SetTextI18n")
    private fun showLoading(text: String) {
        statusTitle.text = "dango"
        statusSubtitle.text = text
        versionText.visibility = View.GONE
        actionCard.visibility = View.GONE
        prefsCard.visibility = View.GONE
        swipeHintContainer.visibility = View.GONE
        retryBtn.visibility = View.GONE
        progressCard.visibility = View.VISIBLE
        progressBar.visibility = View.VISIBLE
        progressText.text = text
        logCard.visibility = View.GONE
    }

    @SuppressLint("SetTextI18n")
    private fun showInstalled(version: String) {
        statusTitle.text = "dango"
        statusSubtitle.text = "Ready to launch"
        val appVersion = installedAppVersion()
        versionText.text = if (appVersion != null) "Server v$version  •  App v$appVersion" else "Server v$version"
        versionText.visibility = View.VISIBLE
        actionCard.visibility = View.VISIBLE
        devServerLabel.visibility = View.GONE
        devServerUrlInput.visibility = View.GONE
        updateBtn.visibility = View.GONE
        appUpdateBtn.visibility = View.GONE
        retryBtn.visibility = View.GONE
        launchBtn.text = "Launch dango"
        launchBtn.visibility = View.VISIBLE
        prefsCard.visibility = View.VISIBLE
        browserSwitch.visibility = View.VISIBLE
        swipeHintContainer.visibility = View.VISIBLE
        progressCard.visibility = View.GONE
        logCard.visibility = View.GONE
    }

    @SuppressLint("SetTextI18n")
    private fun showUpdateAvailable(current: String, latest: String) {
        statusTitle.text = "Update available"
        statusSubtitle.text = "Server v$current → v$latest"
        actionCard.visibility = View.VISIBLE
        retryBtn.visibility = View.GONE
        updateBtn.text = "Update server to v$latest"
        updateBtn.visibility = View.VISIBLE
        launchBtn.text = "Continue with v$current"
        launchBtn.visibility = View.VISIBLE
        prefsCard.visibility = View.VISIBLE
        swipeHintContainer.visibility = View.VISIBLE
        progressCard.visibility = View.GONE
        logCard.visibility = View.GONE
    }

    @SuppressLint("SetTextI18n")
    private fun showProgress(text: String) {
        statusTitle.text = "dango"
        statusSubtitle.text = text
        versionText.visibility = View.GONE
        actionCard.visibility = View.GONE
        prefsCard.visibility = View.GONE
        swipeHintContainer.visibility = View.GONE
        progressCard.visibility = View.VISIBLE
        progressBar.visibility = View.VISIBLE
        progressText.text = text
        logCard.visibility = View.VISIBLE
    }

    @SuppressLint("SetTextI18n")
    private fun showFailure(message: String) {
        statusTitle.text = "Setup issue"
        statusSubtitle.text = message
        progressCard.visibility = View.GONE
        actionCard.visibility = View.VISIBLE
        updateBtn.visibility = View.GONE
        launchBtn.visibility = View.GONE
        retryBtn.visibility = View.VISIBLE
        logCard.visibility = View.VISIBLE
    }

    private fun appendLog(line: String) {
        val lines = line.split("\n").filter { it.isNotBlank() }
        if (lines.isEmpty()) return
        synchronized(logLock) {
            for (l in lines) {
                if (logLines.size >= MAX_LOG_LINES) {
                    logLines.removeFirst()
                }
                logLines.addLast(l)
            }
        }
        scheduleLogFlush()
    }

    private fun scheduleLogFlush() {
        if (logFlushJob?.isActive == true) return
        logFlushJob = scope.launch {
            delay(200)
            flushLogBuffer()
        }
    }

    private fun flushLogBuffer() {
        val text = synchronized(logLock) {
            logLines.joinToString("\n")
        }
        logOutputText.text = text
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun requestBatteryExemption() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (pm.isIgnoringBatteryOptimizations(packageName)) return
            if (prefs.getBoolean("battery_exemption_asked", false)) return
            prefs.edit().putBoolean("battery_exemption_asked", true).apply()
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            try {
                startActivity(intent)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        } catch (_: Exception) {
        }
    }

    private fun startInstall(isUpdate: Boolean) {
        lastFailedWasUpdate = isUpdate
        showProgress(if (isUpdate) "Updating dango server..." else "Installing dango server...")

        scope.launch {
            val success = runNpmInstall(isUpdate)
            if (success) {
                val version = withContext(Dispatchers.IO) { readInstalledVersion() }
                    ?: latestVersion ?: "unknown"
                installedServerVersion = version
                prefs.edit().putString(KEY_INSTALLED_VERSION, version).apply()
                showInstalled(version)
                checkForUpdate(version)
            } else {
                showFailure(
                    if (isUpdate) "Update failed. Check the output below."
                    else "Installation failed. Check the output below."
                )
            }
        }
    }

    private suspend fun isServerHealthy(): Boolean = withContext(Dispatchers.IO) {
        if (!NodeService.isRunning) return@withContext false
        NodeService.isHealthy(NodeService.healthUrl(this@SetupActivity))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (DevConfig.isEnabled(this) || isFinishing) return
        scope.launch {
            if (!isServerHealthy()) return@launch
            startActivity(Intent(this@SetupActivity, MainActivity::class.java))
        }
    }

    override fun onDestroy() {
        logFlushJob?.cancel()
        nodeProcess?.destroy()
        nodeProcess = null
        scope.cancel()
        super.onDestroy()
    }
}
