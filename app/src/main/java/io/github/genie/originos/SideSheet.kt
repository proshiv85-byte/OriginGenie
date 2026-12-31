package io.github.genie.originos

import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * A small window as a sheet that is pulled into the bubble at the side of the screen. Its columns
 * shrink to the bubble's height one after the other, the ones next to the bubble first, and the far
 * side follows last. Restoring the window is the same way back.
 */
internal class SideSheet(private val window: RectF, private val bubble: RectF, private val windowRadius: Float, private val bubbleRadius: Float) {
    /** Which side the bubble is on: 1 for the right, -1 for the left. */
    val side = if (bubble.centerX() >= window.centerX()) 1 else -1

    /** The edge away from the bubble, and the one next to it. */
    var far = 0f; private set
    var near = 0f; private set
    /** How far a column is on its way to the bubble's height: this much at [far], and [lead] more at [near]. */
    var start = 0f; private set
    var lead = 0f; private set

    /**
     * [openness] is the size of the window in the stock animation: 1 for the window, 0 for the bubble.
     * [bend] is how much earlier the columns next to the bubble shrink, and [stretch] how far the two
     * ends come apart on the way.
     */
    fun update(openness: Float, bend: Float, stretch: Float) {
        // The stock spring does nearly everything in its first third. That is too fast to see a shape in.
        val gone = 1 - openness.coerceIn(0f, 1f).pow(PACE)
        lead = LEAD * bend
        start = gone * (1 + lead) - lead
        val ahead = 1 - (1 - gone) * (1 - gone)
        val even = Curves.ease(gone)
        val right = side > 0
        far = mix(if (right) window.left else window.right, if (right) bubble.left else bubble.right, even.pow(maxOf(stretch, 1f)))
        near = mix(if (right) window.right else window.left, if (right) bubble.right else bubble.left, even + (ahead - even) * min(stretch, 1f))
    }

    /** Where the edges are at [part] of the way from [far] to [near]. The shader does the same. */
    fun top(part: Float) = mix(window.top, bubble.top, closed(part))
    fun bottom(part: Float) = mix(window.bottom, bubble.bottom, closed(part))
    fun closed(part: Float) = Curves.ease(start + lead * part)

    /** Walks around the sheet with [point], corners included. */
    fun outline(point: (Float, Float) -> Unit) {
        val width = abs(near - far)
        fun radius(part: Float) =
            min(mix(windowRadius, bubbleRadius, closed(part)), min(width, bottom(part) - top(part)) / 2).coerceAtLeast(0f)
        val r1 = radius(0f)
        val r2 = radius(1f)
        fun edge(lower: Boolean, back: Boolean) {
            fun at(x: Float, inset: Float) {
                val part = (x / width).coerceIn(0f, 1f)
                point(far + side * x, if (lower) bottom(part) - inset else top(part) + inset)
            }
            val total = 2 * ARC + SIDE
            for (k in 0..total) {
                val i = if (back) total - k else k
                when {
                    i <= ARC -> { val a = PI / 2 * i / ARC; at(r1 * (1 - cos(a)).toFloat(), r1 * (1 - sin(a)).toFloat()) }
                    i >= ARC + SIDE -> { val a = PI / 2 * (total - i) / ARC; at(width - r2 * (1 - cos(a)).toFloat(), r2 * (1 - sin(a)).toFloat()) }
                    else -> at(r1 + (width - r1 - r2) * (i - ARC) / SIDE, 0f)
                }
            }
        }
        edge(lower = false, back = false)
        edge(lower = true, back = true)
    }

    private fun mix(from: Float, to: Float, part: Float) = from + (to - from) * part

    companion object {
        /** The bubble's plate, and how much of the window it covers. */
        const val PLATE_COLOR = 0xFFF4F4F4.toInt()
        fun cover(openness: Float) = 1 - Curves.ease((openness - .04f) / .2f)

        private const val LEAD = .8f
        private const val PACE = .65f
        private const val ARC = 12
        private const val SIDE = 40

        /** Draws the page: `page` is the captured window, in its own pixels. */
        const val SHADER = """
            uniform shader page;
            uniform float2 size;
            uniform float2 span;
            uniform float2 ramp;
            uniform float4 rows;
            half4 at(float2 p) {
                float u = clamp((p.x - span.x) / (span.y - span.x), 0.0, 1.0);
                float t = clamp(ramp.x + ramp.y * u, 0.0, 1.0);
                float k = t * t * (3.0 - 2.0 * t);
                float top = mix(rows.x, rows.z, k);
                float v = clamp((p.y - top) / max(mix(rows.y, rows.w, k) - top, 1.0), 0.0, 1.0);
                return page.eval(float2(span.y < span.x ? 1.0 - u : u, v) * size);
            }
            half4 main(float2 p) {
                half4 sum = half4(0.0);
                for (int i = 0; i < 4; i++) {
                    float y = p.y - 0.375 + 0.25 * float(i);
                    sum += at(float2(p.x - 0.25, y)) + at(float2(p.x + 0.25, y));
                }
                return sum * 0.125;
            }
        """
    }
}

/** The spring the stock animation follows, fitted to a recording of it: it is over after [DURATION] ms. */
internal object SideCurve {
    const val DURATION = 400f
    private const val RATE = .02342f
    private val whole = way(DURATION)

    private fun way(ms: Float) = 1 - (1 + RATE * ms) * exp(-RATE * ms)

    /** How large the window is [ms] after the start, as in [SideSheet.update]. */
    fun openness(ms: Float, restoring: Boolean, speed: Float): Float {
        val done = (way((ms * speed).coerceIn(0f, DURATION)) / whole).coerceIn(0f, 1f)
        return if (restoring) done else 1 - done
    }
}
