package com.example.vr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StereoMonoParallaxTest {

    @Test
    fun `EyeShiftSource fromId resolves all ids and falls back to GYRO`() {
        assertEquals(EyeShiftSource.GYRO, EyeShiftSource.fromId("gyro"))
        assertEquals(EyeShiftSource.FIXED_CENTER, EyeShiftSource.fromId("fixed_center"))
        assertEquals(EyeShiftSource.TOUCH, EyeShiftSource.fromId("touch"))
        assertEquals(EyeShiftSource.FACE, EyeShiftSource.fromId("face"))
        assertEquals(EyeShiftSource.GYRO, EyeShiftSource.fromId("unknown_id"))
        assertEquals(EyeShiftSource.GYRO, EyeShiftSource.fromId(null))
    }

    @Test
    fun `isActiveFor only activates for single-screen VR180 SBS video`() {
        assertTrue(
            StereoMonoParallaxMath.isActiveFor(
                enabled = true,
                projectionMode = ProjectionMode.VR_180,
                stereoMode = StereoMode.SBS,
                isSplitScreenVR = false,
                isVideoActive = true,
            ),
        )
        assertFalse(
            StereoMonoParallaxMath.isActiveFor(
                enabled = true,
                projectionMode = ProjectionMode.VR_180,
                stereoMode = StereoMode.SBS,
                isSplitScreenVR = true,
                isVideoActive = true,
            ),
        )
        assertFalse(
            StereoMonoParallaxMath.isActiveFor(
                enabled = true,
                projectionMode = ProjectionMode.VR_360,
                stereoMode = StereoMode.SBS,
                isSplitScreenVR = false,
                isVideoActive = true,
            ),
        )
        assertFalse(
            StereoMonoParallaxMath.isActiveFor(
                enabled = true,
                projectionMode = ProjectionMode.VR_180,
                stereoMode = StereoMode.MONO,
                isSplitScreenVR = false,
                isVideoActive = true,
            ),
        )
        assertFalse(
            StereoMonoParallaxMath.isActiveFor(
                enabled = true,
                projectionMode = ProjectionMode.VR_180,
                stereoMode = StereoMode.SBS,
                isSplitScreenVR = false,
                isVideoActive = false,
            ),
        )
    }

    @Test
    fun `mapGyroToEyeShift is symmetric around 0_5 and clamped to 0_1`() {
        assertEquals(0.5f, StereoMonoParallaxMath.mapGyroToEyeShift(0f), 1e-5f)
        val pos = StereoMonoParallaxMath.mapGyroToEyeShift(12f)
        val neg = StereoMonoParallaxMath.mapGyroToEyeShift(-12f)
        assertTrue(pos > 0.85f && pos <= 1.0f)
        assertEquals(1.0f - pos, neg, 1e-5f)
        assertEquals(0.5f, StereoMonoParallaxMath.mapGyroToEyeShift(Float.NaN), 1e-5f)
    }

    @Test
    fun `smoothEyeShift converges toward target and stays in 0_1`() {
        var cur = 0.5f
        repeat(40) {
            cur = StereoMonoParallaxMath.smoothEyeShift(cur, 1.0f, 0.15f)
        }
        assertTrue(cur > 0.99f && cur <= 1.0f)
    }

    @Test
    fun `ParallaxQuality fromId resolves tiers and defaults to HIGH`() {
        assertEquals(ParallaxQuality.STANDARD, ParallaxQuality.fromId("standard"))
        assertEquals(ParallaxQuality.HIGH, ParallaxQuality.fromId("high"))
        assertEquals(ParallaxQuality.ULTRA, ParallaxQuality.fromId("ultra"))
        assertEquals(ParallaxQuality.Q256, ParallaxQuality.fromId("q256"))
        assertEquals(ParallaxQuality.Q512, ParallaxQuality.fromId("q512"))
        assertEquals(ParallaxQuality.Q1024, ParallaxQuality.fromId("q1024"))
        assertEquals(ParallaxQuality.HIGH, ParallaxQuality.fromId("unknown"))
        assertEquals(ParallaxQuality.HIGH, ParallaxQuality.fromId(null))
        assertEquals(128, ParallaxQuality.HIGH.workSize / ParallaxQuality.HIGH.blockSize)
        assertEquals(160, ParallaxQuality.ULTRA.workSize / ParallaxQuality.ULTRA.blockSize)
        assertEquals(256, ParallaxQuality.Q256.workSize / ParallaxQuality.Q256.blockSize)
        assertEquals(512, ParallaxQuality.Q512.workSize / ParallaxQuality.Q512.blockSize)
        assertEquals(1024, ParallaxQuality.Q1024.workSize / ParallaxQuality.Q1024.blockSize)
    }
}
