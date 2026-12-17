package com.pd2launcher.app.nsh

import android.content.Context
import android.graphics.Bitmap
import android.view.FocusFinder
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import com.longbridge.nsh.NshComponent
import com.longbridge.nsh.NshView
import com.pd2launcher.app.Framebuffer
import com.pd2launcher.app.R
import com.pd2launcher.app.ui.FormFactor
import com.pd2launcher.app.ui.InstallerPictureView
import com.pd2launcher.app.ui.LatticeView
import com.pd2launcher.app.ui.LocalFormFactor
import com.pd2launcher.app.ui.Palette
import com.pd2launcher.app.ui.barsGiveWay
import com.pd2launcher.app.ui.rememberInstallPicture
import java.lang.ref.WeakReference

/** Hosts the bundled launcher presentation inside an Activity-owned Compose screen. */
@Composable
fun NshLauncherScreen(
    screen: NshScreen,
    onAction: (NshActionRequest) -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    enabled: Boolean = true,
    nativeThumbnail: Framebuffer? = null,
) {
    val surface = remember { SurfaceReference() }
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val safe = WindowInsets.safeDrawing
    val insets = with(density) {
        NshInsets(
            top = safe.getTop(this).toDp().value.toDouble(),
            right = safe.getRight(this, direction).toDp().value.toDouble(),
            bottom = safe.getBottom(this).toDp().value.toDouble(),
            left = safe.getLeft(this, direction).toDp().value.toDouble(),
        )
    }
    val thumbnail = if (nativeThumbnail != null) rememberInstallPicture(nativeThumbnail) else null
    val preview = if (thumbnail != null) NshInstallPreview(
        title = stringResource(R.string.install_window),
        enlarge = stringResource(R.string.install_window_hint),
        close = stringResource(R.string.install_window_close),
    ) else null
    val type = remember(density) { launcherTypography(density) }
    val viewport = NshViewport(
        phone = LocalFormFactor.current == FormFactor.PHONE,
        fontScale = density.fontScale.toDouble(),
        hideFlowBars = screen.flow != null && barsGiveWay(),
        insets = insets,
        sp = type.textDp,
        textMetrics = type.textMetrics,
        density = density.density.toDouble(),
        touchMode = LocalInputModeManager.current.inputMode == InputMode.Touch,
        literalEditor = true,
    )
    val shown = screen.copy(
        brand = stringResource(R.string.brand_name),
        viewport = viewport,
        flow = screen.flow?.let { flow -> flow.copy(figure = flow.figure?.copy(preview = preview)) },
    )
    val back = if (screen.dialog == null) screen.back else screen.dialog.dismiss
    BackHandler(enabled && (onBack != null || back?.enabled == true)) {
        if (surface.view?.handleBack() != true) {
            when {
                screen.dialog != null && back?.enabled == true -> onAction(NshActionRequest(back.id))
                onBack != null -> onBack()
                back?.enabled == true -> onAction(NshActionRequest(back.id))
            }
        }
    }
    AndroidView(
        modifier = modifier.background(Palette.Background),
        factory = { LauncherSurface(it).also { view -> surface.view = view } },
        onRelease = { view ->
            if (surface.view === view) surface.view = null
            view.release()
        },
        update = { view -> view.update(shown, enabled, thumbnail, onAction) },
    )
}

private class SurfaceReference(var view: LauncherSurface? = null)

private class LauncherSurface(context: Context) : FrameLayout(context) {
    private val nsh = NshView(context)
    private val setupHorizontalFocus = SetupHorizontalFocus(this, nsh)
    private val bridge = LauncherBridge()
    private var active = false
    private var modalOpen = false
    private var setupFlow = false
    private var started = false
    private var released = false
    private var priorFocus: WeakReference<View>? = null
    private var thumbnail: Bitmap? = null
    private val previews = mutableSetOf<InstallerPictureView>()

    init {
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(nsh, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        // The bundled type scale already carries Android's resolved sizes in dp.
        nsh.setFontScale(1f)
        nsh.setErrorListener { showLoadError() }
        nsh.registerComponent("pd2-literal-input", ::literalInputComponent)
        nsh.registerComponent("pd2-play-lattice") {
            val child = LatticeView(context)
            object : NshComponent {
                override fun view(): View = child
                override fun setProp(name: String, value: Any?) = Unit
            }
        }
        nsh.registerComponent("pd2-installer-picture") {
            val child = InstallerPictureView(context).apply { picture = thumbnail }
            previews.add(child)
            object : NshComponent {
                override fun view(): View = child
                override fun setProp(name: String, value: Any?) {
                    if (name == "enlarged") child.enlarged = value == true
                }
                override fun destroy() {
                    previews.remove(child)
                    child.picture = null
                }
            }
        }
        nsh.handle(LauncherBridge.SNAPSHOT) { _, reply -> reply.resolve(bridge.snapshot) }
        nsh.handle(LauncherBridge.ACTION) { data, reply ->
            val result = bridge.dispatch(data)
            if (result == null) reply.resolve(null) else reply.reject(result)
        }
    }

    fun update(
        screen: NshScreen,
        enabled: Boolean,
        picture: Bitmap?,
        onAction: (NshActionRequest) -> Unit,
    ) {
        if (thumbnail !== picture) {
            thumbnail = picture
            previews.forEach { it.picture = picture }
        }
        val snapshot = bridge.update(screen, enabled, onAction)
        modalOpen = screen.dialog != null
        setupFlow = screen.layout == NshLayout.TASK && screen.flow != null
        updateInput(enabled)
        if (!started) {
            started = true
            nsh.loadAssetBundle("nsh")
        } else if (snapshot != null) {
            nsh.send(LauncherBridge.SCREEN, snapshot)
        }
    }

    fun handleBack(): Boolean = active && nsh.handleBack()

    private fun updateInput(enabled: Boolean) {
        if (active == enabled) return
        active = enabled
        descendantFocusability = if (enabled) FOCUS_AFTER_DESCENDANTS else FOCUS_BLOCK_DESCENDANTS
        importantForAccessibility = if (enabled) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (enabled) {
            restoreFocus()
        } else {
            priorFocus = nsh.findFocus()?.let(::WeakReference)
            nsh.clearFocus()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        restoreFocus()
    }

    private fun restoreFocus() {
        nsh.post {
            if (active && !released && isAttachedToWindow && !nsh.hasFocus()) {
                val previous = priorFocus?.get()?.takeIf(View::isAttachedToWindow)
                if (previous?.requestFocus() != true) nsh.requestFocus()
                priorFocus = null
            }
        }
    }

    override fun focusSearch(focused: View?, direction: Int): View? {
        if (active && modalOpen) {
            return FocusFinder.getInstance().findNextFocus(this, focused, direction)
                ?.takeUnless(::isOutsideModal)
        }
        if (focused != null && focused === nsh.findFocus() && searchesSetupControls(focused, direction)) {
            if (direction == FOCUS_LEFT || direction == FOCUS_RIGHT) {
                return setupHorizontalFocus.next(focused, direction)
            }
            FocusFinder.getInstance().findNextFocus(this, focused, direction)?.let { return it }
        }
        return super.focusSearch(focused, direction)
    }

    override fun addFocusables(views: ArrayList<View>, direction: Int, focusableMode: Int) {
        val first = views.size
        super.addFocusables(views, direction, focusableMode)
        if (modalOpen) {
            views.subList(first, views.size).removeAll(::isOutsideModal)
        } else if (searchesSetupControls(nsh.findFocus(), direction)) {
            // A horizontal move or Tab wrap aims at a real setup control. The NSH root and
            // scroll containers retain their ordinary programmatic focus and scroll behavior.
            val controls = views.subList(first, views.size)
            controls.removeAll { it === nsh || it is ScrollView || it is HorizontalScrollView }
            setupHorizontalFocus.adjustCandidates(controls)
        }
    }

    private fun searchesSetupControls(focused: View?, direction: Int): Boolean =
        active && setupFlow &&
            (direction == FOCUS_FORWARD || direction == FOCUS_BACKWARD || direction == FOCUS_LEFT || direction == FOCUS_RIGHT) &&
            focused != null && focused !== nsh && !focused.onCheckIsTextEditor()

    // NSH hides the covered page from accessibility. Native widgets such as ScrollView still
    // contribute focus candidates unless the Android focus search excludes their subtree.
    private fun isOutsideModal(candidate: View): Boolean {
        var view: View? = candidate
        while (view != null && view !== nsh && view !== this) {
            if (view.importantForAccessibility == IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) return true
            view = view.parent as? View
        }
        return candidate === nsh || view !== nsh
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        active && (super.dispatchKeyEvent(event) || moveAcrossSetupPanes(event))

    private fun moveAcrossSetupPanes(event: KeyEvent): Boolean {
        if (modalOpen || event.action != KeyEvent.ACTION_DOWN || !event.hasNoModifiers()) return false
        val direction = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> FOCUS_RIGHT
            else -> return false
        }
        val focused = nsh.findFocus() ?: return false
        if (!searchesSetupControls(focused, direction)) return false

        // Handle pane entry before AndroidView's enclosing Compose owner searches the whole window.
        return setupHorizontalFocus.next(focused, direction)?.requestFocus(direction) == true
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean = active && super.dispatchTouchEvent(event)

    private fun showLoadError() {
        if (released || nsh.visibility == GONE) return
        nsh.visibility = GONE
        addView(TextView(context).apply {
            setText(R.string.launcher_ui_load_error)
            gravity = Gravity.CENTER
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_ASSERTIVE
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun release() {
        released = true
        nsh.setErrorListener(null)
        bridge.release()
        nsh.destroy()
        thumbnail = null
        previews.clear()
    }
}
