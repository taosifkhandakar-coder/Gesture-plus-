// Copyright (C) 2026  Vijayyaso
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

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vijayyaso.navgesture.R
import com.vijayyaso.navgesture.gesture.GestureConfiguration
import com.vijayyaso.navgesture.gesture.ScreenEdge
import com.vijayyaso.navgesture.gesture.SideEdgeTrim
import kotlin.math.roundToInt

/**
 * Full-screen adjuster for the edge touch area. The three strips are drawn on the real screen
 * at their real dp size and position, over a dark scrim, so what you see and drag is the area
 * the accessibility service actually listens on. The side strips are centered at the configured
 * height percentage and the bottom strip spans 90% of the width, matching the service.
 *
 * A strip is only a few dp thick, so its grab area reaches [HIT_EXPAND] further into the
 * screen. The top and bottom ends of each side strip resize the side height symmetrically.
 */
@Composable
internal fun TouchAreaAdjuster(
    configuration: GestureConfiguration,
    range: ClosedFloatingPointRange<Float>,
    heightRange: IntRange,
    onCommit: (Float) -> Unit,
    onCommitHeight: (Int) -> Unit,
    onCommitTrim: (SideEdgeTrim) -> Unit,
    onDismiss: () -> Unit,
) {
    var dragging by remember { mutableStateOf(false) }
    var local by remember { mutableFloatStateOf(configuration.edgeWidthDp) }
    var localHeight by remember { mutableFloatStateOf(configuration.sideEdgeHeightPercent.toFloat()) }
    var localTrim by remember { mutableStateOf(configuration.sideEdgeTrim) }
    LaunchedEffect(configuration.edgeWidthDp) {
        if (!dragging) local = configuration.edgeWidthDp
    }
    LaunchedEffect(configuration.sideEdgeHeightPercent) {
        if (!dragging) localHeight = configuration.sideEdgeHeightPercent.toFloat()
    }
    LaunchedEffect(configuration.sideEdgeTrim) {
        if (!dragging) localTrim = configuration.sideEdgeTrim
    }

    val heightFloatRange = heightRange.first.toFloat()..heightRange.last.toFloat()

    fun commitWidth(value: Float) {
        local = value.coerceIn(range)
        dragging = false
        onCommit(local.roundToInt().toFloat())
    }

    fun commitHeight(value: Float) {
        localHeight = value.coerceIn(heightFloatRange)
        dragging = false
        onCommitHeight(localHeight.roundToInt())
    }

    fun commitTrim(value: SideEdgeTrim) {
        localTrim = value
        onCommitTrim(value)
    }

    fun commitAll() {
        commitWidth(local)
        commitHeight(localHeight)
        commitTrim(localTrim)
    }

    Dialog(
        onDismissRequest = {
            commitAll()
            onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(SCRIM)
                .testTag(TestTags.EDGE_AREA_OVERLAY),
        ) {
            val density = LocalDensity.current
            val screenHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
            val band = local.dp
            val sideLength = maxHeight * (localHeight / 100f)
            val bottomLength = maxWidth * BOTTOM_LENGTH_FRACTION
            // A side with no strip has no band.
            val leftLabel = sideName(configuration.slots, ScreenEdge.LEFT)
            val rightLabel = sideName(configuration.slots, ScreenEdge.RIGHT)
            val description = stringResource(
                R.string.edge_area_preview_desc,
                local.roundToInt(),
                localHeight.roundToInt(),
            )

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .semantics {
                        contentDescription = description
                        progressBarRangeInfo = ProgressBarRangeInfo(local, range)
                        setProgress { target ->
                            commitWidth(target.coerceIn(range))
                            true
                        }
                    },
            ) {
                val leftAlignment = when (localTrim) {
                    SideEdgeTrim.BOTH -> Alignment.CenterStart
                    SideEdgeTrim.TOP -> Alignment.BottomStart
                    SideEdgeTrim.BOTTOM -> Alignment.TopStart
                }
                val rightAlignment = when (localTrim) {
                    SideEdgeTrim.BOTH -> Alignment.CenterEnd
                    SideEdgeTrim.TOP -> Alignment.BottomEnd
                    SideEdgeTrim.BOTTOM -> Alignment.TopEnd
                }
                val topHandleEnabled = localTrim != SideEdgeTrim.BOTTOM
                val bottomHandleEnabled = localTrim != SideEdgeTrim.TOP
                val dragMultiplier = if (localTrim == SideEdgeTrim.BOTH) 2f else 1f
                val sideLabelVerticalPadding = Modifier.padding(
                    top = if (localTrim == SideEdgeTrim.BOTTOM) 48.dp else 0.dp,
                    bottom = if (localTrim == SideEdgeTrim.TOP) band + 48.dp else 0.dp,
                )

                if (leftLabel != null) {
                    EdgeBand(
                        edge = ScreenEdge.LEFT,
                        thickness = band,
                        length = sideLength,
                        dragging = dragging,
                        topHandleEnabled = topHandleEnabled,
                        bottomHandleEnabled = bottomHandleEnabled,
                        onDragStart = { dragging = true },
                        onDragEnd = { commitWidth(local) },
                        onDelta = { local = (local + it).coerceIn(range) },
                        onHeightDragEnd = { commitHeight(localHeight) },
                        onHeightDeltaPx = { deltaPx ->
                            val percentDelta = (deltaPx * dragMultiplier / screenHeightPx) * 100f
                            localHeight = (localHeight + percentDelta).coerceIn(heightFloatRange)
                        },
                        modifier = Modifier.align(leftAlignment),
                    )
                    OverlayLabel(
                        text = leftLabel,
                        modifier = Modifier
                            .align(leftAlignment)
                            .then(sideLabelVerticalPadding)
                            .padding(start = band + HIT_EXPAND + 10.dp),
                    )
                }
                if (rightLabel != null) {
                    EdgeBand(
                        edge = ScreenEdge.RIGHT,
                        thickness = band,
                        length = sideLength,
                        dragging = dragging,
                        topHandleEnabled = topHandleEnabled,
                        bottomHandleEnabled = bottomHandleEnabled,
                        onDragStart = { dragging = true },
                        onDragEnd = { commitWidth(local) },
                        onDelta = { local = (local + it).coerceIn(range) },
                        onHeightDragEnd = { commitHeight(localHeight) },
                        onHeightDeltaPx = { deltaPx ->
                            val percentDelta = (deltaPx * dragMultiplier / screenHeightPx) * 100f
                            localHeight = (localHeight + percentDelta).coerceIn(heightFloatRange)
                        },
                        modifier = Modifier.align(rightAlignment),
                    )
                    OverlayLabel(
                        text = rightLabel,
                        modifier = Modifier
                            .align(rightAlignment)
                            .then(sideLabelVerticalPadding)
                            .padding(end = band + HIT_EXPAND + 10.dp),
                    )
                }
                EdgeBand(
                    edge = ScreenEdge.BOTTOM,
                    thickness = band,
                    length = bottomLength,
                    dragging = dragging,
                    topHandleEnabled = false,
                    bottomHandleEnabled = false,
                    onDragStart = { dragging = true },
                    onDragEnd = { commitWidth(local) },
                    onDelta = { local = (local + it).coerceIn(range) },
                    onHeightDragEnd = {},
                    onHeightDeltaPx = {},
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
                OverlayLabel(
                    text = stringResource(
                        if (configuration.edgeAppListEnabled) {
                            R.string.gesture_home_app_list_name
                        } else {
                            R.string.gesture_home_recents_name
                        },
                    ),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = band + 16.dp),
                )
            }

            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 3.dp,
                    shadowElevation = 8.dp,
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        AdjusterStepperRow(
                            label = stringResource(R.string.edge_area_width_label),
                            valueText = stringResource(R.string.value_dp, local.roundToInt()),
                            valueTag = TestTags.EDGE_AREA_VALUE,
                            onDecrease = { commitWidth(local - STEP) },
                            onIncrease = { commitWidth(local + STEP) },
                        )
                        AdjusterStepperRow(
                            label = stringResource(R.string.edge_area_height_label),
                            valueText = stringResource(R.string.value_percent, localHeight.roundToInt()),
                            valueTag = TestTags.EDGE_AREA_HEIGHT_VALUE,
                            onDecrease = { commitHeight(localHeight - HEIGHT_STEP) },
                            onIncrease = { commitHeight(localHeight + HEIGHT_STEP) },
                        )
                        Box(modifier = Modifier.widthIn(max = 300.dp)) {
                            SideEdgeTrimSelector(
                                selected = localTrim,
                                onSelect = ::commitTrim,
                                showHeader = false,
                            )
                        }
                        TextButton(
                            onClick = {
                                commitAll()
                                onDismiss()
                            },
                        ) {
                            Text(stringResource(R.string.action_done))
                        }
                    }
                }
                Text(
                    text = stringResource(R.string.edge_area_overlay_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.78f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 10.dp, start = 24.dp, end = 24.dp),
                )
            }
        }
    }
}

@Composable
private fun AdjusterStepperRow(
    label: String,
    valueText: String,
    valueTag: String,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .widthIn(min = 52.dp)
                .padding(end = 4.dp),
        )
        TextButton(onClick = onDecrease) {
            Text(
                text = "−",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Text(
            text = valueText,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .widthIn(min = 60.dp)
                .testTag(valueTag),
        )
        TextButton(onClick = onIncrease) {
            Text(
                text = "+",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun OverlayLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = Color.White.copy(alpha = 0.9f),
        modifier = modifier,
    )
}

/** One real-size strip. Its touch area reaches [HIT_EXPAND] inward, past the strip itself. */
@Composable
private fun EdgeBand(
    edge: ScreenEdge,
    thickness: Dp,
    length: Dp,
    dragging: Boolean,
    topHandleEnabled: Boolean,
    bottomHandleEnabled: Boolean,
    onDragStart: () -> Unit,
    onDragEnd: () -> Unit,
    onDelta: (Float) -> Unit,
    onHeightDragEnd: () -> Unit,
    onHeightDeltaPx: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val horizontal = edge != ScreenEdge.BOTTOM
    val expand = if (horizontal) HIT_EXPAND else BOTTOM_GRAB
    val shape = RoundedCornerShape(
        topStart = if (edge == ScreenEdge.LEFT) 12.dp else 4.dp,
        bottomStart = if (edge == ScreenEdge.LEFT) 12.dp else 4.dp,
        topEnd = if (edge == ScreenEdge.RIGHT) 12.dp else 4.dp,
        bottomEnd = if (edge == ScreenEdge.RIGHT) 12.dp else 4.dp,
    )
    // Lights up fast under the finger and lets go slower.
    val held = tween<Float>(if (dragging) PRESS_IN_MS else PRESS_OUT_MS, easing = EaseOutStrong)
    val fillAlpha by animateFloatAsState(if (dragging) 0.38f else 0.22f, held, label = "band fill")
    val strokeAlpha by animateFloatAsState(if (dragging) 1f else 0.7f, held, label = "band stroke")
    val fill = BAND_FILL.copy(alpha = fillAlpha)
    val stroke = BAND_STROKE.copy(alpha = strokeAlpha)
    val outerWidth = if (horizontal) thickness + expand else length
    val outerHeight = if (horizontal) length else thickness + expand

    Box(
        modifier = modifier.size(width = outerWidth, height = outerHeight),
        contentAlignment = when (edge) {
            ScreenEdge.LEFT -> Alignment.CenterStart
            ScreenEdge.RIGHT -> Alignment.CenterEnd
            ScreenEdge.BOTTOM -> Alignment.BottomCenter
        },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(edge) {
                    if (horizontal) {
                        detectHorizontalDragGestures(
                            onDragStart = { onDragStart() },
                            onDragEnd = onDragEnd,
                            onDragCancel = onDragEnd,
                        ) { change, dragAmount ->
                            change.consume()
                            val dp = dragAmount / density
                            onDelta(if (edge == ScreenEdge.LEFT) dp else -dp)
                        }
                    } else {
                        detectVerticalDragGestures(
                            onDragStart = { onDragStart() },
                            onDragEnd = onDragEnd,
                            onDragCancel = onDragEnd,
                        ) { change, dragAmount ->
                            change.consume()
                            onDelta(-dragAmount / density)
                        }
                    }
                },
        )
        Box(
            modifier = Modifier
                .size(
                    width = if (horizontal) thickness else length,
                    height = if (horizontal) length else thickness,
                )
                .clip(shape)
                .background(fill, shape)
                .border(1.5.dp, stroke, shape),
            contentAlignment = when (edge) {
                ScreenEdge.LEFT -> Alignment.CenterEnd
                ScreenEdge.RIGHT -> Alignment.CenterStart
                ScreenEdge.BOTTOM -> Alignment.TopCenter
            },
        ) {
            Box(
                modifier = Modifier
                    .padding(
                        end = if (edge == ScreenEdge.LEFT) 4.dp else 0.dp,
                        start = if (edge == ScreenEdge.RIGHT) 4.dp else 0.dp,
                        top = if (edge == ScreenEdge.BOTTOM) 4.dp else 0.dp,
                    )
                    .size(
                        width = if (horizontal) 3.dp else 36.dp,
                        height = if (horizontal) 36.dp else 3.dp,
                    )
                    .clip(RoundedCornerShape(50))
                    .background(BAND_STROKE),
            )
            if (horizontal && topHandleEnabled) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 8.dp)
                        .size(width = (thickness - 6.dp).coerceAtLeast(8.dp).coerceAtMost(20.dp), height = 3.dp)
                        .clip(RoundedCornerShape(50))
                        .background(BAND_STROKE.copy(alpha = 0.9f)),
                )
            }
            if (horizontal && bottomHandleEnabled) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 8.dp)
                        .size(width = (thickness - 6.dp).coerceAtLeast(8.dp).coerceAtMost(20.dp), height = 3.dp)
                        .clip(RoundedCornerShape(50))
                        .background(BAND_STROKE.copy(alpha = 0.9f)),
                )
            }
        }
        if (horizontal && topHandleEnabled) {
            Box(
                modifier = Modifier
                    .align(if (edge == ScreenEdge.LEFT) Alignment.TopStart else Alignment.TopEnd)
                    .size(width = outerWidth, height = HEIGHT_HANDLE_TOUCH)
                    .pointerInput(edge, "top") {
                        detectVerticalDragGestures(
                            onDragStart = { onDragStart() },
                            onDragEnd = onHeightDragEnd,
                            onDragCancel = onHeightDragEnd,
                        ) { change, dragAmount ->
                            change.consume()
                            onHeightDeltaPx(-dragAmount)
                        }
                    },
            )
        }
        if (horizontal && bottomHandleEnabled) {
            Box(
                modifier = Modifier
                    .align(if (edge == ScreenEdge.LEFT) Alignment.BottomStart else Alignment.BottomEnd)
                    .size(width = outerWidth, height = HEIGHT_HANDLE_TOUCH)
                    .pointerInput(edge, "bottom") {
                        detectVerticalDragGestures(
                            onDragStart = { onDragStart() },
                            onDragEnd = onHeightDragEnd,
                            onDragCancel = onHeightDragEnd,
                        ) { change, dragAmount ->
                            change.consume()
                            onHeightDeltaPx(dragAmount)
                        }
                    },
            )
        }
    }
}

private val SCRIM = Color(0xE6000000)
private val BAND_FILL = Color(0xFF8FB4F0)
private val BAND_STROKE = Color(0xFFCFE0FF)

/** Grab room inside a side strip, clear of the system back gesture on the edge. */
private val HIT_EXPAND = 32.dp

/** The system Home swipe owns the last ~30 dp, so the bottom strip must be grabbed higher up. */
private val BOTTOM_GRAB = 96.dp

/** Minimum touch height for the top/bottom side-edge height drag handles. */
private val HEIGHT_HANDLE_TOUCH = 48.dp

/** One press of - or + for width. */
private const val STEP = 4f

/** One press of - or + for side-edge height percentage. */
private const val HEIGHT_STEP = 5f

/** The bottom strip spans 90% of the screen width, centered. */
private const val BOTTOM_LENGTH_FRACTION = 0.9f
