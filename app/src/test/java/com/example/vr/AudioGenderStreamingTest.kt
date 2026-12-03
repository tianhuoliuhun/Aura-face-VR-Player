package com.example.vr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AudioGenderStreamingTest {

    @Test
    fun `CrossWindowSpeakerMatcher matches same speaker across windows`() {
        val matcher = AudioGenderAnalyzer.CrossWindowSpeakerMatcher(similarityThreshold = 0.58f)
        val maleEmb1 = floatArrayOf(1.0f, 0.0f, 0.2f, 0.0f)
        val femaleEmb1 = floatArrayOf(0.0f, 1.0f, 0.0f, 0.2f)

        val gMale1 = matcher.assign(maleEmb1, AudioGenderAnalyzer.Gender.MALE)
        val gFemale1 = matcher.assign(femaleEmb1, AudioGenderAnalyzer.Gender.FEMALE)
        assertNotEquals(gMale1, gFemale1)

        // Window 2: reversed local speaker order, slightly perturbed embeddings
        val femaleEmb2 = floatArrayOf(0.05f, 0.98f, 0.0f, 0.18f)
        val maleEmb2 = floatArrayOf(0.97f, 0.04f, 0.22f, 0.0f)
        assertEquals(gFemale1, matcher.assign(femaleEmb2, AudioGenderAnalyzer.Gender.FEMALE))
        assertEquals(gMale1, matcher.assign(maleEmb2, AudioGenderAnalyzer.Gender.MALE))

        // Distinct third speaker
        val maleEmb3 = floatArrayOf(0.0f, 0.0f, 0.1f, 1.0f)
        val gMale3 = matcher.assign(maleEmb3, AudioGenderAnalyzer.Gender.MALE)
        assertNotEquals(gMale1, gMale3)
        assertNotEquals(gFemale1, gMale3)
    }

    @Test
    fun `CrossWindowSpeakerMatcher falls back to gender when embedding missing`() {
        val matcher = AudioGenderAnalyzer.CrossWindowSpeakerMatcher()
        val g0 = matcher.assign(null, AudioGenderAnalyzer.Gender.MALE)
        val g1 = matcher.assign(null, AudioGenderAnalyzer.Gender.FEMALE)
        assertEquals(g0, matcher.assign(null, AudioGenderAnalyzer.Gender.MALE))
        assertEquals(g1, matcher.assign(null, AudioGenderAnalyzer.Gender.FEMALE))
    }
}
