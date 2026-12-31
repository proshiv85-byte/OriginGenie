package io.github.genie.originos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Point
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.SurfaceControl
import android.view.animation.Animation
import android.view.animation.Transformation
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * What System UI's window manager does when a small window is minimized to a bubble at the side of
 * the screen, and restored from it. Everything is looked up at once, so an unknown build fails here.
 */
internal class BubbleContract(loader: ClassLoader) {
    private val home = "com.android.wm.shell.vivofreeform.minimize.transition"
    private fun type(name: String, from: ClassLoader? = null) = Class.forName(name, false, from ?: BubbleContract::class.java.classLoader)
    private val controller = type("$home.AppTransitionController", loader)
    private val spec = type("$home.WindowAnimationSpec", loader)
    private val info = type("$home.animinfo.WindowAnimInfo", loader)
    private val toBack = type("$home.animinfo.WindowToBackAnimInfo", loader)
    private val toFront = type("$home.animinfo.WindowToFrontAnimInfo", loader)
    private val transition = type("android.window.TransitionInfo")
    private val change = type("android.window.TransitionInfo\$Change")
    private val root = type("android.window.TransitionInfo\$Root")
    private val runningTask = type("android.app.ActivityManager\$RunningTaskInfo")

    /** (transition, info, start, finish, change, leash, ...), around the call to [attach]. */
    val animate: Method = controller.declaredMethods.single { it.name == "applyAnimation" && it.parameterTypes.getOrNull(1) == transition }
    /** (spec, info, leash, the task's own leash, transaction, name, minimizing, task) */
    val attach: Method = controller.getDeclaredMethod("attachWindowThumbnail", spec, info, SurfaceControl::class.java, SurfaceControl::class.java,
        SurfaceControl.Transaction::class.java, String::class.java, Boolean::class.javaPrimitiveType, runningTask)
    /** (transaction, leash, ms), for every frame. */
    val apply: Method = spec.getDeclaredMethod("apply", SurfaceControl.Transaction::class.java, SurfaceControl::class.java, Long::class.javaPrimitiveType)
    /** Once it is over, or cancelled. */
    val detach: Method = spec.getDeclaredMethod("detachThumbnail", SurfaceControl.Transaction::class.java)

    private val animation = spec.getDeclaredMethod("getAnimation").apply { isAccessible = true }
    private val duration = spec.getDeclaredMethod("getDuration").apply { isAccessible = true }
    private val temporary = field(spec, "mThreadLocalTmps")
    private val transformation = field(type("$home.WindowAnimationSpec\$TmpValues", loader), "transformation")
    private val clip = Transformation::class.java.getMethod("getClipRect")
    private val clipped = Transformation::class.java.getMethod("hasClipRect")
    private val context = field(controller, "mContext")
    private val rootFor = type("com.android.wm.shell.shared.TransitionUtil", loader).getDeclaredMethod("getRootFor", change, transition).apply { isAccessible = true }
    private val rootLeash = root.getMethod("getLeash")
    private val rootOffset = root.getMethod("getOffset")
    private val start = field(info, "startDisplayBound")
    private val end = field(info, "endDisplayBound")
    private val from = field(info, "fromClipBound")
    private val to = field(info, "toClipBound")
    private val way = field(info, "translate")
    private val icon = field(info, "appIcon")
    private val iconOffset = field(info, "iconOffset")
    private val fromRadius = field(info, "fromRadius")
    private val toRadius = field(info, "toRadius")
    private val away = field(toBack, "moveOutScreen")
    private val fromBubble = field(toFront, "toFrontFromRoot")
    private val configuration = runningTask.getMethod("getConfiguration")
    private val windowConfiguration = type("android.content.res.Configuration").getField("windowConfiguration")
    private val bounds = type("android.app.WindowConfiguration").getMethod("getBounds")

    private fun field(owner: Class<*>, name: String): Field = owner.getDeclaredField(name).apply { isAccessible = true }

    /** One such animation, in the coordinates of [parent]. */
    class Move(
        val parent: SurfaceControl,
        /** Moved, clipped and faded by the stock animation. */
        val leash: SurfaceControl,
        /** The window, below [leash]. */
        val task: SurfaceControl,
        /** The window's own size; on screen it is scaled down. */
        val size: Rect,
        val window: RectF,
        val bubble: RectF,
        val windowRadius: Float,
        val bubbleRadius: Float,
        val icon: Bitmap,
        val iconOffset: Float,
        val restoring: Boolean,
        val duration: Long,
        val screen: Point,
        val offset: Point,
    )

    /**
     * What [attach] is about to be called with, or null for a case that is better left alone. The stock
     * animation is made to last as long as [speed] needs, unless that is null.
     */
    fun read(controller: Any, transition: Any, change: Any, args: Array<Any?>, speed: (restoring: Boolean) -> Float?): Move? {
        val spec = args[0] ?: return null
        val info = args[1] ?: return null
        val leash = args[2] as? SurfaceControl ?: return null
        val task = args[3] as? SurfaceControl ?: return null
        val minimizing = args[6] as Boolean
        val pace = speed(!minimizing) ?: return null
        val running = args[7] ?: return null
        // Without a leash of its own, the window can't be hidden and still be captured.
        if (leash === task || !leash.isValid || !task.isValid) return null
        if (if (minimizing) away.getBoolean(info) else !fromBubble.getBoolean(info)) return null
        val window = RectF((if (minimizing) start else end).get(info) as Rect)
        val clip = (if (minimizing) to else from).get(info) as Rect
        val way = way.get(info) as PointF
        val bubble = RectF(0f, 0f, clip.width().toFloat(), clip.height().toFloat())
        bubble.offset(window.left + way.x + clip.left, window.top + way.y + clip.top)
        val size = Rect(bounds.invoke(windowConfiguration.get(configuration.invoke(running))) as Rect)
        size.offsetTo(0, 0)
        if (size.isEmpty || bubble.isEmpty || window.width() < bubble.width() * 1.2f || window.height() < bubble.height() * 1.2f) return null
        val root = rootFor.invoke(null, change, transition) ?: return null
        val parent = rootLeash.invoke(root) as? SurfaceControl ?: return null
        if (!parent.isValid) return null
        val screen = Point()
        @Suppress("DEPRECATION")
        (context.get(controller) as Context).getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(screen)
        val icon = icon.get(info) as? Bitmap ?: return null
        // Last, as nothing after this gives up any more.
        if (pace != 1f) (animation.invoke(spec) as Animation).scaleCurrentDuration(1 / pace)
        val first = fromRadius.getFloat(info)
        val last = toRadius.getFloat(info)
        return Move(parent, leash, task, size, window, bubble, if (minimizing) first else last, if (minimizing) last else first,
            icon, (iconOffset.get(info) as Number).toFloat(), !minimizing,
            duration.invoke(spec) as Long, screen, Point(rootOffset.invoke(root) as Point))
    }

    /** Where [apply] just put the window. Has to be asked for on the same thread. */
    fun rect(spec: Any): RectF? {
        val now = transformation.get((temporary.get(spec) as ThreadLocal<*>).get()) as Transformation
        if (clipped.invoke(now) != true) return null
        val at = FloatArray(9)
        now.matrix.getValues(at)
        return RectF(clip.invoke(now) as Rect).apply { offset(at[Matrix.MTRANS_X], at[Matrix.MTRANS_Y]) }
    }
}
