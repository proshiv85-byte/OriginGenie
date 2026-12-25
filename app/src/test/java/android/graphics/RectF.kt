package android.graphics

/** The SDK's RectF is an empty stub in local unit tests. */
class RectF(@JvmField var left: Float, @JvmField var top: Float, @JvmField var right: Float, @JvmField var bottom: Float) {
    constructor(r: RectF) : this(r.left, r.top, r.right, r.bottom)
    fun width() = right - left
    fun height() = bottom - top
    fun centerX() = (left + right) / 2
    fun centerY() = (top + bottom) / 2
    fun set(r: RectF) { left = r.left; top = r.top; right = r.right; bottom = r.bottom }
}
