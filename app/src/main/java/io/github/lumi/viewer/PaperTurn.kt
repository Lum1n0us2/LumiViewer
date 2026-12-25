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
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// The reader draws the destination first. This layer adds the moving sheet and its shadows.
@SuppressLint("ViewConstructor")
internal class PaperTurn private constructor(
    private val front: Bitmap,
    private val content: View,
    private val side: Int,
    val paired: Boolean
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
    // Only a backwards, single-page turn needs a separate destination snapshot.
    private val reverse by lazy(LazyThreadSafetyMode.NONE) {
        content.snapshot(pixelLimit())
    }
    private var progress = 0f

    fun startOn(host: ViewGroup) {
        layout(0, 0, host.width, host.height)
        host.overlay.add(this)
        val motion = PaperMotion(paired)
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = motion.duration
            interpolator = motion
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

    // Drag, release, and tap all use the same edge position and page geometry.
    internal fun drawFrame(canvas: Canvas, fraction: Float) {
        if (fraction >= 1f) return
        bounds.set(0, 0, width, height)
        val unfold = !paired && side < 0
        if (fraction <= 0f || unfold) {
            canvas.drawBitmap(front, null, bounds, texture)
            if (fraction <= 0f || content.width == 0 || content.height == 0) return
        }
        val bitmap = if (unfold) reverse ?: return else front
        val travel = if (unfold) 1f - fraction else fraction
        val direction = if (paired) side else 1
        val edge = width * (if (direction > 0) 1f - travel else travel)
        val pages = if (paired) 2 else 1
        val pageWidth = width.toFloat() / pages
        if (paired) {
            // The stationary page stays pixel-aligned right up to the crease.
            val save = canvas.save()
            if (side > 0) canvas.clipRect(0f, 0f, minOf(pageWidth, edge), height.toFloat())
            else canvas.clipRect(maxOf(pageWidth, edge), 0f, width.toFloat(), height.toFloat())
            canvas.drawBitmap(front, null, bounds, texture)
            canvas.restoreToCount(save)
        }

        // Measured from the free edge, x(t) = t - bend*t^4. When the slope
        // reaches zero at the fold, roll the remaining paper underneath.
        val bend = curl(travel * pages)
        val length = (1f - travel) / (1f - bend / pages)
        if (length <= 0f) return
        val span = direction * pageWidth * length
        val fold = edge - span * (1f - bend)
        val wave = sin(PI * travel).toFloat()
        val lift = wave * (2f - wave)
        val rise = minOf(height * 0.052f, context.dp(20).toFloat()) * lift
        val strips = pages * STRIPS
        val bottom = (strips + 1) * 2
        for (i in 0..strips) {
            val column = if (direction > 0) strips - i else i
            val t = (i / (STRIPS * length)).coerceAtMost(1f)
            val x = edge - span * t * (1f - bend * t * t * t)
            setColumn(column, bottom, x, -rise * 4f * t * (1f - t))
        }
        canvas.drawBitmapMesh(bitmap, strips, 1, vertices, 0, null, 0, texture)
        val shadow = minOf(pageWidth * 0.12f, context.dp(56).toFloat()) * (0.55f + 0.45f * lift)
        gradient(canvas, shade, edge, direction * shadow, 96f * lift)
        gradient(canvas, shine, edge, -direction * shadow * 0.16f, 32f * lift)
        gradient(canvas, shade, fold, direction * shadow * 0.24f, 38f * lift)
        if (paired) gradient(canvas, shade, fold, -direction * shadow * 0.3f, 44f * lift)
    }

    // Round off the transition from lifting at the binding to moving the fold.
    // Match both position and slope at either end of the blend.
    private fun curl(distance: Float): Float {
        val blend = 0.08f
        if (distance <= MAX_BEND - blend) return distance
        if (distance >= MAX_BEND + blend) return MAX_BEND
        val left = MAX_BEND + blend - distance
        return MAX_BEND - left * left / (4f * blend)
    }

    private fun setColumn(column: Int, bottom: Int, x: Float, inset: Float) {
        val top = column * 2
        vertices[top] = x
        vertices[top + 1] = inset
        vertices[bottom + top] = x
        vertices[bottom + top + 1] = height - inset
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
        private const val MAX_BEND = 0.25f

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
