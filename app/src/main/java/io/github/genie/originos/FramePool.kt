package io.github.genie.originos

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.HardwareBufferRenderer
import android.graphics.PorterDuff
import android.graphics.RenderNode
import android.hardware.DataSpace
import android.hardware.HardwareBuffer
import android.hardware.SyncFence
import android.os.Handler
import android.os.SystemClock
import android.view.SurfaceControl
import java.time.Duration

/**
 * Draws full-screen frames for [target] and hands each to SurfaceFlinger in a transaction, so that
 * other changes can take effect together with the frame. A Surface can't do that: while the
 * GPU is busy with the launcher's first frames, its buffers arrive long after the transaction
 * that was meant to go with them.
 *
 * SurfaceFlinger applies a process's transactions in order, so one that waits for the GPU would
 * also hold up the launcher's. [presenter] therefore waits first and sends only finished frames.
 * Everything else here runs on [handler].
 */
internal class FramePool(
    private val target: SurfaceControl,
    private val width: Int,
    private val height: Int,
    private val handler: Handler,
    private val presenter: Handler,
) {
    private class Slot(val width: Int, val height: Int) {
        val buffer: HardwareBuffer = HardwareBuffer.create(width, height, HardwareBuffer.RGBA_8888, 1,
            HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_COMPOSER_OVERLAY)
        val node = RenderNode("Genie frame").also { it.setPosition(0, 0, width, height) }
        val renderer = HardwareBufferRenderer(buffer).also { it.setContentRoot(node) }
        @Volatile var drawing = false
        @Volatile var shown = false
        var released: SyncFence? = null
        var restsUntil = 0L

        fun free(): Boolean {
            if (drawing || shown || SystemClock.uptimeMillis() < restsUntil) return false
            val fence = released ?: return true
            if (fence.isValid && fence.signalTime == SyncFence.SIGNAL_TIME_PENDING) return false
            fence.close()
            released = null
            return true
        }

        fun close() {
            released?.close()
            released = null
            renderer.close()
            node.discardDisplayList()
            buffer.close()
        }
    }

    private val slots = ArrayList<Slot>()
    @Volatile private var closed = false

    /**
     * Returns false if every buffer is still in use. [with] may add to the frame's transaction, or
     * refuse the frame; it is called on [presenter] once the frame is finished. SurfaceFlinger keeps
     * the frame until [vsync], a frame timeline's id, or shows it at once if that is negative.
     */
    fun draw(content: (Canvas) -> Unit, vsync: Long, with: (SurfaceControl.Transaction) -> Boolean): Boolean {
        if (closed) return false
        // The one that has been free the longest: drawn slots go to the end.
        val slot = slots.firstOrNull(Slot::free)?.also { slots.remove(it) }
            ?: if (slots.size < COUNT) take(width, height) ?: Slot(width, height) else return false
        slots += slot
        val canvas = slot.node.beginRecording()
        try {
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            content(canvas)
        } finally {
            slot.node.endRecording()
        }
        slot.drawing = true
        slot.renderer.obtainRenderRequest().draw(presenter::post) { result ->
            val transaction = SurfaceControl.Transaction()
            try {
                val finished = result.status == HardwareBufferRenderer.RenderResult.SUCCESS && result.fence.await(PATIENCE)
                if (finished && !closed && with(transaction)) {
                    slot.shown = true
                    if (vsync >= 0) transaction.setFrameTimeline(vsync)
                    transaction.setDataSpace(target, DataSpace.DATASPACE_SRGB)
                        .setBuffer(target, slot.buffer, null) { fence -> handler.post { released(slot, fence) } }
                        .apply()
                }
            } finally {
                result.fence.close()
                transaction.close()
                handler.post {
                    slot.drawing = false
                    if (closed) finish()
                }
            }
        }
        return true
    }

    private fun released(slot: Slot, fence: SyncFence) {
        slot.shown = false
        slot.released = fence
        // With two windows on screen, SurfaceFlinger often gives only one of them a fence. The other's
        // buffer may still be on its way to the panel, and drawing into it now would flash there, but
        // not in a screen recording.
        if (!fence.isValid) slot.restsUntil = SystemClock.uptimeMillis() + REST_MS
        if (closed) finish()
    }

    fun close() {
        if (closed) return
        closed = true
        finish()
        // SurfaceFlinger holds its own reference to a buffer it still shows.
        handler.postDelayed({ slots.forEach(Slot::close); slots.clear() }, GIVE_UP_MS)
    }

    /** Buffers are slow to get, and quick actions start one animation after the other: keep them a while. */
    private fun finish() {
        val done = slots.filter(Slot::free)
        slots.removeAll(done)
        for (slot in done) if (spare.size < COUNT) spare += slot else slot.close()
        if (slots.any { !it.drawing && !it.shown }) handler.postDelayed(::finish, 16)
        used = SystemClock.uptimeMillis()
        handler.postDelayed(::tidy, KEEP_MS + 100)
    }

    private fun tidy() {
        if (SystemClock.uptimeMillis() - used < KEEP_MS) return
        spare.forEach(Slot::close)
        spare.clear()
    }

    private companion object {
        const val COUNT = 5
        const val KEEP_MS = 5000L
        const val REST_MS = 40L
        const val GIVE_UP_MS = 2000L

        /** Used on the one handler all pools share. */
        val spare = ArrayList<Slot>()
        var used = 0L

        fun take(width: Int, height: Int): Slot? =
            spare.firstOrNull { it.width == width && it.height == height }?.also(spare::remove)

        val PATIENCE: Duration = Duration.ofMillis(100)
    }
}
