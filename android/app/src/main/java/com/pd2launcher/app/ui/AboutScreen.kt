package com.pd2launcher.app.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.pd2launcher.app.BuildConfig
import com.pd2launcher.app.R
import com.pd2launcher.app.UserlandAssets
import com.pd2launcher.app.nsh.NshActionKind
import com.pd2launcher.app.nsh.NshDensity
import com.pd2launcher.app.nsh.NshLauncherScreen
import com.pd2launcher.app.nsh.NshLayout
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.nsh.NshScreen
import com.pd2launcher.app.nsh.NshSection
import com.pd2launcher.app.ui.nshsettings.ScreenActions

/** About the launcher and the runtime shipped by this build. */
@Composable
fun AboutScreen(onBack: () -> Unit, runtime: String? = null) {
    val context = LocalContext.current
    val hasSystemDriver = remember(context) { UserlandAssets.carries(context, UserlandAssets.SYSTEM_DRIVER) }
    val actions = ScreenActions(context)
    val product = with(actions) {
        NshSection("about.product", title = words(R.string.app_name), rows = listOf(
            NshRow.Text("about.version", value = words(R.string.about_version, BuildConfig.SHOWN_VERSION)),
            NshRow.Text("about.summary", value = words(R.string.about_what)),
            NshRow.Text("about.disclaimer", description = words(R.string.about_disclaimer)),
        ))
    }
    val runtimeRows = with(actions) {
        buildList {
            add(NshRow.Text("about.wine", value = words(R.string.about_built_wine)))
            add(NshRow.Text("about.box64", value = words(R.string.about_built_box64)))
            add(NshRow.Text("about.mesa", value = words(R.string.about_built_mesa)))
            if (hasSystemDriver) {
                add(NshRow.Text("about.radv", value = words(R.string.about_built_radv)))
                add(NshRow.Text("about.panvk", value = words(R.string.about_built_mali_panvk)))
            }
            add(NshRow.Text("about.dotnet", value = words(R.string.about_built_dotnet)))
            if (runtime != null) add(NshRow.Text("about.runtime", description = words(R.string.about_runtime, runtime)))
            add(NshRow.Text("about.end", description = words(R.string.about_end)))
        }
    }
    val screen = with(actions) {
        NshScreen(
            id = "about",
            layout = NshLayout.ABOUT,
            title = words(R.string.about_title),
            density = NshDensity.TOUCH,
            sections = listOf(product, NshSection("about.tech", title = words(R.string.about_built_title), rows = runtimeRows)),
            back = button("about.back", words(R.string.about_back), kind = NshActionKind.QUIET, autofocus = true, run = onBack)
                .copy(accessibilityLabel = words(R.string.about_back).withoutBackGlyph()),
        )
    }
    NshLauncherScreen(screen, actions::dispatch, Modifier.fillMaxSize(), onBack = onBack)
}
