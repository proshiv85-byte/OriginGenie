package io.github.genie.originos

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** A damped spring, solved exactly for any time step. From ba31k's GenieEngine, by way of OFlow. */
internal class Spring(var position: Double = 0.0, var velocity: Double = 0.0) {
    private var evaluatedVelocity = 0.0

    fun reset(value: Double) {
        position = value
        velocity = 0.0
    }

    fun evaluate(target: Double, response: Double, damping: Double, seconds: Double): Double {
        val omega = 2 * PI / response
        val displacement = position - target
        val decayRate = omega * damping
        if (damping > 1.0) {
            val root = omega * sqrt(damping * damping - 1)
            val slow = root - decayRate
            val fast = -root - decayRate
            val slowStart = (velocity - fast * displacement) / (slow - fast)
            val a = slowStart * exp(slow * seconds)
            val b = (displacement - slowStart) * exp(fast * seconds)
            evaluatedVelocity = slow * a + fast * b
            return target + a + b
        }
        val decay = exp(-decayRate * seconds)
        val impulse = velocity + decayRate * displacement
        val rate = omega * sqrt(1 - damping * damping)
        val sine = if (rate < 1e-6) seconds else sin(rate * seconds) / rate
        val cosine = cos(rate * seconds)
        val next = displacement * cosine + impulse * sine
        evaluatedVelocity = (impulse * cosine - displacement * rate * rate * sine - decayRate * next) * decay
        return target + next * decay
    }

    fun advance(target: Double, response: Double, damping: Double, seconds: Double) {
        position = evaluate(target, response, damping, seconds)
        velocity = evaluatedVelocity
    }
}
