package com.lattice.app

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageBundleTest {
    private val files = mapOf("wall.jpg" to "J", "css/a.css" to "b{background:url(p.png)}", "css/p.png" to "P")

    @Test fun aPagesOwnFilesGoInAndItStaysOffTheNetwork() {
        val asked = ArrayList<String>()
        val out = runBlocking {
            PageBundle.bundle("<!doctype html><head><link href='css/a.css'></head><img src=\"./wall.jpg\"><img src='../x.png'><img src='https://e.com/y.png'>") {
                asked.add(it); files[it]?.toByteArray()
            }
        }
        assertTrue(out.startsWith("<!doctype html>" + PageBundle.POLICY + "<head>"))
        assertTrue("data:image/jpeg;base64,Sg==" in out)
        assertTrue("data:text/css;base64," in out)
        assertEquals(listOf("css/a.css", "css/p.png", "wall.jpg"), asked)
        assertTrue("'../x.png'" in out && "'https://e.com/y.png'" in out)
        assertFalse("wall.jpg" in out)
    }

    @Test fun aHeadInACommentDoesNotMoveThePolicy() {
        val page = "<!-- <head> --><script>x()</script>"
        assertEquals("<!doctype html>" + PageBundle.POLICY + page, runBlocking { PageBundle.bundle(page) { null } })
    }

    @Test fun stylesheetsThatNameEachOtherEnd() {
        val css = mapOf("a.css" to "@import 'b.css';", "b.css" to "@import 'a.css';")
        val asked = ArrayList<String>()
        runBlocking { PageBundle.bundle("<link href='a.css'>") { asked.add(it); css[it]?.toByteArray() } }
        assertEquals(listOf("a.css", "b.css"), asked)
    }

    @Test(expected = PageBundle.TooBig::class) fun aNameRepeatedManyTimesIsRefused() {
        val big = ByteArray(1024 * 1024)
        runBlocking { PageBundle.bundle("<img src='a.png'>".repeat(40)) { big } }
    }
}
