package io.github.genie.originos

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import java.io.File

/** Keeps the picture of the home screen the launcher sends. Nobody else can write it, and nobody can read it. */
class HomeStore : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != KEEP || callingPackage != LAUNCHER || extras == null) return null
        for (name in listOf(PAGE, WALLPAPER)) extras.getByteArray(name)?.let { bytes ->
            val file = file(context!!, name)
            val part = File(file.path + ".new")
            part.writeBytes(bytes)
            part.renameTo(file)
        }
        changed?.invoke()
        return null
    }

    override fun query(uri: Uri, columns: Array<String>?, where: String?, values: Array<String>?, order: String?) = null
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, where: String?, values: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?) = 0

    internal companion object {
        const val AUTHORITY = "io.github.genie.originos.home"
        const val ASK = "io.github.genie.originos.HOME"
        const val KEEP = "keep"
        const val PAGE = "page"
        const val WALLPAPER = "wallpaper"
        const val LAUNCHER = "com.bbk.launcher2"
        /** How many screen pixels make one of the picture. */
        const val SHRINK = 3

        /** Called on any thread after a new picture arrived. */
        @Volatile var changed: (() -> Unit)? = null

        fun file(context: Context, name: String) = File(context.filesDir, name)
        fun ask(context: Context) = context.sendBroadcast(Intent(ASK).setPackage(LAUNCHER))
    }
}
