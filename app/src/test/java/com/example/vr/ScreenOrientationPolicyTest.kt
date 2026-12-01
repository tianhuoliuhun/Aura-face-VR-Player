package com.example.vr

import android.content.pm.ActivityInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenOrientationPolicyTest {

    @Test
    fun modeCycle_and_fromId_workAsExpected() {
        assertEquals(ScreenOrientationMode.REVERSE_LANDSCAPE, ScreenOrientationMode.LANDSCAPE.next())
        assertEquals(ScreenOrientationMode.PORTRAIT, ScreenOrientationMode.REVERSE_LANDSCAPE.next())
        assertEquals(ScreenOrientationMode.AUTO, ScreenOrientationMode.PORTRAIT.next())
        assertEquals(ScreenOrientationMode.LOCKED, ScreenOrientationMode.AUTO.next())
        assertEquals(ScreenOrientationMode.LANDSCAPE, ScreenOrientationMode.LOCKED.next())

        assertEquals(ScreenOrientationMode.LANDSCAPE, ScreenOrientationMode.fromId(null))
        assertEquals(ScreenOrientationMode.LANDSCAPE, ScreenOrientationMode.fromId("unknown"))
        assertEquals(ScreenOrientationMode.REVERSE_LANDSCAPE, ScreenOrientationMode.fromId("reverse_landscape"))
        assertEquals(ScreenOrientationMode.PORTRAIT, ScreenOrientationMode.fromId("portrait"))
        assertEquals(ScreenOrientationMode.AUTO, ScreenOrientationMode.fromId("auto"))
        assertEquals(ScreenOrientationMode.LOCKED, ScreenOrientationMode.fromId("locked"))
    }

    @Test
    fun splitScreenVr_alwaysForcesLandscape() {
        val mode = ScreenOrientationPolicy.resolveEffectiveMode(
            userMode = ScreenOrientationMode.PORTRAIT,
            isSplitScreenVR = true,
            projectionMode = ProjectionMode.STANDARD,
            mediaWidth = 1080,
            mediaHeight = 1920,
            hasManualOverride = true
        )
        assertEquals(ScreenOrientationMode.LANDSCAPE, mode)
    }

    @Test
    fun autoMode_switchesToPortraitForVerticalStandardMedia_unlessPanoramaOrOverridden() {
        val vertical = ScreenOrientationPolicy.resolveEffectiveMode(
            userMode = ScreenOrientationMode.AUTO,
            isSplitScreenVR = false,
            projectionMode = ProjectionMode.STANDARD,
            mediaWidth = 1080,
            mediaHeight = 1920,
            hasManualOverride = false
        )
        assertEquals(ScreenOrientationMode.PORTRAIT, vertical)

        val pano = ScreenOrientationPolicy.resolveEffectiveMode(
            userMode = ScreenOrientationMode.AUTO,
            isSplitScreenVR = false,
            projectionMode = ProjectionMode.VR_360,
            mediaWidth = 1080,
            mediaHeight = 1920,
            hasManualOverride = false
        )
        assertEquals(ScreenOrientationMode.AUTO, pano)

        val overridden = ScreenOrientationPolicy.resolveEffectiveMode(
            userMode = ScreenOrientationMode.AUTO,
            isSplitScreenVR = false,
            projectionMode = ProjectionMode.STANDARD,
            mediaWidth = 1080,
            mediaHeight = 1920,
            hasManualOverride = true
        )
        assertEquals(ScreenOrientationMode.AUTO, overridden)
    }

    @Test
    fun multiWindow_and_largeScreenAuto_yieldUnspecified() {
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            ScreenOrientationPolicy.resolveRequestedOrientation(
                effectiveMode = ScreenOrientationMode.LANDSCAPE,
                isInMultiWindow = true,
                isLargeScreenSw600 = false
            )
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            ScreenOrientationPolicy.resolveRequestedOrientation(
                effectiveMode = ScreenOrientationMode.AUTO,
                isInMultiWindow = false,
                isLargeScreenSw600 = true
            )
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            ScreenOrientationPolicy.resolveRequestedOrientation(
                effectiveMode = ScreenOrientationMode.REVERSE_LANDSCAPE,
                isInMultiWindow = false,
                isLargeScreenSw600 = true
            )
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LOCKED,
            ScreenOrientationPolicy.resolveRequestedOrientation(
                effectiveMode = ScreenOrientationMode.LOCKED,
                isInMultiWindow = false,
                isLargeScreenSw600 = false
            )
        )
    }
}
