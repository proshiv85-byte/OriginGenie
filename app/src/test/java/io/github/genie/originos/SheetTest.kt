package io.github.genie.originos

import android.graphics.RectF
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SheetTest {
    /** Firefox's icon on the phone the reference was recorded on. */
    private val low = RectF(443f, 2242f, 667f, 2466f)
    private val high = RectF(113f, 1251f, 337f, 1475f)

    private fun copy(r: RectF) = RectF(r.left, r.top, r.right, r.bottom)

    private class Shot(val openness: Float, val top: Float, val bottom: Float, val first: Float, val middle: Float, val last: Float)

    private fun play(icon: RectF, opening: Boolean, check: (Sheet, Float) -> Unit = { _, _ -> }): List<Shot> {
        val geometry = WindowGeometry(1440, 3168, icon)
        val full = RectF(0f, 0f, 1440f, 3168f)
        val motion = WindowMotion(1440, 3168, icon, if (opening) copy(icon) else full, opening, LegSpec.default(opening))
        val sheet = Sheet()
        return (0..160).map {
            motion.advance(-1f, 1 / 240.0)
            sheet.update(motion, geometry, 1f, 578f, 132f, 1 / 240.0)
            check(sheet, motion.openness)
            Shot(motion.openness, sheet.top / 3168, sheet.bottom / 3168, sheet.width(.08f) / 1440, sheet.width(.5f) / 1440, sheet.width(.94f) / 1440)
        }
    }

    /** Edges and widths read off the recording, matched by where the top is. Rounded corners are extrapolated. */
    private fun matches(shots: List<Shot>, vararg reference: FloatArray) {
        for ((top, bottom, first, middle, last) in reference.map { it.toList() }) {
            val at = shots.minBy { abs(it.top - top) }
            assertEquals("bottom at top $top", bottom, at.bottom, .012f)
            assertEquals("far width at top $top", first, at.first, .035f)
            assertEquals("middle width at top $top", middle, at.middle, .035f)
            assertEquals("near width at top $top", last, at.last, .035f)
        }
    }

    @Test fun aTouchHitsTheBentWindowOnly() {
        for (icon in listOf(low, high)) play(icon, true) { sheet, openness ->
            for (row in listOf(.02f, .3f, .5f, .7f, .98f)) {
                val y = sheet.top + row * (sheet.bottom - sheet.top)
                val left = sheet.x(sheet.left, row)
                val right = sheet.x(sheet.right, row)
                assertTrue("inside at $openness", sheet.covers((left + right) / 2, y) && sheet.covers(left + 2, y) && sheet.covers(right - 2, y))
                assertTrue("beside at $openness", !sheet.covers(left - 2, y) && !sheet.covers(right + 2, y))
            }
            val middle = sheet.x(sheet.left, .5f) + sheet.width(.5f) / 2
            assertTrue("above and below at $openness", !sheet.covers(middle, sheet.top - 2) && !sheet.covers(middle, sheet.bottom + 2))
        }
    }

    /** The app gets its touches through a real window behind the sheet: near the drawn page, and not to be seen. */
    @Test fun theRealWindowIsHiddenRightBehindTheSheet() {
        var checked = 0
        for (icon in listOf(low, high)) play(icon, true) { sheet, openness ->
            if (openness < .85f) return@play
            sheet.straighten(openness)
            // In parts of the page's width.
            val off = if (openness > .97f) .02f else if (openness > .9f) .05f else .07f
            val area = sheet.area()
            assertEquals(sheet.top, area.rect.top, .01f)
            assertEquals(sheet.bottom, area.rect.bottom, .01f)
            for (i in 0..50) {
                val row = i / 50f
                val left = area.rect.left + area.shift(row)
                val right = area.rect.right + area.shift(row)
                assertEquals("left at $openness", sheet.x(sheet.left, row), left, 1440 * off)
                assertEquals("right at $openness", sheet.x(sheet.right, row), right, 1440 * off)
                // The session keeps another 3 px away.
                assertTrue("sticks out on the left at $openness", left + area.before > sheet.x(sheet.left, row) - 1.5f)
                assertTrue("sticks out on the right at $openness", right - area.after < sheet.x(sheet.right, row) + 1.5f)
            }
            checked++
        }
        assertTrue("only $checked frames compared", checked > 100)
    }

    /** The real window takes over from its picture, which must not be seen. */
    @Test fun theLastBitOfBendGoesUnnoticed() {
        for (icon in listOf(low, high)) {
            var last: FloatArray? = null
            var straight = 0
            play(icon, true) { sheet, openness ->
                fun edges() = FloatArray(22) { if (it < 11) -sheet.x(sheet.left, it / 10f) else sheet.x(sheet.right, (it - 11) / 10f) }
                val bent = edges()
                val shape = sheet.shape()
                sheet.straighten(openness)
                val now = edges()
                if (openness < .95f) assertTrue("changed at $openness", shape.contentEquals(sheet.shape()))
                for (i in now.indices) assertEquals("edge $i at $openness", bent[i], now[i], 1440 * .025f)
                last?.let { before -> for (i in now.indices) if (openness > .9f) assertTrue("edge $i went back at $openness", now[i] > before[i] - 3f) }
                last = now
                if (openness >= Sheet.STRAIGHT) {
                    assertTrue("still bent at $openness", sheet.area().straight)
                    straight++
                }
            }
            assertTrue("only $straight frames compared", straight > 50)
        }
    }

    @Test fun openingMatchesTheRecording() = matches(play(low, true),
        floatArrayOf(.424f, .783f, .555f, .35f, .24f), floatArrayOf(.323f, .795f, .65f, .475f, .34f),
        floatArrayOf(.242f, .817f, .745f, .585f, .46f), floatArrayOf(.164f, .854f, .835f, .71f, .60f))

    @Test fun closingMatchesTheRecording() = matches(play(low, false),
        floatArrayOf(.183f, .913f, .89f, .835f, .775f), floatArrayOf(.285f, .871f, .815f, .735f, .655f),
        floatArrayOf(.383f, .837f, .73f, .64f, .54f), floatArrayOf(.499f, .803f, .61f, .52f, .40f),
        floatArrayOf(.577f, .790f, .455f, .375f, .285f))

    /** A window let go of by a finger: where from, at what speed, and what was on screen after so many milliseconds. */
    private fun matchesSwipe(from: RectF, up: Float, narrower: Float, vararg reference: FloatArray) {
        val icon = RectF(443f, 2239f, 667f, 2463f)
        val usual = LegSpec.default(false)
        fun SpringSpec.at(v: Float) = SpringSpec(omega, damping, v, easing)
        val sheet = Sheet()
        for (r in reference) {
            // The recording's clock is known to about half a frame.
            val off = (-6..6 step 2).minOf { shift ->
                val motion = WindowMotion(1440, 3168, icon, from, false, LegSpec(usual.x, usual.y.at(up), usual.width.at(narrower), usual.crop))
                repeat(r[0].toInt() + shift) { motion.advance(-1f, .001) }
                sheet.update(motion, WindowGeometry(1440, 3168, icon), 1f, 578f, 132f, .001)
                listOf(r[1] - sheet.top / 3168, r[2] - sheet.bottom / 3168, r[3] - sheet.width(.22f) / 1440,
                    r[4] - sheet.width(.54f) / 1440, r[5] - sheet.width(.86f) / 1440).maxOf { abs(it) }
            }
            assertTrue("off by $off after ${r[0]} ms", off < .03f)
        }
    }

    @Test fun aFastFlickMatchesTheRecording() = matchesSwipe(RectF(0f, 0f, 1440f, 3168f), -1259f, -9726f,
        floatArrayOf(56f, .186f, .764f, .774f, .716f, .659f), floatArrayOf(89f, .293f, .696f, .659f, .590f, .501f),
        floatArrayOf(123f, .384f, .669f, .558f, .481f, .392f), floatArrayOf(156f, .449f, .677f, .458f, .390f, .310f),
        floatArrayOf(188f, .501f, .696f, .368f, .319f, .256f))

    @Test fun aDraggedWindowMatchesTheRecording() {
        matchesSwipe(RectF(327f, 288f, 1113f, 2018f), -537f, -4320f,
            floatArrayOf(78f, .222f, .567f, .423f, .393f, .354f), floatArrayOf(111f, .308f, .573f, .365f, .336f, .278f),
            floatArrayOf(146f, .389f, .597f, .305f, .298f, .221f))
        matchesSwipe(RectF(476f, 419f, 964f, 1492f), -573f, -39f,
            floatArrayOf(107f, .258f, .553f, .296f, .284f, .259f), floatArrayOf(140f, .333f, .600f, .276f, .262f, .234f),
            floatArrayOf(174f, .405f, .640f, .257f, .247f, .210f))
    }

    @Test fun oneShapePassesIntoTheNext() {
        val sheet = Sheet()
        val opening = WindowMotion(1440, 3168, copy(low), copy(low), true, LegSpec.default(true))
        repeat(12) { opening.advance(-1f, 1 / 120.0); sheet.update(opening, WindowGeometry(1440, 3168, low), 1f, 578f, 132f, 1 / 120.0) }
        val before = sheet.shape()
        val pose = opening.pose
        val rect = RectF(pose.centerX - pose.width / 2, 900f, pose.centerX + pose.width / 2, 2600f)
        val closing = WindowMotion(1440, 3168, copy(low), rect, false, LegSpec.default(false))
        sheet.continueFrom(before, .15)
        sheet.update(closing, WindowGeometry(1440, 3168, low), 1f, 578f, 132f, 0.0)
        sheet.shape().zip(before).forEach { (a, b) -> assertEquals(b, a, .01f) }
    }

    @Test fun aHighIconBendsTheOtherWay() {
        for (opening in listOf(true, false)) {
            val bent = play(high, opening).filter { it.openness in .3f..(.7f) }
            assertTrue(bent.isNotEmpty() && bent.all { it.last > it.first * 1.15f })
        }
    }

    @Test fun startsAndEndsAsTheIconAndTheFullWindow() {
        for (icon in listOf(low, high)) for (opening in listOf(true, false)) {
            for (full in listOf(true, false)) {
                val sheet = Sheet()
                val motion = WindowMotion(1440, 3168, icon, if (opening) copy(icon) else RectF(0f, 0f, 1440f, 3168f), opening, LegSpec.default(opening))
                if (full != !opening) motion.advance(-1f, 5.0)
                sheet.update(motion, WindowGeometry(1440, 3168, icon), 1f, 578f, 132f, .01)
                val r = if (full) RectF(0f, 0f, 1440f, 3168f) else icon
                for (row in listOf(0f, .5f, 1f)) {
                    assertEquals(r.left, sheet.x(sheet.left, row), .5f)
                    assertEquals(r.right, sheet.x(sheet.right, row), .5f)
                }
                assertEquals(r.top, sheet.top, .5f)
                assertEquals(r.bottom, sheet.bottom, .5f)
                assertEquals(if (full) 132f else 578f * icon.width() / 1440, sheet.radius, .5f)
            }
        }
    }

    @Test fun theWholePageIsAlwaysShownInOrder() {
        for (icon in listOf(low, high)) for (opening in listOf(true, false)) play(icon, opening) { sheet, _ ->
            assertEquals(0f, sheet.page(0f), 1e-4f)
            assertEquals(1f, sheet.page(1f), 1e-4f)
            assertTrue((1..20).all { sheet.page(it / 20f) > sheet.page((it - 1) / 20f) })
            assertTrue((0..20).all { sheet.width(it / 20f) > 150f })
        }
    }

    @Test fun theOutlineStaysInsideTheSheet() {
        for (opening in listOf(true, false)) play(low, opening) { sheet, _ ->
            var count = 0
            sheet.outline { x, y ->
                count++
                val row = (y - sheet.top) / (sheet.bottom - sheet.top)
                assertTrue(y >= sheet.top - .1f && y <= sheet.bottom + .1f)
                assertTrue(x >= sheet.x(sheet.left, row) - .1f && x <= sheet.x(sheet.right, row) + .1f)
            }
            assertTrue(count > 40)
        }
    }

    /** No jump of more than a few pixels per frame beyond the window's own speed. */
    @Test fun turningAroundIsSmooth() {
        val geometry = WindowGeometry(1440, 3168, low)
        val motion = WindowMotion(1440, 3168, copy(low), copy(low), true, LegSpec.default(true))
        val sheet = Sheet()
        var before = 0f
        for (i in 0..100) {
            if (i == 18) {
                motion.reverse(false, LegSpec.default(false))
                sheet.continueFrom(sheet.shape(), .15)
            }
            motion.advance(-1f, 1 / 120.0)
            sheet.update(motion, geometry, 1f, 578f, 132f, 1 / 120.0)
            if (i in 18..60) assertTrue("frame $i", abs(sheet.width(.9f) - before) < 45f)
            before = sheet.width(.9f)
        }
    }

    @Test fun theIconLeavesEarlyAndArrivesLast() {
        assertEquals(1f, Curves.iconCover(.05f, true), 1e-3f)
        assertEquals(0f, Curves.iconCover(.2f, true), 1e-3f)
        assertEquals(0f, Curves.iconCover(.14f, false), 1e-3f)
        assertEquals(1f, Curves.iconCover(0f, false), 1e-3f)
    }

    /** Whatever the sliders say, the sheet keeps its order and its ends. */
    @Test fun extremeSettingsStayInShape() {
        for (opening in listOf(true, false)) for (bend in listOf(0f, 1.5f)) for (stretch in listOf(0f, 1.5f))
            for (corners in listOf(0f, 2f)) for (lift in listOf(0f, 2f)) for (speed in listOf(.5f, 1.5f)) for (y in listOf(700f, 2351f)) {
                val icon = RectF(113f, y - 112, 337f, y + 112)
                val full = RectF(0f, 0f, 1440f, 3168f)
                val usual = LegSpec.default(opening)
                val leg = LegSpec(usual.x, SpringSpec(usual.y.omega, usual.y.damping, if (opening) 0f else -1259f), usual.width, usual.crop)
                val motion = WindowMotion(1440, 3168, copy(icon), if (opening) copy(icon) else full, opening, leg.paced(speed), speed, lift)
                val sheet = Sheet()
                val what = "opening=$opening bend=$bend stretch=$stretch corners=$corners lift=$lift speed=$speed y=$y"
                repeat(500) {
                    motion.advance(-1f, 1 / 120.0)
                    sheet.update(motion, WindowGeometry(1440, 3168, icon), bend, 578f, 132f, 1 / 120.0, stretch, corners)
                    assertTrue(what, sheet.bottom - sheet.top >= 111f)
                    for (row in 0..10) assertTrue("$what: ${sheet.width(row / 10f)} wide at $row", sheet.width(row / 10f) > 60f)
                }
                val end = if (opening) full else icon
                assertTrue(what, abs(sheet.top - end.top) < 6 && abs(sheet.bottom - end.bottom) < 6 && abs(sheet.width(.5f) - end.width()) < 6)
            }
    }

    /** Twice the speed is the same movement in half the time. */
    @Test fun speedChangesOnlyTheTiming() {
        fun at(speed: Float, seconds: Double): Sheet {
            val icon = RectF(443f, 2239f, 667f, 2463f)
            val usual = LegSpec.default(false)
            val leg = LegSpec(usual.x, SpringSpec(usual.y.omega, usual.y.damping, -1259f), usual.width, usual.crop)
            val motion = WindowMotion(1440, 3168, icon, RectF(0f, 0f, 1440f, 3168f), false, leg.paced(speed), speed)
            motion.advance(-1f, seconds)
            return Sheet().also { it.update(motion, WindowGeometry(1440, 3168, icon), 1f, 578f, 132f, 0.0) }
        }
        for (ms in listOf(60, 120, 200, 320)) {
            val slow = at(.5f, ms * .002); val usual = at(1f, ms * .001); val fast = at(1.5f, ms * .001 / 1.5)
            for (other in listOf(slow, fast)) {
                assertTrue(abs(other.top - usual.top) < 1f && abs(other.bottom - usual.bottom) < 1f && abs(other.width(.5f) - usual.width(.5f)) < 1f)
            }
        }
    }
}
