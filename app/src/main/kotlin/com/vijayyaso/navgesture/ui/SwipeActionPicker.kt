// Copyright (C) 2026  Henrique Almeida <me@h3nc4.com>
//
// This file is part of HyperGesture.
//
// This program is free software: you can redistribute it and/or modify
// it under the terms of the GNU General Public License as published by
// the Free Software Foundation, either version 3 of the License, or
// (at your option) any later version.
//
// This program is distributed in the hope that it will be useful,
// but WITHOUT ANY WARRANTY; without even the implied warranty of
// MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
// GNU General Public License for more details.
//
// You should have received a copy of the GNU General Public License
// along with this program.  If not, see <https://www.gnu.org/licenses/>.


package com.vijayyaso.navgesture.ui

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.vijayyaso.navgesture.R
import com.vijayyaso.navgesture.service.NavGestureAccessibilityService
import com.vijayyaso.navgesture.gesture.AppListStyle
import com.vijayyaso.navgesture.gesture.ScreenEdge
import com.vijayyaso.navgesture.gesture.SlotId
import com.vijayyaso.navgesture.gesture.SwipeAction
import com.vijayyaso.navgesture.gesture.SwipeKind
import com.vijayyaso.navgesture.gesture.SwipeZone
import com.vijayyaso.navgesture.service.RuntimeAccess
import com.vijayyaso.navgesture.service.ShortcutCatalog
import com.vijayyaso.navgesture.service.ShortcutEntry
import com.vijayyaso.navgesture.shizuku.ShizukuManager
import com.vijayyaso.navgesture.shizuku.ShizukuStatus
import com.vijayyaso.navgesture.ui.theme.IconTint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One radio row per list style. */
@Composable
internal fun AppListStyleChoice(selected: AppListStyle, onChange: (AppListStyle) -> Unit) {
    AppListStyle.entries.forEach { style ->
        val (title, body) = when (style) {
            AppListStyle.DRAG -> R.string.list_style_drag to R.string.list_style_drag_body
            AppListStyle.TAP -> R.string.list_style_tap to R.string.list_style_tap_body
            AppListStyle.BOTH -> R.string.list_style_both to R.string.list_style_both_body
        }
        ListItem(
            leadingContent = { RadioButton(selected = style == selected, onClick = null) },
            headlineContent = { Text(stringResource(title)) },
            supportingContent = { SupportingText(stringResource(body)) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier
                .testTag(TestTags.listStyle(style))
                .selectable(selected = style == selected, role = Role.RadioButton) { onChange(style) },
        )
    }
}

/** A slot's row: shows its action and opens the picker page. */
@Composable
internal fun SwipeActionRow(
    title: String,
    action: SwipeAction,
    tag: String,
    onOpen: () -> Unit,
) {
    NavigationRow(
        title = title,
        supporting = shortcutLabel(action),
        tag = tag,
        onClick = onOpen,
    )
}

/** The name a shortcut is shown by; an app or app shortcut shows its own name once loaded. */
@Composable
internal fun shortcutLabel(shortcut: SwipeAction): String = when (shortcut) {
    SwipeAction.None -> stringResource(R.string.corner_none)
    SwipeAction.RecentsList -> stringResource(R.string.corner_recents_list)
    SwipeAction.FavouritesList -> stringResource(R.string.corner_favourites_list)
    SwipeAction.Notifications -> stringResource(R.string.corner_notifications)
    SwipeAction.QuickSettings -> stringResource(R.string.corner_quick_settings)
    SwipeAction.Screenshot -> stringResource(R.string.corner_screenshot)
    SwipeAction.LockScreen -> stringResource(R.string.corner_lock_screen)
    SwipeAction.PowerMenu -> stringResource(R.string.corner_power_menu)
    SwipeAction.SplitScreen -> stringResource(R.string.corner_split_screen)
    SwipeAction.Back -> stringResource(R.string.gesture_back_name)
    SwipeAction.Home -> stringResource(R.string.corner_home)
    SwipeAction.Recents -> stringResource(R.string.corner_recents)
    SwipeAction.OneUi7RecentApps -> stringResource(R.string.corner_one_ui_7_recents)
    SwipeAction.PreviousApp -> stringResource(R.string.corner_previous_app)
    is SwipeAction.OpenApp -> {
        val apps by rememberLaunchableApps(waitForScreen = false)
        // Null while the list loads; a loaded list without the app means it was removed.
        val loaded = apps ?: return stringResource(R.string.corner_open_named_app, shortcut.packageName)
        val label = loaded.firstOrNull { it.packageName == shortcut.packageName }?.label
            ?: return stringResource(R.string.corner_app_missing)
        stringResource(R.string.corner_open_named_app, label)
    }
    is SwipeAction.AppShortcut -> appShortcutLabel(shortcut)
    SwipeAction.Torch -> stringResource(R.string.corner_torch)
    SwipeAction.FloatingWindow -> stringResource(R.string.corner_floating_window)
    SwipeAction.GoogleAssistant -> stringResource(R.string.corner_google_assistant)
}

/** "App: Shortcut", read off the main thread; says so when the app no longer offers it. */
@Composable
private fun appShortcutLabel(shortcut: SwipeAction.AppShortcut): String {
    val context = LocalContext.current
    // Null while loading; an empty list when the app no longer offers the shortcut.
    val names by produceState<List<String>?>(initialValue = null, shortcut.id) {
        value = withContext(Dispatchers.IO) {
            val found = ShortcutCatalog.find(context, shortcut.packageName, shortcut.shortcutId)
            if (found == null) emptyList() else listOf(appLabel(context, shortcut.packageName), found.label)
        }
    }
    val loaded = names ?: return stringResource(R.string.switcher_loading)
    if (loaded.isEmpty()) return stringResource(R.string.corner_app_shortcut_missing)
    return stringResource(R.string.corner_app_shortcut_named, loaded[0], loaded[1])
}

private fun appLabel(context: Context, packageName: String): String = runCatching {
    val manager = context.packageManager
    manager.getApplicationLabel(manager.getApplicationInfo(packageName, 0)).toString()
}.getOrDefault(packageName)

/**
 * The picker page for one slot, a corner or a swipe: the fixed choices, then a search box over
 * the apps' own shortcuts and the apps themselves. Picking saves at once and goes back.
 */
@Composable
internal fun SwipeActionPickerScreen(slot: SlotId, model: AppModel, onDone: () -> Unit) {
    val context = LocalContext.current
    val current = model.configuration.actionFor(slot)
    val pick: (SwipeAction) -> Unit = { picked ->
        model.update { it.withAction(slot, picked) }
        onDone()
    }

    // The fixed choices keep the order of SwipeAction.fixed; the bottom 50% swipe adds two extras.
    val unsupported by NavGestureAccessibilityService.unsupported.collectAsState()
    val isBottomFarUp = slot == SlotId.Edge(ScreenEdge.BOTTOM, SwipeZone.WHOLE, SwipeKind.FAR_UP)
    val fixed = SwipeAction.offered(unsupported, current, slot).groupBy(::fixedSection)
    FixedGroup(null, fixed[FixedSection.NOTHING].orEmpty(), current, pick)
    FixedGroup(stringResource(R.string.corner_section_far_up_extras), fixed[FixedSection.EXTRAS].orEmpty(), current, pick)
    if (isBottomFarUp) {
        ShizukuStatusGroup()
    }
    FixedGroup(stringResource(R.string.corner_section_app_lists), fixed[FixedSection.LISTS].orEmpty(), current, pick)
    FixedGroup(stringResource(R.string.corner_section_phone_actions), fixed[FixedSection.ACTIONS].orEmpty(), current, pick)
    // Previous app reads the recent apps, so it says what it needs while access is missing.
    AnimatedVisibility(visible = !model.usageAccess, enter = BlockEnter, exit = BlockExit) {
        SettingsGroup(title = stringResource(R.string.corner_previous_app)) {
            InfoRow(
                title = stringResource(R.string.label_usage_access),
                supporting = stringResource(R.string.feature_needs_usage_access),
                supportingTag = TestTags.USAGE_ACCESS,
                trailing = {
                    FilledTonalButton(onClick = { openUsageAccess(context) }) {
                        Text(stringResource(R.string.action_grant_usage_access))
                    }
                },
            )
        }
    }

    var query by rememberSaveable { mutableStateOf("") }
    SearchField(query, stringResource(R.string.corner_search_apps)) { query = it }

    val apps by rememberLaunchableApps()
    AppShortcutsGroup(apps, query.trim(), current, pick)
    OpenAppGroup(apps, query.trim(), current, pick)
}

private enum class FixedSection { NOTHING, EXTRAS, LISTS, ACTIONS }

private fun fixedSection(shortcut: SwipeAction): FixedSection = when (shortcut) {
    SwipeAction.None -> FixedSection.NOTHING
    SwipeAction.FloatingWindow -> FixedSection.EXTRAS
    SwipeAction.RecentsList, SwipeAction.FavouritesList -> FixedSection.LISTS
    else -> FixedSection.ACTIONS
}

@Composable
private fun FixedGroup(
    title: String?,
    choices: List<SwipeAction>,
    current: SwipeAction,
    pick: (SwipeAction) -> Unit,
) {
    if (choices.isEmpty()) return
    SettingsGroup(title = title) {
        choices.forEach { choice ->
            PickRow(
                title = shortcutLabel(choice),
                selected = choice == current,
                leading = { fixedIcon(choice)?.let { IconBadge(it) } },
            ) { pick(choice) }
        }
    }
}

internal fun fixedIcon(shortcut: SwipeAction): GroupIcon? = when (shortcut) {
    SwipeAction.None -> GroupIcon(Icons.Filled.Clear, IconTint.GREY)
    SwipeAction.RecentsList -> GroupIcon(Icons.AutoMirrored.Filled.List, IconTint.BLUE)
    SwipeAction.FavouritesList -> GroupIcon(Icons.Filled.Star, IconTint.ORANGE)
    SwipeAction.Notifications -> GroupIcon(Icons.Filled.Notifications, IconTint.RED)
    SwipeAction.QuickSettings -> GroupIcon(Icons.Filled.Settings, IconTint.GREY)
    SwipeAction.Screenshot -> GroupIcon(ScreenshotGlyph, IconTint.TEAL)
    SwipeAction.LockScreen -> GroupIcon(Icons.Filled.Lock, IconTint.GREY)
    SwipeAction.PowerMenu -> GroupIcon(PowerGlyph, IconTint.RED)
    SwipeAction.SplitScreen -> GroupIcon(SplitScreenGlyph, IconTint.PURPLE)
    SwipeAction.Back -> GroupIcon(Icons.AutoMirrored.Filled.ArrowBack, IconTint.BLUE)
    SwipeAction.Home -> GroupIcon(Icons.Filled.Home, IconTint.BLUE)
    SwipeAction.Recents -> GroupIcon(RecentsGlyph, IconTint.BLUE)
    SwipeAction.OneUi7RecentApps -> GroupIcon(TiltStackGlyph, IconTint.PURPLE)
    SwipeAction.PreviousApp -> GroupIcon(Icons.Filled.Refresh, IconTint.BLUE)
    SwipeAction.Torch -> GroupIcon(TorchGlyph, IconTint.ORANGE)
    SwipeAction.FloatingWindow -> GroupIcon(FloatingWindowGlyph, IconTint.TEAL)
    SwipeAction.GoogleAssistant -> GroupIcon(AssistantGlyph, IconTint.BLUE)
    is SwipeAction.OpenApp, is SwipeAction.AppShortcut -> null
}

@Composable
internal fun ShizukuStatusGroup() {
    val status by ShizukuManager.status.collectAsState()
    val (titleStatus, supporting) = when (status) {
        ShizukuStatus.READY -> R.string.shizuku_status_ready to R.string.shizuku_ready_body
        ShizukuStatus.NEEDS_PERMISSION -> R.string.shizuku_status_needs_permission to R.string.shizuku_needs_permission_body
        ShizukuStatus.NOT_RUNNING -> R.string.shizuku_status_not_running to R.string.shizuku_not_running_body
    }
    SettingsGroup {
        InfoRow(
            title = "${stringResource(R.string.label_shizuku_floating)} — ${stringResource(titleStatus)}",
            supporting = stringResource(supporting),
            trailing = if (status == ShizukuStatus.NEEDS_PERMISSION) {
                {
                    FilledTonalButton(onClick = { ShizukuManager.requestPermission() }) {
                        Text(stringResource(R.string.action_allow))
                    }
                }
            } else {
                null
            },
        )
    }
}

/** A row that picks: a check mark marks the current choice, and it reads as a radio button. */
@Composable
private fun PickRow(
    title: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    leading: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    ListItem(
        leadingContent = leading,
        headlineContent = { Text(title) },
        trailingContent = if (selected) {
            { Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
        } else {
            null
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
    )
}

/** An app with its usable shortcuts and their icons, loaded once for the page. */
private class AppShortcuts(val app: LaunchableApp, val shortcuts: List<Pair<ShortcutEntry, ImageBitmap?>>)

/** Every app's shortcuts, and whether the run-time ones could be read (github build). */
private class ShortcutPage(val access: RuntimeAccess, val apps: List<AppShortcuts>)

@Composable
private fun AppShortcutsGroup(
    apps: List<LaunchableApp>?,
    query: String,
    current: SwipeAction,
    pick: (SwipeAction) -> Unit,
) {
    val context = LocalContext.current
    val iconPx = (40 * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
    // Bumped on each return to the app, so access given in Settings or from a computer shows.
    // The first resume is the page opening, which loads anyway.
    var returns by remember { mutableIntStateOf(0) }
    val opening = remember { booleanArrayOf(true) }
    LifecycleResumeEffect(Unit) {
        if (opening[0]) opening[0] = false else returns++
        onPauseOrDispose { }
    }
    // A reload keeps the page it replaces on screen until the new one is ready.
    val page by produceState<ShortcutPage?>(initialValue = null, apps, returns) {
        val loaded = apps ?: return@produceState
        value = withContext(Dispatchers.IO) {
            val (access, byPackage) = ShortcutCatalog.forPackages(context, loaded.map { it.packageName })
            val entries = loaded.mapNotNull { app ->
                val shortcuts = byPackage[app.packageName] ?: return@mapNotNull null
                AppShortcuts(
                    app,
                    shortcuts.map { shortcut ->
                        // A drawable that throws while drawing must not take the page down.
                        shortcut to runCatching { ShortcutCatalog.icon(context, shortcut)?.toIconBitmap(iconPx) }.getOrNull()
                    },
                )
            }
            ShortcutPage(access, entries)
        }
    }
    val chosenPackage = (current as? SwipeAction.AppShortcut)?.packageName
    // The app holding the current choice starts open (keyed, as the settings load late); a
    // search opens every match, and those can still be closed one by one.
    var open by remember(chosenPackage) { mutableStateOf(setOfNotNull(chosenPackage)) }
    var closedInSearch by remember { mutableStateOf(emptySet<String>()) }
    SettingsGroup(
        title = stringResource(R.string.corner_section_app_shortcuts),
        footer = stringResource(R.string.corner_app_shortcuts_body),
    ) {
        val loaded = page
        if (loaded == null) {
            FootNote(stringResource(R.string.switcher_loading))
            return@SettingsGroup
        }
        // github build only: how to unlock the run-time shortcuts, when they are locked.
        RuntimeShortcutsHint(loaded.access)
        loaded.apps.forEach { entry ->
            val appMatches = entry.app.label.contains(query, ignoreCase = true)
            val shown = if (query.isEmpty() || appMatches) {
                entry.shortcuts
            } else {
                entry.shortcuts.filter { (shortcut, _) -> shortcut.label.contains(query, ignoreCase = true) }
            }
            if (shown.isEmpty()) return@forEach
            val name = entry.app.packageName
            val searching = query.isNotEmpty()
            val expanded = if (searching) name !in closedInSearch else name in open
            // Keyed by app and by search, so only a tap on the app animates: starting or ending a
            // search, or the filter, rebuilds the block in place without motion.
            key(name, searching) {
                // One child per app, so the card draws its lines between apps, not inside one.
                Column {
                    AppHeaderRow(entry.app, expanded, TestTags.cornerApp(name)) {
                        if (searching) {
                            closedInSearch = if (name in closedInSearch) closedInSearch - name else closedInSearch + name
                        } else {
                            open = if (name in open) open - name else open + name
                        }
                    }
                    AnimatedVisibility(visible = expanded, enter = BlockEnter, exit = BlockExit) {
                        Column {
                            shown.forEach { (shortcut, icon) ->
                                PickRow(
                                    title = shortcut.label,
                                    selected = current == SwipeAction.AppShortcut(shortcut.packageName, shortcut.id),
                                    modifier = Modifier
                                        .padding(start = 40.dp)
                                        .testTag(TestTags.cornerShortcut(shortcut.packageName, shortcut.id)),
                                    leading = { AppIconImage(icon ?: entry.app.icon) },
                                ) { pick(SwipeAction.AppShortcut(shortcut.packageName, shortcut.id)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Opens or closes an app's shortcut list; it picks nothing itself. */
@Composable
private fun AppHeaderRow(app: LaunchableApp, expanded: Boolean, tag: String, onToggle: () -> Unit) {
    val state = stringResource(if (expanded) R.string.corner_expanded else R.string.corner_collapsed)
    // One arrow that turns to point down. It points to the end side, so right-to-left turns it
    // the other way round.
    val down = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -90f else 90f
    val turn by animateFloatAsState(if (expanded) down else 0f, tween(EXPAND_MS, easing = EaseOutStrong))
    ListItem(
        leadingContent = { AppIconImage(app.icon) },
        headlineContent = { Text(app.label) },
        trailingContent = {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.outline,
                modifier = Modifier.rotate(turn),
            )
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier
            .testTag(tag)
            .clickable(role = Role.Button, onClick = onToggle)
            .semantics { stateDescription = state },
    )
}

@Composable
private fun OpenAppGroup(
    apps: List<LaunchableApp>?,
    query: String,
    current: SwipeAction,
    pick: (SwipeAction) -> Unit,
) {
    SettingsGroup(title = stringResource(R.string.corner_open_app)) {
        if (apps == null) {
            FootNote(stringResource(R.string.switcher_loading))
            return@SettingsGroup
        }
        apps.filter { query.isEmpty() || it.label.contains(query, ignoreCase = true) }.forEach { app ->
            PickRow(
                title = app.label,
                selected = current == SwipeAction.OpenApp(app.packageName),
                leading = { AppIconImage(app.icon) },
            ) { pick(SwipeAction.OpenApp(app.packageName)) }
        }
    }
}

// material-icons-core has no screenshot, power, split-screen or recents glyph, so these four are
// drawn here on the same 24-unit grid. Icon() tints them like any other glyph.

private val ScreenshotGlyph: ImageVector = ImageVector.Builder(
    name = "Screenshot",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    // Four corner brackets around the screen.
    path(fill = SolidColor(Color.Black)) {
        moveTo(3f, 3f); horizontalLineTo(10f); verticalLineTo(5f); horizontalLineTo(5f)
        verticalLineTo(10f); horizontalLineTo(3f); close()
        moveTo(21f, 3f); verticalLineTo(10f); horizontalLineTo(19f); verticalLineTo(5f)
        horizontalLineTo(14f); verticalLineTo(3f); close()
        moveTo(3f, 21f); verticalLineTo(14f); horizontalLineTo(5f); verticalLineTo(19f)
        horizontalLineTo(10f); verticalLineTo(21f); close()
        moveTo(21f, 21f); horizontalLineTo(14f); verticalLineTo(19f); horizontalLineTo(19f)
        verticalLineTo(14f); horizontalLineTo(21f); close()
    }
}.build()

private val PowerGlyph: ImageVector = ImageVector.Builder(
    name = "Power",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    // The stem, then a ring open at the top around it.
    path(stroke = SolidColor(Color.Black), strokeLineWidth = 2.2f, strokeLineCap = StrokeCap.Round) {
        moveTo(12f, 3.5f)
        verticalLineTo(11.5f)
        moveTo(7.05f, 7.55f)
        arcTo(7f, 7f, 0f, isMoreThanHalf = true, isPositiveArc = false, x1 = 16.95f, y1 = 7.55f)
    }
}.build()

private val SplitScreenGlyph: ImageVector = ImageVector.Builder(
    name = "SplitScreen",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    // Two windows, one above the other.
    path(fill = SolidColor(Color.Black)) {
        moveTo(5f, 3f); horizontalLineTo(19f); verticalLineTo(11f); horizontalLineTo(5f); close()
        moveTo(5f, 13f); horizontalLineTo(19f); verticalLineTo(21f); horizontalLineTo(5f); close()
    }
}.build()

private val TorchGlyph: ImageVector = ImageVector.Builder(
    name = "Torch",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    // A hand torch: a wide head over a narrow handle.
    path(fill = SolidColor(Color.Black)) {
        moveTo(6f, 2f); horizontalLineTo(18f); verticalLineTo(5f); horizontalLineTo(6f); close()
        moveTo(6f, 6.5f); horizontalLineTo(18f); lineTo(15f, 10.5f); verticalLineTo(22f)
        horizontalLineTo(9f); verticalLineTo(10.5f); close()
    }
}.build()

private val RecentsGlyph: ImageVector = ImageVector.Builder(
    name = "Recents",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    // Two cards, one behind the other, as the phone's Recents button draws them.
    path(fill = SolidColor(Color.Black)) {
        moveTo(8f, 7f); horizontalLineTo(20f); verticalLineTo(21f); horizontalLineTo(8f); close()
        moveTo(4f, 3f); horizontalLineTo(16f); verticalLineTo(5f); horizontalLineTo(6f)
        verticalLineTo(17f); horizontalLineTo(4f); close()
    }
}.build()

private val FloatingWindowGlyph: ImageVector = ImageVector.Builder(
    name = "FloatingWindow",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    // An outer screen outline with a smaller floating window inset in the top-right.
    path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f) {
        moveTo(4f, 5f); horizontalLineTo(20f); verticalLineTo(19f); horizontalLineTo(4f); close()
    }
    path(fill = SolidColor(Color.Black)) {
        moveTo(11f, 8f); horizontalLineTo(18f); verticalLineTo(14f); horizontalLineTo(11f); close()
    }
}.build()

private val AssistantGlyph: ImageVector = ImageVector.Builder(
    name = "Assistant",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    // Four-point sparkle mark for Google Assistant.
    path(fill = SolidColor(Color.Black)) {
        moveTo(12f, 2f)
        lineTo(14.5f, 9.5f)
        lineTo(22f, 12f)
        lineTo(14.5f, 14.5f)
        lineTo(12f, 22f)
        lineTo(9.5f, 14.5f)
        lineTo(2f, 12f)
        lineTo(9.5f, 9.5f)
        close()
    }
}.build()

private val TiltStackGlyph: ImageVector = ImageVector.Builder(
    name = "TiltStack",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    // Three overlapping perspective cards echoing One UI 7 Tilt Stack.
    path(fill = SolidColor(Color.Black), fillAlpha = 0.45f) {
        moveTo(15f, 5f); lineTo(20f, 6.5f); lineTo(20f, 17.5f); lineTo(15f, 19f); close()
    }
    path(fill = SolidColor(Color.Black), fillAlpha = 0.72f) {
        moveTo(10.5f, 4f); lineTo(16.5f, 5.2f); lineTo(16.5f, 18.8f); lineTo(10.5f, 20f); close()
    }
    path(fill = SolidColor(Color.Black)) {
        moveTo(4f, 3f); lineTo(12.5f, 3f); lineTo(12.5f, 21f); lineTo(4f, 21f); close()
    }
}.build()
