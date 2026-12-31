package io.github.genie.originos

import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.os.IBinder
import android.view.SurfaceControl

/** Follows the launcher's SurfaceFlinger animations. Called from the hooks, on launcher threads. */
internal class GenieController(
    private val contract: LauncherContract,
    private val config: () -> Config? = { Config.active(null) },
    private val progress: (Int) -> Float = { contract.progress.invoke(null, it) as Float },
    private val launcherSurface: () -> SurfaceControl? = contract::launcherSurface,
) {
    private val sessions = ArrayList<GenieSession>()
    /** Interrupted, and still on screen for the animation that comes next. */
    @Volatile private var waiting: GenieSession? = null
    private val capture by lazy { LayerCapture() }
    val home = HomePicture { waiting == null && synchronized(sessions) { sessions.isEmpty() } }

    /** A transition whose window entry points at the proxy until the binder call returns. */
    class Pending(val session: GenieSession, private val window: LauncherContract.Window, private val original: Any?,
                  private val restoreIcon: () -> Unit) {
        fun restore() {
            window.list[window.index] = original
            restoreIcon()
        }
    }

    fun beforeStart(transition: Any?): Pending? {
        if (transition == null) return null
        synchronized(sessions) { sessions.toList() }.forEach { it.leave(landed = true) }
        val kept = synchronized(this) { waiting.also { waiting = null } }
        val pending = begin(transition, kept)
        // Whatever starts instead must find the window where the launcher believes it to be.
        if (pending == null) kept?.end()
        return pending
    }

    private fun begin(transition: Any, kept: GenieSession?): Pending? {
        val config = config() ?: return null
        val opening = contract.isOpening(transition)
        val launch = contract.launch(transition, config.style(opening).speed) ?: return null
        if (!contract.isIconScene(transition) || !config.style(opening).on) return null
        val window = contract.window(transition) ?: return null
        val bounds = window.bounds
        // Split, freeform and landscape windows keep the stock animation.
        if (bounds.left != 0 || bounds.top != 0 || bounds.isEmpty || bounds.width() >= bounds.height()) return null
        // Reopened before it had closed, an app starts from where its window is, not from its icon.
        val halfway = if (opening) kept?.takeIf { it.continuesFrom(window.leash, launch.from) } else null
        val icon = halfway?.icon() ?: if (opening) launch.from else launch.to
        if (icon.isEmpty || launch.from.isEmpty || icon.width() > bounds.width() * .5f) return null
        val root = launcherSurface() ?: return null
        val capture = capture

        take { it.owns(window.leash) }.forEach { it.end() }
        val geometry = WindowGeometry(bounds.width(), bounds.height(), RectF(icon))
        val flying = contract.flyingIcon()
        val session = GenieSession(root, window.leash, geometry, RectF(launch.from), launch.fromAlpha,
            fullRadius = if (opening) launch.toRadius else launch.fromRadius,
            iconRadius = halfway?.iconRadius ?: if (opening) launch.fromRadius else launch.toRadius,
            opening, launch.leg, config, capture, progress, contract.callbackOf(transition), flying)
        val original = window.list[window.index]
        val redirected = contract.redirect(window, session.proxy)
        if (kept != null) if (kept.precedes(window.leash, icon)) session.takeOver(kept) else kept.end()
        session.attach()
        window.list[window.index] = redirected
        val delayed = contract.delayIcon(transition)
        val paced = contract.pace(transition, config.style(opening).speed)
        val held = if (flying != null) contract.holdIcon(transition) else ({})
        return Pending(session, window, original) { delayed(); held(); paced() }
    }

    fun afterStart(pending: Pending, handle: Int) {
        pending.restore()
        if (handle < 0) {
            Log.i("SurfaceFlinger refused the animation: $handle")
            pending.session.end()
            return
        }
        synchronized(sessions) { sessions += pending.session }
        pending.session.begin(handle)
    }

    /** Returns what to do once the launcher has passed [data] on. */
    fun beforeReversal(handle: Int, opening: Boolean, data: Any?): () -> Unit {
        val session = find(handle) ?: return {}
        contract.delayReversalIcon(data)
        return contract.pace(data, session.speed(opening))
    }

    /** [data] still has the speed the session wants. */
    fun reversed(handle: Int, opening: Boolean, data: Any? = null) {
        find(handle)?.reverse(opening, contract.reversalLeg(data))
    }

    fun retargeted(handle: Int, icon: RectF) {
        if (!icon.isEmpty) find(handle)?.retarget(icon)
    }

    fun shifted(handle: Int, x: Float, y: Float) {
        find(handle)?.shift(x, y)
    }

    fun faded(handle: Int, opacity: Float) {
        if (opacity < .5f) find(handle)?.leave(landed = false)
    }

    /** Returns the list SurfaceFlinger should get in place of [leashes], or null to leave it alone. */
    fun leashesReplaced(handle: Int, leashes: List<*>): ArrayList<Any?>? {
        val session = find(handle) ?: return null
        val next = leashes.singleOrNull() as? SurfaceControl
        if (next == null || !next.isValid) {
            ended(handle)
            return null
        }
        session.adopt(next)
        return arrayListOf(session.proxy)
    }

    fun interrupted(handle: Int, state: List<Float>?) {
        for (session in take { it.handle == handle }) {
            if (session.hold(state)) synchronized(this) { waiting.also { waiting = session } }?.end()
            else session.end(state)
        }
    }

    /** Whether a touch here, which the home screen was given, is meant for the app that is opening above it. */
    fun covers(x: Float, y: Float) = synchronized(sessions) { sessions.lastOrNull() }?.covers(x, y) == true

    val waits get() = waiting != null

    /** The launcher moves [surface] itself, as it does while a finger drags the window. */
    fun placed(surface: SurfaceControl, matrix: Matrix) {
        waiting?.takeIf { it.owns(surface) }?.placed(matrix)
    }

    fun cropped(surface: SurfaceControl, area: Rect?) {
        if (area != null && !area.isEmpty) waiting?.takeIf { it.owns(surface) }?.cropped(area.height())
    }

    fun ended(handle: Int) {
        take { it.handle == handle }.forEach(::finish)
    }

    fun ended(callback: IBinder) {
        take { it.callback === callback }.forEach(::finish)
    }

    private fun finish(session: GenieSession) {
        session.end()
        if (!session.opening) home.landed()
    }

    private fun find(handle: Int) = synchronized(sessions) { sessions.lastOrNull { it.handle == handle } }

    private fun take(match: (GenieSession) -> Boolean): List<GenieSession> = synchronized(sessions) {
        sessions.filter(match).also { sessions.removeAll(it.toSet()) }
    }
}
