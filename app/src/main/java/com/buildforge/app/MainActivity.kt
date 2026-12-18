package com.buildforge.app

import android.Manifest
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Base64
import android.view.View
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.buildforge.app.core.ApkInstaller
import com.buildforge.app.core.AppPrefs
import com.buildforge.app.core.GitHubApiClient
import com.buildforge.app.core.SecureTokenStore
import com.buildforge.app.core.ZipApkManager
import com.buildforge.app.databinding.ActivityMainBinding
import com.buildforge.app.model.GitHubRepo
import com.buildforge.app.model.WebAuthState
import com.buildforge.app.model.WorkflowRun
import com.buildforge.app.service.BuildWatchService
import com.buildforge.app.service.InstallResultReceiver
import com.buildforge.app.ui.RepoAdapter
import com.buildforge.app.ui.WorkflowRunAdapter
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val executor = Executors.newSingleThreadExecutor()
    private var selectedRepo: GitHubRepo? = null
    private var latestBuiltRepo: GitHubRepo? = null
    private var latestBuiltRun: WorkflowRun? = null
    private var installReceiver: InstallResultReceiver? = null
    private lateinit var repoAdapter: RepoAdapter
    private lateinit var runAdapter: WorkflowRunAdapter

    private val pickLocalZipLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) handlePickedLocalZip(uri)
    }

    private val pickUploadZipLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) handleUploadAndBuildZip(uri)
    }

    private val requestNotifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.etClientId.setText(AppPrefs.getClientId(this))
        binding.etClientSecret.setText(SecureTokenStore.getClientSecret(this))
        setupRecyclerViews()
        setupListeners()
        registerInstallReceiver()
        updateFilterButtonLabel()
        handleDeepLink(intent)

        val savedUser = AppPrefs.getUsername(this)
        val savedToken = SecureTokenStore.getToken(this)
        if (!savedToken.isNullOrEmpty()) {
            if (!savedUser.isNullOrEmpty()) {
                binding.tvConnectedUser.text = "@$savedUser"
                binding.tvConnectedUser.visibility = View.VISIBLE
            }
            binding.tvStatus.text = getString(R.string.token_saved)
            loadRepos()
            refreshUsername(savedToken)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
    }

    private fun handleDeepLink(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "buildforge" || data.host != "auth") return

        val code = data.getQueryParameter("code") ?: return
        val returnedState = data.getQueryParameter("state") ?: ""
        val savedWebAuth = AppPrefs.getWebAuth(this)
        AppPrefs.clearWebAuth(this)

        if (savedWebAuth == null || returnedState != savedWebAuth.state) {
            binding.tvStatus.text = "فشل التحقق من حالة تسجيل الدخول (state mismatch)"
            return
        }

        val clientId = AppPrefs.getClientId(this)
        val clientSecret = SecureTokenStore.getClientSecret(this)
        if (clientId.isEmpty()) {
            binding.tvStatus.text = getString(R.string.client_id_missing)
            return
        }

        binding.tvStatus.text = "جارٍ إتمام ربط حساب GitHub تلقائياً…"
        executor.execute {
            try {
                val token = GitHubApiClient.exchangeWebAuthCode(
                    clientId = clientId,
                    clientSecret = clientSecret,
                    code = code,
                    codeVerifier = savedWebAuth.verifier
                )
                SecureTokenStore.saveToken(applicationContext, token)
                val login = GitHubApiClient.fetchAuthenticatedUser(token)
                AppPrefs.saveUsername(applicationContext, login)
                runOnUiThread {
                    if (!login.isNullOrEmpty()) {
                        binding.tvConnectedUser.text = "@$login"
                        binding.tvConnectedUser.visibility = View.VISIBLE
                    }
                    binding.tvStatus.text = "تم ربط حساب GitHub تلقائياً بنجاح!"
                    loadRepos()
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    binding.tvStatus.text = "خطأ في إتمام الربط: ${e.message}"
                }
            }
        }
    }

    private fun startWebOAuthLogin() {
        val clientId = binding.etClientId.text.toString().trim()
        val clientSecret = binding.etClientSecret.text.toString().trim()
        if (clientId.isEmpty()) {
            binding.tvStatus.text = getString(R.string.client_id_missing)
            return
        }
        AppPrefs.saveClientId(this, clientId)
        SecureTokenStore.saveClientSecret(this, clientSecret)

        val state = randomUrlSafe(24)
        val verifier = randomUrlSafe(48)
        val challenge = sha256Base64Url(verifier)
        AppPrefs.saveWebAuth(this, WebAuthState(state = state, verifier = verifier))

        val authUri = Uri.parse("https://github.com/login/oauth/authorize").buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("redirect_uri", GitHubApiClient.REDIRECT_URI)
            .appendQueryParameter("scope", "repo workflow")
            .appendQueryParameter("state", state)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .build()

        binding.tvStatus.text = "جارٍ فتح GitHub للموافقة التلقائية…"
        startActivity(Intent(Intent.ACTION_VIEW, authUri))
    }

    private fun randomUrlSafe(numBytes: Int): String {
        val bytes = ByteArray(numBytes)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    private fun sha256Base64Url(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    private fun setupRecyclerViews() {
        repoAdapter = RepoAdapter { repo ->
            selectedRepo = repo
            binding.tvRunsHeader.text = repo.fullName
            loadRuns(repo)
        }
        binding.rvRepos.layoutManager = LinearLayoutManager(this)
        binding.rvRepos.adapter = repoAdapter

        runAdapter = WorkflowRunAdapter(
            onWatch = { run -> startWatch(selectedRepo, run) },
            onDownloadInstall = { run -> downloadArtifact(selectedRepo, run, saveOnly = false) },
            onSaveApk = { run -> downloadArtifact(selectedRepo, run, saveOnly = true) }
        )
        binding.rvRuns.layoutManager = LinearLayoutManager(this)
        binding.rvRuns.adapter = runAdapter
    }

    private fun setupListeners() {
        binding.btnLoginGitHub.setOnClickListener { startWebOAuthLogin() }

        binding.btnUploadZipBuild.setOnClickListener {
            val token = SecureTokenStore.getToken(this)
            if (token.isNullOrEmpty()) {
                binding.tvStatus.text = getString(R.string.token_missing)
                return@setOnClickListener
            }
            pickUploadZipLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
        }

        binding.btnResultDownloadInstall.setOnClickListener {
            val repo = latestBuiltRepo
            val run = latestBuiltRun
            if (repo != null && run != null) {
                downloadArtifact(repo, run, saveOnly = false)
            }
        }

        binding.btnResultSaveApk.setOnClickListener {
            val repo = latestBuiltRepo
            val run = latestBuiltRun
            if (repo != null && run != null) {
                downloadArtifact(repo, run, saveOnly = true)
            }
        }

        binding.btnSaveToken.setOnClickListener {
            val token = binding.etToken.text.toString().trim()
            if (token.isEmpty()) {
                binding.tvStatus.text = getString(R.string.token_missing)
                return@setOnClickListener
            }
            SecureTokenStore.saveToken(this, token)
            binding.etToken.setText("")
            binding.tvStatus.text = getString(R.string.token_saved)
            refreshUsername(token)
            loadRepos()
        }

        binding.btnDeleteToken.setOnClickListener {
            AppPrefs.clearWebAuth(this)
            AppPrefs.saveUsername(this, null)
            SecureTokenStore.deleteToken(this)
            binding.tvConnectedUser.visibility = View.GONE
            repoAdapter.submitList(emptyList())
            runAdapter.submitList(emptyList())
            binding.tvStatus.text = getString(R.string.token_deleted)
        }

        binding.btnLangToggle.setOnClickListener {
            val next = if (AppPrefs.getLang(this) == "ar") "en" else "ar"
            AppPrefs.saveLang(this, next)
            binding.tvStatus.text = if (next == "en") "Language saved: EN" else "تم حفظ اللغة: AR"
        }

        binding.switchKeepScreenOn.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        binding.btnFilterToggle.setOnClickListener {
            val current = AppPrefs.getProjectsFilter(this)
            val next = if (current == "app_only") "all" else "app_only"
            AppPrefs.saveProjectsFilter(this, next)
            updateFilterButtonLabel()
            loadRepos()
        }

        binding.btnRefreshRepos.setOnClickListener { loadRepos() }

        binding.btnStopWatch.setOnClickListener {
            BuildWatchService.stop(this)
            binding.tvStatus.text = getString(R.string.watch_stopped)
        }

        binding.btnPickZip.setOnClickListener {
            pickLocalZipLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
        }
    }

    private fun refreshUsername(token: String) {
        executor.execute {
            val login = GitHubApiClient.fetchAuthenticatedUser(token)
            if (!login.isNullOrEmpty()) {
                AppPrefs.saveUsername(this, login)
                runOnUiThread {
                    binding.tvConnectedUser.text = "@$login"
                    binding.tvConnectedUser.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun handleUploadAndBuildZip(uri: Uri) {
        val token = SecureTokenStore.getToken(this) ?: return
        val requestedName = binding.etNewRepoName.text.toString().trim()
        val isPrivate = binding.switchPrivateRepo.isChecked
        val fileBaseName = resolveDisplayName(uri).removeSuffix(".zip").ifEmpty { "buildforge-app" }
        val repoName = sanitizeRepoName(requestedName.ifEmpty { "$fileBaseName-${System.currentTimeMillis() % 10000}" })

        binding.btnResultDownloadInstall.isEnabled = false
        binding.btnResultSaveApk.isEnabled = false
        binding.progressBuild.visibility = View.VISIBLE
        binding.tvBuildStep.visibility = View.VISIBLE
        updateStep("1/4 • جارٍ فك ضغط ملف المشروع بأمان…", 5)

        executor.execute {
            try {
                val tempZip = File(cacheDir, "upload_${System.currentTimeMillis()}.zip")
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tempZip).use { output -> input.copyTo(output) }
                } ?: throw IllegalStateException("تعذر فتح ملف ZIP المختار")

                val projectRoot = ZipApkManager.extractProjectZipSafely(this, tempZip)

                runOnUiThread { updateStep("2/4 • جارٍ إنشاء مستودع GitHub: $repoName…", 15) }
                val repo = GitHubApiClient.createRepository(token, repoName, isPrivate)
                selectedRepo = repo

                GitHubApiClient.uploadDirectoryAsCommit(token, repo, projectRoot) { uploaded, total, path ->
                    val pct = 15 + ((uploaded.toFloat() / total.coerceAtLeast(1)) * 55f).toInt()
                    runOnUiThread {
                        updateStep("3/4 • رفع الملفات ($uploaded/$total): $path", pct)
                    }
                }

                runOnUiThread {
                    binding.tvRunsHeader.text = repo.fullName
                    updateStep("4/4 • اكتمل الرفع! جارٍ انتظار بدء بناء APK…", 75)
                }

                pollForBuildCompletion(token, repo)
            } catch (e: Throwable) {
                runOnUiThread {
                    binding.progressBuild.visibility = View.GONE
                    binding.tvBuildStep.text = "خطأ: ${e.message}"
                    binding.tvStatus.text = "Error: ${e.message}"
                }
            }
        }
    }

    private fun pollForBuildCompletion(token: String, repo: GitHubRepo) {
        val deadline = System.currentTimeMillis() + 15 * 60 * 1000L
        var watchStarted = false
        while (System.currentTimeMillis() < deadline) {
            try {
                val runs = GitHubApiClient.fetchWorkflowRuns(token, repo.owner, repo.name)
                runOnUiThread { runAdapter.submitList(runs) }
                val latest = runs.firstOrNull()
                if (latest != null) {
                    if (!watchStarted) {
                        watchStarted = true
                        runOnUiThread { startWatch(repo, latest) }
                    }
                    if (latest.status == "completed") {
                        latestBuiltRepo = repo
                        latestBuiltRun = latest
                        runOnUiThread {
                            if (latest.conclusion == "success") {
                                updateStep("اكتمل بناء APK بنجاح! اضغط تنزيل أو حفظ.", 100)
                                binding.btnResultDownloadInstall.isEnabled = true
                                binding.btnResultSaveApk.isEnabled = true
                                binding.tvStatus.text = "Build succeeded: ${repo.fullName}"
                            } else {
                                updateStep("انتهى البناء بالحالة: ${latest.conclusion}", 100)
                                binding.tvStatus.text = "Build finished: ${latest.conclusion}"
                            }
                        }
                        return
                    } else {
                        runOnUiThread {
                            updateStep("4/4 • جارٍ البناء على GitHub Actions (${latest.status})…", 88)
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            Thread.sleep(6_000L)
        }
    }

    private fun updateStep(text: String, progress: Int) {
        binding.tvBuildStep.text = text
        binding.progressBuild.progress = progress
        binding.tvStatus.text = text
    }

    private fun resolveDisplayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return c.getString(idx) ?: "project.zip"
            }
        }
        return "project.zip"
    }

    private fun sanitizeRepoName(raw: String): String {
        return raw.lowercase()
            .replace(Regex("[^a-z0-9._-]"), "-")
            .replace(Regex("-+"), "-")
            .trim('-')
            .ifEmpty { "buildforge-app" }
    }

    private fun updateFilterButtonLabel() {
        val filter = AppPrefs.getProjectsFilter(this)
        binding.btnFilterToggle.text = if (filter == "app_only") {
            getString(R.string.filter_app_only)
        } else {
            getString(R.string.filter_all)
        }
    }

    private fun loadRepos() {
        val token = SecureTokenStore.getToken(this)
        if (token.isNullOrEmpty()) {
            binding.tvStatus.text = getString(R.string.token_missing)
            return
        }
        val appOnly = AppPrefs.getProjectsFilter(this) == "app_only"
        binding.tvStatus.text = "Loading repositories…"
        executor.execute {
            try {
                val repos = GitHubApiClient.fetchRepos(token, appOnly)
                runOnUiThread {
                    repoAdapter.submitList(repos)
                    binding.tvStatus.text = "Loaded ${repos.size} repositories"
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    binding.tvStatus.text = "Error: ${e.message}"
                }
            }
        }
    }

    private fun loadRuns(repo: GitHubRepo) {
        val token = SecureTokenStore.getToken(this) ?: return
        binding.tvStatus.text = "Loading runs for ${repo.name}…"
        executor.execute {
            try {
                val runs = GitHubApiClient.fetchWorkflowRuns(token, repo.owner, repo.name)
                runOnUiThread {
                    runAdapter.submitList(runs)
                    binding.tvStatus.text = "Loaded ${runs.size} runs"
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    binding.tvStatus.text = "Error: ${e.message}"
                }
            }
        }
    }

    private fun startWatch(repo: GitHubRepo?, run: WorkflowRun) {
        if (repo == null) return
        requestNotificationPermissionIfNeeded()
        BuildWatchService.start(this, repo.owner, repo.name, run.id)
        binding.tvStatus.text = getString(R.string.watch_started)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted && !AppPrefs.wasNotifPermissionAsked(this)) {
                AppPrefs.markNotifPermissionAsked(this)
                requestNotifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun downloadArtifact(repo: GitHubRepo?, run: WorkflowRun, saveOnly: Boolean) {
        if (repo == null) return
        val token = SecureTokenStore.getToken(this)
        if (token.isNullOrEmpty()) {
            binding.tvStatus.text = getString(R.string.token_missing)
            return
        }
        binding.tvStatus.text = if (saveOnly) "جارٍ تنزيل وحفظ APK…" else "جارٍ تنزيل APK للتثبيت…"
        executor.execute {
            try {
                val artifacts = GitHubApiClient.fetchArtifacts(token, repo.owner, repo.name, run.id)
                val valid = artifacts.firstOrNull { !it.expired }
                    ?: throw IllegalStateException("لم يتم العثور على Artifact متاح لهذا البناء")
                val zipFile = File(cacheDir, "artifact_${valid.id}.zip")
                val ok = GitHubApiClient.downloadArtifactZip(token, valid.archiveDownloadUrl, zipFile)
                if (!ok) throw IllegalStateException("فشل تنزيل ملف البناء")
                val apkFile = ZipApkManager.extractApkFromZip(this, zipFile, "${repo.name}_${run.runNumber}")
                if (saveOnly) {
                    ZipApkManager.saveApkToDownloads(this, apkFile, "${repo.name}_run${run.runNumber}.apk")
                    runOnUiThread {
                        binding.tvStatus.text = getString(R.string.apk_saved_downloads)
                    }
                } else {
                    runOnUiThread { promptInstallApk(apkFile) }
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    binding.tvStatus.text = "Error: ${e.message}"
                }
            }
        }
    }

    private fun handlePickedLocalZip(uri: Uri) {
        binding.tvStatus.text = "Extracting APK safely…"
        executor.execute {
            try {
                val tempZip = File(cacheDir, "picked_${System.currentTimeMillis()}.zip")
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tempZip).use { output -> input.copyTo(output) }
                } ?: throw IllegalStateException("Cannot open selected ZIP")
                val apkFile = ZipApkManager.extractApkFromZip(this, tempZip, "local_build")
                runOnUiThread { promptInstallApk(apkFile) }
            } catch (e: Throwable) {
                runOnUiThread {
                    binding.tvStatus.text = "Error: ${e.message}"
                }
            }
        }
    }

    private fun promptInstallApk(apkFile: File) {
        if (!ApkInstaller.canInstallPackages(this)) {
            binding.tvStatus.text = "Enable Install Unknown Apps permission"
            ApkInstaller.openInstallPermissionSettings(this)
            return
        }
        executor.execute {
            try {
                ApkInstaller.installApk(this, apkFile)
            } catch (e: Throwable) {
                runOnUiThread {
                    binding.tvStatus.text = "Install error: ${e.message}"
                }
            }
        }
    }

    private fun registerInstallReceiver() {
        if (installReceiver != null) return
        val receiver = InstallResultReceiver { status, message ->
            runOnUiThread {
                val detail = if (message.isNotEmpty()) " ($message)" else ""
                binding.tvStatus.text = "Install: $status$detail"
            }
        }
        val filter = IntentFilter(ApkInstaller.ACTION_INSTALL_RESULT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(receiver, filter)
        }
        installReceiver = receiver
    }

    override fun onDestroy() {
        installReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Throwable) {
            }
        }
        installReceiver = null
        executor.shutdown()
        super.onDestroy()
    }
}
