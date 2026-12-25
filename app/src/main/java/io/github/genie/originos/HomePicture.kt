package io.github.genie.originos

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.view.PixelCopy
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Runs in the launcher: remembers what the home screen looks like, for the preview in this module's
 * settings. The picture is taken when the screen has been still for a while after an app closed, so it
 * never competes with an animation. It stays in memory and goes to the settings screen only.
 */
internal class HomePicture(private val idle: () -> Boolean) {
    private val worker by lazy { Handler(HandlerThread("genie-home", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }.looper) }
    private val look = Runnable { runCatching(::look).onFailure { Log.e("No picture of the home screen", it) } }
    private var picture: Bitmap? = null
    private var taken = 0L

    /** An app has closed. */
    fun landed() {
        worker.removeCallbacks(look)
        worker.postDelayed(look, STILL_MS)
    }

    private fun look() {
        if (!idle() || picture != null && SystemClock.elapsedRealtime() - taken < FRESH_MS) return
        val first = take() ?: return
        SystemClock.sleep(150)
        val second = take() ?: return
        // A page being swiped, or something opening.
        if (!idle() || !first.sameAs(second)) return
        picture = second
        taken = SystemClock.elapsedRealtime()
    }

    /** A copy of the launcher's window, made by the GPU. */
    private fun take(): Bitmap? {
        val screen = Resources.getSystem().displayMetrics
        val view = WindowInspector.getGlobalWindowViews().firstOrNull {
            (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_BASE_APPLICATION &&
                it.isAttachedToWindow && it.windowVisibility == View.VISIBLE && it.width == screen.widthPixels
        } ?: return null
        val copy = Bitmap.createBitmap(view.width / HomeStore.SHRINK, view.height / HomeStore.SHRINK, Bitmap.Config.ARGB_8888)
        val done = CountDownLatch(1)
        var ok = false
        PixelCopy.request(PixelCopy.Request.Builder.ofWindow(view).setDestinationBitmap(copy).build(), { it.run() }) {
            ok = it.status == PixelCopy.SUCCESS
            done.countDown()
        }
        return copy.takeIf { done.await(1, TimeUnit.SECONDS) && ok }
    }

    /** Answers the settings screen. Anybody may ask, but the answer goes nowhere else. */
    fun register(context: Context) {
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                worker.post { runCatching { send(context) }.onFailure { Log.e("The settings screen didn't get its picture", it) } }
            }
        }, IntentFilter(HomeStore.ASK), Context.RECEIVER_EXPORTED)
    }

    private fun send(context: Context) {
        val answer = Bundle()
        picture?.let { answer.putByteArray(HomeStore.PAGE, bytes(it)) }
        wallpaper(context)?.let { answer.putByteArray(HomeStore.WALLPAPER, bytes(it)) }
        if (!answer.isEmpty) context.contentResolver.call(Uri.parse("content://${HomeStore.AUTHORITY}"), HomeStore.KEEP, null, answer)
    }

    /** The theme app keeps a still of every live wallpaper. A small one will do. */
    private fun wallpaper(context: Context): Bitmap? = runCatching {
        val info = Settings.System.getString(context.contentResolver, "apply_wallpaper_info_for_desktop") ?: return null
        val id = Regex("\"resid\"\\s*:\\s*\"[A-Za-z_]*(\\d+)\"").find(info)?.groupValues?.get(1) ?: return null
        BitmapFactory.decodeFile(File(STILLS, "$id.jpg").path, BitmapFactory.Options().apply { inSampleSize = 4 })
    }.getOrNull()

    private fun bytes(bitmap: Bitmap) = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 60, it) }.toByteArray()

    private companion object {
        const val STILL_MS = 1500L
        const val FRESH_MS = 30_000L
        const val STILLS = "/data/bbkcore/bbkthemeres/LivePaper/0/Download/i Theme/.Live wallpaper/cache/thumb"
    }
}
