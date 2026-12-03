package com.example.vr

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class MosaicDetectorTest {

    private fun putRgb(buf: ByteBuffer, w: Int, x: Int, y: Int, v: Int) {
        val i = (y * w + x) * 4
        val b = v.coerceIn(0, 255).toByte()
        buf.put(i, b)
        buf.put(i + 1, b)
        buf.put(i + 2, b)
        buf.put(i + 3, 255.toByte())
    }

    @Test
    fun `detectGridAndRle ignores smooth gradient and sharp diagonal lines`() {
        val w = VRGLMosaicDetector.DETECT_W
        val h = VRGLMosaicDetector.DETECT_H
        val buf = ByteBuffer.allocateDirect(w * h * 4)

        // Smooth skin/sky gradient + sharp 1px diagonal pattern
        for (y in 0 until h) {
            for (x in 0 until w) {
                val base = (x + y) / 2
                val sharp = if ((x + y) % 2 == 0 && x < 60) 40 else 0
                putRgb(buf, w, x, y, base + sharp)
            }
        }
        assertNull(VRGLMosaicDetector.detectGridAndRle(buf, w, h))
    }

    @Test
    fun `detectGridAndRle locates 4x4 mosaic patch in center`() {
        val w = VRGLMosaicDetector.DETECT_W
        val h = VRGLMosaicDetector.DETECT_H
        val buf = ByteBuffer.allocateDirect(w * h * 4)

        // Smooth background everywhere
        for (y in 0 until h) {
            for (x in 0 until w) {
                putRgb(buf, w, x, y, 80 + (x / 4))
            }
        }
        // Place an 8x8-pixel mosaic patch in [112..208, 112..208] inside 320x320
        val block = 8
        for (y in 112 until 208) {
            for (x in 112 until 208) {
                val bx = (x - 112) / block
                val by = (y - 112) / block
                val v = if ((bx + by) % 2 == 0) 40 else 200
                putRgb(buf, w, x, y, v)
            }
        }

        val rect = VRGLMosaicDetector.detectGridAndRle(buf, w, h)
        assertNotNull(rect)
        rect!!
        // Should tightly cover [112/320=0.35, 112/320=0.35] .. [208/320=0.65, 208/320=0.65]
        assertTrue("u0=${rect[0]}", rect[0] in 0.28f..0.42f)
        assertTrue("v0=${rect[1]}", rect[1] in 0.28f..0.42f)
        assertTrue("u1=${rect[2]}", rect[2] in 0.58f..0.72f)
        assertTrue("v1=${rect[3]}", rect[3] in 0.58f..0.72f)
    }
}
