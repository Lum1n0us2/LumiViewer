package io.github.lumi.viewer

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import kotlin.math.abs

/** A preview is detached until the turn succeeds. Cancelling never changes the reader's position. */
internal class PagePreview(val view: View, val commit: () -> Unit)

internal class PaperSurface(context: Context) : FrameLayout(context) {
    init {
        // A parent drawing to a software canvas can skip this container's
        // draw() and its animated overlay if only the children need drawing.
        setWillNotDraw(false)
    }

    var pageInput: PageInput = PageInput.BOTH
    var reverseTaps = false
    var prepare: ((Int, (PagePreview) -> Unit) -> Boolean)? = null
    var cancelRequest: () -> Unit = {}
    var onScrollPageTap: ((Int) -> Unit)? = null
    private var scrollStep = 0
    var onCenterTap: (() -> Unit)? = null
        set(value) {
            field = value
            importantForAccessibility = if (value == null) IMPORTANT_FOR_ACCESSIBILITY_AUTO
                else IMPORTANT_FOR_ACCESSIBILITY_YES
        }

    // Observe taps without taking selection or scrolling away from the text views.
    private val taps by lazy(LazyThreadSafetyMode.NONE) {
        GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            private var eligible = false

            override fun onDown(e: MotionEvent): Boolean {
                scrollStep = 0
                eligible = !hasSelection() && (pageTapDirection(e.x) == 0 || onScrollPageTap != null)
                return true
            }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (eligible && onScrollPageTap != null && !hasSelection()) {
                    scrollStep = pageTapDirection(e.x)
                    if (scrollStep != 0) eligible = false
                }
                return scrollStep != 0
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (!eligible || pageTapDirection(e.x) != 0 || !isAttachedToWindow || hasSelection()) return false
                onCenterTap?.invoke()
                return true
            }
        })
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (onCenterTap != null) info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            AccessibilityNodeInfo.ACTION_CLICK, context.getString(R.string.toggle_controls)))
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        if (action == AccessibilityNodeInfo.ACTION_CLICK && onCenterTap != null) {
            onCenterTap?.invoke()
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }

    private class Drag(val direction: Int) {
        var preview: PagePreview? = null
        var sheet: PaperTurn? = null
        var progress = 0f
        var released = false
        var animator: ValueAnimator? = null
    }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var tracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var drag: Drag? = null

    private fun canStart(direction: Int = 0): Boolean {
        if (!pageInput.allowsDrag || prepare == null || width == 0 || height == 0 ||
            !ValueAnimator.areAnimatorsEnabled()) return false
        val current = getChildAt(0) ?: return false
        val touched = if (current is FacingPages)
            current.getChildAt(if (downX < current.width / 2f) 0 else 1) else current
        return (touched !is ZoomView || touched.canSwipePage(direction)) && !current.hasSelection()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val tap = onCenterTap != null && taps.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                finishTurn()
                downX = event.x
                downY = event.y
                if (canStart()) tracker = VelocityTracker.obtain().also { it.addMovement(event) }
            }
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(event)
                val dx = event.x - downX
                val dy = abs(event.y - downY)
                if (drag == null && tracker != null) {
                    if (dy > slop && dy > abs(dx)) clearTracker()
                    else if (abs(dx) > slop && abs(dx) > dy * 1.5f) {
                        val direction = if (dx < 0f) 1 else -1
                        if (canStart(direction)) begin(event, direction)
                        else clearTracker()
                    }
                }
                drag?.let {
                    move(it, event.x)
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                val turn = drag
                if (turn != null) {
                    move(turn, event.x)
                    tracker?.addMovement(event)
                    tracker?.computeCurrentVelocity(1000)
                    val speed = -(tracker?.xVelocity ?: 0f) * turn.direction
                    val travel = (downX - event.x) * turn.direction
                    val fling = context.dp(650)
                    val commit = travel > slop && speed > -fling &&
                        (travel >= width * 0.3f || (travel >= context.dp(24) && speed >= fling))
                    clearTracker()
                    settle(turn, commit, if (commit) speed / width else -speed / width)
                    return true
                }
                clearTracker()
                if (scrollStep != 0) {
                    // TextView otherwise takes focus on UP and scrolls to its top padding.
                    cancelChildTouch(event)
                    if (pageInput.allowsTap) onScrollPageTap?.invoke(scrollStep)
                    scrollStep = 0
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                clearTracker()
                drag?.let {
                    finishTurn(false)
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(event) || tracker != null || tap
    }

    private fun begin(event: MotionEvent, direction: Int) {
        val request = prepare ?: return
        val turn = Drag(direction)
        drag = turn
        val accepted = request(direction) { preview ->
            if (drag === turn) attachPreview(turn, preview)
        }
        if (!accepted) {
            drag = null
            clearTracker()
            return
        }
        // Stop the old page's swipe detector before it can also act on ACTION_UP.
        cancelChildTouch(event)
        parent?.requestDisallowInterceptTouchEvent(true)
        overlay.clear()
    }

    private fun cancelChildTouch(event: MotionEvent) {
        val cancel = MotionEvent.obtain(event)
        cancel.action = MotionEvent.ACTION_CANCEL
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    private fun attachPreview(turn: Drag, preview: PagePreview) {
        val incoming = preview.view
        incoming.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        incoming.layout(0, 0, width, height)
        turn.preview = preview
        turn.sheet = PaperTurn.capture(getChildAt(0), incoming, turn.direction)?.apply {
            layout(0, 0, this@PaperSurface.width, this@PaperSurface.height)
        }
        if (turn.released) {
            // A large image may finish decoding after a short flick.
            turn.progress = 0f
            settle(turn, true)
        }
        invalidate()
    }

    private fun move(turn: Drag, x: Float) {
        val distance = ((downX - x) * turn.direction).coerceAtLeast(0f)
        // Close the initial gap smoothly, then follow the finger one to one.
        val gap = if (turn.direction > 0) width - downX else downX
        val catchUp = maxOf(context.dp(40).toFloat(), gap * 0.6f).coerceAtMost(width * 0.25f)
        val t = (distance / catchUp).coerceAtMost(1f)
        val grip = t * t * (3f - 2f * t)
        turn.progress = ((distance + gap * grip) / width).coerceIn(0f, 1f)
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        val turn = drag
        val sheet = turn?.sheet
        if (sheet == null || turn.progress <= 0f) {
            super.dispatchDraw(canvas)
            return
        }
        val incoming = checkNotNull(turn.preview).view
        val save = canvas.save()
        canvas.drawColor(context.getColor(R.color.paper))
        canvas.translate(-incoming.scrollX.toFloat(), -incoming.scrollY.toFloat())
        incoming.draw(canvas)
        canvas.restoreToCount(save)
        sheet.drawFrame(canvas, turn.progress)
    }

    private fun settle(turn: Drag, commit: Boolean, velocity: Float = 0f) {
        turn.released = commit
        if (turn.preview == null && commit) return
        val end = if (commit) 1f else 0f
        val remaining = abs(end - turn.progress)
        if (turn.sheet == null || remaining < 0.01f || !ValueAnimator.areAnimatorsEnabled()) {
            finishTurn(commit)
            return
        }
        val motion = PaperMotion(turn.sheet?.paired == true, remaining, velocity)
        val animation = ValueAnimator.ofFloat(turn.progress, end)
        turn.animator = animation
        animation.duration = motion.duration
        animation.interpolator = motion
        animation.addUpdateListener {
            turn.progress = it.animatedValue as Float
            invalidate()
        }
        animation.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (drag === turn) finishTurn(commit)
            }
        })
        animation.start()
    }

    private fun clearTracker() {
        tracker?.recycle()
        tracker = null
    }

    fun finishTurn(commit: Boolean = drag?.released == true) {
        clearTracker()
        val turn = drag ?: return
        drag = null
        turn.animator?.cancel()
        parent?.requestDisallowInterceptTouchEvent(false)
        cancelRequest()
        invalidate()
        if (commit) turn.preview?.commit?.invoke()
    }

    override fun onDetachedFromWindow() {
        finishTurn(false)
        super.onDetachedFromWindow()
    }
}
