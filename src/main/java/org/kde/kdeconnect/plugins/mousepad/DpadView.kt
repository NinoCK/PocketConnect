/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.mousepad

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.toPath
import com.google.android.material.color.MaterialColors
import com.google.android.material.shape.MaterialShapes
import org.kde.kdeconnect_tp.R
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import com.google.android.material.R as MaterialR

/**
 * PocketConnect: the TV remote's directional pad. A round tonal surface with four arrows and an OK
 * button in the middle. OK is a Material 3 Expressive cookie that morphs into a circle while pressed,
 * the arrows light up under the finger and repeat while held.
 */
class DpadView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    enum class Key { UP, DOWN, LEFT, RIGHT, OK }

    /** Called for every press, and again for each repeat while an arrow is held */
    var onKey: ((Key) -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private val okMorph = Morph(MaterialShapes.COOKIE_9.normalized(), MaterialShapes.CIRCLE.normalized())

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val okPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        letterSpacing = 0.04f
    }

    private val okPath = Path()
    private val arrowPath = Path()
    private val matrix = Matrix()

    private var cx = 0f
    private var cy = 0f
    private var outerR = 0f
    private var okR = 0f

    private var pressed: Key? = null
    private var okProgress = 0f // 0 = cookie, 1 = circle
    private val haloScale = FloatArray(4) // per arrow, 0 = hidden

    private var okAnimator: ValueAnimator? = null
    private val haloAnimators = arrayOfNulls<ValueAnimator>(4)

    private val repeater = Handler(Looper.getMainLooper())
    private val repeatTask = object : Runnable {
        override fun run() {
            val key = pressed?.takeIf { it != Key.OK } ?: return
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onKey?.invoke(key)
            repeater.postDelayed(this, REPEAT_INTERVAL)
        }
    }

    private val a11y = A11yHelper()

    init {
        isClickable = true
        isFocusable = true
        ViewCompat.setAccessibilityDelegate(this, a11y)
        refreshColors()
    }

    private fun color(attr: Int) = MaterialColors.getColor(this, attr)

    private fun refreshColors() {
        ringPaint.color = color(MaterialR.attr.colorSurfaceContainerHigh)
        okPaint.color = color(MaterialR.attr.colorPrimaryContainer)
        labelPaint.color = color(MaterialR.attr.colorOnPrimaryContainer)
        haloPaint.color = color(MaterialR.attr.colorSecondaryContainer)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // As big a square as the parent gives, never wider than it is tall
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val size = when {
            MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED -> w
            MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED -> h
            else -> min(w, h)
        }
        setMeasuredDimension(
            resolveSize(size, widthMeasureSpec),
            resolveSize(size, heightMeasureSpec),
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        cx = w / 2f
        cy = h / 2f
        outerR = min(w, h) / 2f - 2 * dp
        okR = outerR * OK_RATIO
        arrowPaint.strokeWidth = outerR * 0.035f + 1.5f * dp
        labelPaint.textSize = outerR * 0.2f
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawCircle(cx, cy, outerR, ringPaint)

        val arrowR = (okR + outerR) / 2 + outerR * 0.02f
        val haloR = (outerR - okR) * 0.42f
        for (key in ARROWS) {
            val (dx, dy) = direction(key)
            val ax = cx + dx * arrowR
            val ay = cy + dy * arrowR
            val scale = haloScale[key.ordinal]
            if (scale > 0f) canvas.drawCircle(ax, ay, haloR * scale, haloPaint)
            arrowPaint.color = color(
                if (pressed == key) MaterialR.attr.colorOnSecondaryContainer else MaterialR.attr.colorOnSurfaceVariant
            )
            drawChevron(canvas, ax, ay, dx, dy, outerR * 0.075f)
        }

        // The cookie turns a little as it rounds out, like the expressive loading indicator
        okPath.rewind()
        okMorph.toPath(okProgress, okPath)
        val size = okR * 2 * (1f - 0.04f * okProgress)
        matrix.reset()
        matrix.postTranslate(-0.5f, -0.5f)
        matrix.postRotate(okProgress * 40f)
        matrix.postScale(size, size)
        matrix.postTranslate(cx, cy)
        okPath.transform(matrix)
        okPaint.color = color(if (pressed == Key.OK) androidx.appcompat.R.attr.colorPrimary else MaterialR.attr.colorPrimaryContainer)
        labelPaint.color = color(if (pressed == Key.OK) MaterialR.attr.colorOnPrimary else MaterialR.attr.colorOnPrimaryContainer)
        canvas.drawPath(okPath, okPaint)
        val label = context.getString(R.string.cerz_remote_ok)
        canvas.drawText(label, cx, cy - (labelPaint.descent() + labelPaint.ascent()) / 2, labelPaint)
    }

    private fun drawChevron(canvas: Canvas, x: Float, y: Float, dx: Float, dy: Float, s: Float) {
        // A "^" pointing along (dx, dy)
        val px = -dy
        val py = dx
        arrowPath.rewind()
        arrowPath.moveTo(x - dx * s * 0.5f + px * s, y - dy * s * 0.5f + py * s)
        arrowPath.lineTo(x + dx * s * 0.5f, y + dy * s * 0.5f)
        arrowPath.lineTo(x - dx * s * 0.5f - px * s, y - dy * s * 0.5f - py * s)
        canvas.drawPath(arrowPath, arrowPaint)
    }

    private fun direction(key: Key): Pair<Float, Float> = when (key) {
        Key.UP -> 0f to -1f
        Key.DOWN -> 0f to 1f
        Key.LEFT -> -1f to 0f
        Key.RIGHT -> 1f to 0f
        Key.OK -> 0f to 0f
    }

    private fun keyAt(x: Float, y: Float): Key? {
        val dx = x - cx
        val dy = y - cy
        val r = hypot(dx, dy)
        return when {
            r <= okR * 1.05f -> Key.OK
            r > outerR + 8 * dp -> null
            abs(dx) > abs(dy) -> if (dx > 0) Key.RIGHT else Key.LEFT
            else -> if (dy > 0) Key.DOWN else Key.UP
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val key = keyAt(event.x, event.y) ?: return false
                press(key)
            }
            MotionEvent.ACTION_MOVE -> {
                // Sliding off the pad lets go, sliding onto another arrow presses it
                val key = keyAt(event.x, event.y)
                if (key != pressed) {
                    release()
                    if (key != null && key != Key.OK) press(key)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (pressed != null) performClick()
                release()
            }
            MotionEvent.ACTION_CANCEL -> release()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun press(key: Key) {
        pressed = key
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        onKey?.invoke(key)
        if (key == Key.OK) animateOk(1f) else animateHalo(key, 1f)
        repeater.removeCallbacks(repeatTask)
        if (key != Key.OK) repeater.postDelayed(repeatTask, REPEAT_DELAY)
        a11y.invalidateVirtualView(key.ordinal)
        invalidate()
    }

    private fun release() {
        val key = pressed ?: return
        pressed = null
        repeater.removeCallbacks(repeatTask)
        if (key == Key.OK) animateOk(0f) else animateHalo(key, 0f)
        invalidate()
    }

    private fun animateOk(to: Float) {
        okAnimator?.cancel()
        okAnimator = ValueAnimator.ofFloat(okProgress, to).apply {
            duration = if (to > 0f) 220 else 420
            interpolator = OvershootInterpolator(if (to > 0f) 1.2f else 2.2f)
            addUpdateListener {
                okProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun animateHalo(key: Key, to: Float) {
        val i = key.ordinal
        haloAnimators[i]?.cancel()
        haloAnimators[i] = ValueAnimator.ofFloat(haloScale[i], to).apply {
            duration = if (to > 0f) 180 else 320
            interpolator = OvershootInterpolator(1.6f)
            addUpdateListener {
                haloScale[i] = (it.animatedValue as Float).coerceAtLeast(0f)
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        repeater.removeCallbacks(repeatTask)
        okAnimator?.cancel()
        haloAnimators.forEach { it?.cancel() }
        super.onDetachedFromWindow()
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        a11y.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    /** Each arrow and OK is its own button for TalkBack */
    private inner class A11yHelper : ExploreByTouchHelper(this) {
        override fun getVirtualViewAt(x: Float, y: Float): Int = keyAt(x, y)?.ordinal ?: INVALID_ID

        override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
            Key.entries.forEach { virtualViewIds.add(it.ordinal) }
        }

        override fun onPopulateNodeForVirtualView(virtualViewId: Int, node: AccessibilityNodeInfoCompat) {
            val key = Key.entries[virtualViewId]
            node.contentDescription = context.getString(
                when (key) {
                    Key.UP -> R.string.cerz_remote_up
                    Key.DOWN -> R.string.cerz_remote_down
                    Key.LEFT -> R.string.cerz_remote_left
                    Key.RIGHT -> R.string.cerz_remote_right
                    Key.OK -> R.string.cerz_remote_ok
                }
            )
            node.className = "android.widget.Button"
            node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
            val (dx, dy) = direction(key)
            val r = if (key == Key.OK) okR else (outerR - okR) / 2
            val kx = cx + dx * (okR + outerR) / 2
            val ky = cy + dy * (okR + outerR) / 2
            @Suppress("DEPRECATION")
            node.setBoundsInParent(Rect((kx - r).toInt(), (ky - r).toInt(), (kx + r).toInt(), (ky + r).toInt()))
        }

        override fun onPerformActionForVirtualView(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (action != AccessibilityNodeInfoCompat.ACTION_CLICK) return false
            onKey?.invoke(Key.entries[virtualViewId])
            return true
        }
    }

    companion object {
        private val ARROWS = listOf(Key.UP, Key.DOWN, Key.LEFT, Key.RIGHT)
        private const val OK_RATIO = 0.44f
        private const val REPEAT_DELAY = 400L
        private const val REPEAT_INTERVAL = 110L
    }
}
