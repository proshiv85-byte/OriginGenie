package io.github.genie.originos

/** OriginOS often mutes app logs in logcat, so everything also goes to LSPosed's own log. */
internal object Log {
    const val TAG = "GenieOriginOS"
    @Volatile var copy: ((String) -> Unit)? = null

    fun i(message: String) {
        android.util.Log.i(TAG, message)
        copy?.invoke(message)
    }

    fun e(message: String, error: Throwable? = null) {
        android.util.Log.e(TAG, message, error)
        copy?.invoke("$message: $error")
    }
}
