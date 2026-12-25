package io.github.lumi.viewer

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit

private fun View.readerSurface(): PaperSurface? {
    if (this is PaperSurface) return this
    if (this is ViewGroup) {
        for (i in 0 until childCount) getChildAt(i).readerSurface()?.let { return it }
    }
    return null
}

internal fun ReaderActivity.tapReaderCenter() = tapReader(0.5f)

internal fun ReaderActivity.tapReader(fraction: Float) {
    val surface = checkNotNull(findViewById<View>(android.R.id.content).readerSurface())
    val main = shadowOf(Looper.getMainLooper())
    fun frame() = main.idleFor(16, TimeUnit.MILLISECONDS)
    fun ready() = surface.isShown && surface.width > 0 && surface.height > 0 &&
        surface.childCount > 0 && surface.getChildAt(0).isLaidOut
    for (i in 1..30) {
        if (ready()) break
        frame()
    }
    check(ready()) { "Reader content did not finish layout" }
    val down = SystemClock.uptimeMillis()
    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
            surface.width * fraction, surface.height / 2f, 0)
        surface.dispatchTouchEvent(event)
        event.recycle()
        frame()
    }
    // A single image tap is confirmed only after the double-tap window has expired.
    main.idleFor(ViewConfiguration.getDoubleTapTimeout().toLong(), TimeUnit.MILLISECONDS)
    frame()
}
