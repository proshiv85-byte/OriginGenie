package io.github.genie.originos

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Message
import android.os.Process
import android.view.Choreographer
import android.view.SurfaceControl
import android.view.animation.AnimationUtils
import kotlin.math.roundToInt

/**
 * One small window folding into the bubble at the side of the screen, or out of it.
 *
 * The stock animation goes on as it is, for as long as this one needs. Its window is only made invisible, in its
 * own transactions, once a picture of the window has been drawn on [overlay] above it. When both look
 * the same again, or anything goes wrong, the stock window is made visible and the picture goes.
 *
 * This runs in System UI, so nothing may be thrown on any thread here.
 */
internal class BubbleSession(private val move: BubbleContract.Move, private val style: Style, private val capture: LayerCapture,
                             private val broken: (Throwable) -> Unit) : Choreographer.VsyncCallback {
    private enum class State { WAITING, READY, SHOWN, OVER }

    private val lock = Any()
    @Volatile private var state = State.WAITING
    val gone get() = state == State.OVER
    /** When the stock animation started, once it has. */
    @Volatile private var origin = -1L
    /** The openness of the last frame, to know when the pictures match. */
    @Volatile private var drawn = -1f

    private val sheet = SideSheet(move.window, move.bubble, move.windowRadius, move.bubbleRadius)
    private val overlay = SurfaceControl.Builder().setName("Genie bubble").setParent(move.parent)
        .setBufferSize(move.screen.x, move.screen.y).setFormat(PixelFormat.TRANSLUCENT).build()
    private val frames = FramePool(overlay, move.screen.x, move.screen.y, render, presenter)

    // Render thread only.
    private var choreographer: Choreographer? = null
    private var shader: BitmapShader? = null
    private var capturing = false
    private var submitted = false
    private var late = -1f
    private var caught = 0f
    private var last = 0L
    private var ticks = 0
    private var count = 0
    private var cover = 1f
    private val outline = Path()
    private val page = RuntimeShader(SideSheet.SHADER)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val plate = Paint(Paint.ANTI_ALIAS_FLAG)
    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /** Before the stock animation's first transaction is sent. */
    fun attach() {
        val t = SurfaceControl.Transaction()
        t.setLayer(overlay, LAYER).setPosition(overlay, -move.offset.x.toFloat(), -move.offset.y.toFloat())
            .setAlpha(overlay, 0f).setVisibility(overlay, true)
        setTrusted?.invoke(t, overlay, true)
        t.apply()
        t.close()
        render.post {
            // A window that is minimized fades out in the stock animation, so this one comes first.
            grab()
            choreographer = Choreographer.getInstance().also { it.postVsyncCallback(this) }
        }
        render.postDelayed({ end() }, move.duration + FORGOTTEN_MS)
    }

    /** The stock animation waits for the first picture, but not for long. Returns the time to show. */
    fun hold(ms: Long) = if (state == State.WAITING || state == State.READY) (if (ms < PATIENCE_MS) 0L else ms) else ms

    /** The stock animation has put the window at [rect] with [t], which isn't sent yet. */
    fun follow(t: SurfaceControl.Transaction, ms: Long, rect: RectF?) = synchronized(lock) {
        if (state == State.OVER) return@synchronized
        if (rect == null) return@synchronized over(t, "no rectangle")
        val openness = ((rect.width() - move.bubble.width() + rect.height() - move.bubble.height()) /
            (move.window.width() - move.bubble.width() + move.window.height() - move.bubble.height())).coerceIn(0f, 1f)
        val now = AnimationUtils.currentAnimationTimeMillis()
        if (origin < 0 && ms > 0) origin = now - ms
        when {
            state == State.WAITING && ms >= PATIENCE_MS -> return@synchronized over(t, "no picture in time")
            state == State.WAITING -> return@synchronized
        }
        fun there(at: Float) = if (move.restoring) at > ARRIVED else at in 0f..1 - ARRIVED
        if (state == State.SHOWN && (ms >= move.duration || there(openness) && there(drawn))) return@synchronized over(t, "done")
        if (move.leash.isValid && overlay.isValid) {
            t.setAlpha(move.leash, 0f).setAlpha(overlay, 1f)
            state = State.SHOWN
        }
    }

    /** From here on it is the stock animation again, from [t] on. */
    private fun over(t: SurfaceControl.Transaction, why: String) {
        if (state == State.OVER) return
        state = State.OVER
        if (move.leash.isValid) t.setAlpha(move.leash, 1f)
        if (overlay.isValid) t.setAlpha(overlay, 0f)
        Log.i("Small window: $why, restoring=${move.restoring} frames=$count app=${shader != null}")
        render.post(::release)
    }

    /** The animation is over or was cancelled. May come at any time, and more than once. */
    fun end() = synchronized(lock) {
        if (state == State.OVER) return@synchronized
        SurfaceControl.Transaction().use { t ->
            over(t, "ended early")
            t.apply()
        }
    }

    private fun release() {
        choreographer?.removeVsyncCallback(this)
        frames.close()
        // The transaction that hides it may still be on its way.
        render.postDelayed({
            SurfaceControl.Transaction().use { t -> if (overlay.isValid) t.reparent(overlay, null).apply() }
            overlay.release()
        }, RELEASE_MS)
    }

    private fun failed(error: Throwable) {
        broken(error)
        end()
    }

    override fun onVsync(data: Choreographer.FrameData) {
        if (state == State.OVER) return
        try {
            tick(data)
        } catch (error: Throwable) {
            return failed(error)
        }
        choreographer?.postVsyncCallback(this)
    }

    private fun tick(data: Choreographer.FrameData) {
        val now = data.frameTimeNanos
        val seconds = if (last == 0L) 0f else ((now - last) * 1e-9f).coerceIn(0f, .05f)
        last = now
        ticks++
        // A window that comes back may still be drawing itself; one that goes looks as it did.
        if (shader == null || move.restoring && ticks % REFRESH == 0) grab()
        if (state != State.SHOWN) {
            // The first picture shows the window right where it is, and nothing moves until it is there.
            if (!submitted && (shader != null || move.restoring))
                submitted = draw(if (move.restoring) 0f else 1f, 0f, data.preferredFrameTimeline.vsyncId)
            return
        }
        // The stock animation may still wait for something else.
        val real = if (origin < 0) 0f else (now * 1e-6 - origin).toFloat().coerceAtLeast(0f)
        if (late >= 0) caught += seconds else if (origin >= 0) late = real.coerceAtMost(MOST_LATE)
        val time = real - late.coerceAtLeast(0f) * (1 - Curves.ease(caught * style.speed / CATCH_UP))
        val openness = SideCurve.openness(time, move.restoring, style.speed)
        val usual = data.preferredFrameTimeline.expectedPresentationTimeNanos
        val next = data.frameTimelines.firstOrNull { it.expectedPresentationTimeNanos > usual } ?: data.preferredFrameTimeline
        if (draw(openness, seconds, next.vsyncId)) drawn = openness
    }

    private fun draw(openness: Float, seconds: Float, vsync: Long): Boolean {
        sheet.update(openness, style.bend, style.stretch)
        // A window that has nothing to show yet is a plate with its icon.
        val goal = if (shader == null) 1f else SideSheet.cover(openness)
        cover = if (seconds <= 0f) goal else goal.coerceIn(cover - seconds / FADE, cover + seconds / FADE)
        return frames.draw(::paint, vsync) { _ ->
            synchronized(lock) {
                count++
                if (state == State.WAITING) state = State.READY
                state != State.OVER
            }
        }
    }

    private fun paint(canvas: Canvas) {
        outline.rewind()
        sheet.outline { x, y -> if (outline.isEmpty) outline.moveTo(x, y) else outline.lineTo(x, y) }
        outline.close()
        val app = shader
        if (app != null && cover < 1f) {
            page.setInputShader("page", app)
            page.setFloatUniform("size", move.size.width().toFloat(), move.size.height().toFloat())
            page.setFloatUniform("span", sheet.far, sheet.near)
            page.setFloatUniform("ramp", sheet.start, sheet.lead)
            page.setFloatUniform("rows", move.window.top, move.window.bottom, move.bubble.top, move.bubble.bottom)
            paint.shader = page
            canvas.drawPath(outline, paint)
        }
        if (cover <= 0f) return
        plate.color = SideSheet.PLATE_COLOR
        plate.alpha = (255 * cover).roundToInt()
        canvas.drawPath(outline, plate)
        // As in the bubble, and it keeps its place in the end that goes there.
        val across = sheet.near - sheet.side * move.bubble.width() / 2 + move.iconOffset
        picture.alpha = plate.alpha
        canvas.save()
        canvas.clipPath(outline)
        canvas.drawBitmap(move.icon, null, RectF(across - move.icon.width / 2f, move.bubble.centerY() - move.icon.height / 2f,
            across + move.icon.width / 2f, move.bubble.centerY() + move.icon.height / 2f), picture)
        canvas.restore()
    }

    private fun grab() {
        if (capturing) return
        capturing = true
        val scale = (move.window.width() / move.size.width()).coerceIn(.2f, 1f)
        val checked = shader != null
        captures.post {
            val result = runCatching { capture.take(move.task, move.size, scale, checked) }
            render.post { captured(result) }
        }
    }

    private fun captured(result: Result<Bitmap?>) {
        capturing = false
        if (state == State.OVER) return
        result.exceptionOrNull()?.let {
            // A secure window is nothing unusual, everything else is.
            if (it is LayerCapture.SecureContent) end() else failed(it)
            return
        }
        val bitmap = result.getOrNull() ?: return
        shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale(move.size.width().toFloat() / bitmap.width, move.size.height().toFloat() / bitmap.height) })
        }
    }

    /** An error on one of these threads would take System UI down. */
    private class Safe(looper: Looper) : Handler(looper) {
        override fun dispatchMessage(message: Message) {
            try {
                super.dispatchMessage(message)
            } catch (error: Throwable) {
                Log.e("Small window: failed in the background", error)
            }
        }
    }

    companion object {
        /** Above everything else in the same transition. */
        private const val LAYER = 1_000_000
        private const val FADE = .08f
        /** Close enough to change pictures. */
        private const val ARRIVED = .996f
        private const val PATIENCE_MS = 100L
        private const val CATCH_UP = .2f
        private const val MOST_LATE = 200f
        private const val REFRESH = 3
        private const val RELEASE_MS = 200L
        private const val FORGOTTEN_MS = 1000L

        private fun thread(name: String) =
            Safe(HandlerThread(name, Process.THREAD_PRIORITY_DISPLAY).apply { start() }.looper)
        private val render by lazy { thread("genie") }
        private val captures by lazy { thread("genie-capture") }
        private val presenter by lazy { thread("genie-present") }

        /** So that it can't keep a touch from the app below. Not essential for the few frames it is there. */
        private val setTrusted by lazy {
            runCatching {
                SurfaceControl.Transaction::class.java.getMethod("setTrustedOverlay", SurfaceControl::class.java, Boolean::class.javaPrimitiveType)
            }.getOrNull()
        }
    }
}
