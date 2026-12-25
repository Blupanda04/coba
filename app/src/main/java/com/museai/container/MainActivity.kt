package com.museai.container

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.museai.container.ui.AccountFilter
import com.museai.container.ui.AccountStatus
import com.museai.container.ui.AccountSwitcherScreen
import com.museai.container.ui.AddAccountSheet
import com.museai.container.ui.CardSoundEffects
import com.museai.container.ui.DailyActivityPoint
import com.museai.container.ui.GroupRoomPage
import com.museai.container.ui.HomeTab
import com.museai.container.ui.HomeTelemetry
import com.museai.container.ui.MuseAccount
import com.museai.container.ui.MuseUsageQuota
import com.museai.container.ui.MuseVaultTheme
import com.museai.container.ui.WebViewWorkspaceScreen
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private lateinit var accountRepository: AccountRepository
    private lateinit var telemetryCollector: TelemetryCollector
    private lateinit var backgroundWebViewHost: FrameLayout
    private lateinit var groupRoom: GroupRoom
    private val webViewManager = MuseWebViewManager()

    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingAvatarAccountId: String? = null

    private val avatarPickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        val targetId = pendingAvatarAccountId
        pendingAvatarAccountId = null
        if (targetId == null || uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val savedPath = withContext(Dispatchers.IO) {
                accountRepository.saveAvatarImage(targetId, uri)
            }
            if (savedPath != null) {
                updateAccountField(targetId) { it.copy(avatarPath = savedPath) }
                Toast.makeText(this@MainActivity, "Avatar diperbarui", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this@MainActivity, "Gagal memuat gambar", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = pendingFileCallback
        pendingFileCallback = null
        if (callback == null) return@registerForActivityResult

        val data = result.data
        val uris = parseFileChooserResult(result.resultCode, data)
        callback.onReceiveValue(uris)
    }

    private var accounts by mutableStateOf<List<MuseAccount>>(emptyList())
    private var selectedHomeTab by mutableStateOf(HomeTab.ACCOUNTS)
    private var selectedFilter by mutableStateOf(AccountFilter.ALL)
    private var activeAccountId by mutableStateOf<String?>(null)
    private var showAddSheet by mutableStateOf(false)
    private var telemetry by mutableStateOf(HomeTelemetry())
    private var dailyActivity by mutableStateOf<List<DailyActivityPoint>>(emptyList())
    private var cookieAccountIds by mutableStateOf<Set<String>>(emptySet())
    private var warmAccountIds by mutableStateOf<Set<String>>(emptySet())
    private var webViewRenderEpoch by mutableIntStateOf(0)
    private var sessionStartElapsedMs: Long = 0L
    private var lastHomeBackPressedMs: Long = 0L
    private lateinit var spaceWebViewBridge: SpaceWebViewBridge

    private var cardSoundEnabled by mutableStateOf(true)
    private var backgroundMonitorEnabled by mutableStateOf(true)
    private var vpnAccountIds by mutableStateOf<Set<String>>(emptySet())
    private var offerVpnFor by mutableStateOf<MuseAccount?>(null)
    private var vpnSwitching = false
    private var vpnInfo by mutableStateOf<String?>(null)
    private var update by mutableStateOf<AppUpdateInfo?>(null)
    private var updateStatus by mutableStateOf<String?>(null)
    private var updateApk: File? = null
    private var updateDownloading = false
    private var pendingVpnAccountId: String? = null
    private var openAfterVpnImport = false
    private var pendingVpnPermission: CompletableDeferred<Boolean>? = null

    private val vpnConfigLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        val targetId = pendingVpnAccountId ?: return@registerForActivityResult
        pendingVpnAccountId = null
        val openAfter = openAfterVpnImport
        openAfterVpnImport = false
        if (uri != null) {
            AccountVpn.import(this, targetId, uri)
                .onSuccess {
                    refreshVpnAccounts()
                    webViewManager.destroyWebView(targetId, clearCache = false)
                    warmAccountIds = webViewManager.warmAccountIds
                    groupRoom.invalidate(targetId)
                    Toast.makeText(this, "VPN terpasang di akun ini", Toast.LENGTH_SHORT).show()
                    if (openAfter) accounts.firstOrNull { it.id == targetId }?.let(::openAccount)
                }
                .onFailure {
                    Toast.makeText(this, "Config gagal: ${AccountVpn.reason(it)}", Toast.LENGTH_LONG).show()
                }
        }
    }

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        pendingVpnPermission?.complete(result.resultCode == Activity.RESULT_OK)
        pendingVpnPermission = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableHighRefreshRate()
        configureSystemBars(isHome = true)

        accountRepository = AccountRepository(this)
        telemetryCollector = TelemetryCollector(this)
        backgroundWebViewHost = object : FrameLayout(this) {
            override fun dispatchTouchEvent(ev: android.view.MotionEvent?): Boolean = false
        }.apply {
            isClickable = false
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        spaceWebViewBridge = SpaceWebViewBridge(::prepareAccountWebViewForSpace)
        groupRoom = GroupRoom(
            scope = lifecycleScope,
            spaceClient = CloudflareSpaceClient(this),
            webBridge = spaceWebViewBridge,
            onAccountTurnFinished = { accountId ->
                webViewManager.resetUnreadBaseline(accountId)
            }
        )
        accounts = accountRepository.loadAccounts()
        dailyActivity = accountRepository.loadRecentDailyActivity()
        refreshVpnAccounts()
        AccountVpn.onDown = {
            runOnUiThread {
                val id = activeAccountId
                if (!vpnSwitching && id != null && id in vpnAccountIds) {
                    returnToHome()
                    Toast.makeText(this, "VPN terputus, akun ditutup", Toast.LENGTH_LONG).show()
                }
            }
        }
        val appPrefs = getSharedPreferences("muse_app_prefs", MODE_PRIVATE)
        cardSoundEnabled = appPrefs.getBoolean("card_sound_enabled", true)
        backgroundMonitorEnabled = appPrefs.getBoolean("bg_monitor_enabled", true)
        CardSoundEffects.enabled = cardSoundEnabled
        MuseNotificationHelper.ensureChannels(this)
        requestNotificationPermissionIfNeeded()
        handleNotificationIntent(intent)

        if (!webViewManager.isMultiProfileSupported) {
            Toast.makeText(
                this,
                "WebView perangkat tidak mendukung Multi-Profile terisolasi.",
                Toast.LENGTH_LONG
            ).show()
        }

        setContent {
            MuseVaultTheme {
                val activeAccount = accounts.firstOrNull { it.id == activeAccountId }

                LaunchedEffect(activeAccountId, selectedHomeTab) {
                    configureSystemBars(isHome = activeAccountId == null, homeTab = selectedHomeTab)
                    if (activeAccountId == null) {
                        val isTelemetryTab = selectedHomeTab == HomeTab.MONITOR
                        refreshTelemetry(probeNetwork = telemetry.museOnline == null, checkCookies = true)
                        if (selectedHomeTab == HomeTab.GROUP_ROOM) {
                            refreshGroupRoom()
                            warmGroupRoomAgents()
                        }
                        if (isTelemetryTab) {
                            while (activeAccountId == null && selectedHomeTab == HomeTab.MONITOR) {
                                delay(5000L)
                                refreshTelemetry(probeNetwork = false, checkCookies = false)
                            }
                        }
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    // Full-size 1%-alpha host behind opaque Home UI keeps Chromium compositing & SSE streams awake at full speed
                    AndroidView(
                        factory = { backgroundWebViewHost },
                        modifier = Modifier
                            .fillMaxSize()
                            .alpha(0.01f)
                    )

                    if (activeAccount == null) {
                    BackHandler {
                        when {
                            showAddSheet -> showAddSheet = false
                            selectedHomeTab == HomeTab.GROUP_ROOM && groupRoom.replyingTo != null -> {
                                groupRoom.clearReplyTarget()
                            }
                            selectedHomeTab == HomeTab.GROUP_ROOM && groupRoom.activeMentionQuery() != null -> {
                                groupRoom.dismissMentionQuery()
                            }
                            selectedHomeTab != HomeTab.ACCOUNTS -> {
                                selectedHomeTab = HomeTab.ACCOUNTS
                            }
                            groupRoom.activeDispatchAccountIds.isNotEmpty() -> {
                                Toast.makeText(
                                    this@MainActivity,
                                    "Berjalan di latar agar balasan Muse tetap masuk",
                                    Toast.LENGTH_SHORT
                                ).show()
                                moveTaskToBack(true)
                            }
                            else -> {
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastHomeBackPressedMs <= 2000L) {
                                    moveTaskToBack(true)
                                } else {
                                    lastHomeBackPressedMs = now
                                    Toast.makeText(
                                        this@MainActivity,
                                        "Tekan kembali sekali lagi untuk keluar",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    }

                    AccountSwitcherScreen(
                        accounts = accounts,
                        groupRoomContent = {
                            GroupRoomPage(
                                room = groupRoom,
                                warmAccountIds = warmAccountIds,
                                onOpenAccount = ::openAccount,
                                onWakeAccount = ::warmGroupRoomAgent
                            )
                        },
                        selectedHomeTab = selectedHomeTab,
                        selectedFilter = selectedFilter,
                        telemetry = telemetry,
                        warmAccountIds = warmAccountIds,
                        cookieAccountIds = cookieAccountIds,
                        onHomeTabSelected = { selectedHomeTab = it },
                        onFilterSelected = { selectedFilter = it },
                        onRefreshTelemetry = { refreshTelemetry(probeNetwork = true, checkCookies = true) },
                        onOpenAccount = { target -> openAccount(target) },
                        onAddAccountClick = { showAddSheet = true },
                        onRenameAccount = { target, newLabel -> renameAccount(target, newLabel) },
                        onPickAvatarPhoto = { target ->
                            pendingAvatarAccountId = target.id
                            avatarPickerLauncher.launch("image/*")
                        },
                        onUpdateAvatarStyle = { target, accentId, iconId, clearPhoto ->
                            if (clearPhoto) {
                                accountRepository.deleteAvatarImage(target.avatarPath)
                            }
                            updateAccountField(target.id) {
                                it.copy(
                                    accentId = accentId,
                                    avatarIconId = iconId,
                                    avatarPath = if (clearPhoto) null else it.avatarPath
                                )
                            }
                        },
                        onResetSession = { target -> resetAccountSession(target) },
                        onDeleteAccount = { target -> deleteAccount(target) },
                        onCloseWarmTab = { target -> closeWarmTab(target) },
                        onCloseAllWarmTabs = { closeAllWarmTabs() },
                        onSyncAccountQuota = { target ->
                            val synced = webViewManager.syncAccountUsageById(target.id)
                            if (!synced) {
                                openAccount(target)
                            }
                        },
                        vpnAccountIds = vpnAccountIds,
                        onImportVpn = { target -> pickVpnConfig(target, openAfter = false) },
                        onRemoveVpn = { target ->
                            AccountVpn.remove(this@MainActivity, target.id)
                            refreshVpnAccounts()
                        },
                        cardSoundEnabled = cardSoundEnabled,
                        backgroundMonitorEnabled = backgroundMonitorEnabled,
                        onToggleCardSound = { enabled ->
                            cardSoundEnabled = enabled
                            CardSoundEffects.enabled = enabled
                            getSharedPreferences("muse_app_prefs", MODE_PRIVATE)
                                .edit().putBoolean("card_sound_enabled", enabled).apply()
                        },
                        onToggleBackgroundMonitor = { enabled ->
                            backgroundMonitorEnabled = enabled
                            getSharedPreferences("muse_app_prefs", MODE_PRIVATE)
                                .edit().putBoolean("bg_monitor_enabled", enabled).apply()
                            if (!enabled) {
                                webViewManager.pauseOtherWebViews(exceptId = activeAccountId)
                            } else {
                                webViewManager.resumeAllWarmWebViews()
                            }
                        }
                    )

                    if (showAddSheet) {
                        AddAccountSheet(
                            suggestedLabel = accountRepository.nextSuggestedLabel(accounts),
                            onDismiss = { showAddSheet = false },
                            onCreateAndOpen = { label, accentId, iconId ->
                                showAddSheet = false
                                createAndOpenAccount(label, accentId, iconId)
                            }
                        )
                    }

                    offerVpnFor?.let { target ->
                        AlertDialog(
                            onDismissRequest = { offerVpnFor = null },
                            title = { Text("Pasang VPN untuk ${target.label}?") },
                            text = { Text("Pilih file config WireGuard (.conf) supaya login akun ini langsung lewat VPN.") },
                            confirmButton = {
                                TextButton(onClick = {
                                    offerVpnFor = null
                                    pickVpnConfig(target, openAfter = true)
                                }) { Text("Pilih file") }
                            },
                            dismissButton = {
                                TextButton(onClick = {
                                    offerVpnFor = null
                                    openAccount(target)
                                }) { Text("Tanpa VPN") }
                            }
                        )
                    }
                } else {
                    WebViewWorkspaceScreen(
                        activeAccount = activeAccount,
                        allAccounts = accounts,
                        renderEpoch = webViewRenderEpoch,
                        webViewFactory = { context, account, onProgressChanged ->
                            webViewManager.setAccountEventCallbacks(
                                accountId = account.id,
                                onIdentityDetected = { name ->
                                    updateAccountField(account.id) { it.copy(detectedName = name) }
                                },
                                onSessionStatus = { vmState, vmName, expired ->
                                    updateAccountField(account.id) {
                                        it.copy(
                                            vmState = vmState ?: it.vmState,
                                            vmName = vmName ?: it.vmName,
                                            sessionExpired = expired
                                        )
                                    }
                                },
                                onIncomingMessage = { _ ->
                                    val isForegroundAccount = activeAccountId == account.id
                                    if (!isForegroundAccount && !groupRoom.shouldSuppressUnread(account.id)) {
                                        // Show in-app message icon badge only (no OS status-bar notification)
                                        updateAccountField(account.id) { it.copy(unreadCount = it.unreadCount + 1) }
                                    }
                                },
                                onApprovalsUpdated = { count ->
                                    updateAccountField(account.id) { it.copy(pendingApprovalsCount = count) }
                                },
                                onScheduledTasksUpdated = { tasks ->
                                    updateAccountField(account.id) { it.copy(scheduledTasks = tasks) }
                                }
                            )
                            webViewManager.getOrCreateWebView(
                                context = context,
                                account = account,
                                onProgressChanged = onProgressChanged,
                                onUsageCaptured = { captured, isManual ->
                                    handleUsageCaptured(account.id, captured, showToast = isManual)
                                },
                                onUsageSyncFailed = {
                                    Toast.makeText(
                                        this@MainActivity,
                                        "Pastikan akun sudah login di muse.ai untuk sync kuota.",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                onRendererGone = {
                                    warmAccountIds = webViewManager.warmAccountIds
                                    if (activeAccountId == account.id) {
                                        webViewRenderEpoch++
                                    }
                                },
                                onShowFileChooser = ::launchFileChooser
                            ).also {
                                warmAccountIds = webViewManager.warmAccountIds
                            }
                        },
                        onBackToAccounts = { returnToHome() },
                        onOpenGroupRoom = {
                            selectedHomeTab = HomeTab.GROUP_ROOM
                            returnToHome()
                        },
                        onSwitchAccount = { nextAccount -> openAccount(nextAccount) },
                        onSyncUsage = { webView ->
                            webViewManager.scanUsageNow(webView)
                        },
                        onWebAction = { testId ->
                            webViewManager.triggerWebAction(activeAccount.id, testId)
                        },
                        onWebViewDetached = { detachedAccountId ->
                            if (backgroundMonitorEnabled) {
                                webViewManager.attachToBackgroundHost(detachedAccountId, backgroundWebViewHost)
                            } else {
                                webViewManager.pauseOtherWebViews(exceptId = activeAccountId)
                            }
                        }
                    )
                }

                    update?.takeIf { activeAccount == null }?.let { info ->
                        AlertDialog(
                            onDismissRequest = { update = null },
                            title = { Text("Update ${info.latestVersion} tersedia") },
                            text = { Text(updateStatus ?: "Pasang versi baru sekarang?") },
                            confirmButton = {
                                TextButton(onClick = { installUpdate() }) { Text("Update") }
                            },
                            dismissButton = {
                                TextButton(onClick = { update = null }) { Text("Nanti") }
                            }
                        )
                    }

                    vpnInfo?.takeIf { activeAccount != null }?.let { info ->
                        AlertDialog(
                            onDismissRequest = { vpnInfo = null },
                            title = { Text("VPN aktif") },
                            text = { Text(info) },
                            confirmButton = {
                                TextButton(onClick = { vpnInfo = null }) { Text("OK") }
                            }
                        )
                    }
                }
            }
        }
    }

    private fun checkForUpdate() {
        if (updateDownloading) return
        lifecycleScope.launch {
            val current = GitHubUpdateManager.getInstalledVersionName(this@MainActivity)
            val result = GitHubUpdateManager.checkForUpdate(current)
            if (result is UpdateCheckResult.Available && result.info.latestTag != update?.latestTag) {
                update = result.info
                updateApk = null
                updateStatus = null
            }
        }
    }

    private fun installUpdate() {
        val info = update ?: return
        updateApk?.takeIf { it.exists() }?.let {
            GitHubUpdateManager.installApk(this, it)
            return
        }
        if (updateDownloading) return
        updateDownloading = true
        lifecycleScope.launch {
            GitHubUpdateManager.downloadApk(this@MainActivity, info) { updateStatus = "Mengunduh $it%" }
                .onSuccess {
                    updateApk = it
                    updateStatus = "Sudah diunduh"
                    GitHubUpdateManager.installApk(this@MainActivity, it)
                }
                .onFailure { updateStatus = "Gagal mengunduh, coba lagi" }
            updateDownloading = false
        }
    }

    override fun onResume() {
        super.onResume()
        checkForUpdate()
        if (!AccountVpn.isUp && activeAccountId?.let { it in vpnAccountIds } == true && !vpnSwitching) {
            returnToHome()
        }
        val currentId = activeAccountId
        webViewManager.resumeAllWarmWebViews()
        if (groupRoom.activeDispatchAccountIds.isNotEmpty()) {
            webViewManager.nudgeWarmWebViews(groupRoom.activeDispatchAccountIds)
            groupRoom.refreshNow()
        }
        if (currentId != null) {
            if (sessionStartElapsedMs == 0L) {
                sessionStartElapsedMs = SystemClock.elapsedRealtime()
            }
            webViewManager.resumeActiveWebView(currentId)
        } else {
            refreshTelemetry(probeNetwork = false, checkCookies = true)
        }
    }

    override fun onPause() {
        flushActiveSessionDuration()
        webViewManager.flushAllCookies()
        // Keep active Muse Space dispatch WebViews running across brief minimizes
        webViewManager.pauseAllWebViews(exceptIds = groupRoom.activeDispatchAccountIds)
        super.onPause()
    }

    private fun refreshGroupRoom() {
        val cookies = webViewManager.accountsWithCookies(accounts.map { it.id })
        cookieAccountIds = cookies
        groupRoom.syncAccounts(accounts.filterNot { it.id in vpnAccountIds }, cookies)
    }

    private fun warmGroupRoomAgents() {
        val toWarm = groupRoom.members.filter { it.hasSavedCookie }.take(6)
        toWarm.forEach { groupRoom.markUnreadSuppressed(it.account.id, 10_000L) }
        lifecycleScope.launch {
            spaceWebViewBridge.warmAccounts(toWarm)
            toWarm.forEach {
                groupRoom.markUnreadSuppressed(it.account.id, 4_000L)
                webViewManager.resetUnreadBaseline(it.account.id)
            }
            warmAccountIds = webViewManager.warmAccountIds
        }
    }

    private fun warmGroupRoomAgent(account: MuseAccount) {
        val member = groupRoom.members.firstOrNull { it.account.id == account.id } ?: return
        if (!member.hasSavedCookie) return
        groupRoom.markUnreadSuppressed(member.account.id, 10_000L)
        lifecycleScope.launch {
            spaceWebViewBridge.warmAccounts(listOf(member))
            groupRoom.markUnreadSuppressed(member.account.id, 4_000L)
            webViewManager.resetUnreadBaseline(member.account.id)
            warmAccountIds = webViewManager.warmAccountIds
        }
    }

    private fun prepareAccountWebViewForSpace(account: MuseAccount): android.webkit.WebView? {
        // Jangan buka akun di latar kalau jalurnya bakal salah
        if (account.id in vpnAccountIds || vpnSwitching || AccountVpn.isUp) return null

        webViewManager.setAccountEventCallbacks(
            accountId = account.id,
            onIdentityDetected = { name ->
                updateAccountField(account.id) { it.copy(detectedName = name) }
            },
            onSessionStatus = { vmState, vmName, expired ->
                updateAccountField(account.id) {
                    it.copy(
                        vmState = vmState ?: it.vmState,
                        vmName = vmName ?: it.vmName,
                        sessionExpired = expired
                    )
                }
            },
            onIncomingMessage = { _ ->
                if (activeAccountId != account.id && !groupRoom.shouldSuppressUnread(account.id)) {
                    updateAccountField(account.id) { it.copy(unreadCount = it.unreadCount + 1) }
                }
            },
            onApprovalsUpdated = { count ->
                updateAccountField(account.id) { it.copy(pendingApprovalsCount = count) }
            },
            onScheduledTasksUpdated = { tasks ->
                updateAccountField(account.id) { it.copy(scheduledTasks = tasks) }
            }
        )

        val webView = webViewManager.getOrCreateWebView(
            context = this,
            account = account,
            onProgressChanged = {},
            onUsageCaptured = { captured, isManual ->
                handleUsageCaptured(account.id, captured, showToast = isManual)
            },
            onUsageSyncFailed = {},
            onRendererGone = {
                warmAccountIds = webViewManager.warmAccountIds
            },
            onShowFileChooser = ::launchFileChooser,
            forBackground = activeAccountId != account.id
        )
        warmAccountIds = webViewManager.warmAccountIds

        if (activeAccountId != account.id) {
            webViewManager.attachToBackgroundHost(account.id, backgroundWebViewHost)
        }
        webView.resumeTimers()
        webView.onResume()
        if (webView.url.isNullOrBlank() || webView.url == "about:blank") {
            webView.loadUrl(webViewManager.getSavedOrDefaultUrl(this, account))
        }
        return webView
    }

    private fun refreshTelemetry(probeNetwork: Boolean, checkCookies: Boolean = true) {
        lifecycleScope.launch {
            warmAccountIds = webViewManager.warmAccountIds
            val detectedCookies = if (checkCookies) {
                webViewManager.accountsWithCookies(accounts.map { it.id }).also {
                    cookieAccountIds = it
                }
            } else {
                cookieAccountIds
            }
            groupRoom.syncAccounts(accounts.filterNot { it.id in vpnAccountIds }, detectedCookies)
            if (checkCookies) {
                dailyActivity = accountRepository.loadRecentDailyActivity()
            }

            val snapshot = withContext(Dispatchers.IO) {
                telemetryCollector.collectLocalSnapshot(
                    multiProfileSupported = webViewManager.isMultiProfileSupported,
                    warmWebViewCount = webViewManager.warmCount,
                    cookieProfileCount = detectedCookies.size,
                    previous = telemetry
                )
            }
            telemetry = if (probeNetwork) snapshot.copy(isProbing = true) else snapshot

            if (probeNetwork) {
                telemetry = telemetryCollector.probeMuseEndpoint(telemetry)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun enableHighRefreshRate() {
        runCatching {
            val currentDisplay: Display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display ?: windowManager.defaultDisplay
            } else {
                windowManager.defaultDisplay
            } ?: return

            val currentMode = currentDisplay.mode ?: return
            val bestMode = currentDisplay.supportedModes
                .filter {
                    it.physicalWidth == currentMode.physicalWidth &&
                        it.physicalHeight == currentMode.physicalHeight
                }
                .maxByOrNull { it.refreshRate }
                ?: return

            if (bestMode.modeId != currentMode.modeId) {
                window.attributes = window.attributes.apply {
                    preferredDisplayModeId = bestMode.modeId
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun configureSystemBars(isHome: Boolean, homeTab: HomeTab = HomeTab.ACCOUNTS) {
        if (isHome) {
            window.statusBarColor = 0xFFF4F6FA.toInt()
            window.navigationBarColor = 0xFFFFFFFF.toInt()
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = true
                isAppearanceLightNavigationBars = true
            }
        } else {
            val obsidian = 0xFF0B0D0F.toInt()
            window.statusBarColor = obsidian
            window.navigationBarColor = obsidian
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
    }

    private fun returnToHome() {
        val leavingId = activeAccountId
        flushActiveSessionDuration()
        webViewManager.flushAllCookies()
        if (leavingId != null) {
            updateAccountField(leavingId) { if (it.unreadCount > 0) it.copy(unreadCount = 0) else it }
        }
        // Keep warm WebViews running while inside the app so incoming messages trigger in-app badges
        activeAccountId = null
        if (leavingId != null && leavingId in vpnAccountIds) {
            webViewManager.destroyAll()
            warmAccountIds = webViewManager.warmAccountIds
            AccountVpn.downAsync(this)
        }
        refreshTelemetry(probeNetwork = true, checkCookies = true)
    }

    private fun flushActiveSessionDuration() {
        val currentId = activeAccountId ?: return
        if (sessionStartElapsedMs <= 0L) return

        val elapsedSeconds = ((SystemClock.elapsedRealtime() - sessionStartElapsedMs) / 1000L)
            .coerceAtLeast(0L)
        sessionStartElapsedMs = 0L
        if (elapsedSeconds == 0L) return

        val updated = accounts.map { item ->
            if (item.id == currentId) {
                item.copy(totalSessionSeconds = item.totalSessionSeconds + elapsedSeconds)
            } else {
                item
            }
        }
        accounts = updated
        accountRepository.saveAccounts(updated)
    }

    private fun openAccount(account: MuseAccount) {
        if (vpnSwitching || activeAccountId == account.id) return
        val needsVpn = account.id in vpnAccountIds
        if (!needsVpn && !AccountVpn.isUp) {
            enterAccount(account)
            return
        }

        vpnSwitching = true
        flushActiveSessionDuration()
        webViewManager.flushAllCookies()
        activeAccountId = null
        accounts.forEach { groupRoom.invalidate(it.id) }
        webViewManager.destroyAll()
        warmAccountIds = webViewManager.warmAccountIds

        lifecycleScope.launch {
            try {
                AccountVpn.down(this@MainActivity)
                if (needsVpn) {
                    val error = when {
                        !requestVpnPermission() -> "Izin VPN ditolak"
                        else -> AccountVpn.up(this@MainActivity, account.id)
                            .exceptionOrNull()?.let { "VPN gagal aktif: ${AccountVpn.reason(it)}" }
                    }
                    if (error != null) {
                        Toast.makeText(this@MainActivity, error, Toast.LENGTH_LONG).show()
                        return@launch
                    }
                }
                enterAccount(account)
                if (needsVpn) showVpnLocation(account.id)
            } finally {
                vpnSwitching = false
            }
        }
    }

    private fun showVpnLocation(accountId: String) {
        vpnInfo = "Mengecek IP..."
        lifecycleScope.launch {
            val result = AccountVpn.checkLocation()
            // Abaikan kalau akunnya sudah ditutup selagi mengecek
            vpnInfo = if (activeAccountId == accountId) result else null
        }
    }

    private suspend fun requestVpnPermission(): Boolean {
        val intent = VpnService.prepare(this) ?: return true
        val result = CompletableDeferred<Boolean>()
        pendingVpnPermission = result
        vpnPermissionLauncher.launch(intent)
        return result.await()
    }

    private fun refreshVpnAccounts() {
        vpnAccountIds = accounts.map { it.id }.filter { AccountVpn.has(this, it) }.toSet()
    }

    private fun pickVpnConfig(account: MuseAccount, openAfter: Boolean) {
        pendingVpnAccountId = account.id
        openAfterVpnImport = openAfter
        vpnConfigLauncher.launch("*/*")
    }

    private fun enterAccount(account: MuseAccount) {
        if (activeAccountId != null && activeAccountId != account.id) {
            flushActiveSessionDuration()
        }

        val nowMs = System.currentTimeMillis()
        val updated = accounts.map { item ->
            if (item.id == account.id) {
                item.copy(
                    status = AccountStatus.ACTIVE,
                    lastOpenedText = accountRepository.formatOpenedTimestamp(),
                    openCount = item.openCount + 1,
                    lastOpenedEpochMs = nowMs,
                    unreadCount = 0
                )
            } else {
                item
            }
        }
        accounts = updated
        accountRepository.saveAccounts(updated)
        accountRepository.recordDailyOpen()
        dailyActivity = accountRepository.loadRecentDailyActivity()
        sessionStartElapsedMs = SystemClock.elapsedRealtime()
        activeAccountId = account.id
        webViewManager.setAccountBackgroundState(account.id, inBackground = false)
    }

    private fun createAndOpenAccount(label: String, accentId: String, avatarIconId: String) {
        val newAccount = MuseAccount(
            id = accountRepository.newProfileId(),
            label = label,
            status = AccountStatus.NEW,
            accentId = accentId,
            avatarIconId = avatarIconId,
            lastOpenedText = "Belum dibuka"
        )
        val updated = accounts + newAccount
        accounts = updated
        accountRepository.saveAccounts(updated)
        offerVpnFor = newAccount
    }

    private fun renameAccount(account: MuseAccount, newLabel: String) {
        val updated = accounts.map { item ->
            if (item.id == account.id) item.copy(label = newLabel) else item
        }
        accounts = updated
        accountRepository.saveAccounts(updated)
    }

    private fun resetAccountSession(account: MuseAccount) {
        groupRoom.invalidate(account.id)
        if (activeAccountId == account.id) {
            flushActiveSessionDuration()
            activeAccountId = null
            AccountVpn.downAsync(this)
        }
        webViewManager.clearSavedUrl(this, account.id)
        webViewManager.resetOrDeleteProfile(account.id)
        warmAccountIds = webViewManager.warmAccountIds
        val updated = accounts.map { item ->
            if (item.id == account.id) {
                item.copy(
                    status = AccountStatus.NEW,
                    lastOpenedText = "Sesi direset",
                    usageQuota = null
                )
            } else {
                item
            }
        }
        accounts = updated
        accountRepository.saveAccounts(updated)
        refreshTelemetry(probeNetwork = false, checkCookies = true)
    }

    private fun handleUsageCaptured(
        accountId: String,
        captured: MuseUsageQuota,
        showToast: Boolean
    ) {
        val target = accounts.firstOrNull { it.id == accountId } ?: return
        val normalized = captured.copy(syncedAtText = accountRepository.formatSyncTimestamp())
        val previous = target.usageQuota
        val valuesChanged = previous == null ||
            previous.planName != normalized.planName ||
            previous.weeklyUsedPercent != normalized.weeklyUsedPercent ||
            previous.weeklyResetText != normalized.weeklyResetText ||
            previous.additionalUsedPercent != normalized.additionalUsedPercent ||
            previous.additionalLeftText != normalized.additionalLeftText ||
            previous.additionalPermanent != normalized.additionalPermanent

        val updated = accounts.map { item ->
            if (item.id == accountId) item.copy(usageQuota = normalized) else item
        }
        accounts = updated
        accountRepository.saveAccounts(updated)

        if (showToast) {
            val parts = buildList {
                normalized.weeklyUsedPercent?.let { add("Weekly $it%") }
                normalized.additionalUsedPercent?.let { add("Extra $it%") }
            }.joinToString(" • ")
            val suffix = if (parts.isNotEmpty()) ": $parts" else ""
            Toast.makeText(
                this,
                "Kuota ${target.label} tersimpan$suffix",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun deleteAccount(account: MuseAccount) {
        groupRoom.invalidate(account.id)
        if (activeAccountId == account.id) {
            sessionStartElapsedMs = 0L
            activeAccountId = null
        }
        accountRepository.deleteAvatarImage(account.avatarPath)
        if (account.id in vpnAccountIds) AccountVpn.downAsync(this)
        AccountVpn.remove(this, account.id)
        vpnAccountIds = vpnAccountIds - account.id
        webViewManager.clearSavedUrl(this, account.id)
        webViewManager.resetOrDeleteProfile(account.id)
        warmAccountIds = webViewManager.warmAccountIds
        val updated = accounts.filterNot { it.id == account.id }
        accounts = updated
        accountRepository.saveAccounts(updated)
        refreshTelemetry(probeNetwork = false, checkCookies = true)
    }

    private fun closeWarmTab(account: MuseAccount) {
        webViewManager.destroyWebView(account.id, clearCache = false)
        warmAccountIds = webViewManager.warmAccountIds
        refreshTelemetry(probeNetwork = false, checkCookies = false)
    }

    private fun closeAllWarmTabs() {
        webViewManager.destroyAll()
        warmAccountIds = webViewManager.warmAccountIds
        refreshTelemetry(probeNetwork = false, checkCookies = false)
    }

    private fun launchFileChooser(
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: WebChromeClient.FileChooserParams
    ): Boolean {
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = filePathCallback

        val intent = runCatching {
            fileChooserParams.createIntent().apply {
                if (fileChooserParams.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
            }
        }.getOrElse {
            pendingFileCallback = null
            filePathCallback.onReceiveValue(null)
            return false
        }

        return runCatching {
            fileChooserLauncher.launch(intent)
            true
        }.getOrElse {
            pendingFileCallback = null
            filePathCallback.onReceiveValue(null)
            false
        }
    }

    private fun parseFileChooserResult(resultCode: Int, data: Intent?): Array<Uri>? {
        if (resultCode != Activity.RESULT_OK || data == null) return null

        val clipData = data.clipData
        if (clipData != null && clipData.itemCount > 0) {
            return Array(clipData.itemCount) { index ->
                clipData.getItemAt(index).uri
            }
        }
        return WebChromeClient.FileChooserParams.parseResult(resultCode, data)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationIntent(intent)
    }

    private fun handleNotificationIntent(intent: Intent?) {
        val targetAccountId = intent?.getStringExtra(MuseNotificationHelper.EXTRA_ACCOUNT_ID) ?: return
        val target = accounts.firstOrNull { it.id == targetAccountId } ?: return
        openAccount(target)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun updateAccountField(accountId: String, transform: (MuseAccount) -> MuseAccount) {
        val updated = accounts.map { if (it.id == accountId) transform(it) else it }
        accounts = updated
        accountRepository.saveAccounts(updated)
    }

    override fun onDestroy() {
        flushActiveSessionDuration()
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = null
        webViewManager.destroyAll()
        AccountVpn.onDown = null
        AccountVpn.downAsync(this)
        super.onDestroy()
    }
}
