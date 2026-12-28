package com.billmongan.herdrdroid.update

import java.io.Closeable
import java.io.File

/**
 * 2.3.10: reads a zstd prefix-mode patch (the frame `zstd --patch-from=<installed> <target>` makes)
 * against the installed APK, into caller-supplied buffers.
 *
 * The native side references the whole prefix, bounds its own window with [maxWindow], and refuses
 * to start when the frame's window is larger. Kotlin drives the loop, so it can bound the output,
 * hash it and stop on cancellation. [declaredSize] is the frame's recorded content size, or -1 when
 * the frame does not record one.
 */
class ZstdPatchReader(prefix: File, patch: File, maxWindow: Long) : Closeable {
    private var handle: Long = 0L
    val declaredSize: Long

    init {
        handle = nativeBegin(prefix.absolutePath, patch.absolutePath, maxWindow)
        declaredSize = if (handle == 0L) -1L else nativeDeclaredSize(handle)
    }

    /** The next chunk, 0 at the end of the frame. Throws IOException when the frame is unreadable. */
    fun read(buffer: ByteArray): Int {
        require(handle != 0L) { "the patch reader is closed" }
        val n = nativeStep(handle, buffer)
        if (n == 0) close()
        return n
    }

    override fun close() {
        if (handle != 0L) {
            nativeClose(handle)
            handle = 0L
        }
    }

    private external fun nativeBegin(prefix: String, patch: String, maxWindow: Long): Long
    private external fun nativeDeclaredSize(handle: Long): Long
    private external fun nativeStep(handle: Long, out: ByteArray): Int
    private external fun nativeClose(handle: Long)

    companion object {
        init {
            System.loadLibrary("zstdpatch")
        }
    }
}
