package io.github.genie.originos

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.provider.MediaStore
import android.provider.Settings

/**
 * What this phone's home screen looks like, for the preview: the picture the launcher sent, or until
 * there is one, a plain page with the apps most people have on theirs.
 */
internal class Home(private val context: Context, private val dark: Boolean) {
    private val packages = context.packageManager

    /** The page the launcher last showed, without the wallpaper; null before it sent one. */
    fun page(): Bitmap? = picture(HomeStore.PAGE)

    /** Soft, like the launcher shows it behind the icons. */
    fun wallpaper(): Bitmap? = picture(HomeStore.WALLPAPER)?.let { still ->
        val small = Bitmap.createScaledBitmap(still, 180, 180 * still.height / still.width, true)
        val pixels = IntArray(small.width * small.height).also { small.getPixels(it, 0, small.width, 0, 0, small.width, small.height) }
        // Three passes of a plain average come close to a real blur.
        repeat(3) {
            average(pixels, small.width, small.height, 1, small.width)
            average(pixels, small.height, small.width, small.width, 1)
        }
        Bitmap.createBitmap(pixels, small.width, small.height, Bitmap.Config.ARGB_8888)
    }

    /** Averages every pixel with its neighbours along lines of [length] pixels that are [step] apart. */
    private fun average(pixels: IntArray, length: Int, lines: Int, step: Int, next: Int) {
        val line = IntArray(length)
        for (l in 0 until lines) {
            for (i in 0 until length) line[i] = pixels[l * next + i * step]
            for (i in 0 until length) {
                var r = 0; var g = 0; var b = 0
                for (k in -BLUR..BLUR) line[(i + k).coerceIn(0, length - 1)].let { r += it shr 16 and 255; g += it shr 8 and 255; b += it and 255 }
                val n = 2 * BLUR + 1
                pixels[l * next + i * step] = Color.rgb(r / n, g / n, b / n)
            }
        }
    }

    private fun picture(name: String) = HomeStore.file(context, name).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }

    /**
     * Where the icons are on [page], in its pixels: solid shapes about as large as an icon, with room
     * for a badge. Widgets are larger, labels and dots smaller.
     */
    fun places(page: Bitmap): List<Rect> {
        val w = page.width
        val h = page.height
        val pixels = IntArray(w * h).also { page.getPixels(it, 0, w, 0, 0, w, h) }
        val stack = IntArray(w * h)
        val found = ArrayList<Rect>()
        for (start in pixels.indices) {
            if (pixels[start] ushr 24 < SOLID) continue
            var top = 0
            stack[top++] = start
            pixels[start] = 0
            var count = 0
            val area = Rect(w, h, 0, 0)
            while (top > 0) {
                val at = stack[--top]
                val x = at % w
                val y = at / w
                count++
                area.union(x, y, x + 1, y + 1)
                fun visit(next: Int) { if (pixels[next] ushr 24 >= SOLID) { pixels[next] = 0; stack[top++] = next } }
                if (x > 0) visit(at - 1)
                if (x < w - 1) visit(at + 1)
                if (y > 0) visit(at - w)
                if (y < h - 1) visit(at + w)
            }
            val usual = w * .155f
            val fits = { side: Int -> side > usual * .8f && side < usual * 1.3f }
            if (fits(area.width()) && fits(area.height()) && count > area.width() * area.height() * .6f) found += area
        }
        return found
    }

    fun color(): Int {
        val hsv = runCatching {
            WallpaperManager.getInstance(context).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)?.primaryColor
                ?.let { one -> FloatArray(3).also { Color.colorToHSV(one.toArgb(), it) } }
        }.getOrNull() ?: floatArrayOf(220f, .1f, .4f)
        return Color.HSVToColor(floatArrayOf(hsv[0], hsv[1].coerceAtMost(.42f), if (dark) .40f else .62f))
    }

    /** This app first, then [count] - 5 others, then the four of the dock. */
    fun icons(count: Int, size: Int): List<Bitmap> {
        val all = packages.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        fun app(name: String?) = all.firstOrNull { it.activityInfo.packageName == name }
        fun of(intent: Intent) = app(packages.resolveActivity(intent, 0)?.activityInfo?.packageName)
        fun kind(category: String) = of(Intent(Intent.ACTION_MAIN).addCategory(category))
        val name = { one: ResolveInfo -> ComponentName(one.activityInfo.packageName, one.activityInfo.name) }
        val own = app(context.packageName)!!
        val dock = listOfNotNull(app(android.provider.Telephony.Sms.getDefaultSmsPackage(context)) ?: app("com.android.mms.service") ?: kind(Intent.CATEGORY_APP_MESSAGING),
            of(Intent(Intent.ACTION_DIAL)), app("com.vivo.gallery") ?: kind(Intent.CATEGORY_APP_GALLERY),
            app("com.android.camera") ?: of(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))).distinctBy(name)
        val usual = listOfNotNull(kind(Intent.CATEGORY_APP_CALENDAR), app("com.android.vending"), of(Intent(Settings.ACTION_SETTINGS)),
            kind(Intent.CATEGORY_APP_BROWSER)) + COMMON.mapNotNull(::app)
        // The rest by when it was installed: what somebody chose themselves comes before what was there.
        val rest = all.sortedByDescending { runCatching { packages.getPackageInfo(it.activityInfo.packageName, 0).firstInstallTime }.getOrDefault(0L) }
        val taken = listOf(own) + dock
        val page = (usual + rest).distinctBy(name).filter { one -> taken.none { name(it) == name(one) } }.take(count - taken.size)
        return (listOf(own) + page + dock).map { draw(it, size) }
    }

    private fun draw(app: ResolveInfo, size: Int): Bitmap =
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { bitmap ->
            val canvas = Canvas(bitmap)
            val round = size * .3f
            canvas.clipPath(Path().apply { addRoundRect(0f, 0f, size.toFloat(), size.toFloat(), round, round, Path.Direction.CW) })
            app.loadIcon(packages).run { setBounds(0, 0, size, size); draw(canvas) }
        }

    private companion object {
        const val SOLID = 235
        const val BLUR = 3
        val COMMON = listOf("com.google.android.youtube", "org.telegram.messenger", "com.google.android.gm", "com.whatsapp", "com.google.android.apps.maps",
            "com.spotify.music", "com.instagram.android", "com.zhiliaoapp.musically", "com.discord", "com.valvesoftware.android.steam.community")
    }
}
