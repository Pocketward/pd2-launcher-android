package com.pd2launcher.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withStarted
import com.pd2launcher.app.control.Command
import com.pd2launcher.app.control.Installer
import com.pd2launcher.app.input.ControllerLog
import com.pd2launcher.app.input.ControlsStore
import com.pd2launcher.app.input.PadLayouts
import com.pd2launcher.app.launcher.LauncherOverlay
import com.pd2launcher.app.launcher.LauncherPresenter
import com.pd2launcher.app.launcher.LauncherState
import com.pd2launcher.app.launcher.SavedSetup
import com.pd2launcher.app.ui.AboutScreen
import com.pd2launcher.app.ui.ControlsEditor
import com.pd2launcher.app.ui.CheckScreen
import com.pd2launcher.app.ui.CheckingDeviceScreen
import com.pd2launcher.app.ui.DownloadScreen
import com.pd2launcher.app.ui.FormFactor
import com.pd2launcher.app.ui.GameView
import com.pd2launcher.app.ui.InstallProgress
import com.pd2launcher.app.ui.InstallScreen
import com.pd2launcher.app.ui.InstallState
import com.pd2launcher.app.ui.KeysScreen
import com.pd2launcher.app.ui.LogSaveUi
import com.pd2launcher.app.ui.LauncherTheme
import com.pd2launcher.app.ui.LocalFormFactor
import com.pd2launcher.app.ui.LocalLogSave
import com.pd2launcher.app.ui.LocalNetworkCheck
import com.pd2launcher.app.ui.NetworkCheckUi
import com.pd2launcher.app.ui.navigationKey
import com.pd2launcher.app.ui.LocalRefusal
import com.pd2launcher.app.ui.NotSupportedScreen
import com.pd2launcher.app.ui.Play
import com.pd2launcher.app.ui.PlayDestinations
import com.pd2launcher.app.ui.PlayDownloadsNotice
import com.pd2launcher.app.ui.PlayScreen
import com.pd2launcher.app.ui.PlayVersionQuestion
import com.pd2launcher.app.ui.playCheckWaiting
import com.pd2launcher.app.ui.RefusalNotice
import com.pd2launcher.app.ui.rememberImported
import com.pd2launcher.app.ui.rememberInstallerDownloads
import com.pd2launcher.app.ui.SettingsNav
import com.pd2launcher.app.ui.SettingsPage
import com.pd2launcher.app.ui.SettingsScreen
import com.pd2launcher.app.ui.SourceScreen
import com.pd2launcher.app.ui.SystemState
import com.pd2launcher.app.ui.nshrepair.LauncherControlsScreen
import com.pd2launcher.app.ui.nshrepair.RepairScreen
import com.pd2launcher.app.ui.nshflow.InstallationActions
import com.pd2launcher.app.ui.nshflow.InstallationFlow
import com.pd2launcher.app.launcher.InstallationStage
import com.pd2launcher.app.ui.text
import java.io.File
import java.io.FileNotFoundException
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The native screens: the device check, then Check,
 * Download, Install and Play from the engine's snapshot.
 * Laid out for the display's shape (ui/FormFactor.kt): phones in portrait, handhelds in
 * landscape, edge to edge; the Game view is landscape on both. Touch and controller (d-pad
 * focus, A selects, B goes back). Back goes to the previous step where that is safe; while a
 * download or install runs it leaves the app and the work keeps running.
 */
class MainActivity : ComponentActivity() {
    private lateinit var launcher: LauncherPresenter
    private val settingsNav = SettingsNav()
    /** Save logs, beside a failure on Check, Download and Install, on Repair, and in Settings → Help ([saveLogs]). */
    private val logSave = LogSaveUi(onSave = ::saveLogs)
    /** The network checks' results, beside the app's other logs (Save logs packs them). */
    private val networkLog by lazy { RotatingLog(paths.logs, "network") }
    /** Each controller as it connects, beside the app's other logs (Save logs packs them): what a player's controller sends. */
    private val controllerLog by lazy {
        val log = RotatingLog(paths.logs, "controllers")
        ControllerLog(this) { line ->
            Log.i(CONTROLLERS_TAG, line)
            log.line(line)
        }
    }
    /**
     * The displays that come and go while the app is started, in game-view.log ([GameViewLog]):
     * a phone with a second screen, a cast display. Ids, sizes and rates only, never a name.
     */
    private val displayLog = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            getSystemService(DisplayManager::class.java)?.getDisplay(displayId)?.let { GameViewLog.line(GameViewLines.displayAdded(DisplayFacts.of(it))) }
        }

        override fun onDisplayRemoved(displayId: Int) = GameViewLog.line(GameViewLines.displayRemoved(displayId))

        override fun onDisplayChanged(displayId: Int) {}
    }
    /** Save logs: Android's "Save as" screen for the zip; [saveChosen] copies it where the player chose. */
    private val saveLogsTo = registerForActivityResult(SaveInDownload(), ::saveChosen)
    /**
     * The source step's folder picker; the picked folder's copy starts ([SourceImport.copyFolder]).
     * Registered with the activity, not in Root, so a pick that comes back after Android made the
     * activity again still arrives.
     */
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) SourceImport.copyFolder(this, tree)
    }
    /** Which layout the launcher screens use, from the display's shape (ui/FormFactor.kt). */
    private lateinit var formFactor: FormFactor
    /** App updates: Settings → App and Android's window ([AppUpdateHost]). */
    private val appUpdate = AppUpdateHost(this)
    /**
     * Back on the first screen (Play, or Repair in its place) closes the app: Android moves it to
     * the back, and the idle session ends at once, not after the short wait of Home
     * ([SessionIdle]). Until the next onStart.
     */
    private var closing = false
    private val paths by lazy { SessionPaths(DeviceCheck.dataDir(this)) }
    /** The debug entry points below ([readScreenExtras], [startSession], the tests in onCreate); never in a release build. */
    private val debuggable get() = BuildConfig.DEBUG

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Each controller's layout is read as it connects, for the life of the process.
        PadLayouts.watch(this)
        // The Game view's logs, beside the app's other logs (Save logs packs them).
        GameViewLog.open(paths.logs)
        if (debuggable) {
            // `am start -n com.pd2launcher.app.dev/com.pd2launcher.app.MainActivity --ez probe true`.
            if (intent.getBooleanExtra("probe", false)) {
                Thread { SeccompProbe.runAndRecord(applicationContext) }.start()
            }
            // `am start -n com.pd2launcher.app.dev/com.pd2launcher.app.MainActivity --ez spawntest true`.
            if (intent.getBooleanExtra("spawntest", false)) {
                Thread { SpawnTest.run(applicationContext) }.start()
            }
            // `am start -n com.pd2launcher.app.dev/com.pd2launcher.app.MainActivity --ez unpacktest true [--ez corrupt true]`.
            if (intent.getBooleanExtra("unpacktest", false)) {
                val corrupt = intent.getBooleanExtra("corrupt", false)
                Thread {
                    UnpackTest.run(applicationContext, corrupt) { Log.i(TAG, "unpack test: $it") }
                }.start()
            }
        }

        formFactor = FormFactor.of(this)
        requestedOrientation = formFactor.launcherOrientation
        freshIntent = savedInstanceState == null
        AppSettingsStore.load(this)
        deleteSharedPreferences(MEASURED_FULL_RATE_PREFERENCES)
        appUpdate.create(intent, fresh = savedInstanceState == null)
        launcher = LauncherPresenter(
            applicationContext, paths, lifecycleScope, SetupRecordStore.load(this),
            SavedSetup(
                savedInstanceState?.getStringArrayList(STATE_NAV),
                SourceChoice.named(savedInstanceState?.getString(STATE_SOURCE)),
                savedInstanceState?.getLong(STATE_KEY_REFUSAL, -1L) ?: -1L,
            ),
            startSession = { startSession(intent) },
            checkNetwork = ::checkNetwork,
            logPlayStats = ::logPlayStats,
        )
        // Update notifications and restored state both open the App page over the launcher.
        if (savedInstanceState?.getBoolean(STATE_APP_PAGE) ?: intent.getBooleanExtra(AppUpdater.EXTRA_APP_PAGE, false)) {
            openAppPage(savedInstanceState?.getBoolean(STATE_FROM_PLAY) ?: true)
        }
        readScreenExtras(intent)
        DeviceCheckRun.start(this)
        launcher.observe()

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            LauncherTheme {
                val view by launcher.state.collectAsState()
                // The engine's refusal of the last command shows on the screen it came from; a
                // refused CD key shows under its field on the key page instead.
                val refusal = view.status.refusal?.takeIf { KeyProblems.of(it.reason) == null }
                CompositionLocalProvider(
                    LocalFormFactor provides formFactor,
                    LocalRefusal provides refusal?.let { RefusalNotice(it, SessionService::dismissRefusal) },
                    LocalLogSave provides logSave,
                    LocalNetworkCheck provides view.networkFailure?.let { NetworkCheckUi(view.network, ::openAppSettings) },
                ) { Root(view) }
            }
        }
    }

    @Composable
    private fun Root(view: LauncherState) {
        val device = view.device
        val status = view.status
        val framebuffer by GameEnvironment.framebuffer.collectAsState()
        val record = view.record
        val installed = view.installed
        val launching = view.launching
        val previewName = view.preview
        val settingsOpen = view.settingsOpen
        val overlay = view.activeOverlay
        val leavePreview = { launcher.preview(null) }
        BackHandler(enabled = previewName != null, onBack = leavePreview)
        val previewScreen = previewName?.let { DebugPreview.screen(it, device, status, view.notificationsOff, view.network) }
        val playing = view.play == Play.Mode.GAME
        BackHandler(enabled = playing) {}
        // The running X screen's size, for the game resolution's note in Settings: read as Settings opens.
        val runningScreen by produceState<Pair<Int, Int>?>(null, framebuffer, settingsOpen) {
            value = framebuffer?.let { withContext(Dispatchers.IO) { it.header() } }?.let { it.width to it.height }
        }
        val gamePreview = DebugPreview.gameLayer(previewName)
        val showGameView = view.debugGame || playing || gamePreview != null
        BackHandler(enabled = showGameView && !playing && gamePreview == null) { launcher.debugGame(false) }
        // The controls editor lays them out on the game's landscape screen, without system bars;
        // the Controls screen is the game's own screen, so it shows the same way.
        val gameScreen = showGameView || overlay == LauncherOverlay.EDITOR || overlay == LauncherOverlay.BUTTONS
        // Settings → Display → Keep the screen on during play, followed live (the in-game menu switches it too).
        val keepOn = showGameView && AppSettingsStore.current.collectAsState().value.keepScreenOn
        DisposableEffect(keepOn) {
            if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose { if (keepOn) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        }
        DisposableEffect(gameScreen) {
            val bars = WindowCompat.getInsetsController(window, window.decorView)
            if (gameScreen) {
                bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                bars.hide(WindowInsetsCompat.Type.systemBars())
                // The game's X screen is landscape on every device, phones included, however held.
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            onDispose {
                if (gameScreen) {
                    bars.show(WindowInsetsCompat.Type.systemBars())
                    requestedOrientation = formFactor.launcherOrientation
                }
            }
        }
        val showKeys = view.debugKeys
        BackHandler(enabled = showKeys) { launcher.debugKeys(false) }
        val sourceCopy by SourceImport.copy.collectAsState()

        val back = launcher::back
        val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            // Android stops asking once the player declined twice: its settings page instead.
            if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) openNotificationSettings()
        }
        val grant: (Grant) -> Unit = { grant ->
            when (grant) {
                Grant.NOTIFICATIONS ->
                    // At targetSdk 28 Android asks by itself only when the first channel is made;
                    // after that only its settings page turns notifications on.
                    if (applicationInfo.targetSdkVersion >= 33) {
                        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        openNotificationSettings()
                    }
                Grant.BATTERY -> requestBatteryExemption()
                Grant.NETWORK -> openAppSettings()
            }
        }

        @Composable
        fun Source(onBack: () -> Unit = back, onPreviewContinue: (() -> Unit)? = null) {
            val source = DiabloSource.view(view.selectedSource, status, sourceCopy)
            SourceScreen(
                source,
                onSelect = { launcher.selectSource(it, preview = onPreviewContinue != null) },
                onPickFolder = { pickFolder.launch(null) },
                onContinue = { launcher.continueSource({ pickFolder.launch(null) }, onPreviewContinue) },
                onBack = onBack,
                advice = sourceAdvice(),
            )
        }

        // Play's Settings and Repair's: the last page (Display at first), on a phone the list; Play's Controls: the Controls page.
        val openSettings: (SettingsPage?) -> Unit = { page ->
            if (page == null) settingsNav.openSettings() else settingsNav.open(page)
            launcher.show(LauncherOverlay.SETTINGS)
        }

        if (showKeys) {
            KeysScreen(
                onAuthorize = { d2Key, lodKey ->
                    SessionService.authorize(d2Key, lodKey)
                    launcher.debugKeys(false)
                },
                onBack = { launcher.debugKeys(false) },
            )
        } else if (overlay != null) {
            Box(Modifier.fillMaxSize()) {
                // Keep Settings' scroll and focus while one of its child screens is on top.
                if (settingsOpen) {
                    val app by AppSettingsStore.current.collectAsState()
                    SettingsScreen(
                        launcher = LauncherSettings.view(status.snapshot?.settings, status.engine == SessionStatus.Engine.CONNECTED),
                        app = app,
                        display = remember { GameResolution.display(this@MainActivity) },
                        panel = remember { PanelModes.of(display) },
                        // The device check's probe, not another on the main thread (its ioctls) each time.
                        gpu = (device as? DeviceCheckState.Done)?.facts?.gpu,
                        // The GPU page shows the route that the next Play takes, as Play's label does.
                        gpuInUse = (device as? DeviceCheckState.Done)?.facts?.let { facts ->
                            DriverPage.inUse(facts.graphics.select(app, status.softwareDriver))
                        },
                        system = SystemState(view.batteryRestricted, view.notificationsOff),
                        nav = settingsNav,
                        back = Onboarding.settingsBack(showGameView, previewName == DebugPreview.REPAIR || view.repairOpen || installed == Installed.Repair),
                        onCommand = { SessionService.command(it) },
                        onAppChange = { AppSettingsStore.update(this@MainActivity, it) },
                        onBatterySettings = { openSystemSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) },
                        onNotificationSettings = ::openNotificationSettings,
                        onEditOnScreen = { launcher.show(LauncherOverlay.EDITOR) },
                        onButtons = { launcher.show(LauncherOverlay.BUTTONS) },
                        onAbout = { launcher.show(LauncherOverlay.ABOUT) },
                        onBack = { launcher.close(LauncherOverlay.SETTINGS) },
                        appPage = appUpdate.page(status, sourceCopy is SourceCopy.Copying),
                        // The app's own Play and the official launcher (and a game it starts) use the game resolution.
                        running = runningScreen.takeIf { playing },
                        enabled = view.settingsTakesInput,
                    )
                }
                when (overlay) {
                    LauncherOverlay.SETTINGS -> Unit
                    LauncherOverlay.ABOUT -> AboutScreen(
                        onBack = { launcher.close(LauncherOverlay.ABOUT) },
                        runtime = (status.userland as? SessionStatus.Userland.Ready)?.version,
                    )
                    LauncherOverlay.EDITOR -> ControlsEditor(sample = true, onClose = { launcher.close(LauncherOverlay.EDITOR) })
                    LauncherOverlay.BUTTONS -> {
                        remember { ControlsStore.load(this@MainActivity) }
                        val controls by ControlsStore.current.collectAsState()
                        val app by AppSettingsStore.current.collectAsState()
                        LauncherControlsScreen(
                            controls = controls,
                            save = { ControlsStore.save(this@MainActivity, it) },
                            touch = app.touchMode,
                            onTouch = { mode -> AppSettingsStore.update(this@MainActivity) { it.copy(touchMode = mode) } },
                            onClose = { launcher.close(LauncherOverlay.BUTTONS) },
                            onEditOnScreen = { launcher.show(LauncherOverlay.EDITOR) },
                        )
                    }
                }
            }
        } else if (showGameView) {
            // Settings, when open (the in-game menu has no way there now), show over the running game; back returns to it.
            // The card's Quit opens Settings → Display → GPU over the game, which then stops.
            GameView(
                framebuffer, status.gameEnvironment, presentCounter = paths.presentCounter, preview = gamePreview,
                previewLauncher = DebugPreview.gameLauncher(previewName), onRouteQuit = ::openGpuPage,
            )
        } else if (previewName == DebugPreview.SOURCE || DebugPreview.sourceAdvice(previewName) != null) {
            // Continue sends nothing here: the running Download preview shows what follows.
            Source(onBack = leavePreview, onPreviewContinue = { launcher.preview(DebugPreview.DOWNLOAD) })
        } else if (previewName == DebugPreview.KEYS || previewName == DebugPreview.KEYS_TYPING) {
            KeysScreen(
                onAuthorize = { d2Key, lodKey -> d2Key.fill('\u0000'); lodKey.fill('\u0000') },
                onBack = leavePreview,
                layoutPreview = true,
                typingPreview = previewName == DebugPreview.KEYS_TYPING,
            )
        } else if (previewName != null && DebugPreview.install(previewName, status) != null) {
            val session = DebugPreview.install(previewName, status)!!
            val run = DebugPreview.installRun(previewName, session, SystemClock.elapsedRealtime())
            val install = InstallProgress.view(session, run)
            InstallScreen(
                install, InstallProgress.tasks(install, run, taskLabels(view.copy(status = session, installRun = run))),
                onStopSafely = {}, onInstall = {}, onBack = leavePreview,
                window = framebuffer.takeIf { status.gameEnvironment },
            )
        } else if (previewName == DebugPreview.REPAIR) {
            // As where the app holds Repair on screen: with the logs, and no way to Settings.
            RepairScreen(status, onCheckAgain = {}, onStartOver = {}, onBack = leavePreview, logs = true)
        } else if (previewName == DebugPreview.PLAY || previewName == DebugPreview.PLAY_LANGUAGE || DebugPreview.notice(previewName) != null || DebugPreview.playUpdate(previewName, status) != null ||
            DebugPreview.driverOptions(previewName) != null
        ) Box(Modifier.fillMaxSize()) {
            val shown = DebugPreview.playUpdate(previewName, status) ?: status
            PlayScreen(
                facts = Play.facts(shown.snapshot, (device as? DeviceCheckState.Done)?.facts?.gpu?.name),
                problem = null,
                onPlay = {},
                destinations = PlayDestinations({ openSettings(null) }, { openSettings(SettingsPage.CONTROLS) }, {}, ::openAppPage),
                update = Play.update(shown),
                newVersion = appUpdate.newVersionDot(),
                // The driver previews' route and notice.
                driver = Play.driverView(DebugPreview.driverOptions(previewName)?.let { DriverSelection(it) }, failed = DebugPreview.driverFailed(previewName)),
                language = DebugPreview.language(previewName, shown.snapshot?.gameLanguage),
                gameProgram = LauncherSettings.gameProgram(shown.snapshot?.settings),
                launcherProgram = LauncherSettings.launcherProgram(shown.snapshot?.settings),
                downloadsNotice = DebugPreview.notice(previewName)?.let { PlayDownloadsNotice(it, leavePreview, leavePreview) },
            )
        } else if (previewName == DebugPreview.ABOUT) {
            AboutScreen(onBack = leavePreview, runtime = (status.userland as? SessionStatus.Userland.Ready)?.version)
        } else if (previewScreen != null) {
            when (previewScreen) {
                Screen.CheckingDevice -> CheckingDeviceScreen()
                is Screen.NotSupported -> NotSupportedScreen(previewScreen, onClose = leavePreview)
                is Screen.Check -> CheckScreen(previewScreen, onCheckAgain = {}, onContinue = {}, onGrant = grant)
                is Screen.Download -> {
                    // As on the real page: no Back button while the download runs (system Back leaves the preview).
                    val working = previewScreen.state == DownloadState.RUNNING || previewScreen.state == DownloadState.STOPPING
                    DownloadScreen(previewScreen, onDownload = {}, onStopSafely = {}, onBack = leavePreview.takeUnless { working })
                }
                Screen.Source -> Source()
                Screen.Install, Screen.Keys -> Unit
            }
        } else if (view.fixKeysVisible) {
            // The game's Fix could not read the stored CD keys: the key screen, with its license
            // terms; Agree and install reinstalls the game with these keys.
            KeysScreen(
                onAuthorize = launcher::fixGameWithKeys,
                onBack = launcher::backFromFixKeys,
                keyProblem = view.keyProblem,
            )
        } else if (view.stage != null && device is DeviceCheckState.Done) {
            val stage = checkNotNull(view.stage)
            val decides = when (stage) {
                is InstallationStage.Decide -> stage.part
                is InstallationStage.FixStopped -> stage.part
                else -> null
            }
            InstallationFlow(
                stage,
                Onboarding.parts(device, status, decides, pd2AskedNext = (stage as? InstallationStage.Decide)?.asksNext == true),
                checkNotNull(status.snapshot),
                InstallationActions(
                    onIgnore = launcher::ignoreFiles,
                    onFix = launcher::fixFiles,
                    onCheckAgain = launcher::checkFiles,
                    onStopFix = launcher::stopSafely,
                    onBackFromFix = launcher::backFromFix,
                    onBackFromDecision = launcher::backFromDecision,
                    onDecide = launcher::decide,
                    onStartOver = { launcher.startOver() },
                    // The check opens the app: Back on it leaves the app, as on Play.
                    onBack = {
                        closing = true
                        moveTaskToBack(true)
                    },
                ),
            )
        } else if (view.repairOpen || installed == Installed.Repair) {
            RepairScreen(
                status,
                onCheckAgain = { launcher.checkAgain(keepRepairOpen = true) },
                onStartOver = { launcher.startOver() },
                // Back to Play; with the installation found broken (or Start over running) there
                // is none: Back leaves the app, and the logs are on Repair itself.
                onBack = {
                    if (installed == Installed.Repair) {
                        closing = true
                        moveTaskToBack(true)
                    } else {
                        launcher.closeRepair()
                    }
                },
                logs = Onboarding.repairLinks(record),
                // Only with an engine that can check the game files, for an installed game.
                onCheckGameFiles = { SessionService.command(Command.CheckGameFiles) }
                    .takeIf { GameFileCheck.shown(status.snapshot, status.gameFileCheck) },
                onDismissGameFileCheck = { SessionService.command(Command.DismissGameFileCheck) },
                // After an update in place whose moved game the engine rejected: Import of it first.
                onImport = launcher::importUpdatedGame.takeIf {
                    remember(status.snapshot, record) {
                        UpgradeImport.offersImport(
                            status.snapshot, record,
                            updated = File(paths.managedRoot, LegacyPrefix.UPDATED).exists(),
                            gameThere = paths.managedGame.isDirectory,
                        )
                    }
                },
            )
        } else if (installed is Installed.Refused) {
            NotSupportedScreen(installed.screen, onClose = ::finish, onTryAnyway = { DeviceCheckRun.tryAnyway(this@MainActivity) })
        } else if (view.showPlay) Box(Modifier.fillMaxSize()) {
            // Back on Play closes the app (the notice below takes Back first while it shows).
            BackHandler {
                closing = true
                moveTaskToBack(true)
            }
            val picked = AppSettingsStore.current.collectAsState().value
            // The route of the next Play: the pick on Settings → Display → GPU, a debug build's forced route.
            val deviceFacts = (device as? DeviceCheckState.Done)?.facts
            val plan = deviceFacts?.graphics?.select(picked, status.softwareDriver)
            val selection = plan?.selection
            val importQuestion = status.importQuestion?.takeIf {
                status.playCheck != PlayCheck.State.Found && GameFileCheck.shown(status.snapshot, status.gameFileCheck)
            }
            // After the first game session the player may remove the installer downloads.
            val downloads by rememberInstallerDownloads(status.snapshot?.installation)
            val imported by rememberImported(status.snapshot?.installation, status.snapshot?.gameFolder?.path)
            val cleanup = downloads?.takeIf { files ->
                imported?.let { InstallerDownloads.showNotice(status.snapshot, picked.downloadsNoticeAnswered, picked.gamePlayed, files.bytes, it) } == true
            }
            val updateQuestion = if (status.playCheck == PlayCheck.State.Found) PlayVersionQuestion(
                onUpdate = { launcher.answerNewVersion(update = true) },
                onCancel = { launcher.answerNewVersion(update = false) },
            ) else null
            val downloadsNotice = cleanup?.let {
                val answer = { AppSettingsStore.update(this@MainActivity) { settings -> settings.copy(downloadsNoticeAnswered = true) } }
                PlayDownloadsNotice(
                    notice = InstallerDownloads.notice(
                        it.bytes, imported == true, remember { SourceImport.pickedFolder(this@MainActivity) },
                        remember { SourceImport.pickedFrom(this@MainActivity) }, clientOnly = it.clientOnly,
                    ),
                    onRemove = {
                        answer()
                        SessionService.removeInstallerDownloads { outcome -> Log.i(TAG, "installer downloads from the notice: $outcome") }
                    },
                    onLater = { answer() },
                )
            }
            PlayScreen(
                // The engine's placeholder before its audit names no renderer or update yet.
                facts = Play.facts(
                    status.snapshot?.takeIf(Onboarding::audited), (device as? DeviceCheckState.Done)?.facts?.gpu?.name,
                    software = selection?.route == GraphicsRoute.SOFTWARE,
                ),
                problem = (installed as? Installed.Play)?.problem?.let { text(it) }
                    ?: status.gameEnvironmentFailure ?: Play.officialLauncherProblem(status)?.let { getString(it) },
                // Play's look for a new version says what it does, over the engine's own audit
                // under it ("Getting ready…").
                waiting = playCheckWaiting(status.playCheck)?.let { getString(it) }
                    ?: (installed as? Installed.Play)?.waiting?.let { text(it) },
                onPlay = launcher::play,
                onPlayWithoutUpdating = launcher::playWithoutUpdating,
                playAfterUpdate = (status.playCheck as? PlayCheck.State.Updating)?.goal == PlayCheck.Goal.START_GAME,
                // In the engine alone: no game environment. Check files (Install Project Diablo 2) can
                // fall back to the PD2 installer: it starts as Install's.
                update = Play.update(status),
                onCommand = launcher::playCommand,
                onOfficialLauncher = launcher::officialLauncher.takeIf { Play.officialLauncherEnabled(status) },
                // Also after Play's check, until the game shows, and while Play waits for Check game files.
                launching = launching || status.playCheck is PlayCheck.State.Starting || status.playCheck is PlayCheck.State.FilesChecking,
                onTryAgain = launcher::retry.takeIf { Onboarding.failed(status) },
                // The route's amber line; after a failure, the line that names the driver and a button
                // to Settings → Display → GPU. The pick stays (the owner, 2026-11-04).
                driver = Play.driverView(selection, status.driverFailed),
                onOpenGpu = ::openGpuPage,
                driverLabel = Play.driverLabel(selection)?.let { text(it) },
                destinations = PlayDestinations(
                    onSettings = { openSettings(null) },
                    onControls = { openSettings(SettingsPage.CONTROLS) },
                    onRepair = launcher::openRepair,
                    onVersion = ::openAppPage,
                ),
                newVersion = appUpdate.newVersionDot(),
                stats = PlayStats.shown(PlayStats.current.collectAsState().value, view.playStatsActive),
                language = status.snapshot?.takeIf(Onboarding::audited)?.gameLanguage,
                gameProgram = LauncherSettings.gameProgram(status.snapshot?.settings),
                launcherProgram = LauncherSettings.launcherProgram(status.snapshot?.settings),
                newVersionQuestion = updateQuestion,
                importQuestion = importQuestion,
                onImportAnswer = launcher::answerImport,
                downloadsNotice = downloadsNotice,
            )
        } else when (val screen = view.setupScreen) {
            Screen.CheckingDevice -> CheckingDeviceScreen()
            is Screen.NotSupported -> NotSupportedScreen(screen, onClose = ::finish, onTryAnyway = { DeviceCheckRun.tryAnyway(this@MainActivity) })
            is Screen.Check -> {
                CheckScreen(
                    screen,
                    onCheckAgain = { launcher.checkAgain() },
                    onContinue = launcher::openSource,
                    onRepair = launcher::openRepair,
                    onGrant = grant,
                    onTryAgain = launcher::retry,
                )
            }
            Screen.Source -> Source()
            is Screen.Download -> {
                val downloading = screen.state == DownloadState.RUNNING || screen.state == DownloadState.STOPPING
                // While the download runs Back leaves the app; it goes on in the session service.
                BackHandler(enabled = downloading) { moveTaskToBack(true) }
                DownloadScreen(
                    screen,
                    onDownload = launcher::download,
                    onStopSafely = launcher::stopSafely,
                    onContinue = launcher::openInstall,
                    onBack = if (downloading) null else back,
                )
            }
            // An interrupted stage takes no keys and no install until Start over (Repair).
            Screen.Install, Screen.Keys -> if (view.installPage == InstallProgress.Page.REPAIR) {
                RepairScreen(
                    status,
                    onCheckAgain = { launcher.checkAgain() },
                    onStartOver = { launcher.startOver(duringSetup = true) },
                    onBack = back,
                )
            } else if (screen == Screen.Install) {
                val run = view.installRun
                val install = InstallProgress.view(status, run)
                // Never back to a step while install work runs: Back leaves the app.
                BackHandler(enabled = install.working) { moveTaskToBack(true) }
                InstallScreen(
                    install,
                    InstallProgress.tasks(install, run, taskLabels(view)),
                    onStopSafely = launcher::stopSafely,
                    onInstall = launcher::install,
                    onBack = launcher::backFromInstall,
                    window = framebuffer.takeIf { status.gameEnvironment },
                )
            } else {
                val install = InstallProgress.view(status)
                // The engine's key check failed at the start of Install Diablo II: under the field too.
                val failedKey = KeyProblems.of(status.snapshot?.operation?.failure).takeIf { install.state == InstallState.FAILED }
                val refused = view.keyProblem
                KeysScreen(
                    onAuthorize = launcher::authorize,
                    onBack = launcher::backFromKeys,
                    problem = install.problem?.takeIf { failedKey == null }?.let { text(it) },
                    // A paused Install Diablo II whose keys went with the app: they continue it.
                    resuming = install.state == InstallState.STOPPED,
                    keyProblem = refused ?: failedKey,
                    // Only the keys of this refusal go back into the fields.
                    refill = SessionService::takeRefusedKeys.takeIf { refused != null },
                    download = view.keyDownloadLine,
                    onRetryDownload = launcher::retryKeyDownload.takeIf { KeysWhileDownloading.retries(status) },
                )
            }
        }
    }

    private fun sourceAdvice(): PhoneDriverAdvice? =
        DebugPreview.sourceAdvice(launcher.state.value.preview) ?: (DeviceCheckRun.state.value as? DeviceCheckState.Done)?.facts?.advice

    /** The task names for the player's source (an installed Diablo II is copied or adopted). */
    private fun taskLabels(view: LauncherState): InstallProgress.TaskLabels {
        val existing = view.status.snapshot?.installer as? Installer.Existing
        return InstallProgress.TaskLabels(
            source = view.installSource,
            inPlace = existing?.inPlacePossible == true,
            installers = view.installRun?.joined == true,
        )
    }

    private fun openNotificationSettings() {
        openSystemSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    }

    /** Android's own "Let app always run in background?" for the app, else its battery optimisation list. */
    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (error: ActivityNotFoundException) {
            Log.w(TAG, "no battery optimisation prompt: $error")
            openSystemSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    /** A system settings page; some handhelds' firmware lacks one, which changes nothing. */
    private fun openSystemSettings(intent: Intent) {
        try {
            startActivity(intent)
        } catch (error: ActivityNotFoundException) {
            Log.w(TAG, "no settings page for ${intent.action}: $error")
        }
    }

    /**
     * Save logs: [prepareLogs], then Android's "Save as" screen asks where to put the zip (for
     * example Downloads) and [saveChosen] copies it there. A second press while one is prepared
     * does nothing.
     */
    private fun saveLogs() = prepareLogs { zip -> saveLogsTo.launch(zip.name) }

    /**
     * The zip for Save logs: the engine saves a report first when it runs
     * ([LogShare.awaitReport]), then [LogShare] packs it with the app's logs and [aboutDevice], and
     * [hand] passes it on once the app is on screen (a player who went elsewhere meanwhile finds it
     * on return). A save stays WORKING until the "Save as" screen answers ([saveChosen]).
     */
    private fun prepareLogs(hand: (File) -> Unit) {
        if (logSave.state == LogSaveUi.State.WORKING) return
        logSave.state = LogSaveUi.State.WORKING
        lifecycleScope.launch {
            val handed = try {
                val outcome = LogShare.awaitReport(
                    SessionService.status.map { LogShare.ReportWatch(it.engine == SessionStatus.Engine.CONNECTED, it.snapshot?.report) },
                    request = { SessionService.command(Command.ExportDiagnostics) },
                    dismiss = { SessionService.command(Command.DismissReport) },
                    timeoutMs = REPORT_WAIT_MS,
                )
                if (outcome !is LogShare.ReportOutcome.Saved) Log.w(TAG, "save logs: engine report ${LogShare.describe(outcome)}")
                val zip = withContext(Dispatchers.IO) {
                    SessionService.checkpointLogs()
                    val launcher = officialLauncherFolder()
                    LogShare.write(
                        cacheDir, paths, aboutDevice(outcome, launcher), (outcome as? LogShare.ReportOutcome.Saved)?.file, launcher,
                        SettingsSnapshot.text(allPreferences(), SessionService.status.value.snapshot?.settings),
                    )
                }
                lifecycle.withStarted { hand(zip) }
                true
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "save logs: $error")
                false
            }
            if (!handed) logSave.state = LogSaveUi.State.FAILED
        }
    }

    /**
     * The "Save as" screen's answer: null when the player closed it. Copies the zip the last
     * [prepareLogs] left ([LogShare.latest], also after Android made the activity again meanwhile)
     * to [target] ([LogShare.saveTo]), emptied first: a player who picked an older file to overwrite
     * gets no tail of it. A provider that cannot empty a file ("wt") is written as "w".
     */
    private fun saveChosen(target: Uri?) {
        if (target == null) {
            logSave.state = LogSaveUi.State.IDLE
            return
        }
        logSave.state = LogSaveUi.State.WORKING
        lifecycleScope.launch {
            val saved = try {
                withContext(Dispatchers.IO) {
                    LogShare.saveTo(
                        LogShare.latest(cacheDir),
                        open = {
                            try {
                                contentResolver.openOutputStream(target, "wt")
                            } catch (error: IllegalArgumentException) {
                                contentResolver.openOutputStream(target, "w")
                            } catch (error: FileNotFoundException) {
                                contentResolver.openOutputStream(target, "w")
                            }
                        },
                        delete = { DocumentsContract.deleteDocument(contentResolver, target) },
                    )
                }
                true
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "save logs: $error")
                false
            }
            logSave.state = if (saved) LogSaveUi.State.SAVED else LogSaveUi.State.FAILED
        }
    }

    /** The official PD2 launcher's folder (ProjectD2) in the game folder in use; null without a game folder. */
    /** Every preference file of the app ([SettingsSnapshot]), by name, with its keys and values. */
    private fun allPreferences(): Map<String, Map<String, *>> =
        File(dataDir, "shared_prefs").listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".xml") }
            .map { it.name.removeSuffix(".xml") }
            .associateWith { getSharedPreferences(it, MODE_PRIVATE).all }

    private fun officialLauncherFolder(): File? =
        GameFilesProvider.gameFolder(paths, SessionService.status.value.snapshot?.gameFolder?.path)?.let { File(it, LauncherFiles.FOLDER) }

    /**
     * `device.txt`: this device, the app, where the installation stands, the official PD2
     * launcher's program in [launcher] (its folder) and how the wait for the engine's [report]
     * ended. Free space is measured now, not at the device check.
     */
    private fun aboutDevice(report: LogShare.ReportOutcome, launcher: File?): String {
        val status = SessionService.status.value
        val device = DeviceCheckRun.state.value
        val facts = (device as? DeviceCheckState.Done)?.facts
        val snapshot = status.snapshot
        val operation = snapshot?.operation
        return LogShare.about(
            listOf(
                "App" to "${BuildConfig.SHOWN_VERSION} (${BuildConfig.VERSION_CODE}, ${BuildConfig.APPLICATION_ID}, ${BuildConfig.BUILD_TYPE})" +
                    BuildConfig.TEST_COMMIT.let { if (it.isEmpty()) "" else ", commit $it" },
                "Created" to Instant.now().toString(),
                "Device" to "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})",
                // Android 11 names no chip: its hardware name (Build.HARDWARE) instead.
                "Chip" to if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else "hardware ${Build.HARDWARE}",
                "Android" to "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.SUPPORTED_ABIS.joinToString(" ")}",
                "Android build" to HardwareFacts.androidBuild(
                    Build.MANUFACTURER, Build.BRAND, Build.FINGERPRINT, Build.DISPLAY, Build.VERSION.INCREMENTAL, Build.VERSION.SECURITY_PATCH,
                ),
                "GPU" to (facts?.gpu?.let { gpu -> (gpu as? MaliGpu)?.let { "${it.name} (${it.kernelInterface})" } ?: gpu.name } ?: "not found"),
                "Graphics route" to "${status.graphicsRoute ?: "none"} (can run: ${facts?.driverOptions?.routes ?: "unknown"}; " +
                    "phone's own driver: ${facts?.graphics?.phoneDriver?.let { "${it.name}, Vulkan ${it.apiVersion.first}.${it.apiVersion.second}, Zink ${if (it.zinkStarts) "starts" else "refused"}, host allocation import ${it.hostAllocationImport}, native dma-buf extensions ${it.dmaBufPresentExtensions}" } ?: "not probed"}" +
                    "${SystemDriver.forced(filesDir)?.let { "; forced by the debug file: $it" } ?: ""}" +
                    "${if (status.routeChosen) "; chosen in Settings: ${status.graphicsRoute}" else ""}" +
                    "${status.driverFailed?.let { "; last failure: $it" } ?: ""})",
                // Turnip's TP UBWC flag hint: on an Adreno 740, from the phone's Vulkan driver.
                "UBWC flag hint" to UbwcFlagHint.choice(facts?.gpu, read = { VulkanDriverProbe.read(paths.vulkanProbeMarker) }).describeOn(status.graphicsRoute),
                // The phone's own Vulkan driver, on every GPU; the probe is guarded by a marker file.
                "Vulkan driver" to VulkanDriverProbe.read(paths.vulkanProbeMarker).describe(),
                "Page size" to (facts?.pageSize?.toString() ?: "unknown"),
                "Free space" to "${StatFs(paths.data).availableBytes shr 20} MB",
                "Device check" to when (device) {
                    is DeviceCheckState.Done -> device.result.findings.joinToString("; ") { "${it.kind}: ${it.message}" }.ifEmpty { "passed" }
                    is DeviceCheckState.Failed -> "failed: ${device.reason}"
                    DeviceCheckState.Running -> "running"
                },
                "Data folder" to paths.data,
                "Game support files" to status.userland.toString(),
                "Engine" to status.engine.toString(),
                "Installation" to (snapshot?.installation?.toString() ?: "unknown"),
                "Step" to (snapshot?.step?.toString() ?: "unknown"),
                "Operation" to (operation?.let { "${it.phase} ${it.status}, failure ${it.failure ?: "none"}" } ?: "none"),
                "Game environment" to (status.gameEnvironmentFailure?.let { "failed: $it" } ?: if (status.gameEnvironment) "running" else "stopped"),
                "Official launcher" to (
                    launcher?.let { "${LauncherFiles.LAUNCHER} ${LauncherFiles.describe(LauncherFiles.launcher(it))}" }
                        ?: "no game folder"
                    ),
                "Engine report" to LogShare.describe(report),
                "CPU" to HardwareFacts.cpuOfDevice(),
                "Memory" to HardwareFacts.memoryOfDevice(),
                "Time zone" to HardwareFacts.timeZone(java.util.TimeZone.getDefault(), System.currentTimeMillis()),
                "Runtime" to BuildConfig.RUNTIME_PARTS,
                "Screen" to screenFacts(),
                "Thermal state" to thermalState(),
                "Settings" to SettingsLog.line(
                    AppSettingsStore.load(this),
                    ControlsStore.load(this),
                    LauncherSettings.view(snapshot?.settings, status.engine == SessionStatus.Engine.CONNECTED),
                ),
                "Detailed logging" to if (AppSettingsStore.current.value.detailedLogging) "on" else "off",
            ),
        )
    }

    /** The screen for device.txt ([HardwareFacts.screen]). */
    private fun screenFacts(): String {
        val panel = windowManager.maximumWindowMetrics.bounds
        val window = resources.displayMetrics
        return HardwareFacts.screen(
            panel = panel.width() to panel.height(),
            window = window.widthPixels to window.heightPixels,
            densityDpi = window.densityDpi,
            hertzNow = display?.refreshRate,
            modes = PanelModes.of(display),
            cap = PhoneRefreshCap.read(this),
            measured = ScreenCapabilityStore.load(this),
        )
    }

    /** Android's thermal status (a throttled CPU is slower) and power saving, for device.txt. */
    private fun thermalState(): String {
        val power = getSystemService(PowerManager::class.java) ?: return "unknown"
        val thermal = PerfWatch.thermal(power.currentThermalStatus)
        return "$thermal; power saving ${if (power.isPowerSaveMode) "on" else "off"}"
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // The notice of a new app version opens the App page, over whatever shows.
        if (intent.getBooleanExtra(AppUpdater.EXTRA_APP_PAGE, false)) openAppPage()
        freshIntent = true
        readScreenExtras(intent)
        appUpdate.newIntent(intent)
        launcher.newIntent()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val saved = launcher.saveSetup()
        val settingsOpen = launcher.state.value.settingsOpen
        outState.putBoolean(STATE_APP_PAGE, settingsOpen && settingsNav.page == SettingsPage.APP)
        outState.putBoolean(STATE_FROM_PLAY, settingsNav.fromPlay)
        outState.putStringArrayList(STATE_NAV, saved.pages?.toCollection(ArrayList()))
        saved.source?.let { outState.putString(STATE_SOURCE, it.name) }
        outState.putLong(STATE_KEY_REFUSAL, saved.keyRefusalShown)
    }

    override fun onStart() {
        super.onStart()
        closing = false
        controllerLog.start()
        getSystemService(DisplayManager::class.java)?.registerDisplayListener(displayLog, null)
        launcher.onStarted()
    }

    override fun onStop() {
        super.onStop()
        controllerLog.stop()
        getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(displayLog)
        // Closed (Back on the first screen, or the activity ends), or only left (Home, the lock, another app).
        launcher.onStopped(closed = closing || isFinishing)
    }

    /**
     * The activity became the top resumed one, or no longer is ([top]): on a phone with two
     * displays, or with another app's window over it, the input goes elsewhere. In game-view.log.
     */
    override fun onTopResumedActivityChanged(top: Boolean) {
        super.onTopResumedActivityChanged(top)
        GameViewLog.topResumed = top
        GameViewLog.line(GameViewLines.topResumed(top))
    }

    override fun onDestroy() {
        // Swiped away from the recent apps after Home: closed now.
        if (isFinishing) launcher.onClosed()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        appUpdate.resumed()
        launcher.onResumed(
            notificationsOff = !getSystemService(NotificationManager::class.java).areNotificationsEnabled(),
            batteryRestricted = !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName),
        )
    }

    private suspend fun checkNetwork(): NetworkCheck.Report? = withContext(Dispatchers.IO) {
        runCatching { NetworkCheck.run(this@MainActivity) }
            .onSuccess { networkLog.line(it.describe()) }
            .onFailure { Log.w(TAG, "network check: $it") }
            .getOrNull()
    }

    private suspend fun logPlayStats(before: PlayStats.Stats?, result: PlayStats.Result) {
        if (BuildConfig.DEBUG) Log.d(TAG, "play stats: fetch")
        if (!LogPolicy.on(LogArea.SERVER_STATUS)) return
        val lines = listOfNotNull(
            result.failures.takeIf { it.isNotEmpty() }?.let { "play stats: fetch failed: ${it.joinToString("; ")}" },
            PlayStats.changeLine(before, result.stats),
        )
        if (lines.isNotEmpty()) withContext(Dispatchers.IO) { lines.forEach { networkLog.line(it) } }
    }

    /** Settings → App: Play's Version and the notice of a new app version. */
    private fun openAppPage(fromPlay: Boolean = true) {
        settingsNav.openVersion(fromPlay)
        launcher.showSettingsOnly()
    }

    /**
     * Settings → Display → GPU: Play's button under the error line after a driver failure, and the
     * "Does the game work?" card's Quit (the owner, 2026-11-04: the recovery screen takes the player
     * back to Settings to switch the driver). It changes no driver.
     */
    private fun openGpuPage() {
        settingsNav.openGpu()
        launcher.showSettingsOnly()
    }

    /** The app's own settings page, where Android allows or blocks its Wi-Fi and mobile data. */
    private fun openAppSettings() =
        openSystemSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

    /**
     * Controllers: A selects and B goes back on every native screen. Android does not treat
     * the gamepad's A as a confirm key, so it is handed on as the d-pad's center, and B as Back.
     * While Settings is in front, L1 and R1 step its pages wherever the focus is (also nowhere,
     * in touch mode; [SettingsNav.shoulder]).
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val key = navigationKey(event)
        val press = key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0
        val settingsTakesInput = ::launcher.isInitialized && launcher.state.value.settingsTakesInput
        return (settingsTakesInput && settingsNav.shoulder(key.keyCode, press)) || super.dispatchKeyEvent(key)
    }

    /**
     * Debug builds only: `--es preview <name>` (`--es page <name>` with `settings`: its page, for
     * example `game`; else the list, or the last page; `--ez buttons true` the Controls screen
     * over it), `--ez gameview true` and `--ez keys true`; Settings → Display without taps
     * ([debugGameSettings]): `--es display fit|center` and `--es resolution own|<width>x<height>`.
     */
    private fun readScreenExtras(intent: Intent) {
        if (!debuggable) return
        if (freshIntent) debugGameSettings(intent)
        val preview = intent.getStringExtra("preview")
        if (preview == DebugPreview.SETTINGS) {
            launcher.preview(null)
            SettingsPage.named(intent.getStringExtra("page"))?.let(settingsNav::open) ?: settingsNav.openSettings()
            launcher.showSettingsOnly()
            if (intent.getBooleanExtra("buttons", false)) launcher.show(LauncherOverlay.BUTTONS)
        } else {
            launcher.preview(preview)
            if (preview != null) launcher.close(LauncherOverlay.SETTINGS)
        }
        if (intent.getBooleanExtra("gameview", false)) launcher.debugGame(true)
        if (intent.getBooleanExtra("keys", false)) launcher.debugKeys(true)
    }

    /**
     * Debug builds: `--es display fit|center` sets Display (at once, also over a running game) and
     * `--es resolution own|<width>x<height>` the game resolution (the game's own size or a Custom
     * size the display allows; from the next Play), as Settings would. Each logs one line.
     */
    private fun debugGameSettings(intent: Intent) {
        intent.getStringExtra("display")?.let { name ->
            val display = GameDisplay.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
            if (display != null) AppSettingsStore.update(this) { it.copy(gameDisplay = display) }
            Log.i(TAG, "debug display $name: ${display ?: "unknown, not changed"}")
        }
        intent.getStringExtra("resolution")?.let { value ->
            val (width, height) = GameResolution.display(this)
            val size = if (value == "own") GameResolution.ownSize(width, height) else SessionService.parseSize(value)
            if (size != null && (value == "own" || GameResolution.customAllowed(size, width, height))) {
                AppSettingsStore.update(this) { it.copy(customSize = GameResolution.customPick(size, width, height)) }
                Log.i(TAG, "debug resolution $value: ${size.first}x${size.second} from the next Play")
            } else {
                Log.i(TAG, "debug resolution $value: not allowed on ${width}x$height, not changed")
            }
        }
    }

    /** The intent is new (not the one of an activity Android made again): its debug settings and Play act. */
    private var freshIntent = true

    /**
     * Starts the session service. Debug builds also take
     * `--es session game-start|game-stop` to start or stop the Android game environment,
     * `--es session play` for Play as its button sends it, and
     * `--es xscreen <width>x<height>` with game-start for an X screen of another size than the
     * display's (a phone-sized proxy), and `--es session install-pd2` for Install Project
     * Diablo 2 as Install sends it (the engine refuses it unless the client is what is missing),
     * and `--es session download` for Download as its page sends it (on an installed game it only
     * checks the downloads it holds).
     */
    private fun startSession(intent: Intent) {
        val action = when (if (debuggable) intent.getStringExtra("session") else null) {
            "game-start" -> SessionService.ACTION_GAME_START
            "game-stop" -> SessionService.ACTION_GAME_STOP
            "play" -> if (freshIntent) SessionService.ACTION_PLAY else SessionService.ACTION_START
            "install-pd2" -> SessionService.ACTION_INSTALL_PD2
            "download" -> SessionService.ACTION_DOWNLOAD
            else -> SessionService.ACTION_START
        }
        SessionService.send(this, action, if (debuggable) intent.getStringExtra("xscreen") else null)
    }

    private companion object {
        const val TAG = "pd2-session"
        /** The preferences in which earlier versions kept the screen's full rate that they measured. */
        const val MEASURED_FULL_RATE_PREFERENCES = "screen_rate"
        /** The controllers log's lines in logcat too ([controllerLog]). */
        const val CONTROLLERS_TAG = "pd2-controllers"
        /** How long Save logs wait for the engine's report before they go on without one. */
        const val REPORT_WAIT_MS = 20_000L
        /** Whether Settings → App was open, kept when Android ends the app under it. */
        const val STATE_APP_PAGE = "app_page_open"
        const val STATE_FROM_PLAY = "app_page_from_play"
        /** The first run's pages and the source choice, kept when Android makes the activity again (for example, the process ended under the folder picker). */
        const val STATE_NAV = "flow_nav"
        const val STATE_SOURCE = "source_choice"
        /** The key refusal already shown ([SavedSetup.keyRefusalShown]). */
        const val STATE_KEY_REFUSAL = "key_refusal_shown"
    }
}

/** Android's "Save as" screen for the logs' zip, opened in the Download folder ([LogShare.SAVE_FOLDER_DOCUMENT]). */
private class SaveInDownload : ActivityResultContracts.CreateDocument("application/zip") {
    override fun createIntent(context: Context, input: String): Intent =
        super.createIntent(context, input).putExtra(
            DocumentsContract.EXTRA_INITIAL_URI,
            DocumentsContract.buildDocumentUri(SourceImport.SHARED_STORAGE, LogShare.SAVE_FOLDER_DOCUMENT),
        )
}
