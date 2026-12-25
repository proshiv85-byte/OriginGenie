package io.github.genie.originos

import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/** One of the springs SurfaceFlinger runs. [velocity] is in pixels per second. */
internal class SpringSpec(val omega: Double, val damping: Double, val velocity: Float = 0f, val easing: FloatArray? = null) {
    /** The same movement, [speed] times as fast. */
    fun paced(speed: Float) = SpringSpec(omega * speed, damping, velocity * speed, easing)

    companion object {
        /** vivo's (duration, bounce) springs. The time scale is measured on OriginOS 17.2. */
        fun of(duration: Float, bounce: Float, velocity: Float = 0f, easing: FloatArray? = null): SpringSpec {
            val damping = 1.0 / (1.0 + bounce)
            val scale = if (damping < .95) 1.235 else 1.32
            return SpringSpec(2 * PI / duration * scale, damping, velocity,
                easing?.takeUnless { it[0] == 0f && it[1] == 0f && it[2] == 1f && it[3] == 1f })
        }
    }
}

/** The springs of one leg: centre, width, and how much of the window's height is shown. */
internal class LegSpec(val x: SpringSpec, val y: SpringSpec, val width: SpringSpec, val crop: SpringSpec) {
    fun paced(speed: Float) = LegSpec(x.paced(speed), y.paced(speed), width.paced(speed), crop.paced(speed))

    companion object {
        /** What the launcher uses when it doesn't say, taken from its own transitions. */
        fun default(opening: Boolean): LegSpec {
            if (opening) {
                val rect = SpringSpec.of(.4273f, -.0909f)
                return LegSpec(rect, rect, rect, SpringSpec.of(.3865f, 0f))
            }
            val centre = SpringSpec.of(.7499f, .1364f)
            return LegSpec(centre, centre, SpringSpec.of(.855f, .1364f),
                SpringSpec.of(.9065f, -.0476f, easing = floatArrayOf(.4f, 0f, .6f, 1f)))
        }
    }
}

/** Geometry shared by a transition: the full window and the icon it folds into, in pixels. */
internal class WindowGeometry(val width: Int, val height: Int, val icon: RectF)

/** A window's place on screen, and the height of its visible part in window pixels. */
internal class Pose(var centerX: Float = 0f, var centerY: Float = 0f, var width: Float = 0f, var crop: Float = 0f)

/**
 * Recomputes where SurfaceFlinger has the window, which can't be read back while it is animating.
 * The only thing it reports is how far the width has come between the ends of a leg. That comes in
 * steps, so the springs run on the clock of the frames and are only nudged towards it.
 *
 * Two things follow the recordings instead of SurfaceFlinger, which nobody sees: a closing window's
 * height goes with its width, and one that was swiped away keeps more of the finger's upward speed
 * and a little less of the speed at which it narrows.
 */
internal class WindowMotion(
    private val windowWidth: Int, private val windowHeight: Int,
    private val icon: RectF, start: RectF, opening: Boolean, spec: LegSpec,
    /** The speed [spec] already has, and how much of a flick's height is kept. */
    private val speed: Float = 1f, private val lift: Float = 1f,
) {
    private class Channel(var from: Float, var to: Float, val spec: SpringSpec) {
        val spring = Spring()
        init { if (to != from) spring.velocity = (spec.velocity / (to - from)).toDouble() }

        fun at(seconds: Double) = spring.evaluate(1.0, 2 * PI / spec.omega, spec.damping, seconds)
        fun advance(seconds: Double) = spring.advance(1.0, 2 * PI / spec.omega, spec.damping, seconds)
        fun value(ahead: Double = 0.0): Float {
            val position = (if (ahead != 0.0) at(ahead) else spring.position).toFloat()
            return from + (to - from) * (spec.easing?.let { bezier(it, position) } ?: position)
        }
    }

    private val full = RectF(0f, 0f, windowWidth.toFloat(), windowHeight.toFloat())
    var opening = opening
        private set
    val pose = Pose()
    /** The ends of this leg: the one nearer to the full window, and the one nearer to the icon. */
    var far = RectF(if (opening) full else start)
        private set
    var near = if (opening) RectF(start) else icon
        private set
    /** True after progress has moved, which proves the query works on this build. */
    var moved = false
        private set
    private var last = Float.NaN
    private var fresh = true
    /** Seconds since this leg began. */
    var elapsed = 0.0
        private set
    private var x: Channel
    private var y: Channel
    private var w: Channel
    /** The width on screen. [w] stays in step with SurfaceFlinger. */
    private var shown: Channel
    private var crop: Channel
    /** What a closing window's height is measured against; more than 1 after turning around. */
    private var tall = 1f

    init {
        val end = if (opening) full else icon
        x = Channel(start.centerX(), end.centerX(), spec.x)
        y = Channel(start.centerY(), end.centerY(), spec.y)
        if (!opening && spec.y.velocity != 0f) y = thrown(start.centerY(), end.centerY(), spec.y.velocity)
        w = Channel(start.width(), end.width(), spec.width)
        shown = if (opening || spec.width.velocity == 0f) w
            else Channel(start.width(), end.width(), SpringSpec(spec.width.omega, spec.width.damping, spec.width.velocity * NARROWING))
        crop = Channel(cropOf(start), cropOf(end), spec.crop)
        settle(0.0)
    }

    /** 0 at the icon, 1 at the full window. */
    val openness get() = ((pose.width - icon.width()) / (windowWidth - icon.width())).coerceIn(0f, 1f)

    /** The same within this leg: 0 at [near], 1 at [far]. */
    val travel: Float get() {
        val way = far.width() - near.width()
        return if (way < 1f) (if (opening) 1f else 0f) else ((pose.width - near.width()) / way).coerceIn(0f, 1f)
    }

    /** Turns around on the spot. SurfaceFlinger drops the old speed, and so does this. */
    fun reverse(opening: Boolean, spec: LegSpec) {
        if (opening == this.opening) return
        settle(0.0)
        this.opening = opening
        val end = if (opening) full else icon
        val start = if (opening) icon else full
        far = RectF(full)
        near = icon
        fun turn(from: Float, to: Float, now: Float, s: SpringSpec) =
            Channel(from, to, SpringSpec(s.omega, s.damping, 0f, s.easing)).also {
                it.spring.position = if (to == from) 1.0 else ((now - from) / (to - from)).toDouble()
            }
        x = turn(start.centerX(), end.centerX(), pose.centerX, spec.x)
        y = turn(start.centerY(), end.centerY(), pose.centerY, spec.y)
        w = turn(start.width(), end.width(), w.value(), spec.width)
        shown = turn(start.width(), end.width(), pose.width, spec.width)
        crop = Channel(pose.crop, cropOf(end), SpringSpec(spec.crop.omega, spec.crop.damping, 0f, spec.crop.easing))
        val usual = cropOf(icon) + (cropOf(full) - cropOf(icon)) * Curves.at(Curves.CLOSE_HEIGHT, travel)
        tall = if (opening || usual <= cropOf(icon)) 1f else (pose.crop - cropOf(icon)) / (usual - cropOf(icon))
        fresh = true
        elapsed = 0.0
        last = Float.NaN
    }

    /** The launcher moved the icon, for example because the page was still settling. */
    fun retarget(rect: RectF) {
        icon.set(rect)
        if (opening) return
        x.to = rect.centerX(); y.to = rect.centerY(); w.to = rect.width(); shown.to = rect.width(); crop.to = cropOf(rect)
    }

    /** Moves on by [seconds]. The pose is the one [ahead] of that, or behind it if negative. */
    fun advance(progress: Float, seconds: Double, ahead: Double = 0.0): Pose {
        if (progress in 0f..1f) {
            if (!last.isNaN() && progress != last) moved = true
            last = progress
        }
        var step = seconds
        if (progress > .002f && progress < .985f) {
            val off = timeTo(progress.toDouble()) - seconds
            step += if (fresh) off else (off * PULL).coerceIn(-seconds * MAX_PULL, seconds * MAX_PULL)
            step = step.coerceAtLeast(0.0)
            fresh = false
        }
        elapsed += step
        for (channel in arrayOf(x, y, w, crop)) channel.advance(step)
        if (shown !== w) shown.advance(step)
        settle(ahead.coerceAtLeast(-elapsed))
        return pose
    }

    /** How long the width spring needs, from here, to reach what SurfaceFlinger reports. */
    private fun timeTo(progress: Double): Double {
        var low = -minOf(elapsed, .05)
        var high = .15
        if (w.at(low) >= progress) return low
        if (w.at(high) < progress) return high
        repeat(16) {
            val at = (low + high) * .5
            if (w.at(at) < progress) low = at else high = at
        }
        return high
    }

    private fun settle(ahead: Double) {
        pose.centerX = x.value(ahead)
        pose.centerY = y.value(ahead)
        pose.width = shown.value(ahead).coerceAtLeast(1f)
        pose.crop = (if (opening) crop.value(ahead)
            else cropOf(near) + (cropOf(far) - cropOf(near)) * tall * Curves.at(Curves.CLOSE_HEIGHT, travel))
            .coerceIn(1f, windowHeight.toFloat())
    }

    private fun cropOf(rect: RectF) = min(windowHeight.toFloat(), windowWidth * rect.height() / rect.width())

    /** A swipe always throws the window upwards, and further the longer its way to the icon is. */
    private fun thrown(from: Float, to: Float, velocity: Float) =
        Channel(from, to, SpringSpec(THROW_OMEGA * speed, THROW_DAMPING, velocity * THROW * lift * abs(to - from)))

    private companion object {
        /** How much of a difference to SurfaceFlinger is made up for in one frame, and at most. */
        const val PULL = .12
        const val MAX_PULL = .3
        const val THROW_OMEGA = 10.0
        const val THROW_DAMPING = .85
        const val THROW = .00375f
        const val NARROWING = .89f

        fun bezier(p: FloatArray, x: Float): Float {
            if (x <= 0f || x >= 1f) return x.coerceIn(0f, 1f)
            fun at(a: Float, b: Float, t: Float) = 3 * (1 - t) * (1 - t) * t * a + 3 * (1 - t) * t * t * b + t * t * t
            var low = 0f
            var high = 1f
            repeat(20) { val t = (low + high) / 2; if (at(p[0], p[2], t) < x) low = t else high = t }
            return at(p[1], p[3], high)
        }
    }
}
