package io.github.genie.originos

import android.graphics.*
import android.os.*
import android.view.Surface
import android.view.SurfaceControl
import dalvik.system.PathClassLoader
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.*

/**
 * Runs the port against a real SurfaceFlinger, without a device running OriginOS:
 *   CLASSPATH=debug.apk app_process / io.github.genie.originos.Harness BBKLauncher2.apk out-dir
 * The launcher's classes come from its APK. Only the server-side spring is simulated.
 */
object Harness {
    private const val W = 1080
    private const val H = 2400
    private const val SLOW = 6
    private var failures = 0

    private fun check(name: String, ok: Boolean, detail: Any? = "") {
        println((if (ok) "PASS " else "FAIL ") + name + " " + detail)
        if (!ok) failures++
    }

    @JvmStatic fun main(args: Array<String>) {
        Looper.prepareMainLooper()
        // A bare app_process has no fonts until the zygote step is repeated.
        Typeface::class.java.getDeclaredMethod("loadPreinstalledSystemFontMap").invoke(null)
        val out = File(args[1]).apply { mkdirs() }
        try {
            val loader = PathClassLoader(args[0], ClassLoader.getSystemClassLoader())
            val contract = LauncherContract(loader)
            check("contract resolves against the launcher APK", true)
            val scene = Scene()
            try {
                transitions(loader, contract, scene)
                controller(loader, contract, scene, out)
                for ((name, x, y) in listOf(Triple("top", 200f, 420f), Triple("dock", 860f, 2210f)))
                    for (opening in listOf(true, false)) play(scene, out, "$name-${if (opening) "open" else "close"}", x, y, opening)
                stalled(scene, out)
                interrupted(scene, out)
            } finally { scene.close() }
        } catch (e: Throwable) { e.printStackTrace(System.out); failures++ }
        println("failures=$failures")
        System.exit(if (failures == 0) 0 else 1)
    }

    private class Scene {
        val root = SurfaceControl.Builder().setName("harness launcher").setBufferSize(W, H).setFormat(PixelFormat.OPAQUE).build()
        /** A task leash is a plain container; the fast-launch placeholder is a buffer. */
        private val buffer = window()
        private val leash = SurfaceControl.Builder().setName("harness leash").setParent(root).build()
        private val inside = window(leash)
        var app = leash
            private set
        fun use(placeholder: Boolean) {
            app = if (placeholder) buffer else leash
            SurfaceControl.Transaction().setLayer(leash, 3).setVisibility(leash, true)
                .setAlpha(buffer, 0f).setAlpha(leash, 0f).apply()
        }
        init {
            paint(root) { c ->
                c.drawColor(Color.rgb(28, 60, 92))
                val p = Paint(1).apply { color = Color.rgb(90, 150, 200) }
                for (r in 0..5) for (k in 0..3) c.drawRoundRect(110f + k * 240, 330f + r * 300, 260f + k * 240, 480f + r * 300, 36f, 36f, p)
            }
            SurfaceControl.Transaction().setLayer(root, 2_000_000_000).setVisibility(root, true).apply()
        }
        fun window(parent: SurfaceControl = root): SurfaceControl {
            val sc = SurfaceControl.Builder().setName("harness app").setParent(parent).setBufferSize(W, H).setFormat(PixelFormat.TRANSLUCENT).build()
            paint(sc) { c ->
                c.drawColor(Color.WHITE)
                val p = Paint(1)
                p.color = Color.rgb(220, 60, 50); c.drawRect(0f, 0f, W.toFloat(), 260f, p)
                p.color = Color.WHITE; p.textSize = 90f; c.drawText("Genie test app", 60f, 170f, p)
                for (i in 0..13) { p.color = if (i % 2 == 0) Color.rgb(235, 235, 240) else Color.rgb(200, 215, 235); c.drawRect(40f, 300f + i * 145, W - 40f, 420f + i * 145, p) }
                p.color = Color.rgb(40, 160, 90); c.drawRect(0f, H - 60f, W.toFloat(), H.toFloat(), p)
            }
            SurfaceControl.Transaction().setLayer(sc, 3).setVisibility(sc, true).apply()
            return sc
        }
        private fun paint(sc: SurfaceControl, block: (Canvas) -> Unit) {
            val s = Surface(sc); val c = s.lockHardwareCanvas(); block(c); s.unlockCanvasAndPost(c); s.release()
        }
        fun close() { SurfaceControl.Transaction().reparent(root, null).apply() }
    }

    /** The composited display. A capture of the root layer alone leaves out its own buffer. */
    private fun shot(): Bitmap {
        val pipe = Runtime.getRuntime().exec(arrayOf("screencap", "-p"))
        return pipe.inputStream.use { BitmapFactory.decodeStream(it) }!!.copy(Bitmap.Config.ARGB_8888, false)
    }

    /** Animation time. It stands still while a frame is measured, which can outlast a transition. */
    private val time = Any()
    private var frozenAt = 0L
    private var lost = 0L
    private fun clock(): Long = synchronized(time) { ((if (frozenAt != 0L) frozenAt else System.nanoTime()) - lost) / SLOW }
    private fun paused(block: () -> Unit) {
        synchronized(time) { frozenAt = System.nanoTime() }
        try { block() } finally { synchronized(time) { lost += System.nanoTime() - frozenAt; frozenAt = 0 } }
    }
    private fun Bitmap.save(f: File) = f.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) }
    private fun Bitmap.at(x: Float, y: Float): Int = getPixel(x.toInt().coerceIn(0, width - 1), y.toInt().coerceIn(0, height - 1))
    private fun isBackdrop(c: Int) = Color.red(c) < 130 && Color.blue(c) > Color.green(c) + 20
    private fun isApp(c: Int) = !isBackdrop(c)

    private fun geometry(x: Float, y: Float) = WindowGeometry(W, H, RectF(x - 75, y - 75, x + 75, y + 75))

    private fun rect(g: WindowGeometry, f: Float): RectF {
        val w = g.icon.width() + (W - g.icon.width()) * f; val h = g.icon.height() + (H - g.icon.height()) * f
        val x = g.icon.centerX() + (W / 2f - g.icon.centerX()) * f; val y = g.icon.centerY() + (H / 2f - g.icon.centerY()) * f
        return RectF(x - w / 2, y - h / 2, x + w / 2, y + h / 2)
    }

    /** What SurfaceFlinger's spring does to the surface it is given. */
    private fun drive(target: SurfaceControl, g: WindowGeometry, f: Float) {
        val r = rect(g, f); val s = r.width() / W
        SurfaceControl.Transaction().setPosition(target, r.left, r.top).setScale(target, s, s)
            .setCrop(target, Rect(0, 0, W, (r.height() / s).toInt())).setAlpha(target, 1f).apply()
    }

    private fun spring(t: Double, response: Double): Float {
        val w = 2 * PI / response; val d = .88; val r = w * sqrt(1 - d * d)
        return (1 - exp(-w * d * t) * (cos(r * t) + w * d / r * sin(r * t))).toFloat().coerceIn(0f, 1f)
    }

    private fun session(scene: Scene, g: WindowGeometry, opening: Boolean, start: Float, progress: (Int) -> Float) =
        GenieSession(scene.root, scene.app, g, rect(g, start), 1f, 90f, 320f, opening, LegSpec.default(opening), Config(), LayerCapture(), progress, null, clock = { clock() })

    private fun play(scene: Scene, out: File, name: String, x: Float, y: Float, opening: Boolean) {
        scene.use(placeholder = opening)
        val g = geometry(x, y)
        val p = AtomicReference(0f)
        val s = session(scene, g, opening, if (opening) 0f else 1f) { p.get() }
        s.attach(); s.begin(1)
        val began = clock(); var next = 0; var tapered = 0
        val marks = listOf(.2f, .4f, .6f, .8f)
        while (true) {
            val t = (clock() - began) * 1e-9
            val v = spring(t, if (opening) .42 else .46); p.set(v)
            val f = if (opening) v else 1 - v
            drive(s.proxy, g, f)
            if (next < marks.size && v >= marks[next]) {
                paused {
                    val b = shot(); b.save(File(out, "$name-$next.png"))
                    if (taper(b).let { if (y < H / 2) it > .06f else it < -.06f }) tapered++
                }
                next++
            }
            if (v > .999f || t > 1.2) break
            Thread.sleep(8)
        }
        check("$name draws frames", s.drawn > 8, "frames=${s.drawn}")
        check("$name narrows towards its icon", tapered >= 2, "$tapered of ${marks.size}")
        s.end(); Thread.sleep(150)
        val b = shot(); b.save(File(out, "$name-end.png"))
        val covered = listOf(540f to 100f, 540f to 1200f, 100f to 2370f).all { isApp(b.at(it.first, it.second)) }
        check("$name leaves the window ${if (opening) "full" else "hidden"}", covered == opening && (opening || isBackdrop(b.at(540f, 1200f))))
    }

    /**
     * How much wider the app is near its bottom than near its top, as a share of its own width.
     * Measured between the edges it really has: a closing window has a height of its own.
     */
    private fun taper(b: Bitmap): Float {
        fun cover(y: Float) = (0 until W step 5).count { isApp(b.at(it.toFloat(), y)) } * 5f
        val rows = (0 until H step 10).map { it.toFloat() }.filter { cover(it) > W * .05f }
        if (rows.isEmpty()) return 0f
        val height = rows.last() - rows.first()
        val widest = rows.maxOf { cover(it) }
        return (cover(rows.last() - height * .27f) - cover(rows.first() + height * .27f)) / widest
    }

    /** The whole path the hooks take, with the launcher's own transition and callback objects. */
    private fun controller(loader: ClassLoader, contract: LauncherContract, scene: Scene, out: File) {
        scene.use(placeholder = false)
        val g = geometry(200f, 420f)
        val p = AtomicReference(0f)
        val c = GenieController(contract, { Config() }, { p.get() }, { scene.root })
        val finish = loader.loadClass("u.j").getConstructor(Runnable::class.java, Runnable::class.java, Runnable::class.java)
            .newInstance(null, null, null) as IBinder
        val t = transition(loader, scene, "WindowVTransition", "u.s", "u.u", rect(g, 1f), rect(g, 0f), finish)
        val pending = c.beforeStart(t)
        check("controller accepts an icon transition", pending != null)
        val proxy = pending!!.session.proxy
        check("SurfaceFlinger is given the proxy", contract.window(t)!!.leash === proxy)
        c.afterStart(pending, 0)
        check("the launcher keeps its own leash", contract.window(t)!!.leash === scene.app)
        fun move(from: Float, to: Float, open: (Float) -> Float) {
            for (i in 0..30) { val v = from + (to - from) * i / 30; p.set(v); drive(proxy, g, open(v)); Thread.sleep(12) }
        }
        move(0f, .35f) { 1 - it }
        val late = scene.window()
        check("a replaced leash becomes the proxy", c.leashesReplaced(0, listOf(late))?.single() === proxy)
        check("other animations are not touched", c.leashesReplaced(99, listOf(late)) == null)
        move(.35f, .5f) { 1 - it }
        c.reversed(0, true)
        move(0f, .4f) { .5f + it / 2 }
        val b = shot(); b.save(File(out, "reversed.png"))
        check("a reversed window is still drawn", isApp(b.at(rect(g, .7f).centerX(), rect(g, .7f).centerY())))
        move(.4f, 1f) { .5f + it / 2 }
        c.ended(finish); Thread.sleep(150)
        val e = shot(); e.save(File(out, "reversed-end.png"))
        check("a window reopened mid-close ends up full", listOf(540f to 100f, 100f to 1200f, 1000f to 2370f).all { isApp(e.at(it.first, it.second)) })
        SurfaceControl.Transaction().reparent(late, null).apply()
        for ((name, change) in listOf<Pair<String, (Any) -> Unit>>(
            "disabled" to {}, "not an icon" to { set(loader, it, BASE, "a", 3) }, "landscape" to {
                val list = field(loader, BASE, "g").get(it) as ArrayList<*>
                val app = field(loader, TARGET, "app").get(list[1])!!
                app.javaClass.getField("screenSpaceBounds").apply { isAccessible = true }.set(app, Rect(0, 0, H, W)) })) {
            val other = transition(loader, scene, "WindowTransition", "u.i", "u.o", rect(g, 1f), rect(g, 0f), finish).also(change)
            val quiet = GenieController(contract, { if (name == "disabled") null else Config() }, { 0f }, { scene.root })
            check("$name: stock animation", quiet.beforeStart(other) == null)
        }
    }

    private fun stalled(scene: Scene, out: File) {
        scene.use(placeholder = false)
        val g = geometry(200f, 420f)
        val s = session(scene, g, false, 1f) { 0f }
        s.attach(); s.begin(2); drive(s.proxy, g, .5f)
        Thread.sleep(2500)
        val r = rect(g, .5f); val b = shot(); b.save(File(out, "stalled.png"))
        check("a dead progress query falls back to the stock window", abs(taper(b)) < .02f && isApp(b.at(r.centerX(), r.centerY())))
        s.end()
    }

    private fun interrupted(scene: Scene, out: File) {
        val g = geometry(860f, 2210f)
        val p = AtomicReference(0f)
        val s = session(scene, g, false, 1f) { p.get() }
        s.attach(); s.begin(3)
        for (i in 1..40) { p.set(i / 80f); drive(s.proxy, g, 1 - i / 80f); Thread.sleep(16) }
        val r = rect(g, .5f)
        s.end(listOf(r.left, r.top, r.right, r.bottom, 90f, 1f)); Thread.sleep(150)
        val b = shot(); b.save(File(out, "interrupted.png"))
        check("an interrupted window stays where SurfaceFlinger left it",
            isApp(b.at(r.centerX(), r.centerY())) && isBackdrop(b.at(r.left - 40, r.centerY())) && isBackdrop(b.at(r.centerX(), r.top - 40)))
        // The launcher moves the leash itself from here on.
        drive(scene.app, g, 1f); Thread.sleep(100)
        check("the launcher can take the leash over", isApp(shot().at(100f, 2370f)))
    }

    private const val BASE = "apptransition.sfanim.Transition"
    private const val TARGET = "com.android.systemui.shared.system.RemoteAnimationTargetCompat"
    private const val WRAPPER = "com.android.systemui.shared.system.SurfaceControlCompat"

    private val unsafeType = Class.forName("sun.misc.Unsafe")
    private val unsafe = unsafeType.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
    private fun make(type: Class<*>) = unsafeType.getMethod("allocateInstance", Class::class.java).invoke(unsafe, type)!!
    private fun field(loader: ClassLoader, owner: String, name: String) =
        loader.loadClass(owner).getDeclaredField(name).apply { isAccessible = true }
    private fun set(loader: ClassLoader, o: Any, owner: String, name: String, v: Any?) = field(loader, owner, name).set(o, v)

    private fun target(loader: ClassLoader, scene: Scene, activity: Int): Any {
        val app = make(Class.forName("android.view.RemoteAnimationTarget"))
        app.javaClass.getField("screenSpaceBounds").apply { isAccessible = true }.set(app, Rect(0, 0, W, H))
        return make(loader.loadClass(TARGET)).also {
            set(loader, it, TARGET, "activityType", activity); set(loader, it, TARGET, "app", app)
            set(loader, it, TARGET, "leash", loader.loadClass(WRAPPER).getConstructor(SurfaceControl::class.java).newInstance(scene.app))
        }
    }

    /** One of the launcher's own closing transitions, filled in the way its constructor does. */
    private fun transition(loader: ClassLoader, scene: Scene, kind: String, rects: String, value: String,
                           from: RectF, to: RectF, callback: IBinder): Any {
        val owner = "apptransition.sfanim.$kind"
        val rect = make(loader.loadClass(rects)).also { set(loader, it, rects, "a", from); set(loader, it, rects, "b", to) }
        fun channel(a: Float, b: Float) = make(loader.loadClass(value)).also {
            set(loader, it, "u.o", "b", a); set(loader, it, "u.o", "c", b)
            set(loader, it, "u.o", "i", 1); set(loader, it, "u.o", "j", .8f); set(loader, it, "u.o", "k", .13f)
        }
        for (name in listOf("c", "d", "e", "f")) set(loader, rect, rects, name, channel(0f, 0f))
        return make(loader.loadClass(owner)).also {
            set(loader, it, BASE, "a", 1); set(loader, it, BASE, "d", false); set(loader, it, BASE, "e", callback)
            set(loader, it, BASE, "g", arrayListOf<Any?>(target(loader, scene, 2), target(loader, scene, 1)))
            set(loader, it, BASE, "h", ArrayList<Any?>())
            set(loader, it, owner, "q", rect); set(loader, it, owner, "r", channel(1f, 0f)); set(loader, it, owner, "s", channel(90f, 320f))
        }
    }

    private fun transitions(loader: ClassLoader, contract: LauncherContract, scene: Scene) {
        for ((kind, rects, value) in listOf(Triple("WindowTransition", "u.i", "u.o"), Triple("WindowVTransition", "u.s", "u.u"))) {
            val t = transition(loader, scene, kind, rects, value, RectF(0f, 0f, 1080f, 2400f), RectF(100f, 200f, 250f, 350f), Binder())
            val l = contract.launch(t)!!
            check("$kind is read", l.to.left == 100f && l.fromRadius == 90f && l.toRadius == 320f && l.fromAlpha == 1f && contract.isIconScene(t) && !contract.isOpening(t))
            val w = contract.window(t)
            check("$kind picks the app, not the launcher", w != null && w.index == 1 && w.bounds == Rect(0, 0, W, H))
            @Suppress("UNCHECKED_CAST")
            (field(loader, BASE, "g").get(t) as ArrayList<Any?>).add(target(loader, scene, 1))
            check("$kind with two apps is left alone", contract.window(t) == null)
        }
    }
}
