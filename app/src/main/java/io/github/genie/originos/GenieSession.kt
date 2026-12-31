package io.github.genie.originos

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Process
import android.view.Choreographer
import android.view.SurfaceControl
import java.lang.reflect.Method
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One app window folding into, or out of, its icon.
 *
 * OriginOS runs this animation inside SurfaceFlinger, which has no perspective transform for
 * layers and crops the window to a rectangle. SurfaceFlinger is therefore handed [proxy] in place
 * of the app's leash, and the shape is drawn next to it, following the same springs:
 *
 *     launcher window
 *       anchor            identity; keeps the leash on screen once the proxy is gone
 *         proxy           moved, scaled, cropped and faded by the native spring
 *           holder        the live app, exactly as the stock animation shows it
 *             stage       what gets captured; a window can't be when it is itself a buffer
 *               leash
 *         overlay         covers the screen; the app's pixels, bent
 *
 * The holder is hidden only once the overlay has frames on screen, so any failure leaves the
 * stock animation in view.
 *
 * An app can be used while it still opens. Android gives touches only to a window that is at least half
 * opaque and has nothing of another app on top. So the holder is made visible again once the window is
 * easy to hit, below the overlay, as close to the drawn page as a real window can get and nowhere wider
 * than it. The overlay, which only shows that same window, is a trusted one: the launcher may do that.
 * A picture is always a little behind a window that is being scrolled, though. As soon as the sheet is
 * straight, the holder has exactly its shape, and the picture goes.
 */
internal class GenieSession(
    private val root: SurfaceControl,
    private var leash: SurfaceControl,
    private val geometry: WindowGeometry,
    private val startRect: RectF,
    private val startAlpha: Float,
    private val fullRadius: Float,
    val iconRadius: Float,
    opening: Boolean,
    leg: LegSpec,
    private val config: Config,
    private val capture: LayerCapture,
    private val progress: (Int) -> Float,
    val callback: IBinder?,
    private val icon: FlyingIcon? = null,
    /** From the time of a frame to that of the animation; tests slow it down. */
    private val clock: (Long) -> Long = { it },
) : Choreographer.VsyncCallback {
    private val lock = Any()
    private val track = WindowMotion(geometry.width, geometry.height, geometry.icon, startRect, opening, leg,
        config.close.speed, config.lift)
    private val sheet = Sheet()

    private val anchor = layer("Genie anchor", root)
    val proxy = layer("Genie proxy", anchor)
    private val holder = layer("Genie holder", proxy)
    private val stage = layer("Genie stage", holder)
    private val overlay = SurfaceControl.Builder().setName("Genie overlay").setParent(anchor)
        .setBufferSize(geometry.width, geometry.height).setFormat(PixelFormat.TRANSLUCENT).build()
    private val frames = FramePool(overlay, geometry.width, geometry.height, render, presenter)

    @Volatile var handle = -1
        private set
    private var ended = false
    private var stock = false
    /** Whether the leash is below [stage] already. */
    private var hosted = false
    /** The real window is behind its picture, and gets the touches. */
    private var usable = false
    /** The picture is gone, and the real window is what the user sees. Only its place needs to be set. */
    @Volatile private var live = false
    /** Counts frames, as those that need no drawing may overtake the last ones that do. */
    private var newest = 0
    private var placed = 0
    private var leaving = false
    /** Faded out completely; nothing needs drawing any more. */
    @Volatile private var invisible = false
    private var turned = false
    private var shifted = false
    /** The launcher stopped the animation and moves the window itself, usually to start another. */
    private var held = false
    /** Where the launcher has the window meanwhile. */
    @Volatile private var dragged: RectF? = null
    /** The session this one takes over from. Its picture stays until the first frame here. */
    private var previous: GenieSession? = null

    // Render thread only.
    private var choreographer: Choreographer? = null
    private var recapture = true
    private var capturing = false
    private var seen = false
    private var shader: BitmapShader? = null
    private var longest = 0L
    @Volatile private var restingSince = 0L
    @Volatile private var covering = false
    private var firstTick = 0L
    private var lastTick = 0L
    private var firstSeen = 0L
    private var ticks = 0
    private var misses = 0
    private var heldSince = 0L
    private var heldShape: FloatArray? = null
    private var cover = -1f
    @Volatile var drawn = 0
        private set
    private var started = false
    private var drawing = false
    private var lateBy = 0.0
    private var caught = 0.0
    private var startOfDrag: RectF? = null
    private val outline = Path()
    /** Presenter only. */
    private val place = Matrix()
    private val page = RuntimeShader(Sheet.SHADER)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    val opening get() = track.opening

    fun speed(opening: Boolean) = config.style(opening).speed

    fun owns(other: SurfaceControl) = isSameSurface.invoke(leash, other) == true

    /** Whether a transition of [window] to or from [icon] goes on with the app shown here. */
    fun precedes(window: SurfaceControl, icon: RectF) = held && (owns(window) ||
        abs(icon.centerX() - geometry.icon.centerX()) < SAME && abs(icon.centerY() - geometry.icon.centerY()) < SAME)

    fun icon() = synchronized(lock) { RectF(geometry.icon) }

    /** Whether [start], where a transition of [window] begins, is this window on its way to the icon. */
    fun continuesFrom(window: SurfaceControl, start: RectF): Boolean {
        val at = dragged
        return held && start.width() > geometry.icon.width() * 1.2f && (owns(window) || at != null &&
            abs(start.centerX() - at.centerX()) < SAME && abs(start.centerY() - at.centerY()) < SAME &&
            abs(start.width() - at.width()) < SAME)
    }

    /**
     * Whether an opening app is what the user sees at this point of the screen. False as soon as the
     * stock animation is back or the window is on its way home, so that no touch is lost for longer.
     */
    fun covers(x: Float, y: Float) = synchronized(lock) {
        val covers = !ended && !stock && !held && covering && track.opening && (track.openness > SEEMS_OPEN || sheet.covers(x, y))
        if (covers) Log.i("A touch on the opening app reached the home screen: openness=${track.openness} usable=$usable app=$seen")
        covers
    }

    /** Call before [attach]. */
    fun takeOver(other: GenieSession) { previous = other }

    /** Puts the leash under the proxy, posed where the native animation will start. */
    fun attach() {
        val t = SurfaceControl.Transaction()
        // The launcher's own icon and badge layers sit at 1 and 2 above its window.
        t.setLayer(anchor, 3).setVisibility(anchor, true)
        pose(t, proxy, startRect, startAlpha)
        // Until the first frame is there, an opening app is just the launcher's growing icon.
        t.setLayer(holder, 0).setVisibility(holder, true).setVisibility(stage, true)
            .setAlpha(holder, if (track.opening && icon != null || previous != null) 0f else 1f)
        t.setLayer(overlay, 1).setAlpha(overlay, 0f).setVisibility(overlay, true)
        setTrusted?.invoke(t, overlay, true)
        // A closing app stays where it is until the first frame replaces it: the launcher's window
        // is still hidden when the animation starts, and would take the app off the screen with it.
        if (track.opening) host(t, leash) else render.post { grab() }
        previous?.cover(t)
        t.apply()
        // The launcher takes its icon away right after this, often before the first frame of the
        // animation is drawn. Ours has to be in place by then.
        if (previous != null) render.post { inherit() }
        else if (track.opening && icon != null) render.post { rested() }
    }

    fun begin(handle: Int) {
        this.handle = handle
        render.post {
            choreographer = Choreographer.getInstance().also { it.postVsyncCallback(this) }
            grab()
        }
    }

    /** The real window arrived for an animation that started on a placeholder. */
    fun adopt(next: SurfaceControl) = synchronized(lock) {
        if (ended) return@synchronized
        leash = next
        SurfaceControl.Transaction().also { host(it, next) }.apply()
        render.post { recapture = true }
    }

    fun reverse(opening: Boolean, leg: LegSpec?) = synchronized(lock) {
        track.reverse(opening, leg ?: LegSpec.default(opening))
        turned = true
        if (leaving) {
            leaving = false
            invisible = false
            covering = false
        }
    }

    fun retarget(icon: RectF) = synchronized(lock) { track.retarget(icon) }

    /** Goes on with what the previous session last showed, before the app's picture is here. */
    private fun inherit() {
        val other = previous ?: return
        shader = other.shader
        cover = other.cover
    }

    /**
     * The first frame can only come after the window has been captured and drawn, when the animation
     * is a few frames old. It starts at the beginning all the same, and catches up on the way.
     */
    private fun behind(seconds: Double): Double {
        if (drawing) caught += seconds
        val late = if (drawing) lateBy else track.elapsed + seconds + AHEAD
        if (!drawing) lateBy = late
        return late * (1 - Curves.ease((caught / CATCH_UP).toFloat()))
    }

    override fun onVsync(data: Choreographer.FrameData) {
        synchronized(lock) {
            if (ended || stock) return
            if (held) return hover(data)
        }
        val now = clock(data.frameTimeNanos)
        if (firstTick == 0L) { firstTick = now; lastTick = now }
        val seconds = ((now - lastTick) * 1e-9).coerceIn(0.0, .1)
        longest = maxOf(longest, now - lastTick)
        lastTick = now
        ticks++
        val openness: Float
        val opening: Boolean
        try {
            val value = progress(handle)
            synchronized(lock) {
                track.advance(value, seconds, AHEAD - behind(seconds))
                openness = track.openness
                opening = track.opening
                if (turned) sheet.continueFrom(sheet.shape(), if (opening) REOPEN else TURN)
                turned = false
            }
            val age = now - firstTick
            val landed = !opening && openness < REST && abs(track.pose.centerY - geometry.icon.centerY()) < 1.5f
            if (landed) {
                // Nothing can stall any more.
            } else if (!track.moved && age > STALL_NS || age > LIMIT_NS) {
                Log.i("Stock animation kept: progress=$value moved=${track.moved}")
                return showStock()
            }
            yieldToPage()
            if (covering) icon?.keepHidden()
            if (rest(landed, now) || invisible) {
                choreographer?.postVsyncCallback(this)
                return
            }
            // An opening app is still drawing itself, so its pixels have to be refreshed.
            // Once it can be scrolled it is as often as possible, until the picture is gone.
            if (recapture || opening && (usable && !live || ticks % REFRESH_TICKS == 0)) grab()
            if (shader != null || opening && icon != null) draw(openness, opening, seconds, booked(data))
            else if (++misses > MAX_MISSES) {
                Log.i("Stock animation kept: window can't be captured")
                return showStock()
            }
        } catch (error: Throwable) {
            Log.e("Stock animation kept", error)
            return showStock()
        }
        choreographer?.postVsyncCallback(this)
    }

    /**
     * The refresh a frame is for: one later than usual, so that the GPU is always done in time.
     * Every frame then gets a refresh of its own, however long it took to draw.
     */
    private fun booked(data: Choreographer.FrameData): Long {
        // The first one replaces the real window, and an app may stop drawing any moment now.
        if (!drawing) return data.preferredFrameTimeline.vsyncId
        val usual = data.preferredFrameTimeline.expectedPresentationTimeNanos
        return (data.frameTimelines.firstOrNull { it.expectedPresentationTimeNanos > usual } ?: data.preferredFrameTimeline).vsyncId
    }

    /**
     * Between two animations: the launcher moves the window along with the finger, or is about to
     * start the next one. The shape follows, and becomes a plain window if this goes on.
     */
    private fun hover(data: Choreographer.FrameData) {
        val now = data.frameTimeNanos
        if (heldSince == 0L) heldSince = now
        val shape = heldShape ?: sheet.shape().also { heldShape = it }
        val rect = dragged
        val age = (now - heldSince) * 1e-9f
        val rest = 1 - Curves.ease((age - HOLD) / FLATTEN)
        if (rest <= 0f) {
            render.post { end() }
            return
        }
        try {
            if (rect != null) {
                // The shape moves with the window, and flattens in place.
                val by = startOfDrag ?: RectF(rect).also { startOfDrag = it }
                val moved = shape.copyOf()
                moved[0] += rect.top - by.top; moved[1] += rect.bottom - by.bottom
                moved[4] += rect.left - by.left; moved[8] += rect.right - by.right
                sheet.flatten(rect, fullRadius * rect.width() / geometry.width, moved, rest)
                paint(0f.coerceAtLeast(cover), 1f, booked(data))
            }
        } catch (error: Throwable) {
            Log.e("Handover failed", error)
            render.post { end() }
            return
        }
        choreographer?.postVsyncCallback(this)
    }

    /**
     * The launcher often reports the end of a closing animation late, even after the next app has
     * started to open. The icon stays in place until then, exactly over the launcher's own.
     * Returns whether the window has landed for good and needs no more frames.
     */
    private fun rest(landed: Boolean, now: Long): Boolean {
        if (!landed || drawn == 0) restingSince = 0L
        else if (restingSince == 0L) {
            restingSince = now
        }
        return restingSince != 0L && now - restingSince > SETTLE_NS
    }

    /**
     * Another animation is starting, and the launcher shows its own icon again. Fades out what is
     * left of a closing window; with [landed] only if it has arrived.
     */
    fun leave(landed: Boolean) = synchronized(lock) {
        if (ended || stock || leaving || track.opening || landed && restingSince == 0L) return@synchronized
        leaving = true
        render.post { fade(FADE_STEPS - 1) }
    }

    private fun fade(step: Int) {
        synchronized(lock) {
            if (ended || !leaving) return
            SurfaceControl.Transaction().setAlpha(overlay, step.toFloat() / FADE_STEPS).apply()
            if (step == 0) invisible = true
        }
        if (step > 0) render.postDelayed({ fade(step - 1) }, FADE_STEP_MS)
    }

    /**
     * The home page is being swiped, and the window goes with it. It can't keep up exactly, so once
     * it is down to the icon only the launcher's own is left, which is nearly in the same place.
     */
    fun shift(x: Float, y: Float) = synchronized(lock) {
        if (ended || stock) return@synchronized
        shifted = x != 0f || y != 0f
        SurfaceControl.Transaction().setPosition(overlay, x, y).apply()
        yieldToPage()
    }

    private fun yieldToPage() = synchronized(lock) {
        if (ended || stock || leaving || !shifted || track.opening || track.openness > ICON_SIZED) return@synchronized
        leaving = true
        SurfaceControl.Transaction().setAlpha(overlay, 0f).apply()
        invisible = true
    }

    private fun rested() {
        synchronized(lock) { if (ended || stock) return }
        try {
            draw(0f, true, 0.0, NO_VSYNC)
        } catch (error: Throwable) {
            Log.e("Stock animation kept", error)
            showStock()
        }
    }

    private fun grab() {
        if (capturing) return
        capturing = true
        recapture = false
        val checked = seen
        val source = synchronized(lock) {
            if (ended) return
            if (hosted) stage else leash
        }
        captures.post {
            val result = runCatching {
                capture.take(source, Rect(0, 0, geometry.width, geometry.height), CAPTURE_SCALE, checked)
            }
            render.post { captured(result) }
        }
    }

    private fun captured(result: Result<Bitmap?>) {
        capturing = false
        synchronized(lock) { if (ended || stock) return }
        result.exceptionOrNull()?.let {
            // Content that turned secure must not stay on screen as an old copy either.
            Log.i("Stock animation kept: ${it.message}")
            shader = null
            return showStock()
        }
        val bitmap = result.getOrNull()
        if (bitmap == null) recapture = true
        else {
            if (!seen) firstSeen = clock(System.nanoTime())
            seen = true
            shader = shaderFor(bitmap)
        }
    }

    private fun shaderFor(bitmap: Bitmap) =
        BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply {
                setScale(geometry.width.toFloat() / bitmap.width, geometry.height.toFloat() / bitmap.height)
            })
        }

    private fun draw(openness: Float, opening: Boolean, seconds: Double, vsync: Long) {
        if (drawn == 0 && !started) {
            started = true
            val other = previous
            if (other != null) sheet.continueFrom(other.sheet.shape(), if (opening) REOPEN else TURN)
        }
        val style = config.style(opening)
        // [covers] looks at it from the launcher's main thread.
        val area = synchronized(lock) {
            sheet.update(track, geometry, style.bend, iconRadius, fullRadius, if (drawing) seconds else 0.0, style.stretch, config.corners)
            if (opening) sheet.straighten(openness)
            if (opening && openness > USABLE && shader != null) sheet.area() else null
        }
        if (vsync != NO_VSYNC) drawing = true
        if (live && area != null) return move(area, vsync)
        paint(cover(openness, opening, seconds), if (icon != null) 1f else visibility(openness), vsync, area)
    }

    /** A frame of the real window. The picture below it needs none: hidden, its buffers would soon run out. */
    private fun move(area: Sheet.Area, vsync: Long) {
        val number = ++newest
        presenter.post {
            synchronized(lock) {
                if (ended || stock || held || !live || !track.opening) return@synchronized
                val t = SurfaceControl.Transaction()
                admit(t, area, number)
                if (vsync >= 0) t.setFrameTimeline(vsync)
                t.apply()
            }
        }
    }

    /** With [area], the real window goes there, behind the picture. */
    private fun paint(covered: Float, opacity: Float, vsync: Long, area: Sheet.Area? = null) {
        val number = ++newest
        frames.draw({ canvas ->
            outline.rewind()
            sheet.outline { x, y -> if (outline.isEmpty) outline.moveTo(x, y) else outline.lineTo(x, y) }
            outline.close()
            val app = shader
            if (app != null) {
                page.setInputShader("page", app)
                page.setFloatUniform("size", geometry.width.toFloat(), geometry.height.toFloat())
                page.setFloatUniform("span", sheet.top, sheet.bottom)
                page.setFloatUniform("left", sheet.left)
                page.setFloatUniform("right", sheet.right)
                page.setFloatUniform("squeeze", sheet.squeeze)
                page.setFloatUniform("hanging", if (sheet.hanging) 1f else 0f)
                paint.shader = page
                paint.alpha = (255 * opacity).roundToInt()
                canvas.drawPath(outline, paint)
            }
            icon?.draw(canvas, outline, (sheet.x(sheet.left, .5f) + sheet.x(sheet.right, .5f)) / 2,
                (sheet.top + sheet.bottom) / 2, iconSize(), covered)
        }, vsync) { t -> show(t, area, number) }
    }

    /** An app's icon stands on its plate when it opens, and shrinks with the window when it closes. */
    private fun iconSize(): Float {
        val size = geometry.icon.width()
        return if (track.opening) size else sheet.width(.5f).coerceIn(size, size * 2)
    }

    /** The first frame replaces the stock picture in one transaction: no gap and no double image. */
    private fun show(t: SurfaceControl.Transaction, area: Sheet.Area?, number: Int): Boolean = synchronized(lock) {
        if (ended || stock) return false
        if (!hosted) host(t, leash)
        drawn++
        if (!covering) {
            t.setAlpha(overlay, 1f).setAlpha(holder, 0f)
            icon?.showOriginal(false)
            covering = true
        }
        if (area != null && track.opening && !held && setMatrix != null && setTrusted != null) admit(t, area, number) else if (usable) dismiss(t, if (held) anchor else proxy)
        previous?.let { other ->
            previous = null
            other.vanish(t)
        }
        true
    }

    /** Puts the real window right behind its picture, where it gets the touches, or in its place. */
    private fun admit(t: SurfaceControl.Transaction, area: Sheet.Area, number: Int) {
        if (number < placed) return
        placed = number
        if (!usable) {
            Log.i("The app takes touches: openness=${track.openness}")
            t.reparent(holder, anchor).setAlpha(holder, 1f)
        }
        usable = true
        if (area.straight && !live) {
            live = true
            t.setAlpha(overlay, 0f)
        }
        val across = area.rect.width() / geometry.width
        val down = area.rect.height() / geometry.height
        place.setValues(floatArrayOf(
            across, area.lean / geometry.height, area.rect.left + area.shift(0f),
            0f, down, area.rect.top,
            0f, 0f, 1f))
        setMatrix?.invoke(t, holder, place, FloatArray(9))
        t.setCrop(holder, if (live) Rect(0, 0, geometry.width, geometry.height)
            else Rect(ceil((area.before + MARGIN) / across).toInt(), ceil(MARGIN / down).toInt(),
                geometry.width - ceil((area.after + MARGIN) / across).toInt(), geometry.height - ceil(MARGIN / down).toInt()))
        setCornerRadius.invoke(t, holder, area.radius / minOf(across, down))
    }

    /** Back to the picture alone. Hides the real window, from touches too, and returns the holder to [parent]. */
    private fun dismiss(t: SurfaceControl.Transaction, parent: SurfaceControl) {
        if (live) t.setAlpha(overlay, 1f)
        live = false
        usable = false
        t.reparent(holder, parent).setAlpha(holder, 0f)
            .setPosition(holder, 0f, 0f).setScale(holder, 1f, 1f).setCrop(holder, null)
        setCornerRadius.invoke(t, holder, 0f)
    }

    /** The icon's opacity. A reversal changes what it should be, so it gets there in a few frames. */
    private fun cover(openness: Float, opening: Boolean, seconds: Double): Float {
        // An app that takes long to start has nothing to show yet; its icon stands in for it.
        val goal = if (shader == null) 1f else Curves.iconCover(openness, opening)
        val step = (seconds / FADE).toFloat()
        cover = if (cover < 0f) goal else goal.coerceIn(cover - step, cover + step)
        return cover
    }

    private fun showStock() {
        synchronized(lock) {
            if (ended || stock) return
            stock = true
            val t = SurfaceControl.Transaction()
            if (usable) dismiss(t, proxy)
            t.setAlpha(holder, 1f).reparent(overlay, null)
            previous?.vanish(t)
            previous = null
            if (!hosted) host(t, leash)
            t.apply()
        }
        icon?.showOriginal(true)
        releaseOverlay()
    }

    /**
     * The launcher stopped the animation at [state] and is about to move the leash itself. The next
     * animation mostly starts a few frames later, so the shape stays for that long.
     * Returns false if there is nothing to keep.
     */
    fun hold(state: List<Float>?): Boolean = synchronized(lock) {
        val at = state?.let(::interruptedState)
        if (ended || stock || held || leaving || !covering || icon == null || at == null || !leash.isValid) return false
        held = true
        val t = SurfaceControl.Transaction()
        // Out of SurfaceFlinger's hands, and still hidden. If the picture is gone, the window stays until
        // the next one is drawn.
        val visible = live
        dismiss(t, anchor)
        if (visible) {
            t.setAlpha(holder, 1f).setAlpha(overlay, 0f)
            live = true
            usable = true
        }
        t.reparent(proxy, null)
        host(t, leash)
        pose(t, leash, at.first, at.second)
        t.apply()
        dragged = RectF(at.first)
        true
    }

    /** The launcher put the leash somewhere while [held]. */
    fun placed(matrix: Matrix) {
        val from = dragged ?: return
        val to = RectF(0f, 0f, geometry.width.toFloat(), from.height() / from.width() * geometry.width)
        if (held && matrix.mapRect(to) && !to.isEmpty) dragged = to
    }

    fun cropped(height: Int) {
        val at = dragged ?: return
        if (held) dragged = RectF(at.left, at.top, at.right, at.top + height * at.width() / geometry.width)
    }

    /** The next session takes the window away, and counts on the picture here until it has its own. */
    private fun cover(t: SurfaceControl.Transaction) = synchronized(lock) {
        if (!ended && !stock && live) dismiss(t, anchor)
    }

    /** The next session's first frame is on its way with [t]; the leash is there already, or gone. */
    private fun vanish(t: SurfaceControl.Transaction) {
        synchronized(lock) {
            if (ended) return
            ended = true
            t.reparent(overlay, null)
        }
        finish()
        releaseOverlay()
        render.postDelayed({ reap(handedOver = true) }, REAP_MS)
    }

    private fun finish() = render.post {
        choreographer?.removeVsyncCallback(this)
        Log.i("Genie finished: frames=$drawn longest=${longest / 1_000_000}ms app=${if (seen) (firstSeen - firstTick) / 1_000_000 else -1}ms openness=${track.openness} stock=$stock held=$held")
    }

    /**
     * Hands the leash back. [interrupted] is SurfaceFlinger's last window state when the launcher
     * is about to move the leash itself; otherwise the leash rests where the animation leads.
     */
    fun end(interrupted: List<Float>? = null) {
        val linger: Boolean
        synchronized(lock) {
            if (ended) return
            ended = true
            val t = SurfaceControl.Transaction()
            val at = interrupted?.let(::interruptedState)
            // Never leave the app's own surface transparent: whoever shows it next may not expect
            // that. After closing it is hidden by the holder, until the system takes it back.
            val hide = at == null && !track.opening && !held && leash.isValid
            if (hide) {
                if (usable) dismiss(t, proxy)
                host(t, leash)
                t.setAlpha(holder, 0f)
            } else if (leash.isValid) {
                if (hosted) t.reparent(leash, anchor)
                if (at != null) pose(t, leash, at.first, at.second)
                else if (!held) pose(t, leash, RectF(0f, 0f, geometry.width.toFloat(), geometry.height.toFloat()), 1f)
            }
            // Back at home, the launcher needs a moment to draw its own icon again.
            linger = icon != null && !stock && interrupted == null && !track.opening && !held
            previous?.vanish(t)
            previous = null
            if (!linger && overlay.isValid) t.reparent(overlay, null)
            if (!hide) t.reparent(holder, null).reparent(proxy, null)
            t.apply()
        }
        if (linger) icon?.retire() else icon?.showOriginal(true)
        finish()
        if (linger) render.postDelayed({
            SurfaceControl.Transaction().reparent(overlay, null).apply()
            releaseOverlay()
        }, LINGER_MS) else releaseOverlay()
        render.postDelayed({ reap() }, REAP_MS)
    }

    private fun releaseOverlay() {
        render.post {
            frames.close()
            shader = null
            paint.shader = null
            // It keeps its last picture, a whole screen of memory, for as long as it exists. The rest
            // of the layers may have to wait for the launcher's garbage collector.
            render.postDelayed(overlay::release, RELEASE_MS)
        }
    }

    /**
     * The anchor may go only after the launcher let go of the leash it carries. When another app opens
     * before a closing one has landed, the launcher leaves that to the garbage collector, which can't
     * do it while this waits. The system has long taken the hidden app out of its leash by [FORGET].
     * With [handedOver], the next session has the app, and nothing here is visible any more.
     */
    private fun reap(waited: Int = 1, handedOver: Boolean = false) {
        if (!handedOver && leash.isValid && (track.opening || waited < FORGET)) {
            render.postDelayed({ reap(waited + 1) }, REAP_MS)
            return
        }
        SurfaceControl.Transaction().reparent(anchor, null).apply()
        for (layer in listOf(stage, holder, proxy, anchor)) layer.release()
    }

    private fun host(t: SurfaceControl.Transaction, window: SurfaceControl) {
        t.reparent(window, stage).setPosition(window, 0f, 0f).setScale(window, 1f, 1f)
            .setCrop(window, null).setAlpha(window, 1f).setVisibility(window, true)
        setCornerRadius.invoke(t, window, 0f)
        hosted = true
    }

    private fun pose(t: SurfaceControl.Transaction, layer: SurfaceControl, rect: RectF, alpha: Float) {
        val scale = rect.width() / geometry.width
        t.setPosition(layer, rect.left, rect.top).setScale(layer, scale, scale)
            .setCrop(layer, Rect(0, 0, geometry.width, min(geometry.height.toFloat(), rect.height() / scale).toInt()))
            .setAlpha(layer, alpha).setVisibility(layer, true)
    }

    companion object {
        private const val STALL_NS = 200_000_000L
        private const val LIMIT_NS = 4_000_000_000L
        private const val NO_VSYNC = -1L
        /** From when SurfaceFlinger is asked how far it is, to when the frame drawn then is on screen. */
        private const val AHEAD = .018
        /** How long a shape takes to pass into the next one. */
        private const val TURN = .15
        private const val REOPEN = .10
        private const val CATCH_UP = .4
        private const val HOLD = .06f
        private const val FLATTEN = .12f
        private const val SAME = 60f
        private const val REST = .002f
        /** From here on an opening app looks open, and what is left of the home screen around it is no target. */
        private const val SEEMS_OPEN = .9f
        /** And from here on it is straight enough for a touch to hit what is drawn there. */
        private const val USABLE = .85f
        /** How far the real window stays inside its picture, in pixels. */
        private const val MARGIN = 3f
        private const val FADE = .035
        private const val REFRESH_TICKS = 4
        private const val MAX_MISSES = 20
        private const val CAPTURE_SCALE = .75f
        private const val LINGER_MS = 60L
        private const val ICON_SIZED = .06f
        private const val FADE_STEPS = 5
        private const val FADE_STEP_MS = 8L
        private const val SETTLE_NS = 400_000_000L
        private const val REAP_MS = 3000L
        /** The panel may still be showing it, and a frame may still be on its way. */
        private const val RELEASE_MS = 200L
        private const val FORGET = 4

        private val render by lazy {
            Handler(HandlerThread("genie", Process.THREAD_PRIORITY_DISPLAY).apply { start() }.looper)
        }
        /** Capturing blocks while an app starts, and presenting waits for the GPU; drawing must do neither. */
        private val captures by lazy { Handler(HandlerThread("genie-capture", Process.THREAD_PRIORITY_DISPLAY).apply { start() }.looper) }
        private val presenter by lazy { Handler(HandlerThread("genie-present", Process.THREAD_PRIORITY_DISPLAY).apply { start() }.looper) }
        private val setCornerRadius by lazy {
            SurfaceControl.Transaction::class.java.getMethod(
                "setCornerRadius", SurfaceControl::class.java, Float::class.javaPrimitiveType)
        }

        /** Null on a build without it; an app then has to wait for its touches. */
        private val setMatrix: Method? by lazy {
            runCatching {
                SurfaceControl.Transaction::class.java.getMethod("setMatrix", SurfaceControl::class.java, Matrix::class.java, FloatArray::class.java)
            }.onFailure { Log.e("Apps can't be used while they open on this build", it) }.getOrNull()
        }

        /** Null on a build without it, like [setMatrix]. */
        private val setTrusted: Method? by lazy {
            runCatching {
                SurfaceControl.Transaction::class.java.getMethod("setTrustedOverlay", SurfaceControl::class.java, Boolean::class.javaPrimitiveType)
            }.onFailure { Log.e("Apps can't be used while they open on this build", it) }.getOrNull()
        }

        private val isSameSurface by lazy {
            SurfaceControl::class.java.getMethod("isSameSurface", SurfaceControl::class.java)
        }

        private fun layer(name: String, parent: SurfaceControl) =
            SurfaceControl.Builder().setName(name).setParent(parent).build()

        /** The app gives way to the icon only next to it, where the shape has straightened out. */
        fun visibility(openness: Float) = Curves.ease((openness - .03f) / .14f)

        /** Layout of the launcher's own readers: rect, radius, alpha; a newer copy starts at 10. */
        fun interruptedState(state: List<Float>): Pair<RectF, Float>? {
            val at = if (state.size > 15) 10 else 0
            if (state.size < at + 6) return null
            val rect = RectF(state[at], state[at + 1], state[at + 2], state[at + 3])
            val alpha = state[at + 5]
            if (listOf(rect.left, rect.top, rect.right, rect.bottom, alpha).any { !it.isFinite() } || rect.isEmpty) return null
            return rect to alpha.coerceIn(0f, 1f)
        }
    }
}
