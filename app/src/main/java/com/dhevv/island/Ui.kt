package com.dhevv.island

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

/** Palet & komponen UI hitam elegan untuk layar pengaturan. */
object Ui {
    val BG = Color.rgb(0, 0, 0)
    val CARD = Color.rgb(17, 17, 20)
    val CARD2 = Color.rgb(26, 26, 30)
    val LINE = Color.rgb(36, 36, 42)
    val TEXT = Color.WHITE
    val TEXT2 = Color.rgb(152, 152, 160)
    val TEXT3 = Color.rgb(98, 98, 106)
    val GREEN = Color.rgb(48, 209, 88)
    val BLUE = Color.rgb(10, 132, 255)
    val RED = Color.rgb(255, 69, 58)
    val ORANGE = Color.rgb(255, 159, 10)
    val PURPLE = Color.rgb(175, 82, 222)
    val PINK = Color.rgb(255, 55, 95)
    val TEAL = Color.rgb(64, 200, 224)
    val GRAY = Color.rgb(99, 99, 102)

    fun dp(c: Context, v: Float): Int = (v * c.resources.displayMetrics.density + 0.5f).toInt()

    fun rounded(c: Context, color: Int, radiusDp: Float, stroke: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(c, radiusDp).toFloat()
            if (stroke != 0) setStroke(dp(c, 1f), stroke)
        }

    fun ripple(c: Context, color: Int, radiusDp: Float, stroke: Int = 0) =
        RippleDrawable(ColorStateList.valueOf(Color.argb(40, 255, 255, 255)), rounded(c, color, radiusDp, stroke), rounded(c, Color.WHITE, radiusDp))

    fun text(c: Context, s: CharSequence, sp: Float, color: Int = TEXT, bold: Boolean = false): TextView =
        TextView(c).apply {
            text = s
            textSize = sp
            setTextColor(color)
            if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setLineSpacing(0f, 1.15f)
        }

    fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
        LinearLayout.LayoutParams(w, h)

    fun vbox(c: Context): LinearLayout = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }

    fun hbox(c: Context): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    /** Kartu bersudut besar dengan garis tipis. */
    fun card(c: Context): LinearLayout = vbox(c).apply {
        background = rounded(c, CARD, 22f, LINE)
        val p = dp(c, 4f)
        setPadding(0, p, 0, p)
        layoutParams = lp().apply { bottomMargin = dp(c, 14f) }
    }

    /** Judul kecil di atas kartu. */
    fun section(c: Context, s: String): TextView = text(c, s.uppercase(), 12.5f, TEXT3, true).apply {
        letterSpacing = 0.08f
        setPadding(dp(c, 6f), dp(c, 18f), 0, dp(c, 8f))
    }

    fun divider(c: Context, insetDp: Float = 64f): View = View(c).apply {
        setBackgroundColor(LINE)
        layoutParams = lp(h = 1).apply { marginStart = dp(c, insetDp) }
    }

    /** Ubin ikon bergaya iOS: emoji di atas kotak warna bergradasi. */
    fun tile(c: Context, emoji: String, color: Int, sizeDp: Float = 36f): TextView = TextView(c).apply {
        text = emoji
        textSize = sizeDp * 0.46f
        gravity = Gravity.CENTER
        background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(lighten(color, 0.18f), darken(color, 0.25f)),
        ).apply { cornerRadius = dp(c, sizeDp * 0.27f).toFloat() }
        val s = dp(c, sizeDp)
        layoutParams = LinearLayout.LayoutParams(s, s)
    }

    /** Tombol pil. filled = putih (aksi utama), selain itu abu gelap. */
    fun pill(c: Context, label: String, filled: Boolean = false, onClick: () -> Unit): TextView =
        text(c, label, 14f, if (filled) Color.BLACK else TEXT, true).apply {
            gravity = Gravity.CENTER
            background = ripple(c, if (filled) Color.WHITE else CARD2, 20f, if (filled) 0 else LINE)
            setPadding(dp(c, 16f), dp(c, 10f), dp(c, 16f), dp(c, 10f))
            setOnClickListener { onClick() }
        }

    /** Baris pengaturan: ubin, judul, deskripsi, dan widget di kanan (switch / nilai / panah). */
    fun row(c: Context, emoji: String?, color: Int, title: String, desc: String?, trailing: View?, onClick: (() -> Unit)? = null): LinearLayout {
        val r = hbox(c)
        r.setPadding(dp(c, 16f), dp(c, 12f), dp(c, 14f), dp(c, 12f))
        r.minimumHeight = dp(c, 60f)
        if (emoji != null) r.addView(tile(c, emoji, color))
        val col = vbox(c)
        col.addView(text(c, title, 16f, TEXT, true))
        if (desc != null) col.addView(text(c, desc, 13f, TEXT2).apply { setPadding(0, dp(c, 2f), 0, 0) })
        r.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = if (emoji != null) dp(c, 14f) else 0
            marginEnd = dp(c, 10f)
        })
        if (trailing != null) r.addView(trailing)
        if (onClick != null) {
            r.background = ripple(c, Color.TRANSPARENT, 18f)
            r.setOnClickListener { onClick() }
        }
        return r
    }

    fun chevron(c: Context): TextView = text(c, "›", 24f, TEXT3)

    fun valueText(c: Context, s: String): TextView = text(c, s, 14f, TEXT2).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    /** Badge status kecil (titik + teks). */
    fun statusChip(c: Context, ok: Boolean, label: String): TextView = text(c, "●  $label", 13f, if (ok) GREEN else ORANGE, true).apply {
        background = rounded(c, if (ok) Color.argb(36, 48, 209, 88) else Color.argb(36, 255, 159, 10), 14f)
        setPadding(dp(c, 12f), dp(c, 6f), dp(c, 12f), dp(c, 6f))
    }

    /** Slider dengan judul, nilai, dan keterangan. */
    fun slider(
        c: Context, title: String, desc: String?, min: Int, max: Int, value: Int, unit: String,
        onChange: (Int) -> Unit, onRelease: (() -> Unit)? = null,
    ): LinearLayout {
        val box = vbox(c)
        box.setPadding(dp(c, 16f), dp(c, 12f), dp(c, 16f), dp(c, 8f))
        val head = hbox(c)
        head.addView(text(c, title, 15.5f, TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val v = text(c, "$value$unit", 14f, TEXT2, true)
        head.addView(v)
        box.addView(head)
        if (desc != null) box.addView(text(c, desc, 12.5f, TEXT3).apply { setPadding(0, dp(c, 2f), 0, 0) })
        val sb = SeekBar(c).apply {
            this.max = max - min
            progress = (value - min).coerceIn(0, max - min)
            progressTintList = ColorStateList.valueOf(Color.WHITE)
            progressBackgroundTintList = ColorStateList.valueOf(Color.rgb(70, 70, 76))
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            setPadding(dp(c, 4f), dp(c, 10f), dp(c, 4f), dp(c, 6f))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    val x = p + min
                    v.text = "$x$unit"
                    if (fromUser) onChange(x)
                }

                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {
                    onRelease?.invoke()
                }
            })
        }
        box.addView(sb, lp())
        return box
    }

    /** Pilihan segmen (mis. aksi tekan lama). */
    fun segmented(c: Context, options: List<String>, selected: Int, onSelect: (Int) -> Unit): LinearLayout {
        val wrap = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(c, CARD2, 14f)
            setPadding(dp(c, 3f), dp(c, 3f), dp(c, 3f), dp(c, 3f))
        }
        val items = ArrayList<TextView>()
        fun paint(sel: Int) {
            items.forEachIndexed { i, t ->
                t.setTextColor(if (i == sel) Color.BLACK else TEXT2)
                t.background = if (i == sel) rounded(c, Color.WHITE, 11f) else null
            }
        }
        options.forEachIndexed { i, o ->
            val t = text(c, o, 13f, TEXT2, true).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(c, 6f), dp(c, 8f), dp(c, 6f), dp(c, 8f))
                setOnClickListener {
                    paint(i)
                    onSelect(i)
                }
            }
            items.add(t)
            wrap.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        paint(selected)
        return wrap
    }

    private fun lighten(c: Int, t: Float) = Color.rgb(
        (Color.red(c) + (255 - Color.red(c)) * t).toInt(),
        (Color.green(c) + (255 - Color.green(c)) * t).toInt(),
        (Color.blue(c) + (255 - Color.blue(c)) * t).toInt(),
    )

    private fun darken(c: Int, t: Float) = Color.rgb(
        (Color.red(c) * (1 - t)).toInt(), (Color.green(c) * (1 - t)).toInt(), (Color.blue(c) * (1 - t)).toInt(),
    )
}

/** Switch bergaya iOS dengan animasi halus. */
class IosSwitch(c: Context) : View(c) {
    var checked = false
        private set
    var onChange: ((Boolean) -> Unit)? = null
    private var pos = 0f
    private var anim: ValueAnimator? = null
    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(50, 0, 0, 0) }
    private val r = RectF()

    init {
        isClickable = true
    }

    fun setChecked(v: Boolean, animate: Boolean) {
        checked = v
        anim?.cancel()
        val target = if (v) 1f else 0f
        if (!animate) {
            pos = target
            invalidate()
            return
        }
        anim = ValueAnimator.ofFloat(pos, target).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                pos = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(Ui.dp(context, 51f), Ui.dp(context, 31f))
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val off = Color.rgb(57, 57, 61)
        val on = Ui.GREEN
        track.color = Color.rgb(
            (Color.red(off) + (Color.red(on) - Color.red(off)) * pos).toInt(),
            (Color.green(off) + (Color.green(on) - Color.green(off)) * pos).toInt(),
            (Color.blue(off) + (Color.blue(on) - Color.blue(off)) * pos).toInt(),
        )
        r.set(0f, 0f, w, h)
        canvas.drawRoundRect(r, h / 2f, h / 2f, track)
        val pad = h * 0.065f
        val tr = h / 2f - pad
        val cx = pad + tr + (w - 2 * pad - 2 * tr) * pos
        canvas.drawCircle(cx, h / 2f + pad * 0.4f, tr, shadow)
        canvas.drawCircle(cx, h / 2f, tr, thumb)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            setChecked(!checked, true)
            onChange?.invoke(checked)
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
