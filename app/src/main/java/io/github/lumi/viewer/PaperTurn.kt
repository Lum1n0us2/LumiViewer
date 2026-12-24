package io.github.lumi.viewer

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// The reader draws the destination first. This layer adds the moving sheet and its shadows.
@SuppressLint("ViewConstructor")
internal class PaperTurn private constructor(
    private val front: Bitmap,
    private val content: View,
    private val side: Int,
    private val paired: Boolean
) : View(content.context) {
    private val texture = Paint(Paint.FILTER_BITMAP_FLAG)
    private val vertices = FloatArray((2 * STRIPS + 1) * 4)
    private val bounds = Rect()
    private val shade = Paint().apply {
        shader = LinearGradient(0f, 0f, 1f, 0f, intArrayOf(0xff000000.toInt(), 0x65000000, 0),
            floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
    }
    private val shine = Paint().apply {
        shader = LinearGradient(0f, 0f, 1f, 0f, 0xffffffff.toInt(), 0x00ffffff, Shader.TileMode.CLAMP)
    }
    // A single previous page unfolds over the old one. In a spread only the
    // destination page on the other side of the spine moves.
    private val reverse by lazy(LazyThreadSafetyMode.NONE) {
        if (paired) (content as FacingPages).getChildAt(if (side > 0) 0 else 1).snapshot(pixelLimit() / 2)
        else content.snapshot(pixelLimit())
    }
    private var progress = 0f

    fun startOn(host: ViewGroup) {
        layout(0, 0, host.width, host.height)
        host.overlay.add(this)
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (paired) 480L else 380L
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                progress = it.animatedFraction
                invalidate()
            }
        }
        val listener = object : AnimatorListenerAdapter(), OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = animator.cancel()

            override fun onAnimationEnd(animation: Animator) {
                content.removeOnAttachStateChangeListener(this)
                host.overlay.remove(this@PaperTurn)
            }
        }
        content.addOnAttachStateChangeListener(listener)
        animator.addListener(listener)
        animator.start()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawFrame(canvas, progress)
    }

    internal fun drawFrame(canvas: Canvas, fraction: Float) {
        drawTurn(canvas, fraction, dragging = false)
    }

    internal fun drawDrag(canvas: Canvas, fraction: Float) {
        drawTurn(canvas, fraction, dragging = true)
    }

    private fun drawTurn(canvas: Canvas, fraction: Float, dragging: Boolean) {
        if (fraction >= 1f) return
        bounds.set(0, 0, width, height)
        if (fraction <= 0f) {
            canvas.drawBitmap(front, null, bounds, texture)
            return
        }
        val pageWidth = if (paired) width * 0.5f else width.toFloat()
        val spine = if (paired) pageWidth else 0f
        val back = if (paired) fraction >= 0.5f else side < 0
        val paper = if (back) {
            if (content.width == 0 || content.height == 0) {
                canvas.drawBitmap(front, null, bounds, texture)
                return
            }
            val image = reverse ?: return
            val save = canvas.save()
            if (paired) {
                if (side > 0) canvas.clipRect(0f, 0f, spine, height.toFloat())
                else canvas.clipRect(spine, 0f, width.toFloat(), height.toFloat())
            }
            canvas.drawBitmap(front, null, bounds, texture)
            canvas.restoreToCount(save)
            image
        } else front

        val direction = if (back) -side else side
        val folded = (if (back) 1.0 - fraction else fraction.toDouble()) * (if (paired) 2 else 1)
        val visible = if (dragging) 1.0 - folded else projectedWidth(folded)
        val edge = drawSheet(canvas, paper, direction, spine, pageWidth, visible, paired && !back)
        val lift = sin(PI * fraction).toFloat()
        val shadow = minOf(pageWidth * 0.14f, resources.displayMetrics.density * 52f)
        gradient(canvas, shade, edge, direction * shadow * (0.35f + 0.65f * lift), 94f * lift)
        gradient(canvas, shine, edge, -direction * pageWidth * 0.025f, 42f * lift)
        gradient(canvas, shade, spine, direction * pageWidth * 0.075f, 58f * lift)
        if (paired) gradient(canvas, shade, spine, -direction * pageWidth * 0.045f, 32f * lift)
    }

    private fun bend(turn: Double, lift: Double) = minOf(1.05 * lift, (PI / 2 - turn) * 0.92)

    private fun projectedWidth(phase: Double): Double {
        val turn = phase * PI / 2
        val bend = bend(turn, sin(phase * PI))
        return cos(turn) * if (bend < 0.00001) 1.0 else sin(bend) / bend
    }

    // Project a cylindrical section anchored at the binding. Arc length follows the
    // original sheet, so letters compress at the fold and open out toward the free edge.
    private fun drawSheet(canvas: Canvas, bitmap: Bitmap, direction: Int, spine: Float,
                          pageWidth: Float, visible: Double, includeFlatPage: Boolean): Float {
        // Once the sheet is curved, let it slip behind the spine. This keeps the
        // outer letters legible even with only a sliver of the page left in view.
        val phase = minOf(0.38, (1.0 - visible) * 1.35)
        val turn = phase * PI / 2
        val lift = sin(phase * PI)
        val bend = bend(turn, lift)
        val shift = visible - projectedWidth(phase)
        val strips = if (includeFlatPage) 2 * STRIPS else STRIPS
        val bottom = (strips + 1) * 2
        val start = if (includeFlatPage) STRIPS else 0
        val initial = sin(turn + bend)
        val rim = cos(bend)
        // Bound the apparent lift on tall phones so the first line stays inside its margin.
        val projection = minOf(height * 0.5, 180.0 * resources.displayMetrics.density)
        var edge = spine
        for (i in 0..strips) {
            val column = if (direction > 0) i else strips - i
            val u = (i - start).toDouble() / STRIPS
            var inset = 0f
            val x = if (u <= 0.0 || bend < 0.00001) {
                if (u <= 0.0) u else u * cos(turn)
            } else {
                val angle = bend * (1 - 2 * u)
                val heightAboveChord = (cos(angle) - rim) / (2 * bend)
                val depth = heightAboveChord * 0.31 + u * lift * 0.018
                inset = (-projection * depth / (1 - depth)).toFloat()
                (initial - sin(turn + angle)) / (2 * bend)
            }
            val projected = if (u <= 0.0) u else (x + shift).coerceAtLeast(0.0)
            edge = spine + direction * pageWidth * projected.toFloat()
            val top = column * 2
            vertices[top] = edge
            vertices[top + 1] = inset
            vertices[bottom + top] = edge
            vertices[bottom + top + 1] = height - inset
        }
        if (visible > 0.0) canvas.drawBitmapMesh(bitmap, strips, 1, vertices, 0, null, 0, texture)
        return edge
    }

    private fun gradient(canvas: Canvas, paint: Paint, x: Float, extent: Float, alpha: Float) {
        val save = canvas.save()
        canvas.translate(x, 0f)
        canvas.scale(extent, 1f)
        paint.alpha = alpha.roundToInt()
        canvas.drawRect(0f, 0f, 1f, height.toFloat(), paint)
        canvas.restoreToCount(save)
    }

    companion object {
        private const val STRIPS = 64

        fun capture(previous: View, content: View, direction: Int): PaperTurn? {
            val snapshot = previous.snapshot(pixelLimit()) ?: return null
            return PaperTurn(snapshot, content, if (direction > 0) 1 else -1,
                previous is FacingPages && content is FacingPages)
        }

        private fun pixelLimit() = minOf(2_400_000L, Runtime.getRuntime().maxMemory() / 64)

        private fun View.snapshot(limit: Long): Bitmap? {
            if (width <= 0 || height <= 0) return null
            val scale = minOf(1.0, sqrt(limit.toDouble() / width / height))
            return try {
                val image = Bitmap.createBitmap((width * scale).roundToInt().coerceAtLeast(1),
                    (height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                val canvas = Canvas(image)
                canvas.drawColor(context.getColor(R.color.paper))
                canvas.scale(image.width.toFloat() / width, image.height.toFloat() / height)
                canvas.translate(-scrollX.toFloat(), -scrollY.toFloat())
                draw(canvas)
                image
            } catch (_: OutOfMemoryError) {
                // The real destination page is already available. Skip this transition.
                null
            } catch (_: IllegalArgumentException) {
                // A hardware-only drawable can reject a software canvas.
                null
            }
        }
    }
}
