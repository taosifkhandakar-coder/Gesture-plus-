package com.vijayyaso.navgesture.recents

/**
 * Pure-Kotlin parser for `dumpsys activity recents` across Android 11–16 and Xiaomi HyperOS.
 *
 * Strictly filters out legacy/closed tasks:
 * - When `Visible recent tasks` is present, only tasks listed in that section are retained
 *   (in the exact order reported by Android's recents stack).
 * - When `Visible recent tasks` is absent, entries with `hasTask=false` are discarded.
 * - Home, recents, assistant, dream, self, and excluded packages are always filtered out.
 * - Multiple separate tasks belonging to the same package remain distinct cards (deduplicated
 *   strictly by [ParsedRecentTask.taskId]).
 */
internal object RecentsDumpsysParser {

    data class ParsedRecentTask(
        val taskId: Int,
        val packageName: String,
        val componentName: String?,
        val lastActiveTime: Long,
    )

    private data class CandidateBlock(
        val task: ParsedRecentTask,
        val hasTaskFalse: Boolean,
    )

    private val RECENT_HEADER = Regex("""^\s*\*?\s*Recent(?:TaskInfo)?\s+#\d+.*""")
    private val ID_KEY = Regex("""\b(?:taskId|id)=(\d+)""")
    private val TASK_BRACE_ID = Regex("""Task\{[^}]*#(\d+)""")
    private val REAL_ACTIVITY = Regex("""\brealActivity=([A-Za-z0-9._/$]+)""")
    private val ORIG_ACTIVITY = Regex("""\borigActivity=([A-Za-z0-9._/$]+)""")
    private val CMP_VALUE = Regex("""\bcmp=([A-Za-z0-9._/$]+)""")
    private val AFFINITY_VALUE = Regex("""\baffinity=(?:\d+:)?([A-Za-z0-9._]+)""")
    private val BASE_PACKAGE = Regex("""\bpkg=([A-Za-z0-9._]+)""")
    private val LAST_ACTIVE_TIME = Regex("""\blastActiveTime=(\d+)""")
    private val HAS_TASK_FALSE = Regex("""\bhasTask=false\b""")
    private val IS_EXCLUDED_TYPE = Regex(
        """\bACTIVITY_TYPE_(?:HOME|RECENTS|ASSISTANT|DREAM)\b|\btype=(?:home|recents|assistant|dream)\b""",
    )
    private val SAFE_COMPONENT = Regex("""^[A-Za-z0-9._]+/[A-Za-z0-9._$]+$""")

    /**
     * Parses [output] line-by-line, keeping only active/visible recent tasks from newest to oldest.
     */
    fun parse(
        output: String,
        selfPackage: String,
        excludedPackages: Set<String>,
    ): List<ParsedRecentTask> {
        val candidatesById = LinkedHashMap<Int, CandidateBlock>()
        val visibleOrderedIds = mutableListOf<Int>()
        val visibleIdSet = HashSet<Int>()
        var sawVisibleSection = false

        var inRecentBlock = false
        var inVisibleSection = false
        var blockLines = mutableListOf<String>()

        fun flushRecentBlock() {
            if (!inRecentBlock || blockLines.isEmpty()) return
            parseBlock(blockLines, selfPackage, excludedPackages)?.let { candidate ->
                candidatesById.putIfAbsent(candidate.task.taskId, candidate)
            }
            blockLines = mutableListOf()
        }

        for (rawLine in output.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("ACTIVITY MANAGER ") && !trimmed.contains("RECENT TASKS", ignoreCase = true)) {
                flushRecentBlock()
                inRecentBlock = false
                inVisibleSection = false
                break
            }
            if (trimmed.startsWith("Visible recent tasks", ignoreCase = true)) {
                flushRecentBlock()
                inRecentBlock = false
                inVisibleSection = true
                sawVisibleSection = true
                continue
            }
            if (inVisibleSection) {
                if (trimmed.isEmpty()) continue
                if (!RECENT_HEADER.matches(rawLine) && !trimmed.startsWith("*")) {
                    // Any non-task header ends the Visible recent tasks list.
                    if (trimmed.endsWith(":") || trimmed.startsWith("ACTIVITY MANAGER ")) {
                        inVisibleSection = false
                        continue
                    }
                }
                val id = ID_KEY.find(rawLine)?.groupValues?.get(1)?.toIntOrNull()
                    ?: TASK_BRACE_ID.find(rawLine)?.groupValues?.get(1)?.toIntOrNull()
                if (id != null && id >= 0 && visibleIdSet.add(id)) {
                    visibleOrderedIds.add(id)
                }
                continue
            }
            if (RECENT_HEADER.matches(rawLine)) {
                flushRecentBlock()
                inRecentBlock = true
                blockLines.add(rawLine)
            } else if (inRecentBlock) {
                blockLines.add(rawLine)
            }
        }
        flushRecentBlock()

        return if (sawVisibleSection) {
            visibleOrderedIds.mapNotNull { id -> candidatesById[id]?.task }
        } else {
            candidatesById.values
                .filterNot { it.hasTaskFalse }
                .map { it.task }
        }
    }

    private fun parseBlock(
        lines: List<String>,
        selfPackage: String,
        excludedPackages: Set<String>,
    ): CandidateBlock? {
        val joined = lines.joinToString("\n")
        if (IS_EXCLUDED_TYPE.containsMatchIn(joined)) return null

        val headerLine = lines.firstOrNull().orEmpty()
        val taskId = ID_KEY.find(headerLine)?.groupValues?.get(1)?.toIntOrNull()
            ?: TASK_BRACE_ID.find(headerLine)?.groupValues?.get(1)?.toIntOrNull()
            ?: ID_KEY.find(joined)?.groupValues?.get(1)?.toIntOrNull()
            ?: return null

        if (taskId < 0) return null

        val rawComponent = REAL_ACTIVITY.find(joined)?.groupValues?.get(1)
            ?: ORIG_ACTIVITY.find(joined)?.groupValues?.get(1)
            ?: CMP_VALUE.find(joined)?.groupValues?.get(1)

        val validComponent = rawComponent?.takeIf { SAFE_COMPONENT.matches(it) }
        val packageName = validComponent?.substringBefore('/')
            ?: AFFINITY_VALUE.find(joined)?.groupValues?.get(1)
            ?: BASE_PACKAGE.find(joined)?.groupValues?.get(1)
            ?: return null

        if (packageName == selfPackage || packageName in excludedPackages) return null

        val hasTaskFalse = HAS_TASK_FALSE.containsMatchIn(joined)
        val lastActive = LAST_ACTIVE_TIME.find(joined)?.groupValues?.get(1)?.toLongOrNull() ?: 0L

        return CandidateBlock(
            task = ParsedRecentTask(
                taskId = taskId,
                packageName = packageName,
                componentName = validComponent,
                lastActiveTime = lastActive,
            ),
            hasTaskFalse = hasTaskFalse,
        )
    }
}
