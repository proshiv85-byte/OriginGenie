package io.github.genie.originos

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.view.SurfaceControl

/** The same layer capture the launcher uses itself; Android 17 renamed the class. */
internal class LayerCapture {
    private val type = runCatching { Class.forName("android.window.ScreenCaptureInternal") }
        .getOrElse { Class.forName("android.window.ScreenCapture") }
    private val args = Class.forName("${type.name}\$LayerCaptureArgs")
    private val builder = Class.forName("${type.name}\$LayerCaptureArgs\$Builder")
    private val create = builder.getConstructor(SurfaceControl::class.java)
    private val crop = builder.getMethod("setSourceCrop", Rect::class.java)
    private val scale = builder.getMethod("setFrameScale", Float::class.javaPrimitiveType)
    private val format = builder.getMethod("setPixelFormat", Int::class.javaPrimitiveType)
    private val build = builder.getMethod("build")
    private val capture = type.getMethod("captureLayers", args)
    private val result = Class.forName("${type.name}\$ScreenshotHardwareBuffer")
    private val asBitmap = result.getMethod("asBitmap")
    private val secure = result.getMethod("containsSecureLayers")

    /** Null while there is nothing to see yet. Blocks for a GPU frame, or far longer while an app starts. */
    fun take(layer: SurfaceControl, bounds: Rect, frameScale: Float, checked: Boolean): Bitmap? {
        if (!layer.isValid) return null
        val request = create.newInstance(layer)
        crop.invoke(request, bounds)
        scale.invoke(request, frameScale)
        format.invoke(request, PixelFormat.RGBA_8888)
        val shot = capture.invoke(null, build.invoke(request)) ?: return null
        if (secure.invoke(shot) == true) throw SecureContent()
        val bitmap = asBitmap.invoke(shot) as? Bitmap ?: return null
        return bitmap.takeIf { checked || hasContent(it) }
    }

    /** An app that hasn't drawn yet is captured as a fully transparent picture. */
    private fun hasContent(bitmap: Bitmap): Boolean {
        val small = Bitmap.createScaledBitmap(bitmap.copy(Bitmap.Config.ARGB_8888, false), 9, 16, false)
        var seen = 0
        for (y in 0 until 16) for (x in 0 until 9) if (small.getPixel(x, y) ushr 24 > 200) seen++
        return seen > 9 * 16 / 2
    }

    class SecureContent : Exception("the window is secure")
}
