package com.vijayyaso.navgesture.recents

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentsDumpsysParserTest {

    @Test fun `preserves multiple separate tasks from the same package`() {
        val dump = """
            ACTIVITY MANAGER RECENT TASKS (dumpsys activity recents)
              * Recent #0: Task{a1b2c3 #215 type=standard A=10123:com.android.chrome U=0 visible=true mode=fullscreen}
                realActivity=com.android.chrome/org.chromium.chrome.browser.ChromeTabbedActivity
                lastActiveTime=999000
              * Recent #1: Task{d4e5f6 #214 type=standard A=10123:com.android.chrome U=0 visible=false mode=fullscreen}
                realActivity=com.android.chrome/org.chromium.chrome.browser.multiwindow.MultiInstanceChromeTabbedActivity
                lastActiveTime=998000
              * Recent #2: Task{123456 #213 type=standard A=10155:com.whatsapp U=0 visible=false}
                origActivity=com.whatsapp/.HomeActivity
                lastActiveTime=997000
        """.trimIndent()

        val parsed = RecentsDumpsysParser.parse(dump, "com.vijayyaso.navgesture", emptySet())
        assertEquals(3, parsed.size)
        assertEquals(listOf(215, 214, 213), parsed.map { it.taskId })
        assertEquals("com.android.chrome", parsed[0].packageName)
        assertEquals("com.android.chrome", parsed[1].packageName)
        assertEquals("com.whatsapp", parsed[2].packageName)
    }

    @Test fun `filters self, home launcher, and excluded packages and stops at visible section`() {
        val dump = """
            ACTIVITY MANAGER RECENT TASKS (dumpsys activity recents)
              * Recent #0: Task{aaa #10 type=home A=10001:ginlemon.flowerfree}
                ACTIVITY_TYPE_HOME
                realActivity=ginlemon.flowerfree/.HomeScreen
              * Recent #1: Task{bbb #11 type=standard}
                realActivity=com.vijayyaso.navgesture/.ui.MainActivity
              * Recent #2: Task{ccc #12 type=standard}
                realActivity=com.android.systemui/.recents.RecentsActivity
              * Recent #3: Task{ddd #13 type=standard}
                realActivity=com.openai.chatgpt/.MainActivity
                hasTask=false
            Visible recent tasks (most recent first):
              * RecentTaskInfo #0: id=13 cmp=com.openai.chatgpt/.MainActivity
        """.trimIndent()

        val parsed = RecentsDumpsysParser.parse(
            output = dump,
            selfPackage = "com.vijayyaso.navgesture",
            excludedPackages = setOf("com.android.systemui"),
        )
        assertEquals(1, parsed.size)
        assertEquals(13, parsed[0].taskId)
        assertEquals("com.openai.chatgpt", parsed[0].packageName)
    }

    @Test fun `handles RecentTaskInfo format and does not cap at eight tasks`() {
        val dump = buildString {
            appendLine("ACTIVITY MANAGER RECENT TASKS (dumpsys activity recents)")
            for (i in 0 until 12) {
                appendLine("  * RecentTaskInfo #$i: id=${500 - i} userId=0 hasTask=true baseIntent={cmp=com.example.app$i/.MainActivity}")
            }
        }
        val parsed = RecentsDumpsysParser.parse(dump, "com.vijayyaso.navgesture", emptySet())
        assertEquals(12, parsed.size)
        assertEquals(500, parsed.first().taskId)
        assertEquals(489, parsed.last().taskId)
        assertTrue(parsed.all { it.componentName != null })
    }

    @Test fun `drops legacy closed tasks not listed in visible recent tasks`() {
        val dump = """
            ACTIVITY MANAGER RECENT TASKS (dumpsys activity recents)
              * Recent #0: Task{111 #101 type=standard}
                realActivity=com.whatsapp/.HomeActivity
                hasTask=true
              * Recent #1: Task{222 #102 type=standard}
                realActivity=com.legacy.closed/.MainActivity
                hasTask=false
              * Recent #2: Task{333 #103 type=standard}
                realActivity=com.old.ghost/.MainActivity
                hasTask=true
              * Recent #3: Task{444 #104 type=standard}
                realActivity=com.google.android.youtube/.HomeActivity
                hasTask=true
            Visible recent tasks (most recent first):
              * RecentTaskInfo #0: id=104 cmp=com.google.android.youtube/.HomeActivity
              * RecentTaskInfo #1: id=101 cmp=com.whatsapp/.HomeActivity
        """.trimIndent()

        val parsed = RecentsDumpsysParser.parse(dump, "com.vijayyaso.navgesture", emptySet())
        assertEquals(listOf(104, 101), parsed.map { it.taskId })
        assertEquals(listOf("com.google.android.youtube", "com.whatsapp"), parsed.map { it.packageName })
    }

    @Test fun `drops hasTask=false when visible recent tasks section is absent`() {
        val dump = """
            ACTIVITY MANAGER RECENT TASKS (dumpsys activity recents)
              * Recent #0: Task{111 #201 type=standard}
                realActivity=com.whatsapp/.HomeActivity
                hasTask=true
              * Recent #1: Task{222 #202 type=standard}
                realActivity=com.closed.app/.MainActivity
                hasTask=false
        """.trimIndent()

        val parsed = RecentsDumpsysParser.parse(dump, "com.vijayyaso.navgesture", emptySet())
        assertEquals(listOf(201), parsed.map { it.taskId })
    }
}
