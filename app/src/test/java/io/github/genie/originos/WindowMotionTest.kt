package io.github.genie.originos

import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Checked against rectangles and progress recorded on a phone running OriginOS 7. */
class WindowMotionTest {
    private fun icon() = RectF(1101f, 1910f, 1325f, 2134f)
    private fun full() = RectF(0f, 0f, 1440f, 3168f)
    private fun lines(name: String, kind: String) = javaClass.getResource("/phone-$name.txt")!!.readText().lines()
        .filter { it.startsWith("$kind ") }.map { l -> l.split(' ').drop(1).map(String::toFloat) }
    private fun motion(opening: Boolean, from: RectF = if (opening) icon() else full()) =
        WindowMotion(1440, 3168, icon(), from, opening, LegSpec.default(opening))

    private fun follow(m: WindowMotion, samples: List<List<Float>>): List<FloatArray> {
        var before = samples[0][0]
        return samples.map { (at, p) ->
            m.advance(p, (at - before) / 1000.0); before = at
            val h = m.pose.crop * m.pose.width / 1440
            floatArrayOf(m.pose.width, m.pose.centerX, m.pose.centerY, h)
        }
    }

    private fun matches(name: String, opening: Boolean) {
        val path = follow(motion(opening), lines(name, "p").filter { it[1] >= 0 })
        var checked = 0
        for ((l, t, r, b) in lines(name, "r")) {
            val w = r - l
            if (w !in 300f..1400f) continue
            val i = path.zipWithNext().indexOfFirst { (a, c) -> (a[0] - w) * (c[0] - w) <= 0 && a[0] != c[0] }
            if (i < 0) continue
            val k = (w - path[i][0]) / (path[i + 1][0] - path[i][0])
            fun at(n: Int) = path[i][n] + (path[i + 1][n] - path[i][n]) * k
            assertEquals("centre x at width $w", (l + r) / 2, at(1), 20f)
            assertEquals("centre y at width $w", (t + b) / 2, at(2), 25f)
            assertEquals("height at width $w", b - t, at(3), 55f)
            checked++
        }
        assertTrue("only $checked rectangles compared", checked >= 5)
    }

    @Test fun openingFollowsThePhone() = matches("open", true)
    @Test fun closingFollowsThePhone() = matches("close", false)

    @Test fun aReversalIsContinuousAndLandsOnTheIcon() {
        val samples = lines("reversal", "p").filter { it[1] >= 0 }
        val turn = samples.zipWithNext().indexOfFirst { (a, b) -> b[1] < a[1] - .1f } + 1
        val m = motion(true)
        val before = follow(m, samples.take(turn)).last()
        m.reverse(false, LegSpec.default(false))
        val after = follow(m, samples.drop(turn))
        assertTrue("jumped from ${before[0]} to ${after[0][0]}", abs(before[0] - after[0][0]) < 40)
        assertTrue(abs(before[3] - after[0][3]) < 120)
        assertEquals(224f, after.last()[0], 2f)
        assertEquals(1213f, after.last()[1], 2f)
        assertEquals(224f, after.last()[3], 3f)
    }

    @Test fun aSwipeStartsWhereTheFingerLeftTheWindow() {
        val held = RectF(298f, 262f, 1142f, 2118f)
        val m = motion(false, held)
        assertEquals(844f, m.pose.width, .5f)
        assertEquals(1190f, m.pose.centerY, .5f)
        assertEquals(1856f, m.pose.crop * m.pose.width / 1440, 2f)
        m.advance(.1291f, .008)
        assertEquals(844f - .1291f * 620, m.pose.width, 3f)
    }

    @Test fun aMovedIconIsStillReached() {
        val m = motion(false)
        repeat(30) { m.advance((it + 1) / 60f, .008) }
        m.retarget(RectF(100f, 300f, 324f, 524f))
        repeat(200) { m.advance(1f, .008) }
        assertEquals(212f, m.pose.centerX, 2f)
        assertEquals(412f, m.pose.centerY, 2f)
    }

    @Test fun aConstantAnswerIsReportedAsNoMovement() {
        val m = motion(true)
        repeat(20) { m.advance(0f, .008) }
        assertFalse(m.moved)
        m.advance(.1f, .008)
        assertTrue(m.moved)
    }
}
