package com.lattice.app

import com.lattice.app.lx.ThemeSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeSpecTest {
    @Suppress("UNCHECKED_CAST")
    private fun sample(): Map<String, Any?> {
        val text = javaClass.classLoader!!.getResourceAsStream("theme-sample.json")!!.readBytes().toString(Charsets.UTF_8)
        return MiniJson.parse(text) as Map<String, Any?>
    }

    @Test fun readsTheDesksFile() {
        val t = ThemeSpec.parse(sample() + ("rev" to 1765215720L))
        assertEquals(1765215720L, t.rev)
        assertEquals(0xFFFE987F.toInt(), t.color("accent"))
        assertEquals(0xFFF04984.toInt(), t.color("wallpaper3"))
        assertEquals(0xFFE60000.toInt(), t.color("warn"))
        assertEquals(0.74f, t.ink2, 1e-6f)
        assertEquals("Geist", t.faceText)
        assertEquals("Geist Mono", t.faceCode)
        assertEquals(1.44f, t.role("title").size, 1e-6f)
        assertEquals(600, t.role("title").weight)
        assertTrue(t.role("label").caps)
        assertEquals("data", t.role("data").face)
        assertEquals(1.3f, t.field.areaRadius, 1e-6f)
        assertEquals(0.78f, t.bubble.max, 1e-6f)
        assertEquals(1.25f, t.chat.turnGap, 1e-6f)
    }

    @Test fun missingMembersFallBackOneByOne() {
        val t = ThemeSpec.parse(mapOf("color" to mapOf("accent" to "#112233")))
        assertEquals(0xFF112233.toInt(), t.color("accent"))
        // Every other colour keeps its own default.
        assertEquals(ThemeSpec.DEFAULT_COLORS["ink"], t.color("ink"))
        assertEquals(ThemeSpec.DEFAULT.bubble, t.bubble)
        assertEquals(ThemeSpec.DEFAULT_ROLES["body"], t.role("body"))
    }

    @Test fun malformedMembersFallBackAlone() {
        val t = ThemeSpec.parse(mapOf(
            "color" to mapOf("accent" to "coral", "ink" to "#abc", "ok" to 7L, "caution" to "#cad53b"),
            "type" to mapOf("ink2" to "lots", "ink3" to 0.5, "roles" to mapOf(
                "body" to mapOf("size" to "big", "weight" to "medium"),
                "title" to "nope",
            )),
            "bubble" to mapOf("fill" to 7.0, "max" to 0.6),
            "chat" to listOf(1, 2),
        ))
        assertEquals(ThemeSpec.DEFAULT_COLORS["accent"], t.color("accent"))
        assertEquals(ThemeSpec.DEFAULT_COLORS["ink"], t.color("ink"))
        assertEquals(ThemeSpec.DEFAULT_COLORS["ok"], t.color("ok"))
        assertEquals(0xFFCAD53B.toInt(), t.color("caution"))
        assertEquals(0.74f, t.ink2, 1e-6f)
        assertEquals(0.5f, t.ink3, 1e-6f)
        assertEquals(1f, t.role("body").size, 1e-6f)          // bad size: default for that member only
        assertEquals(500, t.role("body").weight)              // good weight kept
        assertEquals(ThemeSpec.DEFAULT_ROLES["title"], t.role("title"))
        assertEquals(ThemeSpec.DEFAULT.bubble.fill, t.bubble.fill, 1e-6f)   // out of range
        assertEquals(0.6f, t.bubble.max, 1e-6f)
        assertEquals(ThemeSpec.DEFAULT.chat, t.chat)
    }

    @Test fun unknownMembersAndRolesAreHarmless() {
        val t = ThemeSpec.parse(mapOf("t" to "theme", "mystery" to 1L, "type" to mapOf("roles" to mapOf("whisper" to mapOf("size" to 0.6)))))
        assertEquals(0.6f, t.role("whisper").size, 1e-6f)
        assertEquals(ThemeSpec.DEFAULT_ROLES["body"], t.role("body"))
    }

    @Test fun colours() {
        assertEquals(0xFF070000.toInt(), ThemeSpec.parseColor("#070000"))
        assertEquals(0x80FFFFFF.toInt(), ThemeSpec.parseColor("#80ffffff"))
        assertNull(ThemeSpec.parseColor("070000"))
        assertNull(ThemeSpec.parseColor("#07000"))
        assertNull(ThemeSpec.parseColor("#zz0000"))
    }

    @Test fun onlyGeistIsBundled() {
        assertTrue(ThemeSpec.bundledText("Geist"))
        assertFalse(ThemeSpec.bundledText("Inter"))
        assertTrue(ThemeSpec.bundledCode("Geist Mono"))
        val t = ThemeSpec.parse(mapOf("type" to mapOf("faceText" to "Inter")))
        assertEquals("Inter", t.faceText)  // kept as told; the renderer falls back
    }

    @Test fun survivesTheCborRoundTripItIsPersistedAs() {
        val m = sample()
        val back = CborLite.decodeMap(CborLite.encode(m))
        assertEquals(ThemeSpec.parse(m), ThemeSpec.parse(back))
    }
}
