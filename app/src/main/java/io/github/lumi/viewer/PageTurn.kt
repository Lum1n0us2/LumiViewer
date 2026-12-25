package io.github.lumi.viewer

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs

internal enum class TurnEffect { NONE, SLIDE, FADE, PAPER }

// A facing page receives local coordinates. Only the outside quarters of
// the whole reading area turn a page, including when the two widths differ.
internal fun View.pageTapDirection(localX: Float): Int {
    val pair = parent as? FacingPages
    val x = if (pair == null) localX else left + localX
    val fullWidth = pair?.width ?: width
    val edge = when {
        x < fullWidth * 0.25f -> -1
        x > fullWidth * 0.75f -> 1
        else -> 0
    }
    return if (readerSurface?.reverseTaps == true) -edge else edge
}

internal fun FrameLayout.showPage(content: View, direction: Int, effect: TurnEffect) {
    val previous = getChildAt(childCount - 1)
    val keepFocus = previous?.hasFocus() == true && !isInTouchMode
    previous?.animate()?.cancel()
    val animate = previous != null && previous !== content && previous.width > 0 && width > 0 &&
        direction != 0 && effect != TurnEffect.NONE && ValueAnimator.areAnimatorsEnabled()
    // Capture while the old page is still attached, including its current zoom or scroll position.
    val sheet = if (animate && effect == TurnEffect.PAPER)
        PaperTurn.capture(previous, content, direction) else null
    removeAllViews()
    addView(content, MATCH_PARENT, MATCH_PARENT)
    if (keepFocus) content.requestFocus()
    if (!animate) return
    if (effect == TurnEffect.PAPER) {
        sheet?.startOn(this)
        return
    }

    // Keep the outgoing page visible without letting it receive touches or keyboard focus.
    overlay.add(previous)
    val distance = if (direction > 0) width.toFloat() else -width.toFloat()
    if (effect == TurnEffect.SLIDE) content.translationX = distance else content.alpha = 0f
    val listener = object : AnimatorListenerAdapter(), View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) = v.animate().cancel()

        // Android calls onAnimationEnd for cancelled animators as well.
        override fun onAnimationEnd(animation: Animator) {
            content.removeOnAttachStateChangeListener(this)
            content.animate().setListener(null).setUpdateListener(null)
            content.alpha = 1f
            content.translationX = 0f
            overlay.remove(previous)
            previous.alpha = 1f
            previous.translationX = 0f
        }
    }
    content.addOnAttachStateChangeListener(listener)
    content.animate()
        .alpha(1f).translationX(0f)
        .setDuration(180)
        .setInterpolator(DecelerateInterpolator())
        .setListener(listener)
        .setUpdateListener {
            if (effect == TurnEffect.SLIDE) previous.translationX = content.translationX - distance
            else previous.alpha = 1f - content.alpha
        }
        .start()
}

internal class TextPageFrame @JvmOverloads constructor(
    context: Context, private val onPage: (Int) -> Unit = {}
) : FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val swipeDistance = context.dp(48)
    private var startX = 0f
    private var startY = 0f
    private var tracking = false
    private var moved = false

    init {
        isFocusable = true
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tracking = isEnabled && event.pointerCount == 1 && !hasSelection()
                startX = event.x
                startY = event.y
                moved = false
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL ->
                tracking = false
            MotionEvent.ACTION_MOVE -> {
                val x = abs(event.x - startX)
                val y = abs(event.y - startY)
                if (x > slop || y > slop) moved = true
                if (y > slop && y > x) tracking = false
            }
            MotionEvent.ACTION_UP -> {
                val step = direction(event)
                tracking = false
                if (step != 0) {
                    // Let selectable text handle the entire gesture unless a turn was recognized.
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    onPage(step)
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(event) || tracking
    }

    private fun direction(event: MotionEvent): Int {
        if (!tracking || !isEnabled || event.pointerCount != 1 ||
            event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout() || hasSelection()) return 0
        val dx = event.x - startX
        val dy = event.y - startY
        return when {
            readerPageInput.allowsDrag && abs(dx) >= swipeDistance && abs(dx) > 1.5f * abs(dy) ->
                if (dx < 0) 1 else -1
            moved || abs(dx) > slop || abs(dy) > slop || !readerPageInput.allowsTap -> 0
            else -> pageTapDirection(startX)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val step = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_PAGE_UP -> -1
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PAGE_DOWN -> 1
            else -> return super.dispatchKeyEvent(event)
        }
        if (!isEnabled || !event.hasNoModifiers() || hasSelection()) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) onPage(step)
        return true
    }
}

internal fun View.hasSelection(): Boolean = when (this) {
    is TextView -> hasSelection()
    is ViewGroup -> (0 until childCount).any { getChildAt(it).hasSelection() }
    else -> false
}
