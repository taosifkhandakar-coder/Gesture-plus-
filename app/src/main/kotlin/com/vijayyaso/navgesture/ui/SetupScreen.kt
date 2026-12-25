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

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.vijayyaso.navgesture.R
import com.vijayyaso.navgesture.ui.theme.IconTint

@Composable
internal fun SetupScreen(model: AppModel, onOpen: (Screen) -> Unit) {
    val checklist = model.checklist
    val practice = rememberPracticeEntry(model)
    val onPractise = { onOpen(practice()) }
    SettingsGroup {
        NavigationRow(
            title = stringResource(R.string.wizard_title),
            supporting = stringResource(R.string.wizard_row_summary),
            tag = TestTags.ROW_PERMISSION_WIZARD,
            icon = GroupIcon(Icons.Filled.Lock, IconTint.BLUE),
        ) { onOpen(Screen.PERMISSION_WIZARD) }
    }
    SettingsGroup(title = stringResource(R.string.setup_group_required)) {
        SetupRows(checklist.required, model, onPractise)
    }
    SettingsGroup(
        title = stringResource(R.string.setup_group_recommended),
        footer = stringResource(
            if (model.diagnostics.navigationIntegrationAvailable) {
                R.string.setup_footer_hyperos
            } else {
                R.string.setup_footer
            },
        ),
    ) {
        SetupRows(checklist.recommended, model, onPractise)
    }
}
