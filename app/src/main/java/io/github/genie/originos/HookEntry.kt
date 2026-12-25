package io.github.genie.originos

import android.app.Application
import android.app.Instrumentation
import android.graphics.Matrix
import android.graphics.Rect
import android.view.SurfaceControl
import android.graphics.RectF
import android.os.IBinder
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam

class HookEntry : IXposedHookLoadPackage {
    override fun handleLoadPackage(param: LoadPackageParam) {
        if (param.packageName != LAUNCHER || param.processName != LAUNCHER) return
        val hooks = ArrayList<XC_MethodHook.Unhook>()
        Log.copy = { XposedBridge.log("${Log.TAG}: $it") }
        try {
            install(LauncherContract(param.classLoader), hooks)
            Log.i("Installed ${hooks.size} hooks")
        } catch (error: Throwable) {
            hooks.forEach { it.unhook() }
            Log.e("This launcher build isn't supported, nothing was changed", error)
        }
    }

    private fun install(contract: LauncherContract, hooks: MutableList<XC_MethodHook.Unhook>) {
        val stored = XSharedPreferences(MODULE, Config.FILE)
        val controller = GenieController(contract, {
            if (stored.hasFileChanged()) stored.reload()
            Config.active(stored)
        })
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
        const val MODULE = "io.github.genie.originos"
        const val PENDING = "genie"
        const val FINISHED = 1
        const val CLEARED = 10002
    }
}
