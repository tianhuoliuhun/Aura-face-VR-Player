package com.example.vr

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class VRSensorMathTest {

    private fun mulMat4(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(16)
        for (col in 0..3) {
            for (row in 0..3) {
                var sum = 0f
                for (k in 0..3) {
                    sum += a[k * 4 + row] * b[col * 4 + k]
                }
                out[col * 4 + row] = sum
            }
        }
        return out
    }

    private fun rotateY(deg: Float): FloatArray {
        val rad = Math.toRadians(deg.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        return floatArrayOf(
            c, 0f, -s, 0f,
            0f, 1f, 0f, 0f,
            s, 0f, c, 0f,
            0f, 0f, 0f, 1f,
        )
    }

    private fun rotateX(deg: Float): FloatArray {
        val rad = Math.toRadians(deg.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        return floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, c, s, 0f,
            0f, -s, c, 0f,
            0f, 0f, 0f, 1f,
        )
    }

    @Test
    fun `upright device facing north maps to identity in OpenGL`() {
        // SensorManager row-major: East=(1,0,0), North=(0,0,-1), Up=(0,1,0)
        val remapped = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 0f, -1f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 0f, 1f,
        )
        val gl = FloatArray(16)
        VRSensorMath.androidWorldToGl(remapped, gl)

        assertEquals(1f, gl[0], 1e-5f)
        assertEquals(1f, gl[5], 1e-5f)
        assertEquals(1f, gl[10], 1e-5f)
        assertEquals(0f, VRSensorMath.extractGlYawDeg(gl), 1e-4f)
        assertEquals(0f, VRSensorMath.extractGlPitchDeg(gl), 1e-4f)
    }

    @Test
    fun `recenter facing east zeroes yaw while keeping horizon strictly level`() {
        // 设备直立朝东：East=(0,0,-1), North=(-1,0,0), Up=(0,1,0)
        val remapped = floatArrayOf(
            0f, 0f, -1f, 0f,
            -1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 0f, 1f,
        )
        val gl = FloatArray(16)
        VRSensorMath.androidWorldToGl(remapped, gl)

        val yawDeg = VRSensorMath.extractGlYawDeg(gl)
        assertEquals(90f, yawDeg, 1e-4f)

        val baselineInv = rotateY(-yawDeg)
        val output = mulMat4(gl, baselineInv)

        // 归中后应为严格单位阵，地平线（Y 轴）无任何侧倾
        assertEquals(1f, output[0], 1e-5f)
        assertEquals(0f, output[1], 1e-5f)
        assertEquals(0f, output[4], 1e-5f)
        assertEquals(1f, output[5], 1e-5f)
        assertEquals(0f, output[6], 1e-5f)
        assertEquals(1f, output[10], 1e-5f)
        assertEquals(0f, VRSensorMath.extractGlYawDeg(output), 1e-4f)
    }

    @Test
    fun `recenter while reclined resets both yaw and pitch while preserving level horizon`() {
        // 模拟躺姿/仰视：朝东 90° 且抬头 45°
        val glPose = mulMat4(rotateX(45f), rotateY(90f))
        val yawDeg = VRSensorMath.extractGlYawDeg(glPose)
        val pitchDeg = VRSensorMath.extractGlPitchDeg(glPose)
        assertEquals(90f, yawDeg, 1e-4f)
        assertEquals(45f, pitchDeg, 1e-4f)

        val yawAligned = mulMat4(glPose, rotateY(-yawDeg))
        val output = mulMat4(rotateX(-pitchDeg), yawAligned)

        // 归中后无论水平还是上下均回到正前方 (Identity)，且地平线无侧倾
        assertEquals(1f, output[0], 1e-5f)
        assertEquals(0f, output[1], 1e-5f)
        assertEquals(0f, output[4], 1e-5f)
        assertEquals(1f, output[5], 1e-5f)
        assertEquals(0f, output[6], 1e-5f)
        assertEquals(1f, output[10], 1e-5f)
        assertEquals(0f, VRSensorMath.extractGlYawDeg(output), 1e-4f)
        assertEquals(0f, VRSensorMath.extractGlPitchDeg(output), 1e-4f)

        // 保持 45° 仰角向右转头 30° -> 仅产生纯水平偏航 +30°，地平线依然水平
        val turnedPose = mulMat4(rotateX(45f), rotateY(120f))
        val turnedOut = mulMat4(rotateX(-pitchDeg), mulMat4(turnedPose, rotateY(-yawDeg)))
        assertEquals(30f, VRSensorMath.extractGlYawDeg(turnedOut), 1e-4f)
        assertEquals(0f, VRSensorMath.extractGlPitchDeg(turnedOut), 1e-4f)
        assertEquals(1f, turnedOut[5], 1e-5f)
    }
}
