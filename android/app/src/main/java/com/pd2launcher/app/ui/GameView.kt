package com.pd2launcher.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.util.Size
import android.view.Choreographer
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.pd2launcher.app.AppSettings
import com.pd2launcher.app.AppSettingsStore
import com.pd2launcher.app.BuildConfig
import com.pd2launcher.app.DeviceCheck
import com.pd2launcher.app.DisplayFacts
import com.pd2launcher.app.DriverPage
import com.pd2launcher.app.FpsReading
import com.pd2launcher.app.FrameClock
import com.pd2launcher.app.FrameCopy
import com.pd2launcher.app.FrameCounts
import com.pd2launcher.app.FramePick
import com.pd2launcher.app.Framebuffer
import com.pd2launcher.app.GameDisplay
import com.pd2launcher.app.GameEnvironment
import com.pd2launcher.app.GameFrameRate
import com.pd2launcher.app.GameInput
import com.pd2launcher.app.GameResolution
import com.pd2launcher.app.GameViewLines
import com.pd2launcher.app.GameViewLog
import com.pd2launcher.app.InputDispatch
import com.pd2launcher.app.LauncherSettings
import com.pd2launcher.app.LauncherStart
import com.pd2launcher.app.LogArea
import com.pd2launcher.app.LogPolicy
import com.pd2launcher.app.MoveDelays
import com.pd2launcher.app.MoveSource
import com.pd2launcher.app.PadKeyLines
import com.pd2launcher.app.PadStateLines
import com.pd2launcher.app.PanelModes
import com.pd2launcher.app.PhoneRefreshCap
import com.pd2launcher.app.PresentServer
import com.pd2launcher.app.R
import com.pd2launcher.app.ScreenCapabilityProbe
import com.pd2launcher.app.ScreenRate
import com.pd2launcher.app.ScreenRateReader
import com.pd2launcher.app.ScreenRequest
import com.pd2launcher.app.ScreenRequester
import com.pd2launcher.app.SessionPaths
import com.pd2launcher.app.SessionService
import com.pd2launcher.app.SessionStatus
import com.pd2launcher.app.SettingsLog
import com.pd2launcher.app.Shown
import com.pd2launcher.app.XwdHeader
import com.pd2launcher.app.input.Controls
import com.pd2launcher.app.input.ControlsStore
import com.pd2launcher.app.input.GameClipboard
import com.pd2launcher.app.input.GameKeyboard
import com.pd2launcher.app.input.GameShortcut
import com.pd2launcher.app.input.Keys
import com.pd2launcher.app.input.CustomButtons
import com.pd2launcher.app.input.GamePicture
import com.pd2launcher.app.input.PictureDebounce
import com.pd2launcher.app.input.isController
import com.pd2launcher.app.input.LayoutStore
import com.pd2launcher.app.input.Mouse
import com.pd2launcher.app.input.PadAxes
import com.pd2launcher.app.input.PadButton
import com.pd2launcher.app.input.PadInput
import com.pd2launcher.app.input.PadLayouts
import com.pd2launcher.app.input.RelayEvent
import com.pd2launcher.app.input.ScriptedPad
import com.pd2launcher.app.input.TouchGestures
import com.pd2launcher.app.input.TouchMode
import com.pd2launcher.app.input.TouchMouse
import com.pd2launcher.app.input.TrackpadGestures
import com.pd2launcher.app.input.VirtualPad
import com.pd2launcher.app.input.PadState
import com.pd2launcher.app.input.PointerBounds
import java.io.File
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.nanoseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What shows over the game: nothing, the in-game menu, the Controls screen, or the on-screen controls editor. */
enum class GameLayer {
    NONE,
    MENU,
    CONTROLS,
    EDIT,
    ;

    /**
     * The on-screen controls show and play (when [Controls.onScreenShown] says so): over the game
     * and beside the menu, which draws over the pieces it overlaps and takes their touches, so its
     * On-screen controls tile shows at once (with Slower game in the background on, the game is in
     * the background beside the menu: [suspends]). The menu [asking] whether to stop, the Controls
     * screen and the editor (which has its own sample) hide them.
     */
    fun padShown(asking: Boolean = false): Boolean = this == NONE || (this == MENU && !asking)

    /**
     * The on-screen controls show dimmed and take no input ([OnScreenControls]): the game is in
     * the background for this overlay ([suspends] with Slower game in the background on,
     * [tellBackground]); else they play as over the game.
     */
    fun padInert(tellBackground: Boolean): Boolean = suspends && tellBackground

    /**
     * The game lets go of the controller and of touch: the controller drives the native screens
     * and the on-screen controls are the only way into the game (beside the menu). With Slower
     * game in the background on, the game goes to the background meanwhile, as off the screen.
     */
    val suspends: Boolean get() = this != NONE

    /**
     * Android's keyboard stays as it is: over the game, and beside the menu, whose Keyboard tile
     * shows it and hides it. The Controls screen and the editor close it: they need the whole height.
     */
    val keepsKeyboard: Boolean get() = this == NONE || this == MENU

    /** A tap on the game picture, outside the menu and the on-screen controls, closes the menu and never reaches the game. */
    val tapCloses: Boolean get() = this == MENU

    /** The fps counter shows, when [showFps] is on, over the game PD2 draws (never over the official [launcher]) and beside the menu, so its tile shows at once. */
    fun fpsShown(showFps: Boolean, launcher: Boolean): Boolean = showFps && !launcher && (this == NONE || this == MENU)

    /** Its name in `game-view.log` ([GameViewLines.layer]); null for the game itself. */
    val logName: String? get() = when (this) {
        NONE -> null
        MENU -> "in-game menu"
        CONTROLS -> "Controls screen"
        EDIT -> "on-screen controls editor"
    }
}

/**
 * The Game view: the X screen ([framebuffer]) copied into a SurfaceView every display frame,
 * placed as Display says ([GameDisplay], from Settings, followed live;
 * [GameResolution.viewGeometry]): with Fit to screen what PD2 shows (its 4:3 menu while
 * [GamePicture] says MENU, else its 16:9 game picture), or the official launcher's 800 x 600
 * window in the middle ([GameResolution.LAUNCHER_WINDOW]), as large as the screen allows, the X
 * screen's other parts past the screen's edges where they do not fit; with Center at its own
 * pixels in the middle. Or the game's own buffers on a layer above it while it
 * presents them there ([PresentServer]), the game held to the player's Frame rate
 * ([AppSettings.frameRate]) and the display asked for a rate that goes with it ([ScreenRequester]),
 * and the player's input into the game: touch and a mouse as the X screen's mouse (touch through gestures, a mouse 1:1),
 * keyboard keys and Android's keyboard as X keys, the controller as the game's XInput pad
 * (the chord pressed briefly: mouse mode), and the on-screen controls as game keys. The in-game
 * menu ([GameMenu]) opens from the glyph, the chord held, or Back; the game keeps running and
 * showing beside it, the on-screen controls stay shown and playable where the menu does not cover
 * them ([GameLayer.padShown]; dimmed and inert with Slower game in the background on,
 * [GameLayer.padInert]), the controller lets go of the game and drives the menu, and a tap
 * elsewhere on the game closes it. Its gamepad opens the Controls screen ([ControlsScreen]).
 * Android's keyboard never pushes the game up; the menu keeps it as it is (its Keyboard tile
 * shows the real state), the Controls screen and the editor close it ([GameLayer.keepsKeyboard]).
 * The screen stays on as Settings → Display → Keep the screen on during play says (MainActivity sets the window's flag;
 * a view of its own would keep it on whatever the setting).
 *
 * [presentCounter]: the game's present counter, for the fps counter ([SessionPaths.presentCounter]).
 * [preview] (debug builds): the overlay over an empty screen, as if the game ran, at that layer;
 * [previewLauncher]: as if the official PD2 launcher ran.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GameView(
    framebuffer: Framebuffer?,
    running: Boolean,
    presentCounter: File? = null,
    preview: GameLayer? = null,
    previewLauncher: Boolean = false,
    /** The card's Quit: the screens open Settings → Display → GPU ([com.pd2launcher.app.PhoneDriverFailure.asks]). */
    onRouteQuit: () -> Unit = {},
) {
    var header by remember { mutableStateOf<XwdHeader?>(null) }
    LaunchedEffect(running, framebuffer) {
        header = null
        while (running && framebuffer != null && header == null) {
            header = withContext(Dispatchers.IO) { framebuffer.header() }
            if (header == null) delay(200)
        }
    }
    val context = LocalContext.current
    remember { ControlsStore.load(context) }
    val controls by ControlsStore.current.collectAsState()
    val input by GameEnvironment.input.collectAsState()
    var surface by remember { mutableStateOf<GameSurface?>(null) }
    // The clipboard between Android and the game: the Game view sends Android's text, the game's copies come here.
    val clipboard = remember { GameClipboard(context) }
    LaunchedEffect(clipboard) {
        GameEnvironment.clipboardFromGame.collect { text ->
            clipboard.fromGame(text)
            GameViewLog.line(GameViewLines.clipboard(toGame = false, text.length))
        }
    }
    var layer by remember(preview) { mutableStateOf(preview ?: GameLayer.NONE) }
    // When the layer that shows came, for the line of its change in game-view.log.
    var layerSince by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    // Each change of the layer has a line in game-view.log, with [why] where the caller knows it
    // and the controller's last key.
    fun go(to: GameLayer, why: String? = null) {
        val now = SystemClock.elapsedRealtime()
        GameViewLines.layer(layer.logName, to.logName, now - layerSince, why, surface?.lastPadKey())?.let(GameViewLog::line)
        if (to != layer) layerSince = now
        layer = to
        surface?.setLayer(to)
    }
    // The menu opens on Quick, with no question; a change of tab forgets the question. Both change
    // as the menu opens, not as it leaves.
    var menuTab by remember { mutableStateOf(MenuTab.QUICK) }
    var asking by remember { mutableStateOf(false) }
    // The shoulder buttons' steps into a menu tab: each moves the focus into it.
    var focusTab by remember { mutableIntStateOf(0) }
    // The menu's panel's height (px): the Controls screen puts its strip where the menu has it.
    var menuHeight by remember { mutableStateOf<Int?>(null) }
    // The Controls screen shows its action picker or the Pointer speed input: no step then.
    var controlsPopup by remember { mutableStateOf(false) }
    val openMenu = { why: String ->
        menuTab = MenuTab.QUICK
        asking = false
        go(GameLayer.MENU, why)
    }
    // The strip's stop shows: a menu tab, or the Controls screen.
    val showStop = { stop: MenuStop ->
        if (stop == MenuStop.CONTROLS) {
            go(GameLayer.CONTROLS)
        } else {
            menuTab = if (stop == MenuStop.QUICK) MenuTab.QUICK else MenuTab.SETTINGS
            asking = false
            go(GameLayer.MENU)
        }
    }
    val controller = controllerConnected(onRemoved = { surface?.releaseDevice(it) })
    val status by SessionService.status.collectAsState()
    // The launcher's own window; a game it started is the game's ([Play.officialLauncherShown]).
    val launcher = previewLauncher || Play.officialLauncherShown(status)
    // The strip has the Controls stop (not over the official launcher); read when a key comes.
    val stripControls by rememberUpdatedState(MenuItems.of(launcher).controls)
    // The Launcher's Sound in background, once it has sent its settings and takes changes.
    val soundInBackground = LauncherSettings.view(status.snapshot?.settings, status.engine == SessionStatus.Engine.CONNECTED)
        ?.takeIf { it.editable }?.soundInBackground
    val app by AppSettingsStore.current.collectAsState()
    // The launcher is a mouse/touch window: no menu/world picture to read.
    val (picture, pointerPicture) = gamePicture(framebuffer, if (running && !launcher) header else null)
    // While the official launcher starts: its session's start, until its first window shows.
    val starting = launcherStarting(framebuffer, header.takeIf { running }, status.launcherSince.takeIf { launcher && !previewLauncher })
    // Android's keyboard as it is, closed by its own controls too: here it opens only for the game.
    val keyboard = WindowInsets.isImeVisible
    val imeSurface = surface
    LaunchedEffect(imeSurface, input, keyboard) { imeSurface?.observeIme(input, keyboard) }
    val previewControls = remember { OnScreenInput(VirtualPad {}, CustomButtons {}) }
    val onScreenInput = surface?.onScreenInput ?: previewControls
    val live = running || preview != null
    var frameRateInput by remember { mutableStateOf(false) }
    // L1 and R1 step one stop along the strip from the menu and from the Controls screen, wherever
    // the focus is (also nowhere, in touch mode), and stop at its ends; true: the key was theirs.
    val shoulder = { event: KeyEvent ->
        val from = MenuStop.from(event.keyCode, layer, menuTab, popup = frameRateInput || controlsPopup)
        if (from != null && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            MenuStop.step(from, event.keyCode, stripControls)?.let { to ->
                showStop(to)
                if (to != MenuStop.CONTROLS) focusTab++
            }
        }
        from != null
    }
    // The card that asks if the game works: over the game only, where the keys reach it.
    val routeCard = live && status.routeQuestion && layer == GameLayer.NONE && !launcher
    val answerRoute = { answer: RouteAnswer ->
        SessionService.send(context, if (answer == RouteAnswer.WORKS) SessionService.ACTION_ROUTE_WORKS else SessionService.ACTION_ROUTE_QUIT)
        // Quit: the game stops, and the GPU page opens, where the player picks another driver; no driver switches.
        if (answer == RouteAnswer.QUIT) onRouteQuit()
    }
    val cardKeys by rememberUpdatedState(routeCard)
    val cardHold = remember { RouteCardHold() }
    LaunchedEffect(routeCard) { cardHold.clear() }
    val cardScope = rememberCoroutineScope()
    // A and B answer the card when held, and they do not reach the game while it shows.
    val cardKey = key@{ event: KeyEvent ->
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        if (!cardKeys || !cardHold.key(code, down, event.repeatCount, event.eventTime)) return@key false
        if (down && event.repeatCount == 0) {
            cardScope.launch {
                delay(RouteCardHold.HOLD_MS)
                cardHold.answer(code, SystemClock.uptimeMillis())?.let(answerRoute)
            }
        }
        true
    }
    // The controller's mode now (the chord switches it, the Controls screen too).
    var mouseMode by remember { mutableStateOf(false) }
    val panel = remember { PanelModes.of(context.activity()?.display) }
    val screenRate by ScreenRate.last.collectAsState()
    // The game's own frame rate (its presents, counted where it sends them), for the counter.
    var fps by remember { mutableStateOf<FpsReading?>(null) }
    val showCounter = layer.fpsShown(app.showFps, launcher) && !routeCard
    LaunchedEffect(surface, showCounter) {
        fps = null
        if (!showCounter) return@LaunchedEffect
        val view = surface ?: return@LaunchedEffect
        val rate = GameFrameRate()
        try {
            while (true) {
                val counts = withContext(Dispatchers.Default) { view.counts() }
                fps = rate.sample(System.nanoTime(), counts)
                delay(250)
            }
        } finally {
            view.stopCounting()
        }
    }

    // Android's keyboard covers the bottom of the game instead of panning the whole window.
    DisposableEffect(Unit) {
        val window = context.activity()?.window
        val previous = window?.attributes?.softInputMode
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        onDispose { if (previous != null) window.setSoftInputMode(previous) }
    }
    BackHandler(enabled = live) {
        when (layer) {
            GameLayer.NONE, GameLayer.CONTROLS -> openMenu("Back")
            GameLayer.MENU, GameLayer.EDIT -> go(GameLayer.NONE, "Back")
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        val screen = header
        val widthDp = maxWidth.value.roundToInt()
        val heightDp = maxHeight.value.roundToInt()
        val saved by LayoutStore.version.collectAsState()
        val layout = remember(widthDp, heightDp, saved) { LayoutStore.layout(context, widthDp, heightDp) }
        if (preview == null) {
            if (!running || screen == null || framebuffer == null) {
                Text(stringResource(R.string.game_view_waiting), style = Type.Body, color = Palette.Text)
            } else key(screen, framebuffer) {
                // Display: what PD2 or the official launcher's window shows as large as fits, or the X
                // screen's own pixels in the middle. A new size keeps both layers (GameSurface.surfaceChanged).
                val display = app.gameDisplay
                val xScreen = screen.width to screen.height
                val shown = GameResolution.shownArea(launcher, picture == GamePicture.MENU, xScreen)
                val geometry = GameResolution.viewGeometry(display, shown, xScreen, constraints.maxWidth, constraints.maxHeight)
                val pointerArea = GameResolution.pointerArea(GameResolution.shownArea(launcher, pointerPicture == GamePicture.MENU, xScreen), xScreen)
                // Each new pointer area and geometry: a line in game-view.log (and logcat in debug builds).
                LaunchedEffect(pointerArea, display, app.touchMode) {
                    viewLine(
                        GEOMETRY_TAG,
                        GameViewLines.pointerArea(pointerArea, shownName(launcher, pointerPicture == GamePicture.MENU), display, SettingsLog.touch(app.touchMode)),
                    )
                }
                LaunchedEffect(geometry) {
                    viewLine(
                        GEOMETRY_TAG,
                        GameViewLines.geometry(
                            display, shownName(launcher, picture == GamePicture.MENU), xScreen,
                            constraints.maxWidth to constraints.maxHeight, geometry.view, geometry.picture,
                        ),
                    )
                }
                val (viewWidth, viewHeight) = geometry.view
                val density = LocalDensity.current
                AndroidView(
                    modifier = with(density) { Modifier.requiredSize(viewWidth.toDp(), viewHeight.toDp()) },
                    factory = { context ->
                        GameSurface(context, framebuffer, presentCounter, screen)
                            .also { surface = it }
                    },
                    // Gone with its X screen: no old pad to switch, and the next one starts in pad mode.
                    onRelease = {
                        if (surface === it) {
                            surface = null
                            mouseMode = false
                        }
                    },
                    update = {
                        it.onMenu = { openMenu("the chord ${SettingsLog.chord(controls.chord)} held ${PadInput.MENU_HOLD.inWholeMilliseconds} ms") }
                        it.onMouseMode = { on -> mouseMode = on }
                        it.onOverlayKey = shoulder
                        it.onCardKey = cardKey
                        it.controls = controls
                        it.clipboard = clipboard
                        it.setLayer(layer)
                        it.tellBackground = app.lowFrameRateInBackground
                        it.input = input
                        it.touchMode = app.touchMode
                        it.pointerArea = pointerArea
                        it.frameRate = app.frameRate
                    },
                )
                // Over the game's own buffers, the X screen's pointer where they leave it out; under the overlays.
                GamePointer(xScreen, with(density) { Modifier.requiredSize(viewWidth.toDp(), viewHeight.toDp()) })
            }
        }
        // The overlays and the dialogs they open mark a press with a plain tint, not Material's ripple (PressTint).
        if (live) CompositionLocalProvider(LocalIndication provides PressTint) {
            val onScreen = controls.onScreenOn(controller)
            // Under the on-screen controls and the menu, over the game: what they leave of the screen.
            if (layer.tapCloses) TapToClose { go(GameLayer.NONE, "a tap on the game") }
            if (layer.padShown(asking) && controls.onScreenShown(controller, picture, launcher)) {
                key(onScreenInput) {
                    OnScreenControls(
                        layout, controls.onScreenOpacity, onScreenInput.pad, onScreenInput.buttons,
                        inert = layer.padInert(app.lowFrameRateInBackground),
                    )
                }
            }
            // Over the official launcher's window at the top left: its own buttons (minimize, close, and the
            // close of its Options and filters) are at the top right, where Fit to screen can put them.
            val glyphCorner = if (launcher) Alignment.TopStart else Alignment.TopEnd
            if (layer == GameLayer.NONE) MenuGlyph(Modifier.align(glyphCorner).windowInsetsPadding(WindowInsets.safeDrawing)) { openMenu("the menu button") }
            if (layer == GameLayer.NONE && starting != null) LauncherStartingNotice(starting, Modifier.align(Alignment.Center))
            if (routeCard) {
                RouteCard(controller, status.graphicsRoute?.let { text(DriverPage.label(it)) }.orEmpty(), answerRoute, Modifier.align(Alignment.Center).windowInsetsPadding(WindowInsets.safeDrawing))
            }
            // Top centre, clear of the default controls and of the menu; it takes no touch.
            if (showCounter) FpsCounter({ fps }, Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing))
            if (layer == GameLayer.EDIT) ControlsEditor(sample = preview != null, onClose = { go(GameLayer.NONE) })
            GameMenu(
                visible = layer == GameLayer.MENU,
                tab = menuTab,
                onTab = {
                    menuTab = it
                    asking = false
                },
                asking = asking,
                onAsking = { asking = it },
                state = MenuState(
                    launcher = launcher,
                    onScreen = onScreen,
                    showFps = app.showFps,
                    keyboard = keyboard,
                    frameRate = frameRateLabel(app.frameRate, panel),
                    slowerInBackground = app.lowFrameRateInBackground,
                    soundInBackground = soundInBackground,
                    keepScreenOn = app.keepScreenOn,
                ),
                actions = MenuActions(
                    onClose = { go(GameLayer.NONE, "the menu's close button") },
                    onOnScreen = { ControlsStore.save(context, controls.withOnScreen(it)) },
                    onShowFps = { value -> AppSettingsStore.update(context) { it.copy(showFps = value) } },
                    onKeyboard = { on ->
                        // Typing needs the game: the menu closes as the keyboard opens; it stays as the keyboard closes.
                        if (on) go(GameLayer.NONE, "the keyboard opens")
                        surface?.showKeyboard(on)
                    },
                    onCopyItem = {
                        go(GameLayer.NONE, "Copy Item")
                        surface?.press(GameShortcut.COPY)
                    },
                    onPasteText = {
                        go(GameLayer.NONE, "Paste Text")
                        surface?.press(GameShortcut.PASTE)
                    },
                    onFrameRate = { frameRateInput = true },
                    onControls = { go(GameLayer.CONTROLS) },
                    onSlowerInBackground = { value -> AppSettingsStore.update(context) { it.copy(lowFrameRateInBackground = value) } },
                    onSoundInBackground = { SessionService.command(LauncherSettings.soundInBackground(it)) },
                    onKeepScreenOn = { value -> AppSettingsStore.update(context) { it.copy(keepScreenOn = value) } },
                    onStop = {
                        go(GameLayer.NONE, "Stop game")
                        SessionService.send(context, SessionService.ACTION_GAME_STOP)
                    },
                ),
                focusTab = focusTab,
                onPanelHeight = { menuHeight = it },
            )
            ControlsScreen(
                visible = layer == GameLayer.CONTROLS,
                controls = controls,
                activeMouse = mouseMode,
                save = { ControlsStore.save(context, it) },
                touch = app.touchMode,
                onTouch = { mode -> AppSettingsStore.update(context) { it.copy(touchMode = mode) } },
                // As the chord: at once, in the running game; a preview has no game, only the screen follows.
                canUseMode = preview != null || (surface != null && input != null),
                onUseMode = { on -> if (preview != null) mouseMode = on else surface?.useMouseMode(on) },
                menuHeight = menuHeight,
                onStop = showStop,
                onClose = { go(GameLayer.NONE) },
                onPopup = { controlsPopup = it },
                onEditOnScreen = { go(GameLayer.EDIT) },
            )
            // Over the menu, which stays behind it.
            if (frameRateInput) {
                FrameRateInput(
                    app.frameRate, panel,
                    { pick ->
                        AppSettingsStore.update(context) { it.copy(frameRate = pick) }
                        surface?.applyFrameRate(pick) ?: FrameClock.setRate(FramePick.onPanel(pick, panel))
                    },
                    // Only while the game shows: the reading is of its screen then.
                    slowerScreenHertz = surface?.let { ScreenRate.slowerThan(FramePick.onPanel(app.frameRate, panel), screenRate) },
                ) { frameRateInput = false }
            }
        }
    }
}

/**
 * A controller (a gamepad device, built in or attached; [isController]) is there, followed live: a
 * pad that connects or wakes while the game shows counts at once. [onRemoved] runs when a
 * device goes, so what it held is let go.
 */
@Composable
private fun controllerConnected(onRemoved: (Int) -> Unit): Boolean {
    val context = LocalContext.current
    fun now() = InputDevice.getDeviceIds().any { id ->
        InputDevice.getDevice(id)?.let { isController(it.sources, it.isVirtual) } == true
    }
    var connected by remember { mutableStateOf(now()) }
    val removed by rememberUpdatedState(onRemoved)
    DisposableEffect(context) {
        val manager = context.getSystemService(InputManager::class.java)
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) { connected = now() }
            override fun onInputDeviceRemoved(deviceId: Int) {
                connected = now()
                removed(deviceId)
            }
            override fun onInputDeviceChanged(deviceId: Int) { connected = now() }
        }
        manager.registerInputDeviceListener(listener, Handler(Looper.getMainLooper()))
        connected = now()
        onDispose { manager.unregisterInputDeviceListener(listener) }
    }
    return connected
}

/**
 * What PD2 shows ([GamePicture]), read every [PICTURE_MS] while a [screen] is known and steadied
 * ([PictureDebounce]); unknown otherwise. Off the main thread, [PresentServer.readShown] samples
 * a released game frame while the direct layer is visible. When X supplies the picture, sample
 * its framebuffer, mapped once. A Game view made again for the same X
 * screen (back from Settings) starts from the picture steadied last ([SteadiedPicture]), so its
 * size does not change for a moment. Second, the picture for the pointer's area
 * ([GameResolution.pointerArea]): it leaves the menu after one sample of the world, so the pointer
 * reaches the game's whole picture (the HUD's corners) at once, and comes back to the menu after
 * as many samples as the first.
 */
@Composable
private fun gamePicture(framebuffer: Framebuffer?, screen: XwdHeader?): Pair<GamePicture, GamePicture> {
    var picture by remember { mutableStateOf(SteadiedPicture.of(framebuffer, screen)) }
    var pointer by remember { mutableStateOf(picture) }
    LaunchedEffect(framebuffer, screen) {
        val start = SteadiedPicture.of(framebuffer, screen)
        picture = start
        pointer = start
        if (framebuffer == null || screen == null || screen.bitsPerPixel != 32) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            val pixels = framebuffer.map()?.takeIf { it.header == screen } ?: return@withContext
            val steady = PictureDebounce(start)
            val quick = PictureDebounce(start, leaveMenu = 1)
            while (isActive) {
                // No sample while the game's buffer shows but is not ready: the X screen misses that frame.
                val now = Shown.sample(PresentServer.current.value?.readShown { GamePicture.of(it.width, it.height, it::pixel) }) {
                    GamePicture.of(screen.width, screen.height, pixels::pixel)
                }
                if (now != null) {
                    val next = steady.sample(now)
                    val nextPointer = quick.sample(now)
                    SteadiedPicture.keep(framebuffer, screen, next)
                    if (next != picture || nextPointer != pointer) {
                        withContext(Dispatchers.Main) {
                            picture = next
                            pointer = nextPointer
                        }
                    }
                }
                delay(PICTURE_MS)
            }
        }
    }
    return picture to pointer
}

/** The picture [gamePicture] steadied last, for the X screen of one framebuffer and header. */
private object SteadiedPicture {
    private var framebuffer: Framebuffer? = null
    private var screen: XwdHeader? = null
    private var picture = GamePicture.UNKNOWN

    /** The picture kept for this X screen; unknown for another one. */
    @Synchronized
    fun of(framebuffer: Framebuffer?, screen: XwdHeader?): GamePicture =
        if (framebuffer != null && framebuffer === this.framebuffer && screen == this.screen) picture else GamePicture.UNKNOWN

    @Synchronized
    fun keep(framebuffer: Framebuffer, screen: XwdHeader, picture: GamePicture) {
        this.framebuffer = framebuffer
        this.screen = screen
        this.picture = picture
    }
}

/**
 * While the official launcher starts ([LauncherStart]): its session's start ([since]) until the X
 * [screen] (the [framebuffer]'s) shows its first window, which is looked for every
 * [LauncherStart.LOOK_MS] off the main thread; null from then on, also for a Game view made again
 * in the same session ([LauncherShown]), and while no session or X screen is known.
 */
@Composable
private fun launcherStarting(framebuffer: Framebuffer?, screen: XwdHeader?, since: Long?): Long? {
    var shown by remember(since) { mutableStateOf(since == null || LauncherShown.seen(since)) }
    LaunchedEffect(framebuffer, screen, since) {
        if (shown || framebuffer == null || screen == null || since == null || screen.bitsPerPixel != 32) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            val pixels = framebuffer.map()?.takeIf { it.header == screen } ?: return@withContext
            while (isActive && !LauncherStart.shows(screen.width, screen.height, pixels::pixel)) delay(LauncherStart.LOOK_MS)
            if (!isActive) return@withContext
            LauncherShown.keep(since)
            withContext(Dispatchers.Main) { shown = true }
        }
    }
    return since.takeIf { !shown && screen != null && screen.bitsPerPixel == 32 && framebuffer != null }
}

/** The official launcher's session ([SessionStatus.launcherSince]) whose first window has shown ([launcherStarting]). */
private object LauncherShown {
    @Volatile private var since: Long? = null

    fun seen(since: Long): Boolean = this.since == since

    fun keep(since: Long) {
        this.since = since
    }
}

/**
 * The X screen's pointer over the game's own buffers ([PresentServer]), which leave out the
 * pointer Xvfb draws into the X screen: x-input-relay's image of it ([GameEnvironment.pointer];
 * D2GL's menu shows the Windows pointer) with its hot spot where the pointer is
 * ([GameEnvironment.pointerAt]), scaled as the game's picture ([GameResolution.onView]) in the
 * Game view's place ([modifier]) for the whole X [screen]. Only where the game's buffers show
 * ([PresentServer.shownWindow], looked at every [POINTER_SHOWING_MS] while the pointer shows): over a
 * windowed game's window only, the X screen's copy around it showing Xvfb's own pointer, and
 * nowhere while the copy shows the game (the official launcher, a Wine dialog). Nothing while the
 * pointer shows nothing (the game draws its own). It takes no touch and no focus, and the game's
 * frames do not wait for it.
 */
@Composable
private fun GamePointer(screen: Pair<Int, Int>, modifier: Modifier) {
    val image by GameEnvironment.pointer.collectAsState()
    val shape = image ?: return
    val bitmap = remember(shape) { Bitmap.createBitmap(shape.colors(), shape.width, shape.height, Bitmap.Config.ARGB_8888).asImageBitmap() }
    // Read only while drawing: a move draws again, with no new composition.
    val at = GameEnvironment.pointerAt.collectAsState()
    var window by remember { mutableStateOf(PresentServer.current.value?.shownWindow()) }
    LaunchedEffect(Unit) {
        while (isActive) {
            window = PresentServer.current.value?.shownWindow()
            delay(POINTER_SHOWING_MS)
        }
    }
    LaunchedEffect(shape, window != null) {
        viewLine(POINTER_TAG, GameViewLines.pointer(window != null, shape.width, shape.height, shape.hotX, shape.hotY, "the X screen's copy shows it"))
    }
    DisposableEffect(Unit) { onDispose { viewLine(POINTER_TAG, GameViewLines.pointer(false, 0, 0, 0, 0, "it shows nothing, or the Game view closed")) } }
    Canvas(modifier) {
        val place = at.value ?: return@Canvas
        val clip = window ?: return@Canvas
        val to = GameResolution.onView(shape.rect(place.x, place.y), screen, size.width, size.height)
        val c = GameResolution.onView(clip, screen, size.width, size.height)
        clipRect(c.left, c.top, c.right, c.bottom) {
            drawImage(
                bitmap,
                dstOffset = IntOffset(to.left.roundToInt(), to.top.roundToInt()),
                dstSize = IntSize((to.right - to.left).roundToInt().coerceAtLeast(1), (to.bottom - to.top).roundToInt().coerceAtLeast(1)),
            )
        }
    }
}

/** How often [GamePointer] looks whether the game's own buffers show. */
private const val POINTER_SHOWING_MS = 100L

/** Debug builds: [GamePointer]'s lines of game-view.log in logcat too, one line per change. */
private const val POINTER_TAG = "pd2-pointer"

/** How often the Game view looks at the shape of PD2's picture. */
private const val PICTURE_MS = 250L

/** Debug builds: the lines of game-view.log for each new pointer area and geometry in logcat too, for checks without screen captures. */
private const val GEOMETRY_TAG = "pd2-view-geometry"

/** Debug builds: the lines of game-view.log for each change of the controller's mode in logcat too. */
private const val PAD_MODE_TAG = "pd2-pad-mode"

/** [text] in game-view.log ([GameViewLog]), and in debug builds in logcat with [tag]. */
private fun viewLine(tag: String, text: String) {
    GameViewLog.line(text)
    if (BuildConfig.DEBUG) Log.i(tag, text)
}

/** What the X screen shows in its middle, as game-view.log names it. */
private fun shownName(launcher: Boolean, menu: Boolean): String = when {
    launcher -> "the official launcher's window"
    menu -> "PD2's menu"
    else -> "the game's picture"
}

/**
 * Debug builds: each key of a controller (a gamepad or joystick source; no keyboard, so no typed
 * text), with the keycode its layout gives it and the one the game gets, at debug level.
 */
private const val PAD_KEY_TAG = "pd2-pad-keys"

/**
 * Debug builds: the pad states the game gets (buttons as XInput bits, triggers, thumbs), at debug
 * level: each change of a button or trigger, a stick's at most every [PAD_STATE_LOG_MS].
 */
private const val PAD_STATE_TAG = "pd2-pad-state"
private const val PAD_STATE_LOG_MS = 100L

private class OnScreenInput(val pad: VirtualPad, val buttons: CustomButtons)

/**
 * The X screen and the input into it. While attached it sees every key and controller motion of
 * the window first (it wraps the window's callback, so the activity's own mapping of A and B
 * never applies here), and it is the editor Android's keyboard types into. While [suspended]
 * (an overlay layer shows, [GameLayer.suspends]) it lets go of the controller, touch and the mouse and
 * passes keys on, so the controller drives the native screens; the on-screen controls still
 * reach the game ([onScreenInput]).
 */
private class GameSurface(
    context: Context,
    framebuffer: Framebuffer,
    presentCounter: File?,
    private val screen: XwdHeader,
) : SurfaceView(context) {
    /**
     * Settings → Display → Slower game in the background, followed live: while the view does not show (the
     * app in the background, the screen off, the app's own screens over the game) and while an
     * overlay shows ([suspended]: the in-game menu, the Controls screen, their inputs, the editor),
     * the game's window loses the focus, so the game uses its own background frame rate
     * ([RelayEvent.Focus]).
     */
    var tellBackground = AppSettings().lowFrameRateInBackground
        set(value) {
            if (value == field) return
            field = value
            if (value && suspended) releaseHeld("an overlay shows")
            syncGuestFocus("Slower game in the background changed")
        }

    private fun syncGuestFocus(why: String) {
        val binding = boundGame ?: return
        if (!surfaceReady && !tellBackground) return
        val away = tellBackground && (!surfaceReady || !hasWindowFocus() || suspended)
        tell(binding, away, why)
    }

    /** The relay tells the game that it is [away] or back ([RelayEvent.Focus]), and game-view.log says why ([why]). */
    private fun tell(binding: BoundGame, away: Boolean, why: String) {
        if (binding.away == away || !binding.game.isRelayOpen) return
        binding.away = away
        GameViewLog.line(GameViewLines.told(away, why))
        send(binding, listOf(RelayEvent.Focus(!away)))
    }

    /** As stored ([AppSettings.frameRate]); [pace] limits it to this display. */
    var frameRate = AppSettings().frameRate

    fun applyFrameRate(pick: Int) {
        frameRate = pick
        pace()
    }

    /** Only for a new surface and a pick the player confirmed: never for a reading of the screen's rate. */
    private fun pace(): ScreenRequest {
        val display = display
        val modes = PanelModes.of(display)
        val cap = PhoneRefreshCap.read(context)
        val request = ScreenRequest.of(FramePick.onPanel(frameRate, modes), modes, cap)
        FrameClock.setRate(request.pick)
        requester.ask(request, copy)
        val line = GameViewLines.pacing(frameRate, request, modes, cap, display?.displayId)
        if (line != pacingLogged) {
            pacingLogged = line
            GameViewLog.line(line)
        }
        return request
    }

    private var pacingLogged = ""

    private val window: Window? = context.activity()?.window
    private val requester = ScreenRequester(window)

    /** For the logs only: the direct present counts each frame's time on the screen in refreshes of the rate read. */
    private val screenRate = ScreenRateReader(context, { display }) { PresentServer.current.value?.setRefreshRate(it) }

    /** The first seconds of each surface, under the game's own request: only a higher rate counts. */
    private val capability = ScreenCapabilityProbe(this, null)
    private var callback: GameWindowInput? = null
    private val handler = Handler(Looper.getMainLooper())

    /**
     * The window's root view, which asks Android for unbuffered dispatch of [unbuffered] while this
     * view is in the window ([InputDispatch]); null otherwise.
     */
    private var unbufferedRoot: View? = null
    private var unbuffered = InputDevice.SOURCE_CLASS_NONE

    /**
     * Android works out the root view's request again from the focused view at each focus change
     * in the window (after this listener): the request goes in again after it.
     */
    private val focusMoved = ViewTreeObserver.OnGlobalFocusChangeListener { _, _ ->
        post { unbufferedRoot?.requestUnbufferedDispatch(unbuffered) }
    }

    /** Tokens for callbacks posted by the current touch gesture handler. */
    private var touchTimers: Any? = null
    private val longPress = Any()
    private var pad: PadInput? = null
    private var touch: TouchMouse? = null

    /**
     * Touch ([AppSettings.touchMode]; the Controls screen and Settings → Controls), followed live:
     * the next touch goes through [TrackpadGestures] (Trackpad) or [TouchGestures] (Direct); a
     * gesture under way is let go.
     */
    var touchMode = AppSettings().touchMode
        set(value) {
            if (value == field) return
            field = value
            cancelTouch()
        }

    /**
     * Where the pointer may go, in X screen pixels: the game's picture ([GameResolution.pointerArea];
     * the whole game picture from the first sample of the world, `gamePicture`); x-input-relay stops
     * moves by a distance at its edges ([send], [PointerBounds]).
     */
    var pointerArea = GameResolution.PictureRect(0, 0, screen.width, screen.height)

    private val mouse = Mouse()
    /** A mouse is over the game, not over an overlay ([onResolvePointerIcon]). */
    private var mouseOver = false
    private var lastFrameNanos = 0L
    private var frame: Choreographer.FrameCallback? = null
    private var surfaceReady = false
    private val editor = GameEditorLifecycle<GameInputConnection>(
        dismiss = {
            it.dismiss()
            releaseEditorKeys()
        },
        revoke = {
            it.revoke()
            releaseEditorKeys()
        },
    )
    @Volatile private var copy: FrameCopy? = null
    private var copyShape: List<Int>? = null
    /** Debug builds: the pad state last logged ([PAD_STATE_TAG]) and when. */
    private var loggedPad: PadState? = null
    private var loggedPadAt = 0L
    /** The controller's keys for input.log (Detailed logging) and its last key for game-view.log's overlay lines. */
    private val padKeys = PadKeyLines()
    /** The game's pad states for input.log (Detailed logging). */
    private val padStates = PadStateLines()
    /** The controller whose key came last; null before any. */
    private var lastPadDevice: Int? = null
    /** Why the next change of the controller's mode comes ([useMouseMode]); null: the chord. */
    private var modeWhy: String? = null
    /**
     * What moves the pointer in the [send] that comes now ([movingBy]: touch, the mouse, the
     * controller), and Android's time of its input (System.nanoTime's base; 0: none, as for a
     * controller's move with no new stick event since the last move).
     */
    private var moving: MoveSource? = null
    private var movingAt = 0L
    /** The controller's last stick event in mouse mode not yet in a move, Android's time of it (0: none). */
    private var stickAt = 0L
    /** The sources that moved the pointer in this Game view: game-view.log has a line for the first move of each. */
    private val moved = HashSet<MoveSource>()
    /** [block] sends the moves of [source], whose input Android timed at [at] (0: unknown). */
    private inline fun <T> movingBy(source: MoveSource, at: Long, block: () -> T): T {
        moving = source
        movingAt = at
        try {
            return block()
        } finally {
            moving = null
            movingAt = 0L
        }
    }

    /** The controller's events into X: a move takes the time of the stick event that it follows ([stickAt]). */
    private fun padSend(binding: BoundGame, events: List<RelayEvent>) {
        if (boundGame !== binding || !binding.game.isRelayOpen) return
        val at = stickAt
        if (at != 0L && events.any(::isMove)) stickAt = 0L
        movingBy(MoveSource.CONTROLLER, at) {
            send(binding, binding.game.keyboard.route(GameKeyboard.Source.PAD, events))
        }
    }

    /** The controller's last key and how long ago it came ([PadKeyLines.last]), for game-view.log. */
    fun lastPadKey(): String? = padKeys.last(SystemClock.uptimeMillis())

    /** The controller's mode changed to mouse mode ([mouse]) or pad mode: a line in game-view.log (and logcat in debug builds). */
    private fun modeChanged(mouse: Boolean) {
        val why = modeWhy
        val line = GameViewLines.mode(mouse, if (why == null) lastPadDevice else null, why ?: "the chord ${SettingsLog.chord(controls.chord)}")
        GameViewLog.line(line)
        if (BuildConfig.DEBUG) Log.i(PAD_MODE_TAG, line)
        onMouseMode(mouse)
    }

    /** Debug builds: [state] to logcat when a button or trigger changed, or a stick at most every [PAD_STATE_LOG_MS]. */
    private fun logPadState(state: PadState) {
        val last = loggedPad
        val now = SystemClock.uptimeMillis()
        val keys = last == null || state.buttons != last.buttons || state.leftTrigger != last.leftTrigger ||
            state.rightTrigger != last.rightTrigger
        if (!keys && now - loggedPadAt < PAD_STATE_LOG_MS) return
        loggedPad = state
        loggedPadAt = now
        Log.d(PAD_STATE_TAG, "$state")
    }

    /** The HUD worker samples this copy while the surface owns it. */
    fun counts(): FrameCounts? = copy?.counts()

    fun stopCounting() { copy?.stopCounting() }

    /** The chord was held: open the overlay menu. */
    var onMenu: () -> Unit = {}

    /** A key while an overlay shows ([suspended]), before its screens have it; true: it was used. */
    var onOverlayKey: (KeyEvent) -> Boolean = { false }

    /** The card's keys ([RouteCard]) ahead of the game; true: the key was theirs. */
    var onCardKey: (KeyEvent) -> Boolean = { false }

    var onScreenInput by mutableStateOf<OnScreenInput?>(null)
        private set

    var controls: Controls = Controls()
        set(value) {
            field = value
            pad?.controls = value
        }

    /** The clipboard between Android and the game ([offerClipboard]). */
    var clipboard: GameClipboard? = null

    var input: GameInput? = null
        set(value) {
            if (value === field) return
            unbindInput("the game input changed")
            field = value
            bindInput()
        }

    private class BoundGame(val game: GameInput) {
        var away: Boolean? = null
        var releasingControls = false
        /** Move summaries belong to this relay's writer. */
        val moveDelays = MoveDelays()
    }

    private var boundGame: BoundGame? = null
    private val acceptsGameInput: Boolean
        get() = surfaceReady && hasWindowFocus() && boundGame?.game?.isOpen == true
    private val acceptsRelayInput: Boolean
        get() = acceptsGameInput && boundGame?.game?.isRelayOpen == true

    private fun acceptsOnScreenInput(binding: BoundGame): Boolean =
        boundGame === binding && (binding.releasingControls ||
            (acceptsGameInput && layer.padShown() && !layer.padInert(tellBackground)))

    private fun bindInput() {
        val game = input?.takeIf { isAttachedToWindow && it.isOpen } ?: return
        val binding = BoundGame(game)
        game.claimView(binding) {
            if (boundGame === binding) unbindInput("another game view took over")
        }
        boundGame = binding
        pad = PadInput(
            pad = { state ->
                if (boundGame === binding && game.isOpen) {
                    game.writePad(state)
                    if (BuildConfig.DEBUG) logPadState(state)
                    if (LogPolicy.on(LogArea.INPUT)) padStates.next(state, SystemClock.uptimeMillis())?.let(GameViewLog::input)
                }
            },
            relay = { padSend(binding, it) },
            onMenu = { if (boundGame === binding && acceptsGameInput) onMenu() },
            controls = controls,
            pointerScale = screen.width / GameResolution.OWN_SIZE.first.toFloat(),
            onMode = { if (boundGame === binding) modeChanged(it) },
        )
        onScreenInput = OnScreenInput(
            VirtualPad { state -> if (acceptsOnScreenInput(binding)) pad?.onVirtual(state) },
            CustomButtons { events ->
                if (acceptsOnScreenInput(binding) && game.isRelayOpen) {
                    send(binding, game.keyboard.route(GameKeyboard.Source.CUSTOM, events))
                }
            },
        )
        GameViewLog.line(GameViewLines.mode(false, null, "the game's controller is new"))
        onMouseMode(false)
        offerClipboard()
        syncGuestFocus("the relay started")
    }

    private fun unbindInput(why: String) {
        val binding = boundGame ?: return
        cancelEditor(hide = true)
        releaseHeld(why)
        if (tellBackground) tell(binding, away = true, why)
        binding.game.afterWrites { binding.moveDelays.flush().forEach(GameViewLog::input) }
        binding.game.releaseView(binding)
        boundGame = null
        pad = null
        onScreenInput = null
    }

    private var layer = GameLayer.NONE
    private val suspended: Boolean get() = layer.suspends

    fun setLayer(next: GameLayer) {
        if (next == layer) return
        val wasSuspended = suspended
        val hide = editor.requested && !next.keepsKeyboard
        layer = next
        editor.setLayer(next)
        if (hide) hideIme()
        if (next.suspends) {
            if (next.padInert(tellBackground) || !next.padShown()) {
                releaseHeld("an overlay opened")
            } else if (!wasSuspended) {
                releaseGameInput("an overlay opened")
            }
        }
        syncGuestFocus(if (next.suspends) "an overlay shows" else "the overlay closed")
        if (!next.suspends && editor.requested) focusEditor()
    }

    /** The Quick tile closes the overlay before pressing its chord. */
    fun press(shortcut: GameShortcut) {
        val binding = boundGame ?: return
        if (suspended || !acceptsRelayInput) return
        val keyboard = binding.game.keyboard
        val chord = keyboard.pressChord(shortcut.keysyms)
        send(binding, chord.down)
        handler.postDelayed({
            if (boundGame === binding) send(binding, keyboard.releaseChord(chord))
        }, GameShortcut.HOLD_MS)
    }

    /** The controller's mode changed: mouse mode on or off. */
    var onMouseMode: (Boolean) -> Unit = {}

    /** Mouse mode on or off, as the chord switches it ([PadInput.useMouseMode]); [why] names it in game-view.log. */
    fun useMouseMode(on: Boolean, why: String = "the Controls screen") {
        modeWhy = why
        try {
            pad?.useMouseMode(on)
        } finally {
            modeWhy = null
        }
    }

    /** A device went: Android sends no release for what its controller or keyboard held. */
    fun releaseDevice(deviceId: Int) {
        pad?.removeDevice(deviceId)
        val binding = boundGame?.takeIf { it.game.isOpen } ?: return
        send(binding, binding.game.keyboard.releaseDevice(deviceId))
    }

    /**
     * Debug builds: the debug pad injector's way to this view's controller ([ScriptedPad]); none
     * in a release build. The scripted controller takes input only as a real controller's keys
     * reach the game: a game's pad, no overlay over it, and the window's focus (which also stands
     * for a focus check before every command). The mode switches whenever there is a game's pad,
     * as the Controls screen switches it.
     */
    private val scriptedTarget: ScriptedPad.Target? = if (!BuildConfig.DEBUG) null else object : ScriptedPad.Target {
        override fun scripted(buttons: Set<PadButton>, axes: PadAxes): String? {
            val p = pad ?: return "the game's controller is not ready"
            if (suspended) return "an overlay shows over the game (the menu or Controls)"
            if (!acceptsGameInput) return "the game's view does not have input focus"
            p.onScripted(buttons, axes)
            clock()
            return null
        }

        override fun scriptedMouseMode(on: Boolean): String? {
            if (pad == null) return "the game's controller is not ready"
            useMouseMode(on, "the debug pad injector")
            // A scripted stick already out now moves the pointer.
            clock()
            return null
        }
    }

    /**
     * Debug builds: the scripted controller lets go, and the injector forgets what it holds
     * ([ScriptedPad.onReleased]) for the reason [why], so that it presses nothing again later.
     * A real controller's own releases (a device gone, a cancelled key) keep it.
     */
    private fun releaseScripted(why: String) {
        if (!BuildConfig.DEBUG) return
        pad?.onScripted(emptySet(), PadAxes())
        ScriptedPad.onReleased?.invoke(why)
    }

    /**
     * Android's clipboard text to the game when it is new ([GameClipboard.toGame]): each time the
     * window gets the focus back (a copy in another app), as the view opens and as the game's input
     * comes (a copy before the game started); Android lets the app read the clipboard only while it
     * has the focus. game-view.log has its length, never the text.
     */
    private fun offerClipboard() {
        if (boundGame?.game?.isRelayOpen != true || !hasWindowFocus()) return
        val event = clipboard?.toGame() ?: return
        send(listOf(event))
        GameViewLog.line(GameViewLines.clipboard(toGame = true, event.length))
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus) {
            cancelEditor(hide = false)
            releaseHeld("the window lost the focus")
        }
        super.onWindowFocusChanged(hasWindowFocus)
        GameViewLog.line(GameViewLines.focus(hasWindowFocus, display?.displayId, GameViewLog.topResumed))
        if (hasWindowFocus) offerClipboard()
        syncGuestFocus(if (hasWindowFocus) "the window has the focus" else "the window lost the focus")
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        if (!gainFocus && !suspended) {
            cancelEditor(hide = false)
            releaseGameInput("input focus moved away from the game")
        }
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    }

    /**
     * The controller's clock runs while the pad has timed work ([PadInput.ticking]: a chord's
     * timing, the pointer in mouse mode) and the window shows; it starts with the controller's key
     * or stick input that gives it work (the on-screen controls give it none) and counts from that
     * moment.
     */
    private fun clock() {
        val source = pad?.takeIf { it.ticking } ?: return
        if (frame != null || windowVisibility != VISIBLE || !acceptsGameInput || suspended) return
        lastFrameNanos = System.nanoTime()
        val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (frame !== this) return
                source.tick((frameTimeNanos - lastFrameNanos).nanoseconds)
                // A tick can open the menu and stop the clock.
                if (frame !== this) return
                lastFrameNanos = frameTimeNanos
                if (source.ticking) Choreographer.getInstance().postFrameCallback(this) else stopClock()
            }
        }
        frame = callback
        Choreographer.getInstance().postFrameCallback(callback)
    }

    private fun stopClock() {
        frame?.let { Choreographer.getInstance().removeFrameCallback(it) }
        frame = null
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        // Android draws a translucent white over a focused view once a key leaves touch mode (a
        // controller button, a typed letter); over the game's hole it washes out the whole picture.
        defaultFocusHighlightEnabled = false
        holder.addCallback(object : SurfaceHolder.Callback {
            private var parentBuffer: Size? = null

            override fun surfaceCreated(holder: SurfaceHolder) {
                copyShape = null
                parentBuffer = null
            }
            // Called after surfaceCreated and whenever the size changes. The copy starts again when
            // the display turned (the surface is often created before the game's landscape): the frames
            // are stored turned for the rotation. A new size alone (Display, PD2's menu and game) keeps
            // the copy and the game's layer, which take only the new geometry.
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                val shape = listOf(display?.rotation ?: Surface.ROTATION_0, width, height)
                if (shape == copyShape) return
                // Only a new size, the display not turned (Display, PD2's menus): both layers show at it
                // in place, with no new copy or layer, so no older X screen shows meanwhile.
                val running = copy
                if (running != null && copyShape?.get(0) == shape[0]) {
                    copyShape = shape
                    running.resize(width, height)
                    PresentServer.current.value?.resize(holder.surface, width, height)
                    return
                }
                val returning = running == null
                if (running != null) parentBuffer = running.stop()
                copyShape = shape
                screenRate.start()
                val request = pace()
                capability.start()
                // Back on the screen: the game's window has the focus again, also after the
                // setting was turned off meanwhile (x-input-relay does nothing when it did not take
                // the focus away); an overlay can keep the game's window in the background.
                if (returning) {
                    surfaceReady = true
                    syncGuestFocus("the surface is back")
                }
                // The game's own buffers, when it presents them here, on a layer above the copy's.
                // On a return first: a frame the game drew while away shows at once, so the copy,
                // which rests under the layer, never posts the X screen's older picture. On a new
                // shape the copy first: it shows the game while the old layer's frames come back.
                val server = PresentServer.current.value
                if (returning) server?.attach(holder.surface, request)
                copy = FrameCopy.start(holder.surface, framebuffer, screen, shape[0], presentCounter, request.rate, parentBuffer)
                if (!returning) server?.attach(holder.surface, request)
                // A server newer than the last reading has no rate yet.
                display?.let { server?.setRefreshRate(it.refreshRate) }
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                leaveScreen()
                screenRate.stop()
                capability.stop()
                PresentServer.current.value?.detach(holder.surface)
                copy?.stop()
                copy = null
            }
        })
    }

    /**
     * A key of a controller ([raw], as its layout reads it: [event]): the controller's last key for
     * game-view.log's overlay lines, and with Detailed logging a line in input.log
     * ([PadKeyLines]: never a keyboard's key). Repeats count once.
     */
    private fun padKey(raw: KeyEvent, event: KeyEvent) {
        if (raw.repeatCount != 0 || (raw.action != KeyEvent.ACTION_DOWN && raw.action != KeyEvent.ACTION_UP)) return
        if (!PadKeyLines.controllerKey(raw.source, raw.keyCode)) return
        lastPadDevice = raw.deviceId
        val down = raw.action == KeyEvent.ACTION_DOWN
        val detailed = LogPolicy.on(LogArea.INPUT)
        val target = when {
            !detailed -> ""
            suspended -> "the app's screens (an overlay shows)"
            else -> PadKeyLines.target(PadButton.of(PadLayouts.gameKeyCode(event)), controls, pad?.mouseMode == true)
        }
        val layout = if (detailed && down) raw.device?.let { PadLayouts.entry(it).pick.layout.toString() } else null
        val line = padKeys.line(raw.source, raw.deviceId, raw.keyCode, event.keyCode, down, SystemClock.uptimeMillis(), layout, target)
        if (detailed) line?.let(GameViewLog::input)
    }

    private inner class GameWindowInput(val base: Window.Callback) : Window.Callback by base {
        var installed = true
        private val imeInput = GameWindowImeInput()

        // A controller's layout applies to the game, the overlay and the app's screens.
        override fun dispatchKeyEvent(raw: KeyEvent): Boolean {
            if (!installed) return base.dispatchKeyEvent(raw)
            if (Keys.isSoftKeyboardEvent(raw)) {
                val active = editor.current?.takeIf { onCheckIsTextEditor() }
                return imeInput.dispatch(
                    raw.deviceId, raw.keyCode, raw.action, raw.downTime, raw.repeatCount, raw.isCanceled,
                    active?.windowInputOwner,
                ) {
                    active?.dispatchSoftKeyEvent(raw) == true
                } || base.dispatchKeyEvent(raw)
            }
            if (boundGame == null) return base.dispatchKeyEvent(raw)
            val event = PadLayouts.keyEvent(raw)
            padKey(raw, event)
            if (BuildConfig.DEBUG &&
                (raw.isFromSource(InputDevice.SOURCE_GAMEPAD) || raw.isFromSource(InputDevice.SOURCE_JOYSTICK))
            ) {
                Log.d(
                    PAD_KEY_TAG,
                    "device ${raw.deviceId} source 0x${Integer.toHexString(raw.source)} action ${raw.action} " +
                        "scan ${raw.scanCode} key ${raw.keyCode} -> ${event.keyCode} game ${PadLayouts.gameKeyCode(event)} " +
                        "(${raw.device?.let { PadLayouts.entry(it).pick.layout }})",
                )
            }
            return onCardKey(event) || onGameKey(event) || (suspended && onOverlayKey(event)) || base.dispatchKeyEvent(event)
        }

        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
            (installed && onGameMotion(event)) || base.dispatchGenericMotionEvent(event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val window = window ?: return
        callback = GameWindowInput(window.callback).also { window.callback = it }
        bindInput()
        // The display it opens on and every display there is now, in game-view.log.
        display?.let { shown ->
            val all = context.getSystemService(DisplayManager::class.java)?.displays.orEmpty().map(DisplayFacts::of)
            GameViewLog.line(GameViewLines.opens(DisplayFacts.of(shown), all))
        }
        // Each move as it comes, not once a display frame; the debug switch keeps the batches.
        unbuffered = InputDispatch.sources(
            InputDispatch.buffered(BuildConfig.DEBUG) { SessionPaths(DeviceCheck.dataDir(context)).bufferedInputForTest },
        )
        unbufferedRoot = window.decorView.also { it.requestUnbufferedDispatch(unbuffered) }
        viewTreeObserver.addOnGlobalFocusChangeListener(focusMoved)
        GameViewLog.line(GameViewLines.inputDispatch(unbuffered))
        if (BuildConfig.DEBUG) ScriptedPad.target = scriptedTarget
        // A window that has the focus already gives no focus change: the clipboard goes once it is attached.
        handler.post { offerClipboard() }
    }

    // The controller's clock ([frame]) runs only while the window shows (clock): in the background
    // it would wake the main thread on every display frame for nothing (the controller is let go
    // when the window loses focus).
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        stopClock()
        if (visibility == VISIBLE) clock()
    }

    private fun leaveScreen() {
        surfaceReady = false
        cancelEditor(hide = true)
        releaseHeld("the game left the screen")
        syncGuestFocus("the game left the screen")
    }

    private fun cancelTouch() {
        handler.removeCallbacksAndMessages(longPress)
        touch?.cancel()
        touch = null
        touchTimers = null
    }

    /** Release direct input, leaving the on-screen controls playable beside the menu. */
    private fun releaseGameInput(why: String) {
        stopClock()
        stickAt = 0
        cancelTouch()
        send(mouse.release())
        pad?.releaseAll()
        boundGame?.let {
            releaseScripted(why)
            send(it, it.game.keyboard.releaseKeyboard())
        }
    }

    /** Release all input before the game's window loses the focus its keys need. */
    private fun releaseHeld(why: String) {
        releaseGameInput(why)
        val binding = boundGame ?: return
        binding.releasingControls = true
        try {
            onScreenInput?.buttons?.releaseAll()
            onScreenInput?.pad?.releaseAll()
        } finally {
            binding.releasingControls = false
        }
        send(binding, binding.game.keyboard.releaseAll())
    }

    override fun onDetachedFromWindow() {
        if (scriptedTarget != null && ScriptedPad.target === scriptedTarget) ScriptedPad.target = null
        unbindInput("the Game view closed")
        callback?.let { installed ->
            installed.installed = false
            val target = window
            if (target != null && target.callback === installed) {
                var base = installed.base
                while (base is GameWindowInput && !base.installed) base = base.base
                target.callback = base
                // The app's other screens get Android's buffered dispatch again.
                unbufferedRoot?.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_NONE)
            }
        }
        callback = null
        viewTreeObserver.removeOnGlobalFocusChangeListener(focusMoved)
        unbufferedRoot = null
        handler.removeCallbacksAndMessages(null)
        surfaceReady = false
        super.onDetachedFromWindow()
    }

    /** Android's keyboard opens for the game ([on]), or closes and the view is no editor again. */
    fun showKeyboard(on: Boolean) {
        if (on) {
            if (!acceptsRelayInput || suspended) return
            editor.requestOpen()
            focusEditor()
        } else {
            editor.finish()
            hideIme()
            restartEditor()
        }
    }

    private fun focusEditor() {
        if (!editor.permitsEditor || !acceptsRelayInput || !requestFocus()) return
        restartEditor()
        if (editor.opening) window?.let { WindowCompat.getInsetsController(it, this).show(WindowInsetsCompat.Type.ime()) }
    }

    fun observeIme(game: GameInput?, visible: Boolean) {
        if (boundGame?.game === game && editor.observeIme(visible)) restartEditor()
    }

    private fun restartEditor() {
        if (isFocused && hasWindowFocus()) context.getSystemService(InputMethodManager::class.java).restartInput(this)
    }

    private fun cancelEditor(hide: Boolean) {
        val requested = editor.requested
        editor.cancel()
        if (requested && hide) hideIme()
        if (requested) restartEditor()
    }

    private fun hideIme() {
        if (hasWindowFocus() && !nativeEditorFocused()) {
            window?.let { WindowCompat.getInsetsController(it, this).hide(WindowInsetsCompat.Type.ime()) }
        }
    }

    private fun nativeEditorFocused(): Boolean =
        window?.decorView?.findFocus()?.let { it !== this && it.onCheckIsTextEditor() } == true

    private fun controllerKeyCode(event: KeyEvent): Int? {
        val controller = KeyEvent.isGamepadButton(event.keyCode) || event.isFromSource(InputDevice.SOURCE_GAMEPAD) ||
            event.isFromSource(InputDevice.SOURCE_JOYSTICK)
        // A Microsoft pad's Back is its Select here, for the game only.
        return if (controller) PadLayouts.gameKeyCode(event) else null
    }

    /** Controller keys go to the pad (always consumed), keyboard keys to X as keysyms. */
    private fun onGameKey(event: KeyEvent): Boolean {
        if (suspended || !acceptsGameInput || nativeEditorFocused()) return false
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_MUTE) {
            return false
        }
        val down = event.action == KeyEvent.ACTION_DOWN
        val controllerCode = controllerKeyCode(event)
        if (controllerCode != null) {
            // A current cancellation clears the device and skips chord completion.
            if (event.isCanceled) {
                pad?.cancelKey(event.deviceId, controllerCode, event.downTime)
                return true
            }
            if (event.repeatCount == 0 && (down || event.action == KeyEvent.ACTION_UP)) {
                pad?.onKey(event.deviceId, controllerCode, down, event.downTime)
                clock()
            }
            return true
        }
        val sym = Keys.keysym(code) ?: return false
        val binding = boundGame ?: return false
        if (!binding.game.isRelayOpen) return true
        val keyboard = binding.game.keyboard
        val events = when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.isCanceled) emptyList() else
                keyboard.physicalDown(event.deviceId, code, event.downTime, sym, event.repeatCount)
            KeyEvent.ACTION_UP -> keyboard.physicalUp(event.deviceId, code, event.downTime)
            else -> emptyList()
        }
        send(binding, events)
        return true
    }

    /** A controller's sticks, triggers and hat. */
    private fun onGameMotion(event: MotionEvent): Boolean {
        if (suspended || !acceptsGameInput || !event.isFromSource(InputDevice.SOURCE_JOYSTICK)) return false
        if (event.action == MotionEvent.ACTION_CANCEL) {
            // Android ends the motion (focus lost, the device reset or removed): the sticks,
            // triggers and hat rest, or the game would keep the last values. The device's buttons
            // stay: a cancelled key or the device's removal lets go of them.
            pad?.resetAxes(event.deviceId)
            return true
        }
        if (event.action != MotionEvent.ACTION_MOVE) return false
        // In mouse mode the next move of the pointer follows this event (input.log's delays).
        if (pad?.mouseMode == true) stickAt = eventNanos(event)
        pad?.onAxes(event.deviceId, PadLayouts.axes(event))
        clock()
        return true
    }

    /**
     * A new size of the view (Display; Fit to screen between PD2's 4:3 menu and its 16:9 game on a
     * nearly 4:3 screen) maps a finger to other X screen pixels: a Trackpad gesture under way would
     * move the pointer by the difference, so it ends there (the next touch starts afresh; a click
     * still to come stays, [TouchMouse.endTouch]). Direct maps each finger anew.
     */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (touchMode != TouchMode.TRACKPAD || (oldw == 0 && oldh == 0)) return
        touch?.endTouch()
    }

    /** Touch, mapped from this view (the whole X screen, as Display places it) to X screen pixels; a mouse's events go to [onMouse]. */
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return onMouse(event)
        return movingBy(if (touchMode == TouchMode.TRACKPAD) MoveSource.TRACKPAD else MoveSource.DIRECT, eventNanos(event)) { onTouch(event) }
    }

    private fun onTouch(event: MotionEvent): Boolean {
        // Compose's own cancel (another device's press, a device gone) has no source: the mouse lets go too.
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) send(mouse.release())
        if (suspended || !acceptsGameInput) return true
        val binding = boundGame ?: return true
        val gestures = touch ?: touchGestures(binding).also { touch = it }
        val time = event.eventTime
        if (event.actionMasked != MotionEvent.ACTION_DOWN && event.actionMasked != MotionEvent.ACTION_CANCEL) {
            for (sample in 0 until event.historySize) {
                for (index in 0 until event.pointerCount) {
                    gestures.move(
                        event.getPointerId(index), touchX(event.getHistoricalX(index, sample)),
                        touchY(event.getHistoricalY(index, sample)), event.getHistoricalEventTime(sample),
                    )
                }
            }
            for (index in 0 until event.pointerCount) {
                gestures.move(event.getPointerId(index), touchX(event.getX(index)), touchY(event.getY(index)), time)
            }
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                handler.removeCallbacksAndMessages(longPress)
                gestures.down(event.getPointerId(0), touchX(event.x), touchY(event.y), time)
                // Trackpad has no long press.
                if (touchMode == TouchMode.DIRECT) {
                    handler.postDelayed({
                        if (touch === gestures) gestures.longPressDue(SystemClock.uptimeMillis())
                    }, longPress, TouchGestures.LONG_PRESS_MS)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                gestures.secondDown(event.getPointerId(index), touchX(event.getX(index)), touchY(event.getY(index)), time)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                handler.removeCallbacksAndMessages(longPress)
                gestures.pointerUp(event.getPointerId(event.actionIndex), time)
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacksAndMessages(longPress)
                gestures.up(time)
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacksAndMessages(longPress)
                gestures.cancel()
            }
        }
        return true
    }

    private fun touchGestures(binding: BoundGame): TouchMouse {
        // A finger may wander this far, in X screen pixels, and still tap.
        val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat() * screen.width / width.coerceAtLeast(1)
        val token = Any()
        touchTimers = token
        val emit: (List<RelayEvent>) -> Unit = { events ->
            if (touchTimers === token) send(binding, events)
        }
        val later: (Long, () -> Unit) -> Unit = { delayMs, click ->
            handler.postDelayed({ if (touchTimers === token) click() }, token, delayMs)
        }
        val dropLater = { handler.removeCallbacksAndMessages(token) }
        return when (touchMode) {
            TouchMode.DIRECT -> TouchGestures(slop, emit, later, dropLater)
            TouchMode.TRACKPAD -> TrackpadGestures(slop, { controls.pointerSpeed }, emit, later, dropLater)
        }
    }

    /** A mouse's moves with no button held and its wheel. */
    override fun onGenericMotionEvent(event: MotionEvent): Boolean = when (event.actionMasked) {
        MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_EXIT, MotionEvent.ACTION_SCROLL ->
            event.isFromSource(InputDevice.SOURCE_MOUSE) && onMouse(event)
        else -> super.onGenericMotionEvent(event)
    }

    /**
     * A mouse, 1:1 into X ([Mouse]) and never through the touch gestures: a click is a click at
     * once. Its buttons come with the moves (Android's button state), so `ACTION_BUTTON_PRESS`,
     * which Android sends here even under an overlay, is not used.
     */
    private fun onMouse(event: MotionEvent): Boolean = movingBy(MoveSource.MOUSE, eventNanos(event)) { mouseEvent(event) }

    private fun mouseEvent(event: MotionEvent): Boolean {
        mouseOver = event.actionMasked != MotionEvent.ACTION_HOVER_EXIT
        if (suspended || !acceptsGameInput) return true
        send(
            when (event.actionMasked) {
                MotionEvent.ACTION_CANCEL -> mouse.release()
                // Out of the view into the black around it: the pointer stops at the X screen's edge, however fast.
                MotionEvent.ACTION_HOVER_EXIT -> listOf(RelayEvent.Motion(screenX(event.x), screenY(event.y)))
                // The wheel only from a scroll: Compose copies a scroll's axes into a hover it makes up.
                MotionEvent.ACTION_SCROLL ->
                    mouse.events(screenX(event.x), screenY(event.y), event.buttonState, event.getAxisValue(MotionEvent.AXIS_VSCROLL))
                else -> mouse.events(screenX(event.x), screenY(event.y), event.buttonState)
            },
        )
        return true
    }

    // Over the game only the game's own cursor shows; Android's arrow shows over an overlay.
    override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): PointerIcon? =
        if (!suspended && mouseOver && event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            PointerIcon.getSystemIcon(context, PointerIcon.TYPE_NULL)
        } else {
            super.onResolvePointerIcon(event, pointerIndex)
        }

    // Only while the player asked for Android's keyboard; a tap on the game never opens it.
    override fun onCheckIsTextEditor(): Boolean = editor.permitsEditor && isFocused && acceptsRelayInput

    /** Android's keyboard: committed text is typed into X, deletions are BackSpace and Delete. */
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        if (!onCheckIsTextEditor()) return null
        val binding = boundGame ?: return null
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NONE
        lateinit var connection: GameInputConnection
        fun ownsConnection() = editor.current === connection && boundGame === binding && binding.game.isRelayOpen
        fun canEdit() = ownsConnection() && onCheckIsTextEditor()
        val keyboard = binding.game.keyboard
        connection = GameInputConnection(
            tapKeys = { keys -> if (canEdit()) send(binding, keyboard.tap(keys)) },
            forwardHardwareEvent = { event -> canEdit() && onGameKey(event) },
            captureForwardedRelease = { event -> captureHardwareRelease(binding, event) },
            setModifier = { sym, down ->
                if (ownsConnection() && (!down || canEdit())) {
                    send(binding, keyboard.route(GameKeyboard.Source.EDITOR, listOf(RelayEvent.Key(sym, down))))
                }
            },
        )
        editor.replace(connection)
        return connection
    }

    private fun captureHardwareRelease(binding: BoundGame, event: KeyEvent): ((Boolean) -> Unit)? {
        val controllerCode = controllerKeyCode(event)
        if (controllerCode != null) {
            val controller = pad ?: return null
            val release = controller.captureKeyRelease(event.deviceId, controllerCode, event.downTime) ?: return null
            return { canceled ->
                if (boundGame === binding && binding.game.isOpen && pad === controller && release(canceled)) clock()
            }
        }
        val release = binding.game.keyboard.capturePhysicalRelease(event.deviceId, event.keyCode, event.downTime) ?: return null
        return {
            if (boundGame === binding && binding.game.isRelayOpen) send(binding, release())
        }
    }

    private fun releaseEditorKeys() {
        val binding = boundGame ?: return
        send(binding, binding.game.keyboard.releaseSource(GameKeyboard.Source.EDITOR))
    }

    /**
     * Events into X through the relay, in order, off the main thread; first [pointerArea] where the
     * relay does not have it yet, so that it keeps the pointer's moves by a distance (Trackpad, mouse
     * mode) inside it ([PointerBounds]).
     */
    private fun send(events: List<RelayEvent>) {
        boundGame?.let { send(it, events) }
    }

    private fun send(binding: BoundGame, events: List<RelayEvent>) {
        if (boundGame !== binding || events.isEmpty() || !binding.game.isRelayOpen) return
        // A move of the pointer: the first of its source has a line in game-view.log, and with
        // Detailed logging its time from the input to the socket goes into input.log's summaries,
        // and the time of its write into the direct present's pointer split (the service log).
        val source = moving?.takeIf { events.any(::isMove) }
        if (source != null && moved.add(source)) GameViewLog.line(GameViewLines.firstMove(source))
        val at = movingAt
        val written: (() -> Unit)? = if (source != null && LogPolicy.on(LogArea.POINTER_SPLIT)) {
            {
                val now = System.nanoTime()
                PresentServer.pointerMoved(now)
                if (at != 0L) binding.moveDelays.add(source, now - at, now).forEach(GameViewLog::input)
            }
        } else null
        binding.game.send(events, pointerArea, written)
    }

    private fun screenX(x: Float) = (x * screen.width / width.coerceAtLeast(1)).toInt().coerceIn(0, screen.width - 1)

    private fun screenY(y: Float) = (y * screen.height / height.coerceAtLeast(1)).toInt().coerceIn(0, screen.height - 1)

    // Trackpad counts a finger's moves past the view's edges too; x-input-relay keeps the pointer on the game's picture.
    private fun touchX(x: Float) = if (touchMode == TouchMode.TRACKPAD) floor(x * screen.width / width.coerceAtLeast(1)).toInt() else screenX(x)

    private fun touchY(y: Float) = if (touchMode == TouchMode.TRACKPAD) floor(y * screen.height / height.coerceAtLeast(1)).toInt() else screenY(y)
}

private fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/** Whether [event] moves the pointer. */
private fun isMove(event: RelayEvent): Boolean = event is RelayEvent.Motion || event is RelayEvent.Relative

/** Android's time of [event] in System.nanoTime's base (both are CLOCK_MONOTONIC); in ms steps before Android 14. */
private fun eventNanos(event: MotionEvent): Long =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) event.eventTimeNanos else event.eventTime * 1_000_000L
