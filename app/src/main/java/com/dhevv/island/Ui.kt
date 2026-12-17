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

/** Palet & komponen UI untuk layar pengaturan: gelap elegan (bawaan) atau terang bersih. */
object Ui {
    /** Mode gelap aktif? Dimuat dari pengaturan dengan [load]. */
    var dark = true

    fun load(c: Context) {
        dark = Prefs.bool(c, Prefs.UI_DARK, true)
    }

    val BG: Int get() = if (dark) Color.rgb(0, 0, 0) else Color.rgb(242, 242, 247)
    val CARD: Int get() = if (dark) Color.rgb(17, 17, 20) else Color.WHITE
    val CARD2: Int get() = if (dark) Color.rgb(26, 26, 30) else Color.rgb(229, 229, 234)
    val LINE: Int get() = if (dark) Color.rgb(36, 36, 42) else Color.rgb(222, 222, 228)
    val TEXT: Int get() = if (dark) Color.WHITE else Color.rgb(17, 17, 20)
    val TEXT2: Int get() = if (dark) Color.rgb(152, 152, 160) else Color.rgb(107, 107, 114)
    val TEXT3: Int get() = if (dark) Color.rgb(98, 98, 106) else Color.rgb(150, 150, 158)
    /** Warna tombol utama (putih di mode gelap, hitam di mode terang) dan teks di atasnya. */
    val INV: Int get() = if (dark) Color.WHITE else Color.rgb(17, 17, 20)
    val ON_INV: Int get() = if (dark) Color.BLACK else Color.WHITE
    val dialogTheme: Int
        get() = if (dark) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert

    /** Warna status bar & navigasi + ikon gelap/terang. */
    fun applyBars(a: android.app.Activity, color: Int = BG, lightIcons: Boolean = !dark) {
        val w = a.window
        w.decorView // pastikan jendela sudah siap sebelum mengatur status bar
        w.statusBarColor = color
        w.navigationBarColor = color
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            try {
                w.insetsController?.setSystemBarsAppearance(if (lightIcons) mask else 0, mask)
            } catch (_: Exception) {
            }
        } else {
            @Suppress("DEPRECATION")
            val f = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            @Suppress("DEPRECATION")
            w.decorView.systemUiVisibility = if (lightIcons) w.decorView.systemUiVisibility or f else w.decorView.systemUiVisibility and f.inv()
        }
    }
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
        RippleDrawable(ColorStateList.valueOf(if (dark) Color.argb(40, 255, 255, 255) else Color.argb(26, 0, 0, 0)), rounded(c, color, radiusDp, stroke), rounded(c, Color.WHITE, radiusDp))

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

    /** Tombol pil. filled = kontras penuh (aksi utama), selain itu abu. */
    fun pill(c: Context, label: String, filled: Boolean = false, onClick: () -> Unit): TextView =
        text(c, label, 14f, if (filled) ON_INV else TEXT, true).apply {
            gravity = Gravity.CENTER
            background = ripple(c, if (filled) INV else CARD2, 20f, if (filled) 0 else LINE)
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
            progressTintList = ColorStateList.valueOf(INV)
            progressBackgroundTintList = ColorStateList.valueOf(if (dark) Color.rgb(70, 70, 76) else Color.rgb(200, 200, 206))
            thumbTintList = ColorStateList.valueOf(INV)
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
                t.background = if (i == sel) rounded(c, Color.WHITE, 11f, if (dark) 0 else Color.rgb(214, 214, 220)) else null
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
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(if (Ui.dark) 50 else 40, 0, 0, 0) }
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
        val off = if (Ui.dark) Color.rgb(57, 57, 61) else Color.rgb(222, 222, 227)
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

/**
 * Tombol mode gelap/terang: ikon matahari <-> bulan yang berubah bentuk dengan halus.
 * morph 0 = matahari (mode terang), 1 = bulan (mode gelap).
 */
class ThemeToggle(c: Context) : View(c) {
    var morph = if (Ui.dark) 1f else 0f
        set(v) {
            field = v
            invalidate()
        }
    var iconColor = Ui.TEXT
        set(v) {
            field = v
            invalidate()
        }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ray = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val body = android.graphics.Path()
    private val cut = android.graphics.Path()

    init {
        isClickable = true
        contentDescription = "Ganti mode gelap / terang"
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val s = Ui.dp(context, 40f)
        setMeasuredDimension(s, s)
    }

    override fun onDraw(canvas: Canvas) {
        val m = morph.coerceIn(0f, 1f)
        val s = width.toFloat()
        val cx = s / 2f
        val cy = s / 2f
        val R = s * 0.5f
        canvas.save()
        canvas.rotate(-40f * m, cx, cy) // berputar sedikit saat berubah
        fill.color = iconColor
        ray.color = iconColor
        // sinar matahari: mengecil & memudar saat jadi bulan
        val sunA = (1f - m)
        if (sunA > 0.01f) {
            ray.strokeWidth = s * 0.055f
            ray.alpha = (255 * sunA).toInt()
            val r0 = R * (0.36f + 0.06f * m)
            val r1 = r0 + R * 0.17f * sunA
            for (k in 0 until 8) {
                val ang = Math.toRadians(k * 45.0 + 90.0 * m)
                val dx = Math.cos(ang).toFloat()
                val dy = Math.sin(ang).toFloat()
                canvas.drawLine(cx + dx * r0, cy + dy * r0, cx + dx * r1, cy + dy * r1, ray)
            }
        }
        // inti: lingkaran kecil (matahari) -> lingkaran besar terpotong (bulan sabit)
        val rc = R * (0.22f + 0.18f * m)
        body.reset()
        body.addCircle(cx, cy, rc, android.graphics.Path.Direction.CW)
        val ox = cx + rc * (2.2f - 1.55f * m)
        val oy = cy - rc * (2.2f - 1.75f * m)
        cut.reset()
        cut.addCircle(ox, oy, rc * 0.86f, android.graphics.Path.Direction.CW)
        body.op(cut, android.graphics.Path.Op.DIFFERENCE)
        fill.alpha = 255
        canvas.drawPath(body, fill)
        canvas.restore()
    }
}
