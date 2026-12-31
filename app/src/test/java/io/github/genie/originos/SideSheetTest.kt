package io.github.genie.originos

import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SideSheetTest {
    // As on the phone, and the same thing on the other side.
    private val window = RectF(180f, 684f, 1260f, 2484f)
    private val right = RectF(1230f, 1486f, 1524f, 1682f)
    private val left = RectF(-84f, 1486f, 210f, 1682f)

    private fun points(sheet: SideSheet) = ArrayList<Pair<Float, Float>>().also { sheet.outline { x, y -> it += x to y } }

    private fun assertIs(rect: RectF, sheet: SideSheet) {
        val all = points(sheet)
        assertEquals(rect.left, all.minOf { it.first }, .01f)
        assertEquals(rect.right, all.maxOf { it.first }, .01f)
        assertEquals(rect.top, all.minOf { it.second }, .01f)
        assertEquals(rect.bottom, all.maxOf { it.second }, .01f)
    }

    @Test fun startsAsTheWindowAndEndsAsTheBubble() {
        for (bubble in listOf(right, left)) for (bend in listOf(0f, .6f, 1f, 1.5f)) {
            val sheet = SideSheet(window, bubble, 40f, 60f)
            sheet.update(1f, bend, bend); assertIs(window, sheet)
            sheet.update(0f, bend, bend); assertIs(bubble, sheet)
        }
    }

    @Test fun nextToTheBubbleItIsNarrowerThanFarAway() {
        val sheet = SideSheet(window, right, 40f, 60f)
        sheet.update(.4f, 1f, 1f)
        val near = sheet.bottom(1f) - sheet.top(1f)
        val far = sheet.bottom(0f) - sheet.top(0f)
        assertTrue("$near $far", near < far * .4f)
    }

    @Test fun neverTurnsBackOrFoldsOver() {
        for (bubble in listOf(right, left)) for (bend in listOf(0f, 1f, 1.5f)) {
            val sheet = SideSheet(window, bubble, 40f, 60f)
            var far = Float.NaN
            var near = Float.NaN
            var height = Float.MAX_VALUE
            for (i in 1000 downTo 0) {
                sheet.update(i / 1000f, bend, bend)
                assertTrue((sheet.near - sheet.far) * sheet.side > 100)
                assertTrue(points(sheet).all { it.first.isFinite() && it.second.isFinite() })
                if (!far.isNaN()) {
                    assertTrue((sheet.far - far) * sheet.side >= -.01f)
                    // The bubble's outer side is further out than the window's.
                    assertTrue((sheet.near - near) * sheet.side >= -.01f)
                    assertTrue(abs(sheet.far - far) < 12 && abs(sheet.near - near) < 12)
                }
                far = sheet.far; near = sheet.near
                val now = sheet.bottom(.5f) - sheet.top(.5f)
                assertTrue(now <= height + .01f); height = now
            }
        }
    }

    @Test fun leftIsTheMirrorOfRight() {
        val a = SideSheet(window, right, 40f, 60f).apply { update(.5f, 1f, 1f) }
        val b = SideSheet(window, left, 40f, 60f).apply { update(.5f, 1f, 1f) }
        assertEquals(1, a.side); assertEquals(-1, b.side)
        val middle = window.left + window.right
        assertEquals(middle - a.far, b.far, .01f)
        assertEquals(middle - a.near, b.near, .01f)
    }

    @Test fun stretchPullsTheEndsApart() {
        fun width(stretch: Float) = SideSheet(window, right, 40f, 60f).run { update(.4f, 1f, stretch); near - far }
        assertTrue(width(0f) < width(.5f) && width(.5f) < width(1f) && width(1f) < width(1.5f))
    }

    @Test fun curveIsTheRecordedOne() {
        val times = floatArrayOf(16f, 49f, 81f, 113f, 143f, 180f, 217f, 252f, 307f, 357f)
        val seen = floatArrayOf(.986f, .753f, .494f, .298f, .172f, .094f, .043f, .023f, .007f, .003f)
        // The recording is a frame behind.
        for (i in times.indices) assertEquals(seen[i], SideCurve.openness(times[i] - 8.35f, false, 1f), .01f)
    }

    @Test fun curveArrivesInTimeAtAnySpeed() {
        for (speed in listOf(.5f, 1f, 1.5f)) for (restoring in listOf(false, true)) {
            assertEquals(if (restoring) 0f else 1f, SideCurve.openness(-50f, restoring, speed), 0f)
            assertEquals(if (restoring) 1f else 0f, SideCurve.openness(400 / speed, restoring, speed), .0001f)
            assertEquals(SideCurve.openness(120f, restoring, 1f), SideCurve.openness(120 / speed, restoring, speed), .0001f)
        }
    }
}
