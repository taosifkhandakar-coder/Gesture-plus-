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

/** Read by the e2e suites as resource ids, so renaming one breaks a suite. */
internal object TestTags {
    const val NAV_BACK = "nav_back"
    const val SERVICE_STATUS = "service_status"
    const val ROW_SETUP = "row_setup"
    const val ROW_APP_SWITCHING = "row_app_switching"
    const val ROW_FAVOURITE_APPS = "row_favourite_apps"
    const val APP_SEARCH = "app_search"
    const val ROW_LEFT_CORNER = "row_left_corner"
    const val ROW_RIGHT_CORNER = "row_right_corner"
    const val ROW_LEFT_EDGE = "row_left_edge"
    const val ROW_RIGHT_EDGE = "row_right_edge"
    const val ROW_BOTTOM_EDGE = "row_bottom_edge"
    const val SWITCH_SPLIT_LEFT = "switch_split_left"
    const val SWITCH_SPLIT_RIGHT = "switch_split_right"
    const val SLIDER_LONG_SWIPE = "slider_long_swipe"
    const val SLIDER_WAIT = "slider_wait"
    const val SLIDER_SIDE_EDGE_HEIGHT = "slider_side_edge_height"
    const val WARNING_NO_HOME = "warning_no_home"
    const val WARNING_NO_BACK = "warning_no_back"
    const val ROW_BANK_APPS = "row_bank_apps"
    const val BANK_APPS_COPY = "bank_apps_copy"
    const val ROW_CIRCLE_TO_SEARCH = "row_circle_to_search"
    const val ROW_UPDATES = "row_updates"
    const val ROW_GESTURE_SETTINGS = "row_gesture_settings"
    const val ROW_TROUBLESHOOTING = "row_troubleshooting"
    const val ROW_ABOUT = "row_about"
    const val ROW_CREDITS = "row_credits"
    const val ROW_CREDIT_HYPERGESTURE = "row_credit_hypergesture"
    const val ROW_REPORT_BUG = "row_report_bug"
    const val ROW_REQUEST_FEATURE = "row_request_feature"
    const val ROW_EMAIL_DEVELOPER = "row_email_developer"
    const val ROW_SUPPORT = "row_support"
    const val SWITCH_EDGE_APP_LIST = "switch_edge_app_list"
    const val SWITCH_ADAPTIVE_SPEED = "switch_adaptive_speed"
    const val SWITCH_SWAP_APP_LISTS = "switch_swap_app_lists"
    const val EDGE_AREA_OVERLAY = "edge_area_overlay"
    const val EDGE_AREA_ADJUST = "edge_area_adjust"
    const val EDGE_AREA_VALUE = "edge_area_value"
    const val EDGE_AREA_HEIGHT_VALUE = "edge_area_height_value"
    const val SWITCH_CIRCLE_TO_SEARCH = "switch_circle_to_search"
    const val SWITCH_LANDSCAPE_CONFIRM = "switch_landscape_confirm"
    const val USAGE_ACCESS = "usage_access"
    const val DIAG_CIRCLE_TO_SEARCH_FAILURE = "diag_circle_to_search_failure"
    const val DIAG_COPY = "diag_copy"
    const val SCREEN_UPDATES = "screen_updates"
    const val STATUS_TURN_ON = "status_turn_on"
    const val STATUS_SWITCH = "status_switch"
    const val STATUS_BAR_STUCK = "status_bar_stuck"
    const val STATUS_OPEN_NAVIGATION = "status_open_navigation"
    const val GESTURE_BAR_STUCK = "gesture_bar_stuck"
    const val GESTURE_BAR_OPEN_NAVIGATION = "gesture_bar_open_navigation"
    const val GESTURE_BAR_COPY = "gesture_bar_copy"
    const val DISCLOSURE_AGREE = "disclosure_agree"
    const val DISCLOSURE_NOT_NOW = "disclosure_not_now"
    const val SWITCH_UPDATE_CHECK = "switch_update_check"
    const val UPDATE_STATUS = "update_status"
    const val UPDATE_CHECK_NOW = "update_check_now"
    const val UPDATE_INSTALL = "update_install"
    const val UPDATE_ALLOW_INSTALLS = "update_allow_installs"
    const val RUNTIME_SHORTCUTS_HINT = "runtime_shortcuts_hint"
    const val RUNTIME_SHORTCUTS_COPY = "runtime_shortcuts_copy"
    const val ROW_DEMO = "row_demo"
    const val DEMO_PHONE = "demo_phone"
    const val DEMO_STEP = "demo_step"
    const val DEMO_SKIP = "demo_skip"
    const val DEMO_SKIP_STEP = "demo_skip_step"
    const val DEMO_DONE = "demo_done"
    const val PRACTICE_PAGE = "practice_page"
    const val PRACTICE_STEP = "practice_step"
    const val PRACTICE_RESULT = "practice_result"
    const val PRACTICE_WAITING = "practice_waiting"
    const val PRACTICE_PAUSED = "practice_paused"
    const val PRACTICE_CLOSE = "practice_close"
    const val PRACTICE_SKIP_STEP = "practice_skip_step"
    const val SETUP_PRACTISE = "setup_practise"
    const val ROW_PERMISSION_WIZARD = "row_permission_wizard"
    const val WIZARD_CONTINUE = "wizard_continue"
    const val WIZARD_SKIP = "wizard_skip"

    fun listStyle(style: com.vijayyaso.navgesture.gesture.AppListStyle): String =
        "list_style_${style.name.lowercase()}"

    fun bottomHoldAction(action: com.vijayyaso.navgesture.gesture.BottomHoldAction): String =
        "bottom_hold_${action.name.lowercase()}"

    fun sideEdgeTrim(trim: com.vijayyaso.navgesture.gesture.SideEdgeTrim): String =
        "side_edge_trim_${trim.name.lowercase()}"

    /**
     * A swipe's row on its edge page, named by its storage key: `row_slot_left_whole_short`,
     * `row_slot_left_top_long`, `row_slot_left_whole_wait`.
     */
    fun slotRow(slot: com.vijayyaso.navgesture.gesture.SlotId.Edge): String =
        "row_" + com.vijayyaso.navgesture.gesture.SwipeSlots.keyOf(slot)

    /** An app's header in the corner picker's App shortcuts card. */
    fun cornerApp(packageName: String): String = "corner_app_$packageName"

    /** One app shortcut row in the corner picker. */
    fun cornerShortcut(packageName: String, shortcutId: String): String =
        "corner_shortcut_$packageName/$shortcutId"
}
