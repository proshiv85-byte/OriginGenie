package io.github.genie.originos

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.View

/**
 * The icon the launcher flies along with the window. SurfaceFlinger moves the launcher's own copy
 * as a flat rectangle, so that one is hidden and the picture is drawn into the bent window instead.
 *
 * The launcher's bitmap is as tall as the window, with the icon at [content] and its plate's
 * colour below. Here the icon stays in the middle, so only [content] is used.
 */
internal class FlyingIcon(bitmap: Bitmap, content: Rect?, private val view: View) {
    private val picture = run {
        val area = Rect(0, 0, bitmap.width, bitmap.height)
        if (content != null && !content.isEmpty && !area.intersect(content)) area.set(0, 0, bitmap.width, bitmap.height)
        // A copy: the launcher recycles its own when the animation ends.
        Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ARGB_8888).also {
            val source = if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
            Canvas(it).drawBitmap(source, area, Rect(0, 0, it.width, it.height), null)
        }
    }
    private val placement = Matrix()
    // The edges are continued, which fills the window above and below the icon.
    private val shader = BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    /** The plate's colour, for corners the icon itself leaves open. 0 for icons without a plate. */
    private val background = picture.getPixel(picture.width / 2, picture.height / 16)
        .let { if (Color.alpha(it) < 250) 0 else it }

    /** Fills [outline] with the icon, at its own size [size], around a centre. */
    fun draw(canvas: Canvas, outline: Path, centerX: Float, centerY: Float, size: Float, alpha: Float) {
        if (alpha <= 0f) return
        val opacity = (255 * alpha).toInt().coerceIn(0, 255)
        if (background != 0) {
            fill.color = background
            fill.alpha = opacity
            canvas.drawPath(outline, fill)
        }
        val scale = size / picture.width
        placement.setScale(scale, scale)
        placement.postTranslate(centerX - size / 2, centerY - picture.height * scale / 2)
        shader.setLocalMatrix(placement)
        paint.shader = shader
        paint.alpha = opacity
        canvas.drawPath(outline, paint)
    }

    fun showOriginal(visible: Boolean) {
        val change = Runnable {
            // Sessions overlap when an app is reopened, and they share the launcher's one view.
            if (!visible) hidden = this
            else if (hidden !== this) return@Runnable
            else hidden = null
            view.alpha = if (visible) 1f else 0f
        }
        if (main.looper.isCurrentThread) change.run() else main.post(change)
    }

    /** The launcher makes its icon visible again when it starts the next animation. */
    fun keepHidden() {
        if (view.alpha != 0f) main.post { if (hidden === this) view.alpha = 0f }
    }

    /**
     * The window has landed and the launcher draws the icon on its page again. Its flying copy is no
     * longer moved by SurfaceFlinger then, and would show next to it until the launcher removes it.
     */
    fun retire() {
        val change = Runnable {
            if (hidden != null && hidden !== this) return@Runnable
            hidden = this
            view.alpha = 0f
            main.postDelayed({ showOriginal(true) }, RETIRED_MS)
        }
        if (main.looper.isCurrentThread) change.run() else main.post(change)
    }

    private companion object {
        const val RETIRED_MS = 500L
        val main = Handler(Looper.getMainLooper())
        /** Main thread only. */
        var hidden: FlyingIcon? = null
    }
}
