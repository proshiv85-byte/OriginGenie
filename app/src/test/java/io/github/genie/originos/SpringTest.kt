package io.github.genie.originos

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpringTest {
    @Test fun springRetainsVelocityWhenItsTargetChanges() {
        val spring = Spring()
        spring.advance(1.0, .36, .78, .045)
        val before = spring.position
        val velocity = spring.velocity
        spring.advance(0.0, .36, .78, .0001)
        assertEquals(velocity, (spring.position - before) / .0001, .06)
        repeat(50) { spring.advance(0.0, .36, .78, .016) }
        assertEquals(0.0, spring.position, .0001)
    }

    @Test fun springPositionIsIndependentOfRefreshRate() {
        for (damping in listOf(.84, 1.0, 1.1)) {
            fun position(rate: Int): Double {
                val spring = Spring()
                repeat(rate * 3 / 10) { spring.advance(1.0, .36, damping, 1.0 / rate) }
                return spring.position
            }
            assertEquals(position(60), position(90), 1e-12)
            assertEquals(position(60), position(120), 1e-12)
        }
    }
}
