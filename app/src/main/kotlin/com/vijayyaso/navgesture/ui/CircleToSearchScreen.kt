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

import android.view.ViewConfiguration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.vijayyaso.navgesture.R
import com.vijayyaso.navgesture.gesture.BottomHoldAction

@Composable
internal fun CircleToSearchScreen(model: AppModel) {
    val configuration = model.configuration
    SettingsGroup(footer = stringResource(R.string.section_circle_to_search_body)) {
        ToggleRow(
            label = stringResource(R.string.label_circle_to_search),
            checked = configuration.circleToSearchEnabled,
            tag = TestTags.SWITCH_CIRCLE_TO_SEARCH,
        ) { updated -> model.update { it.copy(circleToSearchEnabled = updated) } }
    }
    // The groups below open and close with the switch, whole, so no title is left behind.
    AnimatedVisibility(visible = configuration.circleToSearchEnabled, enter = BlockEnter, exit = BlockExit) {
        Column { CircleToSearchDetails(model) }
    }
}

@Composable
private fun CircleToSearchDetails(model: AppModel) {
    val context = LocalContext.current
    val configuration = model.configuration
    SettingsGroup(title = stringResource(R.string.section_bottom_hold_action)) {
        BottomHoldActionChoice(configuration.bottomHoldAction) { action ->
            model.update { it.copy(bottomHoldAction = action) }
        }
    }
    SettingsGroup(title = stringResource(R.string.section_timing)) {
        ToggleRow(
            label = stringResource(R.string.label_circle_to_search_system_timing),
            supporting = stringResource(
                R.string.value_seconds,
                ViewConfiguration.getLongPressTimeout() / 1000f,
            ),
            checked = configuration.circleToSearchFollowsSystemTiming,
        ) { updated -> model.update { it.copy(circleToSearchFollowsSystemTiming = updated) } }
        AnimatedVisibility(
            visible = !configuration.circleToSearchFollowsSystemTiming,
            enter = BlockEnter,
            exit = BlockExit,
        ) {
            ThresholdSlider(
                label = stringResource(R.string.label_circle_to_search_hold),
                value = configuration.circleToSearchHoldMs.toFloat(),
                range = 250f..1500f,
                formatter = { stringResource(R.string.value_seconds, it / 1000f) },
            ) { updated -> model.update { it.copy(circleToSearchHoldMs = updated.toLong()) } }
        }
    }

    // Shown only until Google is the assistant: after that there is nothing to do here.
    if (model.assistant != Assistant.GOOGLE) {
        SettingsGroup(title = stringResource(R.string.section_needs)) {
            InfoRow(
                title = stringResource(R.string.label_assistant),
                supporting = stringResource(
                    if (model.assistant == Assistant.OTHER) {
                        R.string.assistant_other
                    } else {
                        R.string.label_circle_to_search_assistant
                    },
                ),
                actions = {
                    FilledTonalButton(onClick = { openAssistantSettings(context) }) {
                        Text(stringResource(R.string.action_open_assistant_settings))
                    }
                },
            )
        }
    }
    LastProblem(model.diagnostics.lastCircleToSearchFailure)
}

@Composable
private fun BottomHoldActionChoice(
    selected: BottomHoldAction,
    onChange: (BottomHoldAction) -> Unit,
) {
    BottomHoldAction.entries.forEach { action ->
        val (title, body) = when (action) {
            BottomHoldAction.CIRCLE_TO_SEARCH -> R.string.bottom_hold_search to R.string.bottom_hold_search_body
            BottomHoldAction.GOOGLE_ASSISTANT -> R.string.bottom_hold_assistant to R.string.bottom_hold_assistant_body
        }
        ListItem(
            leadingContent = { RadioButton(selected = action == selected, onClick = null) },
            headlineContent = { Text(stringResource(title)) },
            supportingContent = { SupportingText(stringResource(body)) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier
                .testTag(TestTags.bottomHoldAction(action))
                .selectable(selected = action == selected, role = Role.RadioButton) { onChange(action) },
        )
    }
}

@Composable
internal fun circleToSearchSummary(model: AppModel): String = stringResource(
    when {
        !model.configuration.circleToSearchEnabled -> R.string.feature_off
        model.assistant == Assistant.OTHER -> R.string.feature_needs_assistant
        model.configuration.bottomHoldAction == BottomHoldAction.GOOGLE_ASSISTANT -> R.string.bottom_hold_assistant
        else -> R.string.feature_on
    },
)
