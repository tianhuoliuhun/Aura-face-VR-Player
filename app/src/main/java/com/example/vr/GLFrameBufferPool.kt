package com.example.vr

import android.opengl.GLES20

/**
 * 可复用的 OpenGL ES 离屏 FBO + 纹理池。
 *
 * 按 `(key, width, height)` 缓存并复用 FBO 与纹理，避免美颜/超分/投影切换时
 * 反复 `glGenTextures` / `glDeleteTextures` 造成的显存碎片与首帧抖动。
 */
internal class GLFrameBufferPool {

    data class Slot(
        val fboId: Int,
        val texId: Int,
        val width: Int,
        val height: Int,
    )

    private val slots = LinkedHashMap<String, Slot>()

    fun acquire(key: String, width: Int, height: Int): Slot {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val existing = slots[key]
        if (existing != null && existing.width == w && existing.height == h && existing.fboId != 0 && existing.texId != 0) {
            return existing
        }
        if (existing != null) {
            deleteSlot(existing)
        }
        val texId = VRGLShaders.createFboTexture(w, h)
        val fboId = VRGLShaders.createFboFor(texId)
        val fresh = Slot(fboId = fboId, texId = texId, width = w, height = h)
        slots[key] = fresh
        return fresh
    }

    fun get(key: String): Slot? = slots[key]

    fun release(key: String) {
        slots.remove(key)?.let { deleteSlot(it) }
    }

    fun releaseAll() {
        slots.values.forEach { deleteSlot(it) }
        slots.clear()
    }

    private fun deleteSlot(slot: Slot) {
        if (slot.texId != 0) GLES20.glDeleteTextures(1, intArrayOf(slot.texId), 0)
        if (slot.fboId != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(slot.fboId), 0)
    }
}
