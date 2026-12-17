package com.example.miyoushecheckin

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/**
 * 体力卡：视频控件式结构。
 *
 * 顶部是游戏名、角色 UID 和「实时 / 缓存」徽章；底部渐隐控件栏放进度轨（带位置白点）、数值、回满时间和记录入口。
 * 画面用 Canvas 画并持续做慢速动画：原神天色随体力由暗到亮、云不停流动，
 * 星穹铁道星辰随开拓力越亮越多并各自闪烁，绝区零霓虹都市随体力亮灯。
 */
internal class StaminaCard(
    context: Context,
    gameKey: String,
    gameLabel: String,
    private val title: String,
    accent: Int,
    subtitle: String?,
    onRecord: () -> Unit,
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private fun dp(n: Int) = (n * density + .5f).toInt()

    private val scene = SceneView(context, gameKey)
    private val badge = TextView(context)
    private val track = TrackView(context, accent)
    private val value = TextView(context)
    val clock = TextView(context)
    val record = ImageButton(context)
    val indicator = TextView(context)

    init {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(16).toFloat()
            setColor(Color.parseColor("#101a33"))
        }
        clipToOutline = true
        addView(scene, LayoutParams(-1, -1))

        // 顶部：游戏名 + UID + 徽章
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), 0)
        }
        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titles = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(TextView(context).apply {
            text = gameLabel
            textSize = 17f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
        })
        if (!subtitle.isNullOrBlank()) {
            titles.addView(TextView(context).apply {
                text = subtitle
                textSize = 12f
                setTextColor(Color.argb(204, 255, 255, 255))
                isSingleLine = true
            })
        }
        head.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        indicator.apply {
            textSize = 13f
            setTextColor(accent)
            setPadding(dp(8), 0, dp(8), 0)
            visibility = View.GONE
        }
        head.addView(indicator)
        badge.apply {
            textSize = 13f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = GradientDrawable().apply {
                cornerRadius = dp(5).toFloat()
                setColor(Color.TRANSPARENT)
                setStroke(dp(1), Color.argb(115, 255, 255, 255))
            }
            visibility = View.INVISIBLE
        }
        head.addView(badge)
        top.addView(head)
        addView(top, LayoutParams(-1, -2, Gravity.TOP))

        // 底部：进度轨 + 数值行
        val bottom = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(18), dp(14), dp(12))
        }
        bottom.addView(track, LinearLayout.LayoutParams(-1, dp(18)))
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(24)
        }
        value.apply {
            textSize = 15f
            setTextColor(Color.WHITE)
            isSingleLine = true
        }
        row.addView(value, LinearLayout.LayoutParams(0, -2, 1f))
        clock.apply {
            textSize = 13f
            setTextColor(Color.argb(235, 255, 255, 255))
            gravity = Gravity.END
            maxLines = 2
        }
        row.addView(clock)
        record.apply {
            setImageResource(R.drawable.ic_pencil)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setColorFilter(Color.WHITE)
            setPadding(dp(13), dp(13), dp(13), dp(13))
            setBackgroundColor(Color.TRANSPARENT)
            contentDescription = "记录$title"
            isFocusable = false
            setOnClickListener { onRecord() }
        }
        row.addView(record, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(-8) })
        bottom.addView(row)
        addView(bottom, LayoutParams(-1, -2, Gravity.BOTTOM))

        showEmpty()
    }

    /** 已读到或用缓存读数：显示数值与进度。 */
    fun show(n: Int, max: Int) {
        render(n.toString(), max.toString(), false)
        track.visibility = View.VISIBLE
        track.fraction = if (max > 0) n.toFloat() / max else 0f
        scene.fraction = track.fraction
    }

    /** 按上次读数估算的数值：带「（估算）」，进度同步。 */
    fun showEstimate(n: Int, max: Int) {
        render(n.toString(), max.toString(), true)
        track.visibility = View.VISIBLE
        track.fraction = if (max > 0) n.toFloat() / max else 0f
        scene.fraction = track.fraction
    }

    /** 没有读数：只显示名称和破折号，隐藏进度轨。 */
    fun showEmpty() {
        render("—", "", false)
        track.visibility = View.INVISIBLE
        scene.fraction = 0f
    }

    /** 徽章：实时读到为「实时」，否则为「缓存」。 */
    fun setSource(source: String) {
        if (badge.text == source) return
        badge.text = source
        badge.visibility = View.VISIBLE
    }

    /** 同一游戏多个角色时的页码，可点击切到下一个。 */
    fun setIndicator(index: Int, total: Int) {
        indicator.text = "‹  $index / $total  ›"
        indicator.visibility = View.VISIBLE
    }

    private fun render(n: String, max: String, estimated: Boolean) {
        val sb = SpannableStringBuilder()
        fun add(s: String, size: Int, alpha: Int, bold: Boolean = false) {
            val start = sb.length
            sb.append(s)
            val end = sb.length
            sb.setSpan(AbsoluteSizeSpan(size, true), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(Color.argb(alpha, 255, 255, 255)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (bold) sb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        add(title, 13, 204)
        sb.append("  ")
        add(n, 20, 255, true)
        if (max.isNotEmpty()) {
            sb.append(" ")
            add("/ $max", 15, 204)
        }
        if (estimated) add("（估算）", 13, 204)
        value.text = sb
    }

    /** 进度轨：半透明底轨 + 主色进度 + 位置白点。只表示进度，不可拖动。 */
    private class TrackView(context: Context, private val accent: Int) : View(context) {
        var fraction: Float = 0f
            set(v) {
                field = v.coerceIn(0f, 1f)
                invalidate()
            }

        private val density = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val cy = height / 2f
            val r = 2f * density
            paint.color = Color.argb(66, 255, 255, 255)
            canvas.drawRoundRect(RectF(0f, cy - r, w, cy + r), r, r, paint)
            val fw = w * fraction
            if (fw > 0f) {
                paint.color = accent
                canvas.drawRoundRect(RectF(0f, cy - r, maxOf(fw, r), cy + r), r, r, paint)
            }
            val knob = 5.5f * density
            val kx = fw.coerceIn(0f, (w - knob).coerceAtLeast(0f))
            paint.color = Color.argb(90, 0, 0, 0)
            canvas.drawCircle(kx, cy + density, knob, paint)
            paint.color = Color.WHITE
            canvas.drawCircle(kx, cy, knob, paint)
        }
    }

    /** 卡片画面。三套场景共用顶/底渐隐遮罩，发光体高度由 [fraction] 驱动。 */
    private class SceneView(context: Context, private val style: String) : View(context) {
        var fraction: Float = 0f
            set(v) {
                field = v.coerceIn(0f, 1f)
                invalidate()
            }

        private val density = resources.displayMetrics.density
        private fun dp(n: Float) = n * density
        private fun dp(n: Int) = n * density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val t0 = SystemClock.uptimeMillis()

        /** 系统关闭动画（减少动效）时画面保持静止。 */
        private val animated = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f

        private val rnd = java.util.Random(20251214L)

        /** 星穹铁道的星：固定种子先算好位置、大小、闪烁相位和出现顺序，体力越满亮的星越多。 */
        private val starField = Array(80) {
            floatArrayOf(
                rnd.nextFloat(), rnd.nextFloat() * .8f, .7f + rnd.nextFloat() * 1.3f,
                rnd.nextFloat() * 6.283f, .8f + rnd.nextFloat() * 2.6f, rnd.nextFloat(),
            )
        }.also { it.sortBy { s -> s[5] } }

        private fun c(hex: String, alpha: Float = 1f): Int {
            val v = Color.parseColor(hex)
            return Color.argb((255 * alpha).toInt().coerceIn(0, 255), Color.red(v), Color.green(v), Color.blue(v))
        }

        private fun mix(a: Int, b: Int, k: Float): Int {
            val f = k.coerceIn(0f, 1f)
            return Color.argb(
                (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * f).toInt(),
                (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
                (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
                (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt(),
            )
        }

        /** 着色器会受画笔透明度影响：每次换着色器前都把透明度复位。 */
        private fun shader(sh: Shader) {
            paint.alpha = 255
            paint.shader = sh
        }

        private fun line(canvas: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, color: Int, width: Float) {
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = width
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = color
            canvas.drawLine(x0, y0, x1, y1, paint)
            paint.style = Paint.Style.FILL
            paint.strokeCap = Paint.Cap.BUTT
        }

        /** 0..1 的伪随机数，用序号做种子，同一扇窗每帧取到同一个值。 */
        private fun hash(seed: Int): Float {
            val v = sin(seed * 12.9898f) * 43758.547f
            return v - floor(v)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val t = if (animated) (SystemClock.uptimeMillis() - t0) / 1000f else 0f
            when (style) {
                "genshin" -> drawSunrise(canvas, w, h, t)
                "star_rail" -> drawSpace(canvas, w, h, t)
                else -> drawCyber(canvas, w, h, t)
            }
            drawShades(canvas, w, h)
            // 只有真正可见时才继续重绘（约 30 帧/秒）；切走标签页或退到后台时自然停下。
            if (animated && isAttachedToWindow && isShown) postInvalidateDelayed(33L)
        }

        private fun sky(canvas: Canvas, w: Float, h: Float, colors: IntArray, pos: FloatArray) {
            paint.alpha = 255
            paint.shader = LinearGradient(0f, 0f, 0f, h, colors, pos, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, w, h, paint)
            paint.shader = null
        }

        private fun radial(canvas: Canvas, cx: Float, cy: Float, r: Float, colors: IntArray, pos: FloatArray) {
            paint.alpha = 255
            paint.shader = RadialGradient(cx, cy, r, colors, pos, Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, r, paint)
            paint.shader = null
        }

        /** 外发光：内圈实色，向外渐隐到透明。 */
        private fun glow(canvas: Canvas, cx: Float, cy: Float, inner: Float, outer: Float, color: Int) {
            radial(canvas, cx, cy, outer, intArrayOf(color, color, color and 0x00FFFFFF), floatArrayOf(0f, inner / outer, 1f))
        }

        private fun stars(canvas: Canvas, w: Float, h: Float) {
            paint.color = c("#ffffff", .85f)
            val pts = arrayOf(
                floatArrayOf(.12f, .20f, 1.2f), floatArrayOf(.26f, .62f, 1f), floatArrayOf(.38f, .14f, 1.4f),
                floatArrayOf(.47f, .40f, 1f), floatArrayOf(.58f, .22f, 1.2f), floatArrayOf(.66f, .58f, 1f),
                floatArrayOf(.84f, .30f, 1.3f), floatArrayOf(.91f, .66f, 1f), floatArrayOf(.08f, .70f, 1f),
            )
            for (p in pts) canvas.drawCircle(w * p[0], h * p[1], dp(p[2]), paint)
        }

        /** 原神：山谷日出。天色随体力由破晓前的暗蓝过渡到清晨的亮蓝，云不停向右飘，太阳随进度升起。 */
        private fun drawSunrise(canvas: Canvas, w: Float, h: Float, t: Float) {
            val f = fraction
            val horizon = mix(c("#f0b05e"), c("#fdecc4"), f)
            sky(
                canvas, w, h,
                intArrayOf(
                    mix(c("#0b1430"), c("#3f7fd8"), f), mix(c("#1c2b55"), c("#6fa9ea"), f), mix(c("#56486f"), c("#a9cdf2"), f),
                    mix(c("#c06f4d"), c("#f7dcae"), f), horizon, horizon,
                ),
                floatArrayOf(0f, .28f, .50f, .70f, .86f, 1f),
            )
            val sx = w * .72f + (f - .5f) * dp(64)
            val sy = h - dp(48) - f * dp(100)
            glow(canvas, sx, sy, dp(26) + f * dp(10), dp(50) + f * dp(26), mix(c("#ffd27a", .42f), c("#fff3c4", .62f), f))
            radial(canvas, sx, sy, dp(20), intArrayOf(c("#fffdf2"), mix(c("#ffe07a"), c("#fff4b8"), f), mix(c("#ffc24d", 0f), c("#ffe89a", 0f), f)), floatArrayOf(0f, .55f, 1f))
            clouds(canvas, w, h, t, f)
            dome(canvas, w * .32f, h + dp(10), w * .46f, dp(96), mix(c("#2a3350"), c("#40607a"), f), mix(c("#0f1424"), c("#1d3344"), f))
            dome(canvas, w * .74f, h + dp(10), w * .44f, dp(80), mix(c("#1b2238"), c("#2c4a60"), f), mix(c("#080b14"), c("#142634"), f))
        }

        /** 流云：三朵云各自以不同速度向右飘，飘出右缘后从左侧重新进入；天越亮云越白。 */
        private fun clouds(canvas: Canvas, w: Float, h: Float, t: Float, f: Float) {
            paint.shader = null
            paint.style = Paint.Style.FILL
            paint.color = mix(c("#8f9cc4", .28f), c("#ffffff", .8f), f)
            val span = w + dp(110)
            for (i in 0 until 3) {
                val k = 1f - i * .24f
                val x = ((i * span / 3f + t * dp(10f + i * 6f)) % span) - dp(90)
                val y = dp(58f + i * 17f)
                val cw = dp(64) * k
                val ch = dp(14) * k
                canvas.drawRoundRect(RectF(x, y, x + cw, y + ch), ch / 2, ch / 2, paint)
                canvas.drawRoundRect(RectF(x + cw * .25f, y - ch * .65f, x + cw * .72f, y + ch * .1f), ch * .46f, ch * .46f, paint)
            }
        }

        /** 半椭圆山脊：圆心在卡片底边之下，只露出上半部分。 */
        private fun dome(canvas: Canvas, cx: Float, baseY: Float, rx: Float, ry: Float, top: Int, bottom: Int) {
            paint.alpha = 255
            paint.shader = LinearGradient(0f, baseY - ry, 0f, baseY, top, bottom, Shader.TileMode.CLAMP)
            canvas.drawOval(RectF(cx - rx, baseY - ry, cx + rx, baseY + ry), paint)
            paint.shader = null
        }

        /** 星穹铁道：宇宙。星云、带环行星、随进度升起的恒星和星球地平线；星辰随开拓力越亮越多，并各自闪烁。 */
        private fun drawSpace(canvas: Canvas, w: Float, h: Float, t: Float) {
            val f = fraction
            sky(canvas, w, h, intArrayOf(c("#04060f"), c("#0a1230"), c("#141c44")), floatArrayOf(0f, .55f, 1f))
            val nw = w * .72f
            val nh = h * .9f
            val nx = -w * .12f + nw / 2
            val ny = -h * .3f + nh / 2
            shader(RadialGradient(
                nx, ny, min(nw, nh) / 2,
                intArrayOf(c("#607cff", .24f), c("#607cff", 0f)), null, Shader.TileMode.CLAMP,
            ))
            canvas.drawOval(RectF(nx - nw / 2, ny - nh / 2, nx + nw / 2, ny + nh / 2), paint)
            paint.shader = null
            // 星辰：亮的数量随开拓力增加，每颗按自己的节奏闪烁，亮星带十字星芒。
            val lit = (8 + f * (starField.size - 8)).toInt()
            for (i in 0 until lit) {
                val s = starField[i]
                val x = w * s[0]
                val y = h * s[1]
                val tw = .5f + .5f * sin(t * s[4] + s[3])
                val r = dp(s[2]) * (.8f + .35f * tw)
                paint.color = c("#ffffff", .3f + .65f * tw)
                canvas.drawCircle(x, y, r, paint)
                if (s[2] > 1.6f) {
                    val len = r * 2.8f
                    line(canvas, x - len, y, x + len, y, c("#cfe0ff", .45f * tw), dp(.8f))
                    line(canvas, x, y - len, x, y + len, c("#cfe0ff", .45f * tw), dp(.8f))
                }
            }
            // 流星：每 9 秒一颗，沿斜线划过。
            val m = (t % 9f) / 9f
            if (t > 0f && m < .14f) {
                val p = m / .14f
                val mx = w * (.12f + .7f * p)
                val my = h * (.1f + .32f * p)
                shader(LinearGradient(mx - dp(46), my - dp(20), mx, my, c("#ffffff", 0f), c("#ffffff", .9f), Shader.TileMode.CLAMP))
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(1.4f)
                paint.strokeCap = Paint.Cap.ROUND
                canvas.drawLine(mx - dp(46), my - dp(20), mx, my, paint)
                paint.style = Paint.Style.FILL
                paint.strokeCap = Paint.Cap.BUTT
                paint.shader = null
            }
            val px = w * .19f + dp(18)
            val py = h * .3f + dp(18)
            paint.alpha = 255
            paint.shader = LinearGradient(px - dp(13), py - dp(13), px + dp(13), py + dp(13), c("#7f8ee6"), c("#1b2250"), Shader.TileMode.CLAMP)
            canvas.drawCircle(px, py, dp(18), paint)
            paint.shader = null
            canvas.save()
            canvas.rotate(-18f, px, py)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1.5f)
            paint.color = c("#c4d2ff", .6f)
            canvas.drawOval(RectF(px - dp(31), py - dp(4.5f), px + dp(31), py + dp(4.5f)), paint)
            paint.style = Paint.Style.FILL
            canvas.restore()
            val sx = w * .68f + (fraction - .5f) * dp(64)
            val sy = h - dp(55) - fraction * dp(90)
            glow(canvas, sx, sy, dp(21), dp(36), c("#a9c6ff", .36f))
            radial(canvas, sx, sy, dp(15), intArrayOf(c("#ffffff"), c("#a9c6ff"), c("#a9c6ff", 0f)), floatArrayOf(0f, .55f, 1f))
            val lx = w / 2
            val ly = h + dp(262)
            val lr = dp(280)
            val outer = lr + dp(26)
            paint.alpha = 255
            paint.shader = RadialGradient(
                lx, ly, outer,
                intArrayOf(c("#607cff", 0f), c("#607cff", 0f), c("#607cff", .42f), c("#607cff", 0f)),
                floatArrayOf(0f, (lr - dp(1)) / outer, lr / outer, 1f), Shader.TileMode.CLAMP,
            )
            canvas.drawCircle(lx, ly, outer, paint)
            paint.shader = LinearGradient(0f, ly - lr, 0f, ly, c("#1b2556"), c("#070a18"), Shader.TileMode.CLAMP)
            canvas.drawCircle(lx, ly, lr, paint)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1)
            paint.color = c("#a0baff", .55f)
            canvas.drawCircle(lx, ly, lr, paint)
            paint.style = Paint.Style.FILL
        }

        /** 绝区零：霓虹都市。远/近两层天际线、条纹落日、探照灯、飞车和霓虹招牌；体力越满全城亮灯越多，招牌与窗灯持续闪烁。 */
        private fun drawCyber(canvas: Canvas, w: Float, h: Float, t: Float) {
            val f = fraction
            sky(canvas, w, h, intArrayOf(c("#07060f"), c("#170a2a"), c("#3a1048")), floatArrayOf(0f, .58f, 1f))
            stars(canvas, w, h)
            shader(LinearGradient(0f, h * .38f, 0f, h, c("#ff2d6f", 0f), c("#ff2d6f", .18f), Shader.TileMode.CLAMP))
            canvas.drawRect(0f, h * .38f, w, h, paint)
            paint.shader = null
            // 落日：位置随进度升高，光晕缓慢呼吸
            val sx = w * .66f + (f - .5f) * dp(64)
            val sy = h - dp(62) - f * dp(95)
            val breathe = .5f + .5f * sin(t * 1.3f)
            glow(canvas, sx, sy, dp(26), dp(48) + breathe * dp(8), c("#ff2d6f", .34f + .12f * breathe))
            canvas.save()
            val disc = Path().apply { addCircle(sx, sy, dp(22), Path.Direction.CW) }
            canvas.clipPath(disc)
            shader(LinearGradient(0f, sy - dp(22), 0f, sy + dp(22), c("#ffb24d"), c("#ff2d6f"), Shader.TileMode.CLAMP))
            val bands = arrayOf(floatArrayOf(0f, .52f), floatArrayOf(.56f, .66f), floatArrayOf(.71f, .82f), floatArrayOf(.88f, 1f))
            for (b in bands) {
                canvas.drawRect(sx - dp(22), sy - dp(22) + dp(44) * b[0], sx + dp(22), sy - dp(22) + dp(44) * b[1], paint)
            }
            canvas.restore()
            paint.shader = null
            // 探照灯：两道光柱在楼群后面来回扫
            beam(canvas, w * .2f, h - dp(40), -1.1f + .35f * sin(t * .5f), dp(150), c("#c9a6ff", .16f))
            beam(canvas, w * .82f, h - dp(50), -2.0f + .3f * sin(t * .37f + 1.7f), dp(140), c("#7fe9ff", .13f))
            // 远景楼群
            val far = arrayOf(
                floatArrayOf(.02f, .10f, 60f), floatArrayOf(.14f, .08f, 82f), floatArrayOf(.25f, .12f, 54f), floatArrayOf(.40f, .09f, 96f),
                floatArrayOf(.52f, .11f, 66f), floatArrayOf(.70f, .08f, 88f), floatArrayOf(.80f, .12f, 58f), floatArrayOf(.93f, .07f, 74f),
            )
            paint.color = c("#2a1245")
            for (b in far) canvas.drawRect(w * b[0], h - dp(b[2]), w * (b[0] + b[1]), h, paint)
            // 近景楼群 + 窗灯：亮灯比例随体力上升，一部分窗灯忽明忽暗
            val blds = arrayOf(
                floatArrayOf(0f, .09f, 52f), floatArrayOf(.09f, .12f, 84f), floatArrayOf(.21f, .11f, 46f),
                floatArrayOf(.32f, .13f, 98f), floatArrayOf(.45f, .12f, 62f), floatArrayOf(.57f, .10f, 76f),
                floatArrayOf(.67f, .12f, 50f), floatArrayOf(.79f, .11f, 90f), floatArrayOf(.90f, .10f, 58f),
            )
            paint.color = c("#0a0a14")
            for (b in blds) canvas.drawRect(w * b[0], h - dp(b[2]), w * (b[0] + b[1]), h, paint)
            for ((bi, b) in blds.withIndex()) {
                val left = w * b[0] + dp(5)
                val right = w * (b[0] + b[1]) - dp(5)
                val bottom = h - dp(4)
                var row = 0
                var y = h - dp(b[2]) + dp(12)
                while (y <= bottom) {
                    var col = 0
                    var x = left + dp(4.5f)
                    while (x <= right) {
                        val seed = bi * 977 + row * 31 + col
                        val kind = hash(seed + 5000)
                        val on = hash(seed) < .1f + .88f * f
                        var a = if (on) .9f else .1f
                        if (on && kind > .8f) a *= .55f + .45f * sin(t * (2f + kind * 3f) + seed)
                        paint.color = if (kind > .86f) c("#ff2d6f", a) else c("#00e0ff", a)
                        canvas.drawCircle(x, y, dp(1), paint)
                        x += dp(9)
                        col++
                    }
                    y += dp(10)
                    row++
                }
            }
            // 霓虹招牌：持续微微闪烁，粉色那块偶尔断电一下
            val fl = .78f + .22f * sin(t * 9f)
            val drop = t > 0f && (t % 6.5f) > 6.25f
            neon(canvas, w * .14f, h - dp(130), dp(3), dp(34), c("#00e0ff"), fl)
            neon(canvas, w * .88f - dp(26), h - dp(81), dp(26), dp(3), c("#ff2d6f"), if (drop) .15f else fl)
            // 飞车：两点车灯拖着短尾横穿夜空
            flyby(canvas, w, h, t, 11f, .34f, c("#ffb24d"), 1)
            flyby(canvas, w, h, t, 17f, .22f, c("#7fe9ff"), -1)
            // 扫描线：整屏细横线缓缓下移
            paint.shader = null
            paint.color = c("#000000", .1f)
            var sy2 = (t * dp(14)) % dp(4)
            while (sy2 < h) {
                canvas.drawRect(0f, sy2, w, sy2 + dp(1), paint)
                sy2 += dp(4)
            }
        }

        /** 探照灯光柱：从 (x, y) 沿 ang（弧度，0 = 向右，-π/2 = 向上）射出的一束渐隐窄光。 */
        private fun beam(canvas: Canvas, x: Float, y: Float, ang: Float, len: Float, color: Int) {
            val spread = .09f
            val path = Path()
            path.moveTo(x, y)
            path.lineTo(x + cos(ang - spread) * len, y + sin(ang - spread) * len)
            path.lineTo(x + cos(ang + spread) * len, y + sin(ang + spread) * len)
            path.close()
            shader(LinearGradient(x, y, x + cos(ang) * len, y + sin(ang) * len, color, color and 0x00FFFFFF, Shader.TileMode.CLAMP))
            canvas.drawPath(path, paint)
            paint.shader = null
        }

        /** 飞车：一颗带短尾的车灯，period 秒横穿一次；dir = 1 向右，-1 向左。 */
        private fun flyby(canvas: Canvas, w: Float, h: Float, t: Float, period: Float, yFrac: Float, color: Int, dir: Int) {
            if (t <= 0f) return
            val p = (t % period) / period
            val x = if (dir > 0) -dp(20) + (w + dp(40)) * p else w + dp(20) - (w + dp(40)) * p
            val y = h * yFrac + sin(p * 6.283f) * dp(3)
            val tail = dp(22) * dir
            shader(LinearGradient(x - tail, y, x, y, color and 0x00FFFFFF, color, Shader.TileMode.CLAMP))
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1.2f)
            paint.strokeCap = Paint.Cap.ROUND
            canvas.drawLine(x - tail, y, x, y, paint)
            paint.style = Paint.Style.FILL
            paint.strokeCap = Paint.Cap.BUTT
            paint.shader = null
            paint.color = Color.WHITE
            canvas.drawCircle(x, y, dp(1.1f), paint)
        }

        /** 霓虹招牌：三层圆角矩形叠出光晕，k 为亮度（闪烁 / 断电）。 */
        private fun neon(canvas: Canvas, x: Float, y: Float, w: Float, h: Float, color: Int, k: Float) {
            paint.shader = null
            paint.style = Paint.Style.FILL
            paint.color = color
            paint.alpha = (40 * k).toInt()
            canvas.drawRoundRect(RectF(x - dp(4), y - dp(4), x + w + dp(4), y + h + dp(4)), dp(4), dp(4), paint)
            paint.alpha = (90 * k).toInt()
            canvas.drawRoundRect(RectF(x - dp(2), y - dp(2), x + w + dp(2), y + h + dp(2)), dp(2), dp(2), paint)
            paint.alpha = (255 * k).toInt()
            canvas.drawRect(x, y, x + w, y + h, paint)
        }

        /** 顶、底渐隐遮罩，保证画面上的文字和控件可读。 */
        private fun drawShades(canvas: Canvas, w: Float, h: Float) {
            paint.alpha = 255
            paint.shader = LinearGradient(0f, 0f, 0f, dp(52), c("#000000", .5f), c("#000000", 0f), Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, w, dp(52), paint)
            val top = h - dp(58)
            paint.shader = LinearGradient(
                0f, top, 0f, h,
                intArrayOf(c("#000000", 0f), c("#000000", .5f), c("#000000", .88f)),
                floatArrayOf(0f, .42f, 1f), Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, top, w, h, paint)
            paint.shader = null
        }
    }
}
