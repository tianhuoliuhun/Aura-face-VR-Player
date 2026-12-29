package com.example.vr

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GrowingFileDataSourceTest {

    @Test
    fun isLikelyGrowingFile_detectsTempSuffixAndRecentWrites() {
        val dir = createTempDir("growing_test")
        try {
            val part = File(dir, "movie.mkv.part").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            part.setLastModified(System.currentTimeMillis() - 3_600_000L)
            assertTrue(GrowingFileDataSource.isLikelyGrowingFile(part))

            val recent = File(dir, "movie.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            assertTrue(GrowingFileDataSource.isLikelyGrowingFile(recent))

            val old = File(dir, "old.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val oldTime = System.currentTimeMillis() - 120_000L
            old.setLastModified(oldTime)
            assertFalse(GrowingFileDataSource.isLikelyGrowingFile(old))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun read_waitsForAppendedBytesAndFinishesCleanly() {
        val dir = createTempDir("growing_read")
        try {
            val f = File(dir, "stream.ts.part")
            val chunk1 = "HELLO-".toByteArray()
            val chunk2 = "GROWING-".toByteArray()
            val chunk3 = "FILE!".toByteArray()
            f.writeBytes(chunk1)

            val ds = GrowingFileDataSource(pollIntervalMs = 30L, stallTimeoutMs = 450L)
            val len = ds.open(DataSpec(Uri.fromFile(f)))
            assertEquals(C.LENGTH_UNSET.toLong(), len)

            val writer = Thread {
                Thread.sleep(100)
                FileOutputStream(f, true).use { it.write(chunk2) }
                Thread.sleep(100)
                FileOutputStream(f, true).use { it.write(chunk3) }
            }
            writer.start()

            val out = ByteArrayOutputStream()
            val buf = ByteArray(16)
            while (true) {
                val n = ds.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
                out.write(buf, 0, n)
            }
            ds.close()
            writer.join(2000)

            assertEquals("HELLO-GROWING-FILE!", out.toString("UTF-8"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
