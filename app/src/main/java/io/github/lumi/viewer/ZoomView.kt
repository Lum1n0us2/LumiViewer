package io.github.lumi.viewer

import android.content.Context
import android.graphics.Matrix
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import kotlin.math.abs

internal enum class ImageFit { AUTO, WIDTH, HEIGHT, FIT, FILL }

class ZoomView @JvmOverloads constructor(
    context: Context,
    private val alignment: Int = Gravity.CENTER_HORIZONTAL
) : ImageView(context) {
    var onPage: (Int) -> Unit = {}
    var onToggle: () -> Unit = {}

    private val transform = Matrix()
    private var zoom = 1f
    internal var fitMode = ImageFit.AUTO
        set(value) {
            if (value == field) return
            field = value
            resetTransform()
        }
    internal val canTurnPage get() = zoom == 1f && !pinch.isInProgress
    private var limitX = 0f
    private val horizontalPan get() = limitX > 0.5f
    private var verticalPan = false
    private var initialPosition = true
    private var offsetX = 0f
    private var offsetY = 0f
    private var visibleToUser = false
    private var pageGesture = false
    private var tapPending = false
    private var startX = 0f
    private var startY = 0f
    private val swipeDistance = 48f * resources.displayMetrics.density

    // At either boundary only a new drag away from the image can turn a page.
    // At ACTION_DOWN the direction isn't known yet, so check for either edge.
    internal fun canSwipePage(direction: Int = 0): Boolean {
        if (!canTurnPage) return false
        if (!horizontalPan) return true
        return if (direction == 0) abs(offsetX) >= limitX else -direction * offsetX >= limitX
    }

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoomTo(zoom * detector.scaleFactor, detector.focusX, detector.focusY)
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (!tapPending || e.eventTime - e.downTime >= ViewConfiguration.getLongPressTimeout()) return false
            tapPending = false
            val step = pageTapDirection(e.x)
            if (step == 0 || !canTurnPage) return performClick()
            if (pageGesture && readerPageInput.allowsTap) onPage(step)
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            tapPending = false
            pageGesture = false
            toggleZoom(e.x, e.y)
            return true
        }

        override fun onScroll(
            e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float
        ): Boolean {
            if ((horizontalPan || verticalPan) && !pinch.isInProgress) {
                val dx = e2.x - startX
                if (!canSwipePage(if (dx < 0) 1 else -1) || abs(e2.y - startY) >= abs(dx)) pageGesture = false
                panBy(-distanceX, -distanceY)
            }
            return true
        }
    }).apply { setIsLongpressEnabled(false) }

    init {
        scaleType = ScaleType.MATRIX
        contentDescription = "페이지"
        isFocusable = true
        isClickable = true
    }

    override fun performClick(): Boolean {
        super.performClick()
        onToggle()
        return true
    }

    override fun setImageDrawable(drawable: Drawable?) {
        (this.drawable as? Animatable)?.stop()
        super.setImageDrawable(drawable)
        if (visibleToUser) (drawable as? Animatable)?.start()
        resetTransform()
    }

    private fun resetTransform() {
        zoom = 1f
        offsetX = 0f
        offsetY = 0f
        limitX = 0f
        verticalPan = false
        initialPosition = true
        updateTransform()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visibleToUser = isVisible
        val animation = drawable as? Animatable ?: return
        if (isVisible) animation.start() else animation.stop()
    }

    override fun onDetachedFromWindow() {
        tapPending = false
        pageGesture = false
        visibleToUser = false
        (drawable as? Animatable)?.stop()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val image = drawable ?: return
        if (oldw > 0 && oldh > 0 && image.intrinsicWidth > 0 && image.intrinsicHeight > 0) {
            val ratio = fit(image, w, h) / fit(image, oldw, oldh)
            offsetX *= ratio
            offsetY *= ratio
        }
        updateTransform()
    }

    private fun fit(image: Drawable, w: Int, h: Int): Float {
        val fitWidth = w.toFloat() / image.intrinsicWidth
        val fitHeight = h.toFloat() / image.intrinsicHeight
        return when (fitMode) {
            // Keep long strips readable without cropping ordinary pages on landscape screens.
            ImageFit.AUTO -> if (image.intrinsicHeight >= 3f * image.intrinsicWidth) fitWidth
                else minOf(fitWidth, fitHeight)
            ImageFit.WIDTH -> fitWidth
            ImageFit.HEIGHT -> fitHeight
            ImageFit.FIT -> minOf(fitWidth, fitHeight)
            ImageFit.FILL -> maxOf(fitWidth, fitHeight)
        }
    }

    private fun updateTransform() {
        val image = drawable ?: return
        if (width <= 0 || height <= 0 || image.intrinsicWidth <= 0 || image.intrinsicHeight <= 0) return
        val scale = fit(image, width, height) * zoom
        val left = (width - image.intrinsicWidth * scale) / 2
        val top = (height - image.intrinsicHeight * scale) / 2
        val limitY = (-top).coerceAtLeast(0f)
        limitX = (-left).coerceAtLeast(0f)
        verticalPan = top < -0.5f
        if (initialPosition && (fitMode == ImageFit.WIDTH || fitMode == ImageFit.AUTO)) offsetY = limitY
        initialPosition = false
        offsetX = when {
            left <= 0f -> offsetX.coerceIn(left, -left)
            alignment == Gravity.END -> left
            alignment == Gravity.START -> -left
            else -> 0f
        }
        offsetY = offsetY.coerceIn(-limitY, limitY)
        transform.setScale(scale, scale)
        transform.postTranslate(left + offsetX, top + offsetY)
        imageMatrix = transform
    }

    private fun panBy(dx: Float, dy: Float) {
        offsetX += dx
        offsetY += dy
        updateTransform()
    }

    private fun zoomTo(target: Float, x: Float, y: Float) {
        val bounded = target.coerceIn(1f, 6f)
        val ratio = bounded / zoom
        offsetX = offsetX * ratio + (x - width / 2f) * (1f - ratio)
        offsetY = offsetY * ratio + (y - height / 2f) * (1f - ratio)
        zoom = bounded
        updateTransform()
    }

    private fun toggleZoom(x: Float, y: Float) = zoomTo(if (zoom > 1f) 1f else 2.5f, x, y)

    // GestureDetector calls performClick only after it rules out a double tap.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tapPending = true
                pageGesture = zoom == 1f
                startX = event.x
                startY = event.y
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                tapPending = false
                pageGesture = false
            }
            MotionEvent.ACTION_UP -> {
                if (abs(event.x - startX) >= swipeDistance || abs(event.y - startY) >= swipeDistance)
                    tapPending = false
            }
        }
        pinch.onTouchEvent(event)
        taps.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP && pageGesture && readerPageInput.allowsDrag) {
            val dx = event.x - startX
            val direction = if (dx < 0) 1 else -1
            if (abs(dx) >= swipeDistance && abs(dx) > abs(event.y - startY) * 1.5f && canSwipePage(direction)) {
                onPage(direction)
            }
        }
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS -> zoomTo(zoom * 2, width / 2f, height / 2f)
            KeyEvent.KEYCODE_MINUS -> zoomTo(zoom / 2, width / 2f, height / 2f)
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val delta = if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                if (canSwipePage(delta)) onPage(delta) else panBy(-delta * width / 4f, 0f)
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (zoom == 1f && !verticalPan) return super.onKeyDown(keyCode, event)
                panBy(0f, if (keyCode == KeyEvent.KEYCODE_DPAD_UP) height / 4f else -height / 4f)
            }
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,
            context.getString(R.string.toggle_controls)))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(android.R.id.button1, if (zoom > 1f) "화면에 맞추기" else "확대"))
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (action != android.R.id.button1) return super.performAccessibilityAction(action, arguments)
        toggleZoom(width / 2f, height / 2f)
        return true
    }
}
