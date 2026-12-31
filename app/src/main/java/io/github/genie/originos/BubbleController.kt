package io.github.genie.originos

import android.graphics.RectF
import android.view.SurfaceControl
import java.util.concurrent.ConcurrentHashMap

/** Goes along with System UI's animations of small windows. After any surprise it stays out of them for good. */
internal class BubbleController(private val contract: BubbleContract, private val config: () -> Config?) {
    private class Transition(val info: Any, val change: Any)

    private val current = ThreadLocal<Transition>()
    /** By the stock object that animates the window. */
    private val sessions = ConcurrentHashMap<Any, BubbleSession>()
    private val capture by lazy { LayerCapture() }
    @Volatile private var broken = false

    fun entering(info: Any?, change: Any?) {
        if (!broken && info != null && change != null) current.set(Transition(info, change))
    }

    fun left() = current.remove()

    /** The stock animation is ready, and about to get its icon. */
    fun attaching(controller: Any, args: Array<Any?>) = safely {
        val transition = current.get() ?: return@safely
        val config = config() ?: return@safely
        val move = contract.read(controller, transition.info, transition.change, args) { config.window(it).takeIf(Style::on)?.speed } ?: return@safely
        Log.i("Small window: restoring=${move.restoring} window=${move.window} bubble=${move.bubble} duration=${move.duration} icon=${move.icon.width}+${move.iconOffset}")
        val session = BubbleSession(move, config.window(move.restoring), capture, ::fail)
        session.attach()
        sessions.values.removeIf { it.gone }
        sessions[args[0]!!] = session
    }

    fun time(spec: Any, ms: Long): Long = sessions[spec]?.hold(ms) ?: ms

    fun applied(spec: Any, t: SurfaceControl.Transaction, ms: Long) {
        val session = sessions[spec] ?: return
        val rect: RectF? = try { contract.rect(spec) } catch (error: Throwable) { fail(error); null }
        session.follow(t, ms, rect)
    }

    fun detached(spec: Any) {
        sessions.remove(spec)?.end()
    }

    private fun fail(error: Throwable) {
        broken = true
        Log.e("Small window: failed, stock animation from now on", error)
    }

    private inline fun safely(block: () -> Unit) = try { block() } catch (error: Throwable) { fail(error) }
}
