package com.pd2launcher.app.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.pd2launcher.app.AppSettings
import com.pd2launcher.app.DriverPage
import com.pd2launcher.app.HostGpu
import com.pd2launcher.app.PlayerDriver
import com.pd2launcher.app.R
import com.pd2launcher.app.nsh.NshDensity
import com.pd2launcher.app.nsh.NshLauncherScreen
import com.pd2launcher.app.nsh.NshLayout
import com.pd2launcher.app.nsh.NshRow
import com.pd2launcher.app.nsh.NshScreen
import com.pd2launcher.app.nsh.NshSection
import com.pd2launcher.app.nsh.NshTone
import com.pd2launcher.app.ui.nshsettings.ScreenActions

/**
 * The page model of [app]'s pick for [gpu], with a debug build's chip ([DriverPage.debugChip]), or
 * else the route in use ([inUse], [DriverPage.inUse]); and the chip's name.
 */
@Composable
internal fun driverPage(app: AppSettings, gpu: HostGpu?, inUse: DriverPage.InUse? = null): Pair<DriverPage.Page, String?> {
    val context = LocalContext.current
    val debugChip = remember { DriverPage.debugChip(context.filesDir) }
    val chip = DriverPage.chip(gpu, debugChip?.first)
    val orderGpu = DriverPage.orderGpu(gpu, debugChip?.first)
    val grey = remember { DriverPage.debugGrey(context.filesDir) }
    val onRoute = inUse?.takeIf { debugChip == null }?.greyed(grey)
    return DriverPage.page(chip, app.driverPick, app.driverWay, orderGpu, onRoute = onRoute) to (debugChip?.second ?: gpu?.name)
}

/** Display's GPU row value: "App driver", "Phone driver · VirGL", "Software driver" ([DriverPage.value]); null: none in use. */
@Composable
internal fun gpuValue(page: DriverPage.Page): String? = DriverPage.value(page)?.let { (driver, way) ->
    val name = stringResource(driverTitle(driver))
    if (way == null) name else stringResource(R.string.settings_gpu_value_way, name, stringResource(way.label))
}

private fun driverTitle(driver: PlayerDriver): Int = when (driver) {
    PlayerDriver.APP -> R.string.driver_app
    PlayerDriver.PHONE -> R.string.driver_phone
    PlayerDriver.SOFTWARE -> R.string.driver_software
}

/** Shows the route of the next Play and applies only choices available on the device. */
@Composable
fun GpuPage(
    app: AppSettings,
    gpu: HostGpu?,
    onAppChange: ((AppSettings) -> AppSettings) -> Unit,
    inUse: DriverPage.InUse? = null,
    onBack: () -> Unit,
) {
    val (page, name) = driverPage(app, gpu, inUse)
    val actions = ScreenActions(LocalContext.current)
    NshLauncherScreen(
        screen = gpuScreen(page, name, app.driverPick, actions, onAppChange, onBack),
        onAction = actions::dispatch,
        modifier = Modifier.fillMaxSize(),
        onBack = onBack,
    )
}

internal fun gpuScreen(
    page: DriverPage.Page,
    name: String?,
    storedDriver: PlayerDriver?,
    actions: ScreenActions,
    onAppChange: ((AppSettings) -> AppSettings) -> Unit,
    onBack: () -> Unit,
): NshScreen {
    val firstDriver = page.rows.firstOrNull { it.enabled }?.driver
    val active = actions.words(R.string.driver_in_use)
    val rows = buildList {
        page.note?.let { add(NshRow.Text("route-note", label = actions.words(it), tone = NshTone.WARNING)) }
        page.rows.forEach { row ->
            val id = "driver-${row.driver.name.lowercase()}"
            val label = actions.words(driverTitle(row.driver))
            add(NshRow.Action(
                id = id,
                label = label,
                action = actions.button(id, label, row.enabled, autofocus = row.driver == firstDriver) {
                    // A route may be in use because the stored pick had no usable route. Re-selecting it stores that driver.
                    if (!row.selected || storedDriver != row.driver) onAppChange { it.withPick(row.driver) }
                },
                description = actions.words(row.body),
                value = active.takeIf { row.tag },
                checked = row.selected,
                focusable = row.focusable,
            ))
            if (row.driver == PlayerDriver.PHONE && page.ways.isNotEmpty()) {
                page.ways.forEach { way ->
                    val wayId = "phone-way-${way.name.lowercase()}"
                    val wayLabel = actions.words(way.label)
                    add(NshRow.Action(
                        id = wayId,
                        label = wayLabel,
                        action = actions.button(wayId, wayLabel) {
                            if (way != page.way) onAppChange { it.withPick(PlayerDriver.PHONE, way) }
                        },
                        description = if (way == page.better) actions.words(R.string.driver_way_better) else null,
                        value = active.takeIf { way == page.way },
                        checked = way == page.way,
                    ))
                }
                page.greyWays.forEach { way ->
                    val wayId = "phone-way-${way.name.lowercase()}"
                    val wayLabel = actions.words(way.label)
                    add(NshRow.Action(
                        id = wayId,
                        label = wayLabel,
                        action = actions.button(wayId, wayLabel, enabled = false) {},
                        description = actions.words(R.string.driver_phone_none),
                        checked = false,
                    ))
                }
            }
        }
    }
    val chip = if (name == null) actions.words(R.string.settings_driver_chip_unknown)
        else actions.words(R.string.settings_driver_chip, name)
    return NshScreen(
        id = "settings-gpu",
        layout = NshLayout.DETAILS,
        title = actions.words(R.string.settings_gpu),
        density = NshDensity.TOUCH,
        sections = listOf(NshSection("driver", actions.words(R.string.settings_section_gpu_driver), chip, rows)),
        back = actions.button(
            "back", actions.words(R.string.back_to_display).withoutBackGlyph(), autofocus = firstDriver == null, run = onBack,
        ),
    )
}
