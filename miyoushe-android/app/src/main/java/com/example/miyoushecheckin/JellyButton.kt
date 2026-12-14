package com.example.miyoushecheckin

import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.cos
import kotlin.math.sin

/**
 * 果冻按钮：按下横向压扁，松手用弹簧曲线弹回并抖两下，同时向外扩散一圈细环、炸开八颗小粒子。
 *
 * 手感照 dsh-design-studio 的 like-jelly 组件：按下 scale(1.14, .82) / 120ms，
 * 松手 900ms 弹簧曲线；细环 600ms 由 scale .9 扩到 1.7、线宽 3px → .5px；
 * 粒子 620ms 由 30px 飞到 66px、缩小到 .3 并淡出（组件以 76px 圆钮为基准，这里按按钮高度折算）。
 * 系统关闭动画（减少动效）时不做形变和粒子，只换按下时的底色。
 *
 * 圆环和粒子会画到按钮边界之外，父容器需要 clipChildren = false。
 * 动作在松手后 [TAP_DELAY_MS] 才触发，让炸开看得见；页面因此重建时按钮会被移除。
 */
internal class JellyButton(
    context: Context,
    private val label: String,
    private val onTap: () -> Unit,
) : View(context) {

    private val density = resources.displayMetrics.density
    private fun dp(n: Int) = n * density
    private fun dp(n: Float) = n * density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp(14)
        typeface = Typeface.DEFAULT
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()
    private val ringRect = RectF()

    private val primary = context.getColor(R.color.primary)
    private val accent = context.getColor(R.color.accent)
    private val cyan = context.getColor(R.color.cyan)
    private val lineColor = context.getColor(R.color.line2)

    private val reduced = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

    private var sx = 1f
    private var sy = 1f
    private var pressed = false
    private var burstAt = -1L
    private var pressAnim: ValueAnimator? = null
    private var springAnim: ValueAnimator? = null

    init {
        isClickable = true
        isFocusable = false
        contentDescription = label
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = (textPaint.measureText(label) + dp(32)).toInt()
        val h = dp(34).toInt()
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2
        val cy = h / 2
        val r = dp(10)

        canvas.save()
        canvas.scale(sx, sy, cx, cy)
        rect.set(dp(.5f), dp(.5f), w - dp(.5f), h - dp(.5f))
        fillPaint.color = withAlpha(primary, if (pressed) 0x26 else 0)
        canvas.drawRoundRect(rect, r, r, fillPaint)
        strokePaint.color = lineColor
        strokePaint.strokeWidth = dp(1)
        canvas.drawRoundRect(rect, r, r, strokePaint)
        textPaint.color = primary
        canvas.drawText(label, cx, cy - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
        canvas.restore()

        val now = SystemClock.uptimeMillis()
        if (burstAt >= 0) {
            val age = now - burstAt
            if (age >= BURST_MS) burstAt = -1L else drawBurst(canvas, cx, cy, h, age)
            if (burstAt >= 0) postInvalidateOnAnimation()
        }
    }

    /** 细环 + 八颗粒子。unit 把组件的 76px 基准换算成这个按钮的高度。 */
    private fun drawBurst(canvas: Canvas, cx: Float, cy: Float, h: Float, age: Long) {
        val unit = h / 76f
        val p = (age / RING_MS.toFloat()).coerceIn(0f, 1f)
        val s = .9f + .8f * RING_EASE.getInterpolation(p)
        ringRect.set(cx - cx * s, cy - cy * s, cx + cx * s, cy + cy * s)
        strokePaint.color = withAlpha(primary, (255 * .9f * (1f - p)).toInt())
        strokePaint.strokeWidth = unit * (3f - 2.5f * p)
        canvas.drawRoundRect(ringRect, dp(10) * s, dp(10) * s, strokePaint)

        val q = age / FLY_MS.toFloat()
        if (q < 1f) {
            val f = FLY_EASE.getInterpolation(q)
            val dist = unit * (30f + 36f * f)
            val radius = unit * 3.5f * (1f - .7f * f)
            val alpha = (255 * (1f - q)).toInt()
            for (i in 0 until 8) {
                val a = Math.toRadians(-90.0 + i * 45.0)
                val color = when (i % 3) {
                    1 -> accent
                    2 -> cyan
                    else -> primary
                }
                fillPaint.color = withAlpha(color, alpha)
                canvas.drawCircle(cx + cos(a).toFloat() * dist, cy + sin(a).toFloat() * dist, radius, fillPaint)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = true
                if (!reduced) startPress()
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                val inside = event.x >= 0f && event.x <= width && event.y >= 0f && event.y <= height
                release(inside)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                release(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        onTap()
        return true
    }

    private fun startPress() {
        pressAnim?.cancel()
        springAnim?.cancel()
        val fromX = sx
        val fromY = sy
        pressAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 120
            interpolator = PRESS_EASE
            addUpdateListener {
                val k = it.animatedValue as Float
                sx = fromX + (1.14f - fromX) * k
                sy = fromY + (.82f - fromY) * k
                invalidate()
            }
            start()
        }
    }

    private fun release(inside: Boolean) {
        pressed = false
        pressAnim?.cancel()
        if (reduced) {
            sx = 1f
            sy = 1f
            invalidate()
            if (inside) onTap()
            return
        }
        if (inside) burstAt = SystemClock.uptimeMillis()
        springAnim?.cancel()
        val fromX = sx
        val fromY = sy
        springAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 900
            interpolator = SPRING_EASE
            addUpdateListener {
                val s = it.animatedValue as Float
                sx = fromX + (1f - fromX) * s
                sy = fromY + (1f - fromY) * s
                invalidate()
            }
            start()
        }
        invalidate()
        if (inside) postDelayed({ onTap() }, TAP_DELAY_MS)
    }

    private fun withAlpha(color: Int, alpha: Int) =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private companion object {
        const val RING_MS = 600L
        const val FLY_MS = 620L
        const val BURST_MS = 620L
        const val TAP_DELAY_MS = 200L

        val PRESS_EASE: TimeInterpolator = PathInterpolator(.3f, 0f, .5f, 1f)
        val RING_EASE: TimeInterpolator = PathInterpolator(.2f, .8f, .2f, 1f)
        val FLY_EASE: TimeInterpolator = PathInterpolator(.15f, .7f, .3f, 1f)

        /** 组件里的 linear() 弹簧曲线：41 个等距点，分段线性插值。 */
        val SPRING = floatArrayOf(
            0f, .07f, .245f, .475f, .716f, .931f, 1.1f, 1.212f, 1.267f, 1.272f, 1.239f, 1.184f, 1.118f, 1.054f,
            .999f, .958f, .934f, .925f, .928f, .94f, .956f, .975f, .992f, 1.005f, 1.015f, 1.02f, 1.021f, 1.019f,
            1.015f, 1.01f, 1.005f, 1.001f, .997f, .995f, .994f, .994f, .995f, .996f, .998f, .999f, 1f,
        )
        val SPRING_EASE = TimeInterpolator { v ->
            val x = v.coerceIn(0f, 1f) * (SPRING.size - 1)
            val i = x.toInt().coerceAtMost(SPRING.size - 2)
            SPRING[i] + (SPRING[i + 1] - SPRING[i]) * (x - i)
        }
    }
}
