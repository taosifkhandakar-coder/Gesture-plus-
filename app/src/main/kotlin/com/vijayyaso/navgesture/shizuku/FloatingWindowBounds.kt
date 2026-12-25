package com.vijayyaso.navgesture.shizuku

/**
 * Pure bounds math and task-ID line matchers for Shizuku floating-window launches.
 *
 * Portrait/flexible apps use a 0.625 : 1 (5 : 8) width-to-height ratio.
 * Landscape-only apps (e.g. Clash of Clans) retain the inverse 1.6 : 1 (8 : 5) ratio.
 * On a landscape screen, height is capped at 88% so the floating chrome and bottom handle stay
 * visible and HyperOS accepts the resize cleanly.
 */
internal object FloatingWindowBounds {

    private val TASK_ID_REGEX = Regex("""Task(?:Record)?\{[^\n]*?#(\d+)""")
    private const val LANDSCAPE_MAX_HEIGHT_PERCENT = 88
    private const val LANDSCAPE_MAX_WIDTH_PERCENT = 82

    data class RectPx(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    ) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    fun compute(
        screenWidth: Int,
        screenHeight: Int,
        landscapeOnlyApp: Boolean = false,
    ): RectPx {
        val screenIsLandscape = screenWidth > screenHeight
        val fw: Int
        val fh: Int

        if (landscapeOnlyApp) {
            if (screenIsLandscape) {
                val maxH = screenHeight * LANDSCAPE_MAX_HEIGHT_PERCENT / 100
                var w = screenWidth * LANDSCAPE_MAX_WIDTH_PERCENT / 100
                var h = w * 5 / 8
                if (h > maxH) {
                    h = maxH
                    w = h * 8 / 5
                }
                fw = w
                fh = h
            } else {
                var w = screenWidth * 98 / 100
                var h = w * 5 / 8
                val maxH = screenHeight * LANDSCAPE_MAX_HEIGHT_PERCENT / 100
                if (h > maxH) {
                    h = maxH
                    w = h * 8 / 5
                }
                fw = w
                fh = h
            }
        } else {
            if (screenIsLandscape) {
                val maxH = screenHeight * LANDSCAPE_MAX_HEIGHT_PERCENT / 100
                var h = maxH
                var w = h * 5 / 8
                val maxW = screenWidth * 98 / 100
                if (w > maxW) {
                    w = maxW
                    h = w * 8 / 5
                }
                fw = w
                fh = h
            } else {
                var w = screenWidth * 98 / 100
                var h = w * 8 / 5
                if (h > screenHeight) {
                    h = screenHeight
                    w = h * 5 / 8
                }
                fw = w
                fh = h
            }
        }

        val left = (screenWidth - fw) / 2
        val top = (screenHeight - fh) / 2
        return RectPx(
            left = left,
            top = top,
            right = left + fw,
            bottom = top + fh,
        )
    }

    fun packageRegex(packageName: String): Regex =
        Regex("""(?<![A-Za-z0-9._])${Regex.escape(packageName)}(?:/|\s|:|\}|$)""")

    fun findTaskId(lines: Sequence<String>, packageName: String): Int? {
        if (packageName.isBlank()) return null
        val pkgRegex = packageRegex(packageName)
        var currentTaskId: Int? = null
        for (line in lines) {
            val taskMatch = TASK_ID_REGEX.find(line)
            if (taskMatch != null) {
                currentTaskId = taskMatch.groupValues[1].toIntOrNull()
            }
            if (currentTaskId != null && pkgRegex.containsMatchIn(line)) {
                return currentTaskId
            }
        }
        return null
    }

    /**
     * Finds a task ID for [packageName] only if that task is currently in freeform mode,
     * so rotation sync never resizes a fullscreen task.
     */
    fun findFreeformTaskId(lines: Sequence<String>, packageName: String): Int? {
        if (packageName.isBlank()) return null
        val pkgRegex = packageRegex(packageName)
        var currentTaskId: Int? = null
        var currentIsFreeform = false
        var currentMatchesPkg = false

        for (line in lines) {
            val taskMatch = TASK_ID_REGEX.find(line)
            if (taskMatch != null) {
                if (currentTaskId != null && currentIsFreeform && currentMatchesPkg) {
                    return currentTaskId
                }
                currentTaskId = taskMatch.groupValues[1].toIntOrNull()
                currentIsFreeform = lineIsFreeform(line)
                currentMatchesPkg = pkgRegex.containsMatchIn(line)
                continue
            }
            if (currentTaskId != null) {
                if (!currentIsFreeform && lineIsFreeform(line)) currentIsFreeform = true
                if (!currentMatchesPkg && pkgRegex.containsMatchIn(line)) currentMatchesPkg = true
                if (currentIsFreeform && currentMatchesPkg) return currentTaskId
            }
        }
        return if (currentTaskId != null && currentIsFreeform && currentMatchesPkg) currentTaskId else null
    }

    private fun lineIsFreeform(line: String): Boolean =
        line.contains("mode=freeform", ignoreCase = true) ||
            line.contains("mWindowingMode=freeform", ignoreCase = true) ||
            line.contains("windowingMode=5", ignoreCase = true)
}
