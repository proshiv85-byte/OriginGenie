package io.github.genie.originos

import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The app as a bent sheet. The whole page is squeezed between [top] and [bottom], and every row of
 * it travels between the icon's column and the full width on its own: the rows next to the icon
 * come last when opening, and arrive there first when closing.
 *
 * The curves are measurements of how such an animation looks on this phone, taken from screen
 * recordings. They say how far each row is ahead of, or behind, the rectangle SurfaceFlinger moves.
 */
internal class Sheet {
    var top = 0f; private set
    var bottom = 0f; private set
    /** Edges by height, as cubics: 0 at [top], 1 at [bottom]. */
    val left = FloatArray(4)
    val right = FloatArray(4)
    /** How much closer together the page's rows are next to the icon. */
    var squeeze = 0f; private set
    /** The icon is in the upper half of the screen, so the sheet hangs from it. */
    var hanging = false; private set
    var radius = 0f; private set

    private val rows = FloatArray(4)
    private var before = FloatArray(0)
    private var fading = 0.0
    private var age = 0.0

    /** Everything that makes up the shape, so that one can pass into another. */
    fun shape() = floatArrayOf(top, bottom, squeeze, radius, *left, *right)

    /** Goes on from [shape], whatever it was, and gets to where it should be within [seconds]. */
    fun continueFrom(shape: FloatArray, seconds: Double) {
        before = shape.copyOf()
        fading = seconds
        age = -1.0
    }

    /** [weight] is 0 for the plain rectangle and 1 for the full bend. */
    fun update(motion: WindowMotion, geometry: WindowGeometry, weight: Float, iconRadius: Float, fullRadius: Float, seconds: Double,
               stretch: Float = 1f, corners: Float = 1f) {
        val pose = motion.pose
        // How far the window has come since it was let go counts, not how large it is.
        val travel = motion.travel
        val far = motion.far
        val near = motion.near
        fun curve(open: FloatArray, close: FloatArray) = Curves.at(if (motion.opening) open else close, travel)

        val scale = pose.width / geometry.width
        val height = pose.crop * scale
        hanging = geometry.icon.centerY() < geometry.height * .5f
        val above = near.top - far.top
        val below = far.bottom - near.bottom
        val lead = curve(Curves.OPEN_LEAD, Curves.CLOSE_LEAD) * weight * stretch
        // An edge can't fall further behind than where it started.
        val lag = (curve(Curves.OPEN_LAG, Curves.CLOSE_LAG) * weight * stretch).coerceAtMost(travel)
        top = pose.centerY - height / 2 + if (hanging) lag * above else -lead * above
        bottom = pose.centerY + height / 2 + if (hanging) lead * below else -lag * below

        for (i in 0..3) {
            val row = curve(Curves.OPEN_ROWS[i], Curves.CLOSE_ROWS[i]) * weight
            rows[if (hanging) 3 - i else i] = row.coerceAtLeast(-travel - .05f)
        }
        val from = pose.centerX - pose.width / 2
        cubic(rows, from, far.left - near.left, left)
        cubic(rows, from + pose.width, far.right - near.right, right)
        squeeze = curve(Curves.OPEN_SQUEEZE, Curves.CLOSE_SQUEEZE) * weight
        val corner = curve(Curves.OPEN_CORNER, Curves.CLOSE_CORNER) * geometry.width * corners
        // Both ends belong to someone else: the launcher's icon, and the full window.
        val arriving = 1 - Curves.ease(motion.openness / .12f)
        val full = Curves.ease((travel - .88f) / .12f)
        val flying = corner + (fullRadius * scale - corner) * full
        radius = flying + (iconRadius * scale - flying) * arriving

        if (before.isNotEmpty()) {
            // The new motion counts from its first frame on; only the difference in shape fades.
            if (age < 0) shape().forEachIndexed { i, now -> before[i] -= now }
            age = if (age < 0) 0.0 else age + seconds
            val rest = 1 - Curves.ease((age / fading).toFloat())
            if (rest <= 0f) before = FloatArray(0) else add(before, rest)
        }
        bottom = maxOf(bottom, top + geometry.icon.height() * .5f)
    }

    /** The plain window at [rect], [rest] of the way back to the shape it had. */
    fun flatten(rect: RectF, radius: Float, shape: FloatArray, rest: Float) {
        top = rect.top; bottom = rect.bottom; squeeze = 0f; this.radius = radius
        left.fill(0f); right.fill(0f)
        left[0] = rect.left; right[0] = rect.right
        val flat = shape()
        add(FloatArray(shape.size) { shape[it] - flat[it] }, rest)
    }

    /** Adds [part] of [difference], in the order of [shape]. */
    private fun add(difference: FloatArray, part: Float) {
        top += difference[0] * part
        bottom += difference[1] * part
        squeeze += difference[2] * part
        radius += difference[3] * part
        for (i in 0..3) {
            left[i] += difference[4 + i] * part
            right[i] += difference[8 + i] * part
        }
    }

    fun x(edge: FloatArray, row: Float) = edge[0] + row * (edge[1] + row * (edge[2] + row * edge[3]))
    fun width(row: Float) = x(right, row) - x(left, row)

    /** Whether the sheet is over a point of the screen. Its corners count as square. */
    fun covers(across: Float, down: Float): Boolean {
        if (down < top || down > bottom || bottom <= top) return false
        val row = (down - top) / (bottom - top)
        return across >= x(left, row) && across <= x(right, row)
    }

    /**
     * A leaning rectangle, the only shape a real window can take: [rect] is its place at half height, and
     * its bottom is [lean] further right than its top. With [before] cut off on the left and [after] on
     * the right, it is nowhere wider than the sheet.
     */
    class Area(val rect: RectF, val lean: Float, val before: Float, val after: Float, val radius: Float) {
        /** The sheet has this very shape. */
        val straight = before < .5f && after < .5f

        fun shift(row: Float) = lean * (row - .5f)
    }

    /** The one that comes closest to where the page is drawn. */
    fun area(): Area {
        var from = 0f
        var to = 0f
        var lean = 0f
        var spread = 0f
        for (i in 0..ROWS) {
            val row = i.toFloat() / ROWS
            val l = x(left, row)
            val r = x(right, row)
            from += l / (ROWS + 1); to += r / (ROWS + 1)
            lean += (row - .5f) * (l + r) / 2
            spread += (row - .5f) * (row - .5f)
        }
        lean /= spread
        var before = 0f
        var after = 0f
        for (i in 0..ROWS) {
            val row = i.toFloat() / ROWS
            val shift = lean * (row - .5f)
            before = maxOf(before, x(left, row) - from - shift)
            after = maxOf(after, to + shift - x(right, row))
        }
        return Area(RectF(from, top, maxOf(to, from + 1), bottom), lean, before, after, radius)
    }

    /**
     * Takes the last bit of bend out of an opening window. From [STRAIGHT] on it has exactly the shape of
     * its [area], and the real window can take over. The closest shape would pull some of the edges back
     * while the window still grows, and one that holds the sheet would be far off, so it is in between.
     */
    fun straighten(openness: Float) {
        val part = Curves.ease((openness - BENT) / (STRAIGHT - BENT))
        if (part <= 0f) return
        val area = area()
        var before = 0f
        var after = 0f
        for (i in 0..ROWS) {
            val row = i.toFloat() / ROWS
            before = maxOf(before, area.rect.left + area.shift(row) - x(left, row))
            after = maxOf(after, x(right, row) - area.rect.right - area.shift(row))
        }
        fun line(edge: FloatArray, middle: Float) {
            val straight = floatArrayOf(middle - area.lean / 2, area.lean, 0f, 0f)
            for (i in 0..3) edge[i] += (straight[i] - edge[i]) * part
        }
        line(left, area.rect.left - before / 2)
        line(right, area.rect.right + after / 2)
        squeeze *= 1 - part
    }

    /** Walks around the sheet with [point], corners included. */
    fun outline(point: (Float, Float) -> Unit) {
        val height = bottom - top
        val r1 = min(radius, min(width(0f), height) * .5f).coerceAtLeast(0f)
        val r2 = min(radius, min(width(1f), height) * .5f).coerceAtLeast(0f)
        fun side(edge: FloatArray, sign: Float, down: Boolean) {
            fun at(y: Float, inset: Float) = point(x(edge, ((y - top) / height).coerceIn(0f, 1f)) + sign * inset, y)
            val total = 2 * ARC + SIDE
            for (k in 0..total) {
                val i = if (down) k else total - k
                when {
                    i <= ARC -> { val a = PI / 2 * i / ARC; at(top + r1 * (1 - cos(a)).toFloat(), r1 * (1 - sin(a)).toFloat()) }
                    i >= ARC + SIDE -> { val a = PI / 2 * (total - i) / ARC; at(bottom - r2 * (1 - cos(a)).toFloat(), r2 * (1 - sin(a)).toFloat()) }
                    else -> at(top + r1 + (height - r1 - r2) * (i - ARC) / SIDE, 0f)
                }
            }
        }
        side(right, -1f, true)
        side(left, 1f, false)
    }

    /** Which row of the page is shown at [row] of the sheet. The shader does the same. */
    fun page(row: Float): Float {
        val t = if (hanging) 1 - row else row
        val b = 1 + squeeze
        val v = 2 * t / (b + sqrt((b * b - 4 * squeeze * t).coerceAtLeast(0f)))
        return if (hanging) 1 - v else v
    }

    /** The cubic through base + rows * reach at 0, 1/3, 2/3 and 1. */
    private fun cubic(rows: FloatArray, base: Float, reach: Float, out: FloatArray) {
        val (a, b, c, d) = rows
        out[0] = base + reach * a
        out[1] = reach * (-5.5f * a + 9f * b - 4.5f * c + d)
        out[2] = reach * (9f * a - 22.5f * b + 18f * c - 4.5f * d)
        out[3] = reach * (-4.5f * a + 13.5f * b - 13.5f * c + 4.5f * d)
    }

    companion object {
        private const val ROWS = 16
        /** An opening window is bent as measured up to here. */
        private const val BENT = .95f
        /** What is left by then is a few pixels, and gone from here on. */
        const val STRAIGHT = .985f
        private const val ARC = 12
        private const val SIDE = 24

        /** Draws the page: `page` is the captured window, in window pixels. */
        const val SHADER = """
            uniform shader page;
            uniform float2 size;
            uniform float2 span;
            uniform float4 left;
            uniform float4 right;
            uniform float squeeze;
            uniform float hanging;
            float edge(float4 e, float q) { return e.x + q * (e.y + q * (e.z + q * e.w)); }
            half4 at(float2 p) {
                float q = clamp((p.y - span.x) / (span.y - span.x), 0.0, 1.0);
                float l = edge(left, q);
                float u = clamp((p.x - l) / max(edge(right, q) - l, 1.0), 0.0, 1.0);
                float t = mix(q, 1.0 - q, hanging);
                float b = 1.0 + squeeze;
                float v = 2.0 * t / (b + sqrt(max(b * b - 4.0 * squeeze * t, 0.0)));
                return page.eval(float2(u, mix(v, 1.0 - v, hanging)) * size);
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

/** Measured at [KNOTS], by how far the window is open. */
internal object Curves {
    private val KNOTS = floatArrayOf(0f, .1f, .15f, .2f, .3f, .4f, .5f, .6f, .7f, .8f, .9f, .95f, 1f)

    /** Lead of four rows, from the far edge to the one at the icon, as a share of the way to full width. */
    val OPEN_ROWS = arrayOf(
        floatArrayOf(0f, -.100f, -.060f, -.020f, .035f, .055f, .056f, .048f, .045f, .040f, .028f, .016f, 0f),
        floatArrayOf(0f, -.100f, -.121f, -.142f, -.156f, -.159f, -.152f, -.134f, -.110f, -.083f, -.047f, -.027f, 0f),
        floatArrayOf(0f, -.100f, -.138f, -.176f, -.244f, -.282f, -.294f, -.282f, -.247f, -.193f, -.111f, -.065f, 0f),
        floatArrayOf(0f, -.100f, -.160f, -.218f, -.286f, -.348f, -.380f, -.382f, -.354f, -.286f, -.173f, -.101f, 0f))
    val CLOSE_ROWS = arrayOf(
        floatArrayOf(0f, .055f, .090f, .131f, .182f, .193f, .174f, .155f, .131f, .094f, .052f, .028f, 0f),
        floatArrayOf(0f, .023f, .039f, .063f, .090f, .093f, .086f, .077f, .064f, .050f, .029f, .015f, 0f),
        floatArrayOf(0f, -.010f, -.012f, -.010f, -.008f, -.011f, -.010f, -.006f, -.001f, .005f, .004f, .002f, 0f),
        floatArrayOf(0f, -.030f, -.054f, -.079f, -.110f, -.119f, -.114f, -.092f, -.065f, -.040f, -.021f, -.011f, 0f))
    /** How far the far edge is ahead, and the edge at the icon behind, as a share of their ways. */
    val OPEN_LEAD = floatArrayOf(0f, -.073f, -.102f, -.131f, -.084f, -.012f, -.002f, .004f, .003f, -.003f, 0f, 0f, 0f)
    val CLOSE_LEAD = floatArrayOf(0f, .027f, .041f, .045f, .022f, .007f, .003f, 0f, -.003f, -.004f, 0f, 0f, 0f)
    val OPEN_LAG = floatArrayOf(0f, .013f, .019f, .025f, .082f, .182f, .257f, .340f, .378f, .366f, .240f, .140f, 0f)
    val CLOSE_LAG = floatArrayOf(0f, .006f, .014f, .032f, .077f, .122f, .149f, .174f, .180f, .159f, .090f, .045f, 0f)
    val OPEN_SQUEEZE = FloatArray(13)
    val CLOSE_SQUEEZE = floatArrayOf(0f, .20f, .33f, .41f, .45f, .39f, .31f, .22f, .15f, .11f, .07f, .03f, 0f)
    /** A closing window's height for its width: 1 as at the start, 0 as at the icon. */
    val CLOSE_HEIGHT = floatArrayOf(0f, .066f, .111f, .163f, .285f, .426f, .572f, .711f, .831f, .923f, .980f, .995f, 1f)
    /** Corner radius as a share of the screen's width. */
    val OPEN_CORNER = floatArrayOf(.061f, .062f, .064f, .066f, .070f, .073f, .075f, .076f, .077f, .078f, .080f, .085f, .092f)
    val CLOSE_CORNER = floatArrayOf(.061f, .055f, .058f, .065f, .088f, .108f, .127f, .143f, .155f, .165f, .160f, .125f, .092f)

    fun ease(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }

    /** Smooth, and never past the measured values on either side. */
    fun at(values: FloatArray, openness: Float): Float {
        val x = openness.coerceIn(0f, 1f)
        var i = 0
        while (i < KNOTS.size - 2 && x > KNOTS[i + 1]) i++
        fun slope(k: Int) = (values[k + 1] - values[k]) / (KNOTS[k + 1] - KNOTS[k])
        fun tangent(k: Int): Float {
            if (k == 0) return slope(0)
            if (k == KNOTS.size - 1) return slope(k - 1)
            val a = slope(k - 1)
            val b = slope(k)
            return if (a * b <= 0f) 0f else 2 * a * b / (a + b)
        }
        val h = KNOTS[i + 1] - KNOTS[i]
        val t = (x - KNOTS[i]) / h
        val t2 = t * t
        val t3 = t2 * t
        return (2 * t3 - 3 * t2 + 1) * values[i] + (t3 - 2 * t2 + t) * h * tangent(i) +
            (3 * t2 - 2 * t3) * values[i + 1] + (t3 - t2) * h * tangent(i + 1)
    }

    /**
     * How much of the icon covers the app: it gives way as soon as the window leaves the icon, and
     * comes back when the window has nearly the icon's size.
     */
    fun iconCover(openness: Float, opening: Boolean) =
        1f - if (opening) ease((openness - .08f) / .12f) else ease((openness - .03f) / .11f)
}
