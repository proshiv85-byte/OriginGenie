package io.github.genie.originos

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.os.IBinder
import android.os.Parcel
import android.view.SurfaceControl
import android.view.View
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import kotlin.math.sqrt

/**
 * The parts of BBKLauncher2 17.0.0.454 this port relies on. R8 renamed most of them, so every
 * lookup checks types as well as names: an unknown build fails here, before anything is hooked.
 */
internal class LauncherContract(private val loader: ClassLoader) {
    private val int = Int::class.javaPrimitiveType!!
    private val float = Float::class.javaPrimitiveType!!
    private val boolean = Boolean::class.javaPrimitiveType!!
    private val transactionType = SurfaceControl.Transaction::class.java

    /** Binder bridge to the animations SurfaceFlinger runs. */
    private val bridge = type("u.m")
    val starts = listOf(static("m", int, Any::class.java), static("n", int, Any::class.java))
    val cancel = static("a", Void.TYPE, int, int)
    val progress = static("c", float, int)
    val interrupt = static("o", ArrayList::class.java, int)
    val leashUpdates = listOf(
        static("d", Void.TYPE, int, ArrayList::class.java, transactionType),
        static("r", Void.TYPE, int, ArrayList::class.java, transactionType))
    val reversals = listOf(
        static("e", boolean, int, boolean, FloatArray::class.java, LongArray::class.java,
            RectF::class.java, RectF::class.java, float, float, float, float),
        static("f", boolean, int, boolean, type("u.k")),
        static("g", boolean, int, boolean, type("u.t")))
    /** The icon's place, corrected while the window is on its way to it. */
    val retarget = static("q", Void.TYPE, int, RectF::class.java)
    /** The animation goes along with a home page that is swiped away. */
    val shift = static("h", Void.TYPE, int, float, float)
    /** The window's opacity from here on: 0 when the next app opens before it has landed. */
    val opacity = static("p", Void.TYPE, int, float)
    val callback: Method = type("u.j").getDeclaredMethod(
        "onTransact", int, Parcel::class.java, Parcel::class.java, int)

    private val transition = type("apptransition.sfanim.Transition")
    private val scene = field(transition, "a", int)
    private val open = field(transition, "d", boolean)
    private val binder = field(transition, "e", IBinder::class.java)
    private val targets = field(transition, "g", ArrayList::class.java)
    private val placeholders = field(transition, "h", ArrayList::class.java)

    private val springs = Springs("apptransition.sfanim.WindowTransition", "u.i", "u.o")
    private val vSprings = Springs("apptransition.sfanim.WindowVTransition", "u.s", "u.u")
    private val valueStart = field(type("u.o"), "b", float)
    private val valueEnd = field(type("u.o"), "c", float)
    private val valueDamping = field(type("u.o"), "e", float)
    private val valueStiffness = field(type("u.o"), "f", float)
    private val valueVelocity = field(type("u.o"), "h", float)
    private val valueModel = field(type("u.o"), "i", int)
    private val valueDuration = field(type("u.o"), "j", float)
    private val valueBounce = field(type("u.o"), "k", float)
    private val valueLateDuration = field(type("u.o"), "l", float)
    private val valueEasing = field(type("u.u"), "n", FloatArray::class.java)
    private val reversalRects = listOf(
        Triple(type("u.k"), field(type("u.k"), "p", type("u.i")), springs),
        Triple(type("u.t"), field(type("u.t"), "a", type("u.s")), vSprings))
    private val reversalIconStart = listOf(field(type("u.k"), "m", float), field(type("u.t"), "p", float))
    private val launcherWindow = type("apptransition.sfanim.WindowTransition")
        .getDeclaredMethod("c", View::class.java).also {
            check(Modifier.isStatic(it.modifiers) && it.returnType == SurfaceControl::class.java)
            it.isAccessible = true
        }

    private val remoteTarget = Class.forName("android.view.RemoteAnimationTarget")
    private val target = type("com.android.systemui.shared.system.RemoteAnimationTargetCompat")
    private val wrapper = type("com.android.systemui.shared.system.SurfaceControlCompat")
    private val targetLeash = field(target, "leash", wrapper)
    private val targetActivity = field(target, "activityType", int)
    private val targetApp = field(target, "app", remoteTarget)
    private val targetBounds = remoteTarget.getField("screenSpaceBounds")
    private val wrapped = field(wrapper, "mSurfaceControl", SurfaceControl::class.java)
    private val wrap = wrapper.getConstructor(SurfaceControl::class.java)

    private val placeholder = type("u.a")
    private val placeholderLeash = field(placeholder, "a", SurfaceControl::class.java)
    private val placeholderBounds = field(placeholder, "f", Rect::class.java)

    /** Optional: how the launcher places a window that no animation is running for. */
    val placements = runCatching {
        transactionType.getMethod("setMatrix", SurfaceControl::class.java, Matrix::class.java, FloatArray::class.java) to
            transactionType.getMethod("setWindowCrop", SurfaceControl::class.java, Rect::class.java)
    }.onFailure { Log.e("Dragged windows can't be followed on this build", it) }.getOrNull()

    /** Optional: without it the launcher's flat icon stays, and the window fades out next to it. */
    private val icons = runCatching {
        val controller = type("i.k")
        val item = controller.getMethod("y").also { check(it.returnType == type("i.a")) }
        val info = type("i.a").getMethod("x").also { check(it.returnType == type("i.l")) }
        val floating = controller.getMethod("x").also { check(it.returnType == type("h.c")) }
        IconAccess(controller.getMethod("z").also { check(Modifier.isStatic(it.modifiers) && it.returnType == controller) },
            item, info, field(type("i.l"), "b", Bitmap::class.java),
            field(type("i.l"), "l", Rect::class.java), floating,
            type("h.c").getMethod("getSelfView").also { check(it.returnType == View::class.java) })
    }.onFailure { Log.e("The launcher's icon can't be bent on this build", it) }.getOrNull()

    /** Whether SurfaceFlinger moves the launcher's icon too: a flag in the icon's half of the data. */
    private val iconFlags = runCatching {
        listOf("apptransition.sfanim.LauncherAppTransition" to "u.d", "apptransition.sfanim.LauncherAppVTransition" to "u.q")
            .map { (owner, data) -> field(type(owner), "C", type(data)) to field(type(data), "a", boolean) }
    }.onFailure { Log.e("The launcher's icon can't be held back on this build", it) }.getOrDefault(emptyList())

    /**
     * Leaves the launcher's icon where it is. It would fly along as a rectangle, on SurfaceFlinger's
     * path instead of the window's, and the launcher is too busy opening an app to hide it before
     * that shows. Returns how to undo it.
     */
    fun holdIcon(source: Any): () -> Unit {
        val (data, moves) = iconFlags.firstOrNull { it.first.declaringClass.isInstance(source) } ?: return {}
        val icon = data.get(source) ?: return {}
        val before = moves.getBoolean(icon)
        moves.setBoolean(icon, false)
        return { moves.setBoolean(icon, before) }
    }

    private class IconAccess(val controller: Method, val item: Method, val info: Method, val bitmap: Field, val content: Field,
                             val floating: Method, val view: Method)

    fun flyingIcon(): FlyingIcon? = runCatching {
        val access = icons ?: return null
        val controller = access.controller.invoke(null) ?: return null
        val info = access.info.invoke(access.item.invoke(controller) ?: return null) ?: return null
        val bitmap = access.bitmap.get(info) as Bitmap? ?: return null
        val view = access.view.invoke(access.floating.invoke(controller) ?: return null) as View? ?: return null
        if (bitmap.isRecycled) null else FlyingIcon(bitmap, access.content.get(info) as Rect?, view)
    }.onFailure { Log.e("Icon not available", it) }.getOrNull()

    private inner class Springs(owner: String, rects: String, value: String) {
        val owner = type(owner)
        val rects = type(rects)
        private val rect = field(this.owner, "q", type(rects))
        private val alpha = field(this.owner, "r", type(value))
        private val radius = field(this.owner, "s", type(value))
        private val from = field(type(rects), "a", RectF::class.java)
        private val to = field(type(rects), "b", RectF::class.java)
        /** How far a closing window has come when the launcher's icon starts to show through. */
        private val iconStart = field(this.owner, "l", float)
        private val springs = listOf("c", "d", "e", "f").map { field(type(rects), it, type(value)) }

        fun isRects(value: Any) = rects.isInstance(value)

        fun delayIcon(source: Any): () -> Unit {
            val before = iconStart.getFloat(source)
            iconStart.setFloat(source, ICON_START)
            return { iconStart.setFloat(source, before) }
        }

        fun leg(data: Any): LegSpec {
            val (x, y, width, crop) = springs.map { spring(it.get(data)) }
            return LegSpec(x, y, width, crop)
        }

        fun read(source: Any, speed: Float) = Launch(
            RectF(from.get(rect.get(source)) as RectF), RectF(to.get(rect.get(source)) as RectF),
            valueStart.getFloat(radius.get(source)), valueEnd.getFloat(radius.get(source)),
            valueStart.getFloat(alpha.get(source)), leg(rect.get(source)!!).paced(speed))
    }

    class Launch(val from: RectF, val to: RectF, val fromRadius: Float, val toRadius: Float, val fromAlpha: Float, val leg: LegSpec)

    /** The single app window of a transition, wherever the launcher keeps it. */
    class Window(val list: ArrayList<Any?>, val index: Int, val leash: SurfaceControl, val bounds: Rect)

    fun launch(source: Any, speed: Float = 1f): Launch? = when {
        springs.owner.isInstance(source) -> springs.read(source, speed)
        vSprings.owner.isInstance(source) -> vSprings.read(source, speed)
        else -> null
    }

    /**
     * Makes the springs in [source], a transition or a reversal, [speed] times as fast. They reach
     * SurfaceFlinger that way, so the launcher learns the real end. Returns how to undo it.
     */
    fun pace(source: Any?, speed: Float): () -> Unit {
        if (source == null || speed == 1f) return {}
        val values = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        fun collect(from: Any) = fieldsOf(from.javaClass).mapNotNull { it.get(from) }
        for (part in collect(source)) {
            if (valueStart.declaringClass.isInstance(part)) values.add(part)
            else if (springs.isRects(part) || vSprings.isRects(part))
                values.addAll(collect(part).filter { valueStart.declaringClass.isInstance(it) })
        }
        val undo = ArrayList<() -> Unit>()
        fun scale(field: Field, value: Any, by: Float) {
            val before = field.getFloat(value)
            field.setFloat(value, before * by)
            undo += { field.setFloat(value, before) }
        }
        for (value in values) {
            scale(valueStiffness, value, speed * speed)
            scale(valueVelocity, value, speed)
            scale(valueDuration, value, 1 / speed)
            scale(valueLateDuration, value, 1 / speed)
        }
        return { undo.forEach { it() } }
    }

    /** Instance fields that can hold a spring, by class; looked up once. */
    private val pacedFields = java.util.concurrent.ConcurrentHashMap<Class<*>, List<Field>>()
    private fun fieldsOf(type: Class<*>) = pacedFields.getOrPut(type) {
        generateSequence<Class<*>>(type) { it.superclass }.flatMap { it.declaredFields.asSequence() }
            .filter { !Modifier.isStatic(it.modifiers) && (valueStart.declaringClass.isAssignableFrom(it.type) ||
                springs.rects == it.type || vSprings.rects == it.type) }
            .onEach { it.isAccessible = true }.toList()
    }

    private fun spring(source: Any?): SpringSpec {
        val velocity = valueVelocity.getFloat(source)
        if (valueModel.getInt(source) == 0) return SpringSpec(
            sqrt(valueStiffness.getFloat(source).toDouble()), valueDamping.getFloat(source).toDouble(), velocity)
        val easing = if (valueEasing.declaringClass.isInstance(source)) valueEasing.get(source) as FloatArray? else null
        return SpringSpec.of(valueDuration.getFloat(source), valueBounce.getFloat(source), velocity, easing?.takeIf { it.size == 4 })
    }

    /** The springs a reversal continues with, from the data of whichever call the launcher made. */
    fun reversalLeg(data: Any?): LegSpec? = reversalRects.firstOrNull { it.first.isInstance(data) }
        ?.let { (_, rects, springs) -> rects.get(data)?.let(springs::leg) }

    /**
     * Keeps the launcher's icon hidden until the window is next to it. It is as large as the stock
     * window, so it would stick out behind the narrow end. Returns how to undo it.
     */
    fun delayIcon(source: Any): () -> Unit = (if (springs.owner.isInstance(source)) springs else vSprings).delayIcon(source)

    fun delayReversalIcon(data: Any?) {
        reversalIconStart.firstOrNull { it.declaringClass.isInstance(data) }?.setFloat(data, ICON_START)
    }

    fun isIconScene(source: Any) = scene.getInt(source) == WINDOW_TO_ICON
    fun isOpening(source: Any) = open.getBoolean(source)
    fun callbackOf(source: Any) = binder.get(source) as IBinder?
    fun launcherSurface() = (launcherWindow.invoke(null, null) as SurfaceControl?)?.takeIf { it.isValid }

    @Suppress("UNCHECKED_CAST")
    fun window(source: Any): Window? {
        val real = targets.get(source) as ArrayList<Any?>
        if (real.isEmpty()) {
            val fake = placeholders.get(source) as ArrayList<Any?>
            val only = fake.singleOrNull() ?: return null
            val leash = placeholderLeash.get(only) as SurfaceControl? ?: return null
            return Window(fake, 0, leash, placeholderBounds.get(only) as Rect).takeIf { leash.isValid }
        }
        val apps = real.withIndex().filter { (_, it) -> it != null && targetActivity.getInt(it) !in LAUNCHER_ACTIVITIES }
        val (index, app) = apps.singleOrNull() ?: return null
        val leash = wrapped.get(targetLeash.get(app)) as SurfaceControl? ?: return null
        return Window(real, index, leash, targetBounds.get(targetApp.get(app)) as Rect).takeIf { leash.isValid }
    }

    /** A copy of the window's entry that names another surface. The launcher keeps the original. */
    fun redirect(window: Window, to: SurfaceControl): Any {
        val copy = shallowCopy(window.list[window.index]!!)
        if (placeholder.isInstance(copy)) placeholderLeash.set(copy, to) else targetLeash.set(copy, wrap.newInstance(to))
        return copy
    }

    private fun shallowCopy(source: Any): Any {
        val copy = allocate.invoke(unsafe, source.javaClass)!!
        var owner: Class<*>? = source.javaClass
        while (owner != null && owner != Any::class.java) {
            for (field in owner.declaredFields) {
                if (Modifier.isStatic(field.modifiers)) continue
                field.isAccessible = true
                field.set(copy, field.get(source))
            }
            owner = owner.superclass
        }
        return copy
    }

    private fun type(name: String): Class<*> = Class.forName(name, false, loader)

    private fun static(name: String, returns: Class<*>, vararg args: Class<*>): Method =
        bridge.getDeclaredMethod(name, *args).also {
            check(Modifier.isStatic(it.modifiers) && it.returnType == returns) { "u.m.$name changed" }
            it.isAccessible = true
        }

    private fun field(owner: Class<*>, name: String, type: Class<*>): Field =
        owner.getDeclaredField(name).also {
            check(it.type == type && !Modifier.isStatic(it.modifiers)) { "${owner.name}.$name changed" }
            it.isAccessible = true
        }

    private companion object {
        const val WINDOW_TO_ICON = 1
        const val ICON_START = .8f
        val LAUNCHER_ACTIVITIES = setOf(2, 3)
        val unsafeType: Class<*> = Class.forName("sun.misc.Unsafe")
        val unsafe: Any? = unsafeType.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocate: Method = unsafeType.getMethod("allocateInstance", Class::class.java)
    }
}
