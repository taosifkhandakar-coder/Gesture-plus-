package com.vijayyaso.navgesture.recents

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HyperOsLockedAppsCodecTest {

    @Test fun `parses locked packages for user 0 and ignores other users`() {
        val raw = """[{"u":0,"pkgs":["com.whatsapp","com.openai.chatgpt"]},{"u":-100,"pkgs":["com.other"]}]"""
        val parsed = HyperOsLockedAppsCodec.parseLockedPackages(raw, userId = 0)
        assertEquals(setOf("com.whatsapp", "com.openai.chatgpt"), parsed)
    }

    @Test fun `returns null for absent or malformed payload`() {
        assertNull(HyperOsLockedAppsCodec.parseLockedPackages(null))
        assertNull(HyperOsLockedAppsCodec.parseLockedPackages(""))
        assertNull(HyperOsLockedAppsCodec.parseLockedPackages("null"))
        assertNull(HyperOsLockedAppsCodec.parseLockedPackages("{not-json"))
        assertNull(HyperOsLockedAppsCodec.updateLockedPackage("{not-json", "com.whatsapp", locked = true))
    }

    @Test fun `adds package without duplicating and preserves other users and fields`() {
        val raw = """[{"u":0,"pkgs":["com.whatsapp"],"extra":true},{"u":-100,"pkgs":["com.keep"]}]"""
        val updated = HyperOsLockedAppsCodec.updateLockedPackage(raw, "com.komi.store", locked = true, userId = 0)
        assertEquals(
            """[{"u":0,"pkgs":["com.whatsapp","com.komi.store"],"extra":true},{"u":-100,"pkgs":["com.keep"]}]""",
            updated,
        )
        val deduped = HyperOsLockedAppsCodec.updateLockedPackage(updated, "com.whatsapp", locked = true, userId = 0)
        assertEquals(updated, deduped)
    }

    @Test fun `removes package for user 0 while keeping other entries intact`() {
        val raw = """[{"u":0,"pkgs":["com.whatsapp","com.komi.store"]},{"u":-100,"pkgs":["com.whatsapp"]}]"""
        val updated = HyperOsLockedAppsCodec.updateLockedPackage(raw, "com.whatsapp", locked = false, userId = 0)
        assertEquals(
            """[{"u":0,"pkgs":["com.komi.store"]},{"u":-100,"pkgs":["com.whatsapp"]}]""",
            updated,
        )
    }

    @Test fun `creates user 0 entry when setting is initially null`() {
        val updated = HyperOsLockedAppsCodec.updateLockedPackage("null", "com.whatsapp", locked = true, userId = 0)
        assertEquals("""[{"u":0,"pkgs":["com.whatsapp"]}]""", updated)
    }

    @Test fun `rejects unsafe package names`() {
        val result = HyperOsLockedAppsCodec.updateLockedPackage("[]", "com.bad;rm -rf /", locked = true)
        assertNull(result)
        val valid = HyperOsLockedAppsCodec.updateLockedPackage("[]", "com.good.app_1", locked = true)
        assertTrue(valid != null && valid.contains("com.good.app_1"))
    }
}
