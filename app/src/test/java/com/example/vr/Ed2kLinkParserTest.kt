package com.example.vr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ed2kLinkParserTest {

    @Test
    fun parse_validFileLinkWithHttpSource() {
        val raw = "ed2k://|file|Sample%20VR180.mp4|1073741824|0123456789abcdef0123456789abcdef|s=https://cdn.example.com/sample.mp4|/"
        assertTrue(Ed2kLinkParser.isEd2kUri(raw))
        val parsed = Ed2kLinkParser.parse(raw)
        assertNotNull(parsed)
        assertEquals("Sample VR180.mp4", parsed!!.fileName)
        assertEquals(1073741824L, parsed.fileSize)
        assertEquals("0123456789ABCDEF0123456789ABCDEF", parsed.md4Hash)
        assertEquals(listOf("https://cdn.example.com/sample.mp4"), parsed.httpSources)
    }

    @Test
    fun parse_validLinkWithoutHttpSource() {
        val raw = "ed2k://|file|movie.mkv|52428800|ABCDEF0123456789ABCDEF0123456789|/"
        val parsed = Ed2kLinkParser.parse(raw)
        assertNotNull(parsed)
        assertEquals("movie.mkv", parsed!!.fileName)
        assertTrue(parsed.httpSources.isEmpty())
    }

    @Test
    fun parse_rejectsInvalidHashOrScheme() {
        assertFalse(Ed2kLinkParser.isEd2kUri("magnet:?xt=urn:btih:123"))
        assertNull(Ed2kLinkParser.parse("ed2k://|file|bad.mp4|100|not_a_md4|/"))
        assertNull(Ed2kLinkParser.parse("ed2k://|server|1.2.3.4|4661|/"))
    }

    @Test
    fun extractFromText_findsEd2kInsideMessage() {
        val msg = "分享给你 ed2k://|file|demo.mp4|2048|0123456789ABCDEF0123456789ABCDEF|/ 快来看"
        assertEquals(
            "ed2k://|file|demo.mp4|2048|0123456789ABCDEF0123456789ABCDEF|/",
            Ed2kLinkParser.extractFromText(msg)
        )
    }
}
