package com.example.vr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TinyAsrSegmentRecognizerTest {

    @Test
    fun resolveLangCode_matchesExactPrefixOrFirst() {
        val langs = listOf("zh-Hans", "zh-Hant")
        assertEquals("zh-Hans", TinyAsrSegmentRecognizer.resolveLangCode("zh", langs))
        assertEquals("zh-Hant", TinyAsrSegmentRecognizer.resolveLangCode("zh-hant", langs))
        assertEquals("zh-Hans", TinyAsrSegmentRecognizer.resolveLangCode("en", langs))
    }

    @Test
    fun isCjkLang_detectsExpectedCodes() {
        assertTrue(TinyAsrSegmentRecognizer.isCjkLang("zh-Hans"))
        assertTrue(TinyAsrSegmentRecognizer.isCjkLang("ja"))
        assertTrue(TinyAsrSegmentRecognizer.isCjkLang("yue"))
    }

    @Test
    fun extractTextFromJson_handlesEmptyAndInvalid() {
        assertEquals("", TinyAsrSegmentRecognizer.extractTextFromJson(""))
        assertEquals("", TinyAsrSegmentRecognizer.extractTextFromJson("[]"))
        assertEquals("", TinyAsrSegmentRecognizer.extractTextFromJson("not-json"))
    }

    @Test
    fun padTrailingSilence_appendsZeroSamples() {
        val src = floatArrayOf(0.5f, -0.5f)
        val out = TinyAsrSegmentRecognizer.padTrailingSilence(src, 4)
        assertEquals(6, out.size)
        assertEquals(0.5f, out[0], 1e-6f)
        assertEquals(-0.5f, out[1], 1e-6f)
        assertEquals(0f, out[5], 1e-6f)
    }
}
