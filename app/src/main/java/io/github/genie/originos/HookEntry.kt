package io.github.genie.originos

import android.app.Application
import android.app.Instrumentation
import android.graphics.Matrix
import android.graphics.Rect
import android.view.SurfaceControl
import android.graphics.RectF
import android.os.IBinder
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam

class HookEntry : IXposedHookLoadPackage {
    override fun handleLoadPackage(param: LoadPackageParam) {
        val launcher = param.packageName == LAUNCHER && param.processName == LAUNCHER
        val system = param.packageName == SYSTEM && param.processName == SYSTEM
        if (!launcher && !system) return
        val hooks = ArrayList<XC_MethodHook.Unhook>()
        Log.copy = { XposedBridge.log("${Log.TAG}: $it") }
        try {
            if (launcher) install(LauncherContract(param.classLoader), hooks) else install(BubbleContract(param.classLoader), hooks)
            Log.i("Installed ${hooks.size} hooks")
        } catch (error: Throwable) {
            hooks.forEach { it.unhook() }
            Log.e("This ${if (launcher) "launcher" else "System UI"} build isn't supported, nothing was changed", error)
        }
    }

    private fun settings(): () -> Config? {
        val stored = XSharedPreferences(MODULE, Config.FILE)
        return {
            if (stored.hasFileChanged()) stored.reload()
            Config.active(stored)
        }
    }

    /** Small windows, in System UI. Does nothing there unless it is turned on. */
    private fun install(contract: BubbleContract, hooks: MutableList<XC_MethodHook.Unhook>) {
        val controller = BubbleController(contract, settings())
        hooks += XposedBridge.hookMethod(contract.animate, object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) = guarded { controller.entering(p.args[1], p.args[4]) }
            override fun afterHookedMethod(p: MethodHookParam) = guarded { controller.left() }
        })
        hooks += XposedBridge.hookMethod(contract.attach, object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) = guarded { controller.attaching(p.thisObject, p.args) }
        })
        hooks += XposedBridge.hookMethod(contract.apply, object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) = guarded {
                val ms = p.args[2] as Long
                p.setObjectExtra(PENDING, ms)
                p.args[2] = controller.time(p.thisObject, ms)
            }
            override fun afterHookedMethod(p: MethodHookParam) = guarded {
                val ms = p.getObjectExtra(PENDING) as? Long ?: return@guarded
                if (!p.hasThrowable()) controller.applied(p.thisObject, p.args[0] as SurfaceControl.Transaction, ms)
            }
        })
        hooks += after(contract.detach) { p -> controller.detached(p.thisObject) }
    }

    private fun install(contract: LauncherContract, hooks: MutableList<XC_MethodHook.Unhook>) {
        val controller = GenieController(contract, settings())
        for (method in contract.starts) hooks += XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) = guarded {
                p.setObjectExtra(PENDING, controller.beforeStart(p.args[0]))
            }
            override fun afterHookedMethod(p: MethodHookParam) = guarded {
                val pending = p.getObjectExtra(PENDING) as? GenieController.Pending ?: return@guarded
                controller.afterStart(pending, if (p.hasThrowable()) -1 else p.result as Int)
            }
        })
        for (method in contract.reversals) hooks += XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) = guarded {
                p.setObjectExtra(PENDING, controller.beforeReversal(p.args[0] as Int, p.args[1] as Boolean, p.args[2]))
            }
            override fun afterHookedMethod(p: MethodHookParam) = guarded {
                try {
                    if (p.result == true) controller.reversed(p.args[0] as Int, p.args[1] as Boolean, p.args[2])
                } finally {
                    @Suppress("UNCHECKED_CAST")
                    (p.getObjectExtra(PENDING) as? () -> Unit)?.invoke()
                }
            }
        })
        for (method in contract.leashUpdates) hooks += XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) = guarded {
                controller.leashesReplaced(p.args[0] as Int, p.args[1] as List<*>)?.let { p.args[1] = it }
            }
        })
        hooks += after(contract.retarget) { p ->
            (p.args[1] as? RectF)?.let { controller.retargeted(p.args[0] as Int, it) }
        }
        hooks += after(contract.shift) { p -> controller.shifted(p.args[0] as Int, p.args[1] as Float, p.args[2] as Float) }
        hooks += after(contract.opacity) { p -> controller.faded(p.args[0] as Int, p.args[1] as Float) }
        hooks += after(contract.interrupt) { p ->
            @Suppress("UNCHECKED_CAST")
            controller.interrupted(p.args[0] as Int, p.result as? List<Float>)
        }
        contract.placements?.let { (matrix, crop) ->
            hooks += after(matrix) { p ->
                if (controller.waits) controller.placed(p.args[0] as SurfaceControl, p.args[1] as Matrix)
            }
            hooks += after(crop) { p ->
                if (controller.waits) controller.cropped(p.args[0] as SurfaceControl, p.args[1] as Rect?)
            }
        }
        // The animation works without it, so it may fail.
        runCatching {
            val touch = Class.forName("com.android.internal.policy.DecorView")
                .getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)
            hooks += XposedBridge.hookMethod(touch, TouchGuard(controller))
        }.onFailure { Log.e("Icons below an opening app can still be tapped", it) }
        // Only for the preview in the settings, so it may fail.
        runCatching {
            hooks += after(Instrumentation::class.java.getMethod("callApplicationOnCreate", Application::class.java)) { p ->
                controller.home.register(p.args[0] as Application)
            }
        }.onFailure { Log.e("The settings won't show the home screen", it) }
        hooks += after(contract.cancel) { p -> controller.ended(p.args[0] as Int) }
        hooks += XposedBridge.hookMethod(contract.callback, object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) = guarded {
                // Restore the leash before the launcher reports the transition as finished.
                if (p.args[0] == FINISHED || p.args[0] == CLEARED) controller.ended(p.thisObject as IBinder)
            }
        })
    }

    /**
     * An opening app gets the touches on it itself, but not before it is easy to hit. Until then a
     * tap on it would start whatever icon is below, so such a gesture is dropped as a whole. One that
     * starts at the bottom edge is left alone: it may be a swipe home.
     */
    private inner class TouchGuard(private val controller: GenieController) : XC_MethodHook() {
        /** Main thread only. */
        private var dropping = false

        override fun beforeHookedMethod(p: MethodHookParam) = guarded {
            val window = p.thisObject as View
            if ((window.layoutParams as? WindowManager.LayoutParams)?.type != WindowManager.LayoutParams.TYPE_BASE_APPLICATION) return@guarded
            val event = p.args[0] as MotionEvent
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                val edge = window.rootWindowInsets?.getInsets(WindowInsets.Type.mandatorySystemGestures())?.bottom ?: 0
                dropping = event.y < window.height - edge && controller.covers(event.rawX, event.rawY)
            }
            if (dropping) p.result = true
        }
    }

    private fun after(method: java.lang.reflect.Method, block: (XC_MethodHook.MethodHookParam) -> Unit) =
        XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) = guarded { if (!p.hasThrowable()) block(p) }
        })

    /** Nothing thrown here may reach the launcher. */
    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (error: Throwable) {
            Log.e("Hook failed, stock behaviour kept", error)
        }
    }

    private companion object {
        const val LAUNCHER = "com.bbk.launcher2"
        const val SYSTEM = "com.android.systemui"
        const val MODULE = "io.github.genie.originos"
        const val PENDING = "genie"
        const val FINISHED = 1
        const val CLEARED = 10002
    }
}
