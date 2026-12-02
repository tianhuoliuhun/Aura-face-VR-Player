package com.example.vr

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MediaFormatsLiveTest {

    @Test
    fun exo_onlyTrustsMpIsLive_neverDurationLeZero() {
        assertFalse(
            MediaFormats.shouldTreatAsLive(
                isExo = true,
                mpIsLive = false,
                durationMs = -1L,
                uriString = "https://cdn.example.com/video/720P.mp4?token=abc"
            )
        )
        assertTrue(
            MediaFormats.shouldTreatAsLive(
                isExo = true,
                mpIsLive = true,
                durationMs = -1L,
                uriString = "https://example.com/live/stream.m3u8"
            )
        )
    }

    @Test
    fun nonExo_doesNotMisclassifyKnownVodExtensionsAsLive() {
        for (ext in listOf("mp4", "mkv", "avi", "mov")) {
            assertFalse(
                "Expected .$ext not to be treated as live",
                MediaFormats.shouldTreatAsLive(
                    isExo = false,
                    mpIsLive = false,
                    durationMs = 0L,
                    uriString = "https://cdn.example.com/video/test.$ext?token=123"
                )
            )
        }
        assertTrue(
            MediaFormats.shouldTreatAsLive(
                isExo = false,
                mpIsLive = false,
                durationMs = 0L,
                uriString = "https://cdn.example.com/live/abc"
            )
        )
    }
}
