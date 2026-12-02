package com.example.vr

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MdxNcnnModelsTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AudioGenderModels.deleteAll(context)
    }

    @After
    fun tearDown() {
        AudioGenderModels.deleteAll(context)
    }

    @Test
    fun `mdxNcnnFiles requires both valid param and bin`() {
        assertNull(AudioGenderModels.mdxNcnnFiles(context))
        assertFalse(MdxSeparator.isModelReady(context))

        val dir = AudioGenderModels.dir(context)
        val param = File(dir, AudioGenderModels.MDX_NCNN_PARAM_NAME)
        val bin = File(dir, AudioGenderModels.MDX_NCNN_BIN_NAME)
        param.writeText("7767517\n" + "a".repeat(4500))
        assertNull(AudioGenderModels.mdxNcnnFiles(context))

        RandomAccessFile(bin, "rw").use { it.setLength(AudioGenderModels.MDX_NCNN.minBytes) }
        assertNotNull(AudioGenderModels.mdxNcnnFiles(context))
        assertTrue(MdxSeparator.isModelReady(context))
    }

    @Test
    fun `MdxSeparator isModelReady falls back to onnx when ncnn missing`() {
        val onnx = AudioGenderModels.fileOf(context, AudioGenderModels.MDX)
        RandomAccessFile(onnx, "rw").use { it.setLength(AudioGenderModels.MDX.minBytes) }
        assertNull(AudioGenderModels.mdxNcnnFiles(context))
        assertTrue(MdxSeparator.isModelReady(context))
    }

    @Test
    fun `MdxNcnnBackend open returns null gracefully without native lib`() {
        assertNull(MdxNcnnBackend.open("/nonexistent.param", "/nonexistent.bin", useVulkan = true))
    }
}
