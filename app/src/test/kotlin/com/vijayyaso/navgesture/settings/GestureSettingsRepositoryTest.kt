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

package com.vijayyaso.navgesture.settings

import com.vijayyaso.navgesture.FilesContext
import com.vijayyaso.navgesture.MemoryDataStore
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GestureSettingsRepositoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `two concurrent updates of different fields both land`() = runBlocking {
        val repository = GestureSettingsRepository(FilesContext(folder.root), MemoryDataStore())

        coroutineScope {
            launch { repository.update { it.copy(edgeWidthDp = 40f) } }
            launch { repository.update { it.copy(hapticFeedbackEnabled = false) } }
        }

        val stored = repository.read()
        assertEquals(40f, stored.edgeWidthDp)
        assertFalse(stored.hapticFeedbackEnabled)
    }

    @Test
    fun `side edge trim and bottom hold action persist across reads`() = runBlocking {
        val repository = GestureSettingsRepository(FilesContext(folder.root), MemoryDataStore())

        repository.update {
            it.copy(
                sideEdgeTrim = com.vijayyaso.navgesture.gesture.SideEdgeTrim.BOTTOM,
                bottomHoldAction = com.vijayyaso.navgesture.gesture.BottomHoldAction.GOOGLE_ASSISTANT,
            )
        }

        val stored = repository.read()
        assertEquals(com.vijayyaso.navgesture.gesture.SideEdgeTrim.BOTTOM, stored.sideEdgeTrim)
        assertEquals(com.vijayyaso.navgesture.gesture.BottomHoldAction.GOOGLE_ASSISTANT, stored.bottomHoldAction)
        assertEquals(
            com.vijayyaso.navgesture.gesture.SideEdgeTrim.BOTH,
            com.vijayyaso.navgesture.gesture.SideEdgeTrim.decode("invalid"),
        )
        assertEquals(
            com.vijayyaso.navgesture.gesture.BottomHoldAction.CIRCLE_TO_SEARCH,
            com.vijayyaso.navgesture.gesture.BottomHoldAction.decode("invalid"),
        )
    }
}
