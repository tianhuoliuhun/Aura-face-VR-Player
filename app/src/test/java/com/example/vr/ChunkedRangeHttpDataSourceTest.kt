package com.example.vr

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ChunkedRangeHttpDataSourceTest {

    private class FakeChunkedHttpDataSource(
        private val fullPayload: ByteArray,
        private val maxChunkBytes: Int
    ) : BaseDataSource(true), HttpDataSource {
        private var pos = 0
        private var endExclusive = 0
        private var currentHeaders: Map<String, List<String>> = emptyMap()
        private var openedUri: Uri? = null

        override fun open(dataSpec: DataSpec): Long {
            openedUri = dataSpec.uri
            val start = dataSpec.position.toInt().coerceIn(0, fullPayload.size)
            val reqEnd = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
                fullPayload.size
            } else {
                (start + dataSpec.length.toInt()).coerceAtMost(fullPayload.size)
            }
            pos = start
            endExclusive = (start + maxChunkBytes).coerceAtMost(reqEnd)
            val chunkLen = (endExclusive - start).toLong()
            currentHeaders = mapOf(
                "Content-Range" to listOf("bytes $start-${endExclusive - 1}/${fullPayload.size}")
            )
            return chunkLen
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (pos >= endExclusive) return C.RESULT_END_OF_INPUT
            val n = minOf(length, endExclusive - pos)
            System.arraycopy(fullPayload, pos, buffer, offset, n)
            pos += n
            return n
        }

        override fun getUri(): Uri? = openedUri
        override fun close() { openedUri = null }
        override fun setRequestProperty(name: String, value: String) {}
        override fun clearRequestProperty(name: String) {}
        override fun clearAllRequestProperties() {}
        override fun getResponseCode(): Int = 206
        override fun getResponseHeaders(): Map<String, List<String>> = currentHeaders
    }

    @Test
    fun chunked206Response_bridgesAcrossChunksAndReportsTotalLength() {
        val full = ByteArray(1024) { (it % 251).toByte() }
        val factory = object : HttpDataSource.Factory {
            override fun createDataSource(): HttpDataSource = FakeChunkedHttpDataSource(full, 256)
            override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>) = this
        }
        val ds = ChunkedRangeHttpDataSource(factory)
        val totalReported = ds.open(DataSpec(Uri.parse("https://cdn.example.com/720P.mp4")))
        assertEquals(1024L, totalReported)

        val out = ByteArrayOutputStream()
        val buf = ByteArray(100)
        while (true) {
            val n = ds.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        ds.close()
        assertArrayEquals(full, out.toByteArray())
    }
}
