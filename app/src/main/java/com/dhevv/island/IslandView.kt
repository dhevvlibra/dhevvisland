package com.dhevv.island

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class Mode { IDLE, COMPACT, EXPANDED }

private val STROKE = Color.argb(48, 255, 255, 255)
private val PLACEHOLDER = Color.argb(255, 58, 58, 68)

/**
 * View island.
 *
 * Semua gerakan digerakkan spring fisika di Choreographer: satu langkah per vsync layar,
 * jadi animasinya jalan di refresh rate layar (60/90/120 Hz), bukan pakai timer.
 *
 * Lebar saat terbuka = persen dari lebar layar (beda untuk potret & lanskap), dan ikut
 * berubah halus saat tablet diputar.
 *
 * Supaya tiap frame tetap ringan:
 *  - tidak ada clipPath per frame (pakai clipRect yang murah)
 *  - ikon dirender sekali ke bitmap, tiap frame cuma drawBitmap
 *  - teks & label tombol di-layout sekali saat konten berganti
 */
class IslandView(context: Context, private val cb: Callbacks) : View(context) {

    interface Callbacks {
        fun onIslandTap()
        fun onIslandSwipeUp()
        fun onIslandInteract()
        fun onIslandActionRun()
        fun onIslandAnimStart()
        fun onIslandSettled()
        fun onIslandStats(fps: Float, worstMs: Float)
        fun onIslandLongPress()
        fun onIslandHaptic(strong: Boolean)
        fun onPanel(code: Int)
    }

    var mode = Mode.IDLE
        private set

    // ---------- konten ----------
    private var expC: IslandContent? = null
    private var expPending: IslandContent? = null
    private var cmpC: IslandContent? = null
    private var initialized = false
    private var phase = 0f

    // ---------- dimensi (px) ----------
    private var screenW = 0f
    private var screenH = 0f
    private var pillW = 0f
    private var pillH = 0f
    private var compactH = 0f
    private var expW = 0f
    private var showIdle = true
    private var shadow = 0.6f

    val smallW: Int get() = (pillW + dp(156f) + dp(24f)).toInt()
    val smallH: Int get() = (compactH + dp(24f)).toInt()
    val bigW: Int
        get() {
            val w = expW + dp(60f) // ruang untuk overshoot + bayangan
            return (if (screenW > 0f) min(w, screenW) else w).toInt()
        }
    val bigH: Int get() = (dp(MAX_EXP_H) + dp(40f)).toInt()

    // ---------- spring ----------
    private val wS = Spring(0f, 300f, 27f, 0.05f)
    private val hS = Spring(0f, 300f, 27f, 0.05f)
    private val eS = Spring(0f, 900f, 60f, 0.002f)
    private val cS = Spring(0f, 900f, 60f, 0.002f)
    private val aS = Spring(1f, 700f, 53f, 0.002f)
    private val vS = Spring(1f, 500f, 45f, 0.002f)
    // efek kenyal saat ditekan (damping ratio ~0.33 -> memantul beberapa kali saat dilepas)
    private val pX = Spring(1f, 520f, 15f, 0.0005f)
    private val pY = Spring(1f, 520f, 15f, 0.0005f)

    // ---------- gambar ----------
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.75f)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
        strokeCap = Paint.Cap.ROUND
    }
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = sp(15f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C_GRAY
        textSize = sp(13f)
    }
    private val sidePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(14f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.RIGHT
    }
    private val bigPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(24f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.RIGHT
    }
    private val smallPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(11f)
    }
    private val actionPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(13f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val glyphPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }

    private val islandRect = RectF()
    private val touchRect = RectF()
    private val rect2 = RectF()
    private val arcRect = RectF()
    private val ctrl = Path()
    private val bolt = Path()
    private val prevHit = RectF()
    private val playHit = RectF()
    private val nextHit = RectF()
    private val seekHit = RectF()
    private val actionHits = Array(3) { RectF() }
    private var actionCount = 0
    private var actionLabels: List<String> = emptyList()
    // ---------- panel ----------
    private var panel: PanelState? = null
    private val favBmps = HashMap<String, Bitmap?>()
    private var musicBmp: Bitmap? = null
    private var musicKey = ""
    private var musicTitle = ""
    private var musicArtist = ""
    private var panelInfo = ""
    private val panelHits = Array(24) { RectF() }
    private val panelCodes = IntArray(24)
    private var panelCount = 0
    private val clockFmt = SimpleDateFormat("HH:mm", Locale.US)
    private val dateFmt = SimpleDateFormat("EEEE, d MMM", Locale("id", "ID"))
    private var clockMin = Long.MIN_VALUE
    private var clockStr = ""
    private var dateStr = ""
    private val clockPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(34f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val datePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(14f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.RIGHT
    }
    private val infoPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(13f)
        textAlign = Paint.Align.RIGHT
    }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(13f)
    }
    private val musicTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(14f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val musicArtistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(12f)
    }
    private val playPath = Path()

    private var titleLayout: StaticLayout? = null
    private var textLayout: StaticLayout? = null

    // cache teks waktu (supaya tidak bikin String baru tiap frame)
    private var chronoS = Long.MIN_VALUE
    private var chronoStr = ""
    private var posS = Long.MIN_VALUE
    private var posStr = ""
    private var remS = Long.MIN_VALUE
    private var remStr = ""

    // ---------- touch ----------
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var downX = 0f
    private var downY = 0f
    private var downOnIsland = false
    private var longFired = false
    private val longPress = Runnable {
        if (downOnIsland && mode != Mode.EXPANDED) {
            longFired = true
            pX.target = 1f
            pY.target = 1f
            kick()
            cb.onIslandLongPress()
        }
    }

    // ---------- frame loop + statistik ----------
    private var lastNanos = 0L
    private var scheduled = false
    private var inFrame = false
    private var notifiedSettled = true
    private var frameInterval = 1f / 60f
    private var statActive = false
    private var statFrames = 0
    private var statTime = 0f
    private var statWorst = 0f

    private val secTick = Runnable {
        invalidate()
        scheduleSec()
    }

    private val frameCb = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            scheduled = false
            inFrame = true
            val dt: Float
            if (lastNanos == 0L) {
                dt = frameInterval
            } else {
                dt = (frameTimeNanos - lastNanos) / 1_000_000_000f
                if (statActive) {
                    statFrames++
                    statTime += dt
                    if (dt > statWorst) statWorst = dt
                }
            }
            lastNanos = frameTimeNanos
            tick(dt)
            invalidate()

            val done = springsSettled()
            if (done && !notifiedSettled) {
                notifiedSettled = true
                if (statActive) {
                    statActive = false
                    if (statFrames >= 5 && statTime > 0f) {
                        cb.onIslandStats(statFrames / statTime, statWorst * 1000f)
                    }
                }
                cb.onIslandSettled()
            } else if (!done) {
                notifiedSettled = false
            }
            inFrame = false

            if (busy()) {
                scheduled = true
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                lastNanos = 0L
                scheduleSec()
            }
        }
    }

    init {
        applyPrefs()
    }

    // =====================================================================================
    //  API
    // =====================================================================================

    /** Ukuran layar penuh saat ini (berubah saat tablet diputar). */
    fun setScreen(w: Float, h: Float) {
        screenW = w
        screenH = h
        applyPrefs()
    }

    fun applyPrefs() {
        val c = context
        pillW = dp(Prefs.int(c, Prefs.PILL_W).toFloat())
        pillH = dp(Prefs.int(c, Prefs.PILL_H).toFloat())
        showIdle = Prefs.bool(c, Prefs.SHOW_IDLE, true)
        shadow = Prefs.int(c, Prefs.SHADOW) / 100f
        compactH = max(pillH + dp(6f), dp(36f))

        val sw = if (screenW > 0f) screenW else resources.displayMetrics.widthPixels.toFloat()
        val sh = if (screenH > 0f) screenH else resources.displayMetrics.heightPixels.toFloat()
        val landscape = sw > sh
        val pct = Prefs.int(c, if (landscape) Prefs.EXP_LAND else Prefs.EXP_PORT) / 100f
        val maxW = sw - dp(24f)
        expW = (sw * pct).coerceIn(min(dp(340f), maxW), maxW)

        expC?.let { buildLayouts(it) }
        layoutPanelText()
        retarget()
        if (!initialized) {
            initialized = true
            wS.snap(wS.target)
            hS.snap(hS.target)
            vS.snap(vS.target)
        }
    }

    fun idleVisible() = showIdle

    fun targetW(m: Mode, c: IslandContent?): Float = when (m) {
        Mode.IDLE -> if (showIdle) pillW else pillW * 0.8f
        Mode.COMPACT -> compactWFor(c)
        Mode.EXPANDED -> expW
    }

    fun targetH(m: Mode, c: IslandContent?): Float = when (m) {
        Mode.IDLE -> if (showIdle) pillH else pillH * 0.8f
        Mode.COMPACT -> compactH
        Mode.EXPANDED -> expHFor(c)
    }

    fun show(newMode: Mode, c: IslandContent?) {
        mode = newMode
        if (c != null) {
            when (newMode) {
                Mode.EXPANDED -> setExpanded(c)
                Mode.COMPACT -> {
                    prepare(c)
                    cmpC = c
                }
                Mode.IDLE -> {}
            }
        }
        retarget()
        scheduleSec()
    }

    private fun setExpanded(c: IslandContent) {
        prepare(c)
        val cur = expC
        val hidden = eS.value < 0.05f
        if (cur == null || hidden || (cur.kind == c.kind && cur.key == c.key)) {
            expC = c
            expPending = null
            buildLayouts(c)
            aS.target = 1f
            if (cur == null || hidden) aS.snap(1f)
        } else {
            expPending = c
            aS.target = 0f
            wS.velocity += dp(200f)
            hS.velocity += dp(80f)
        }
    }

    // =====================================================================================
    //  Ukuran per jenis konten
    // =====================================================================================

    private fun isChrono(k: Kind) = k == Kind.TIMER || k == Kind.CALL

    private fun compactWFor(c: IslandContent?): Float =
        pillW + dp(if (c != null && isChrono(c.kind)) 156f else 110f)

    private fun baseHFor(c: IslandContent?): Float = dp(
        when (c?.kind) {
            Kind.MEDIA -> 156f
            Kind.PANEL -> PANEL_H
            Kind.NOTIFICATION, null -> 92f
            Kind.PROGRESS -> 96f
            else -> 76f
        }
    )

    private fun hasActionRow(c: IslandContent?) = c != null && c.kind != Kind.MEDIA && c.actions.isNotEmpty()

    private fun expHFor(c: IslandContent?): Float = baseHFor(c) + if (hasActionRow(c)) dp(46f) else 0f

    private fun iconSize(k: Kind) = dp(
        when (k) {
            Kind.MEDIA -> 52f
            Kind.NOTIFICATION -> 44f
            else -> 40f
        }
    )

    // =====================================================================================
    //  Animasi
    // =====================================================================================

    private fun retarget() {
        val c = if (mode == Mode.COMPACT) cmpC else (expPending ?: expC)
        val tw = targetW(mode, c)
        val th = targetH(mode, c)
        // Menutup: spring lebih lembut (damping ratio ~0.9) supaya island "mengendap" pelan ke
        // ukuran kecil tanpa memantul, dan isinya memudar sambil ikut mengecil bersama bentuknya.
        // Membuka: tetap gesit dengan overshoot tipis.
        val closing = th < hS.value - 1f || (th <= hS.value + 1f && tw < wS.value - 1f)
        if (closing) {
            wS.stiffness = 190f; wS.damping = 25f
            hS.stiffness = 190f; hS.damping = 25f
            eS.stiffness = 240f; eS.damping = 31f
        } else {
            wS.stiffness = 300f; wS.damping = 27f
            hS.stiffness = 300f; hS.damping = 27f
            eS.stiffness = 900f; eS.damping = 60f
        }
        wS.target = tw
        hS.target = th
        eS.target = if (mode == Mode.EXPANDED) 1f else 0f
        cS.target = if (mode == Mode.COMPACT) 1f else 0f
        vS.target = if (mode == Mode.IDLE && !showIdle) 0f else 1f
        if (!statActive) {
            statActive = true
            statFrames = 0
            statTime = 0f
            statWorst = 0f
        }
        notifiedSettled = false
        if (isAttachedToWindow) cb.onIslandAnimStart()
        kick()
    }

    private fun kick() {
        if (inFrame) return
        if (!scheduled && isAttachedToWindow) {
            scheduled = true
            lastNanos = 0L
            val r = display?.refreshRate ?: 60f
            frameInterval = 1f / (if (r > 1f) r else 60f)
            Choreographer.getInstance().postFrameCallback(frameCb)
        }
    }

    private fun springsSettled() =
        wS.isSettled && hS.isSettled && eS.isSettled && cS.isSettled &&
            aS.isSettled && vS.isSettled && pX.isSettled && pY.isSettled && expPending == null

    private fun busy(): Boolean {
        if (!springsSettled()) return true
        if (mode == Mode.COMPACT) {
            val c = cmpC
            if (c != null && c.kind == Kind.MEDIA && c.playing) return true
        }
        if (mode == Mode.EXPANDED) {
            val c = expC
            if (c != null && c.kind == Kind.MEDIA && c.playing && c.mediaDur > 0) return true
        }
        return false
    }

    private fun needSec(): Boolean {
        val c = when (mode) {
            Mode.COMPACT -> cmpC
            Mode.EXPANDED -> expC
            Mode.IDLE -> null
        }
        if (c == null) return false
        return c.kind == Kind.PANEL || (isChrono(c.kind) && c.chronoBase > 0L)
    }

    /** Timer & panggilan cukup digambar ulang tiap pergantian detik, bukan tiap frame. */
    private fun scheduleSec() {
        removeCallbacks(secTick)
        if (!isAttachedToWindow || !needSec()) return
        val delay = 1000L - (System.currentTimeMillis() % 1000L) + 8L
        postDelayed(secTick, delay)
    }

    private fun tick(dt: Float) {
        wS.step(dt)
        hS.step(dt)
        eS.step(dt)
        cS.step(dt)
        aS.step(dt)
        vS.step(dt)
        pX.step(dt)
        pY.step(dt)
        phase += dt
        if (phase > 1000f) phase = 0f

        val p = expPending
        if (p != null && aS.value < 0.06f) {
            expC = p
            expPending = null
            buildLayouts(p)
            aS.target = 1f
        }
        if (mode != Mode.EXPANDED && expPending == null && eS.isSettled) expC = null
        if (mode != Mode.COMPACT && cS.isSettled) cmpC = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        kick()
    }

    override fun onDetachedFromWindow() {
        Choreographer.getInstance().removeFrameCallback(frameCb)
        removeCallbacks(secTick)
        removeCallbacks(longPress)
        scheduled = false
        super.onDetachedFromWindow()
    }

    // =====================================================================================
    //  Persiapan konten (sekali per konten, bukan per frame)
    // =====================================================================================

    private fun prepare(c: IslandContent) {
        if (c.prepared) return
        c.prepared = true
        val d = c.icon
        if (d != null) {
            // foto profil (ada badge aplikasi) dibuat bulat penuh, ikon aplikasi rounded-square
            val frac = if (c.badge != null) 0.5f else 0.26f
            c.iconSmall = roundIcon(d, dp(22f).toInt(), frac)
            c.iconBig = roundIcon(d, iconSize(c.kind).toInt(), frac)
        }
        val b = c.badge
        if (b != null) c.badgeBmp = roundIcon(b, dp(18f).toInt(), 0.26f)
    }

    private fun roundIcon(d: Drawable, size: Int, radiusFrac: Float): Bitmap? = try {
        val s = max(size, 1)
        val src = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, s, s)
        d.draw(Canvas(src))
        val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        p.shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val rr = s * radiusFrac
        Canvas(out).drawRoundRect(0f, 0f, s.toFloat(), s.toFloat(), rr, rr, p)
        out
    } catch (_: Exception) {
        null
    }

    private fun makeLayout(text: String, paint: TextPaint, width: Int, maxLines: Int): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, max(width, 1))
            .setEllipsize(TextUtils.TruncateAt.END)
            .setMaxLines(maxLines)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .build()

    private fun buildLayouts(c: IslandContent) {
        val pad = dp(16f)
        val extra = when (c.kind) {
            Kind.CHARGING, Kind.BATTERY -> dp(96f)
            Kind.TIMER, Kind.CALL -> if (c.chronoBase > 0L) dp(124f) else 0f
            else -> 0f
        }
        val wText = (expW - pad * 2 - iconSize(c.kind) - dp(12f) - extra).toInt()
        titleLayout = makeLayout(c.title, titlePaint, wText, 1)
        textLayout = makeLayout(c.text, textPaint, wText, if (c.kind == Kind.NOTIFICATION) 2 else 1)

        val n = min(c.actions.size, 3)
        actionLabels = if (n == 0) {
            emptyList()
        } else {
            val bw = (expW - pad * 2 - dp(8f) * (n - 1)) / n
            c.actions.take(n).map {
                TextUtils.ellipsize(it.label, actionPaint, bw - dp(16f), TextUtils.TruncateAt.END).toString()
            }
        }
    }

    // =====================================================================================
    //  Gambar
    // =====================================================================================

    override fun onDraw(canvas: Canvas) {
        val vis = vS.value.coerceIn(0f, 1f)
        val w = max(wS.value, 0f)
        val h = max(hS.value, 0f)
        if (vis < 0.01f || w < 1f || h < 1f) {
            islandRect.setEmpty()
            return
        }
        val cx = width / 2f
        val left = cx - w / 2f
        islandRect.set(left, 0f, left + w, h)
        val r = min(h / 2f, dp(34f))

        canvas.save()
        canvas.scale(pX.value, pY.value, cx, 0f)
        drawHalo(canvas, left, w, h, r, vis)
        setA(bg, Color.BLACK, vis)
        setA(stroke, STROKE, vis)
        canvas.drawRoundRect(islandRect, r, r, bg)
        canvas.drawRoundRect(islandRect, r, r, stroke)
        canvas.clipRect(islandRect)

        val cc = cmpC
        if (cc != null) {
            val cw = compactWFor(cc)
            val gate = smooth(cw * 0.62f, cw * 0.96f, w)
            val a = cS.value.coerceIn(0f, 1f) * gate * vis
            if (a > 0.01f) drawCompact(canvas, cc, left, w, h, a)
        }

        val ec = expC
        if (ec != null) {
            val eh = expHFor(ec)
            val pe = (h - compactH) / max(eh - compactH, 1f)
            val a = eS.value.coerceIn(0f, 1f) * smooth(0.55f, 0.97f, pe) *
                aS.value.coerceIn(0f, 1f) * vis
            if (a > 0.01f) {
                val pc = pe.coerceIn(0f, 1.05f)
                val s = min(0.88f + 0.12f * pc, (w - dp(6f)) / expW).coerceAtLeast(0.6f)
                canvas.save()
                canvas.translate(0f, -dp(6f) * (1f - min(pc, 1f)))
                canvas.scale(s, s, cx, 0f)
                drawExpanded(canvas, ec, cx, a)
                canvas.restore()
            }
        }
        canvas.restore()
    }

    /**
     * Bayangan lembut di sekeliling island: beberapa lapis rounded-rect transparan yang menumpuk,
     * jadi makin dekat island makin gelap. Jauh lebih ringan daripada blur bayangan sungguhan,
     * dan ikut membesar/mengecil bersama spring island.
     */
    private fun drawHalo(canvas: Canvas, left: Float, w: Float, h: Float, r: Float, vis: Float) {
        val grow = ((h - compactH) / dp(60f)).coerceIn(0f, 1f)
        val strength = shadow * vis * max(grow, 0.35f * cS.value.coerceIn(0f, 1f))
        if (strength < 0.01f) return
        setA(haloPaint, Color.BLACK, 0.11f * strength)
        val step = dp(3f)
        for (i in 1..HALO_LAYERS) {
            val g = step * i
            rect2.set(left - g, 0f, left + w + g, h + g)
            canvas.drawRoundRect(rect2, r + g, r + g, haloPaint)
        }
    }

    private fun drawCompact(canvas: Canvas, c: IslandContent, left: Float, w: Float, h: Float, a: Float) {
        val cy = min(h, compactH) / 2f
        val base = dp(22f)
        val sz = base * (0.78f + 0.22f * a)
        drawIcon(canvas, c, false, left + dp(12f) + (base - sz) / 2f, cy - sz / 2f, sz, a)
        val right = left + w - dp(14f)
        when (c.kind) {
            Kind.MEDIA -> drawEq(canvas, right, cy, c.playing, a)
            Kind.CHARGING, Kind.BATTERY -> sideText(canvas, c.text, right, cy, c.accent, a)
            Kind.TIMER, Kind.CALL -> if (c.chronoBase > 0L) sideText(canvas, chronoText(c), right, cy, c.accent, a)
            Kind.PROGRESS -> drawRing(canvas, right - dp(9f), cy, dp(8f), c.progress, c.accent, a)
            else -> {}
        }
    }

    private fun drawExpanded(canvas: Canvas, c: IslandContent, cx: Float, a: Float) {
        if (c.kind == Kind.PANEL) {
            actionCount = 0
            drawPanel(canvas, cx, a)
            return
        }
        val l0 = cx - expW / 2f
        val r0 = l0 + expW
        val pad = dp(16f)
        val isz = iconSize(c.kind)
        drawIcon(canvas, c, true, l0 + pad, pad, isz, a)

        val tx = l0 + pad + isz + dp(12f)
        val tl = titleLayout
        val xl = textLayout
        if (tl != null) {
            setA(titlePaint, Color.WHITE, a)
            canvas.save()
            canvas.translate(tx, pad - dp(1f))
            tl.draw(canvas)
            canvas.restore()
        }
        if (xl != null) {
            setA(textPaint, C_GRAY, a)
            canvas.save()
            canvas.translate(tx, pad + (tl?.height ?: 0) + dp(2f))
            xl.draw(canvas)
            canvas.restore()
        }
        when (c.kind) {
            Kind.MEDIA -> drawMedia(canvas, c, l0, r0, pad + isz, a)
            Kind.CHARGING, Kind.BATTERY -> drawBar(canvas, r0 - pad - dp(80f), r0 - pad, pad + isz / 2f - dp(4f), dp(8f), c.progress, c.accent, a)
            Kind.PROGRESS -> drawBar(canvas, l0 + pad, r0 - pad, pad + isz + dp(12f), dp(6f), c.progress, c.accent, a)
            Kind.TIMER, Kind.CALL -> if (c.chronoBase > 0L) {
                setA(bigPaint, c.accent, a)
                canvas.drawText(chronoText(c), r0 - pad, pad + isz / 2f + bigPaint.textSize * 0.36f, bigPaint)
            }
            else -> {}
        }
        actionCount = 0
        if (hasActionRow(c)) drawActions(canvas, c, l0, r0, baseHFor(c) - dp(2f), a)
    }

    private fun drawIcon(canvas: Canvas, c: IslandContent, big: Boolean, x: Float, y: Float, size: Float, a: Float) {
        if (c.kind == Kind.CHARGING) {
            drawBolt(canvas, x, y, size, a)
            return
        }
        val g = c.glyph
        if (g != null) {
            setA(fill, c.accent, a * 0.22f)
            canvas.drawCircle(x + size / 2f, y + size / 2f, size / 2f, fill)
            glyphPaint.textSize = size * 0.5f
            setA(glyphPaint, Color.WHITE, a)
            canvas.drawText(g, x + size / 2f, y + size / 2f + glyphPaint.textSize * 0.36f, glyphPaint)
            return
        }
        rect2.set(x, y, x + size, y + size)
        val bmp = if (big) c.iconBig else c.iconSmall
        if (bmp == null) {
            setA(fill, PLACEHOLDER, a)
            canvas.drawRoundRect(rect2, size * 0.26f, size * 0.26f, fill)
        } else {
            bmpPaint.alpha = (255 * a.coerceIn(0f, 1f)).toInt()
            canvas.drawBitmap(bmp, null, rect2, bmpPaint)
        }
        // ikon kecil aplikasi di pojok foto profil (seperti iOS)
        val badge = c.badgeBmp
        if (big && badge != null) {
            val bs = dp(18f)
            val bx = x + size - bs + dp(3f)
            val by = y + size - bs + dp(3f)
            val ring = dp(1.5f)
            rect2.set(bx - ring, by - ring, bx + bs + ring, by + bs + ring)
            setA(fill, Color.BLACK, a)
            canvas.drawRoundRect(rect2, bs * 0.32f, bs * 0.32f, fill)
            rect2.set(bx, by, bx + bs, by + bs)
            canvas.drawBitmap(badge, null, rect2, bmpPaint)
        }
    }

    private fun sideText(canvas: Canvas, t: String, rightX: Float, cy: Float, color: Int, a: Float) {
        setA(sidePaint, color, a)
        canvas.drawText(t, rightX, cy + sidePaint.textSize * 0.35f, sidePaint)
    }

    private fun drawRing(canvas: Canvas, cx: Float, cy: Float, r: Float, progress: Float, color: Int, a: Float) {
        setA(ringPaint, Color.WHITE, a * 0.22f)
        canvas.drawCircle(cx, cy, r, ringPaint)
        setA(ringPaint, color, a)
        arcRect.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(arcRect, -90f, 360f * progress.coerceIn(0f, 1f), false, ringPaint)
    }

    private fun drawBar(canvas: Canvas, left: Float, right: Float, top: Float, hgt: Float, progress: Float, color: Int, a: Float) {
        val rad = hgt / 2f
        rect2.set(left, top, right, top + hgt)
        setA(fill, Color.WHITE, a * 0.18f)
        canvas.drawRoundRect(rect2, rad, rad, fill)
        rect2.set(left, top, left + max((right - left) * progress.coerceIn(0f, 1f), hgt), top + hgt)
        setA(fill, color, a)
        canvas.drawRoundRect(rect2, rad, rad, fill)
    }

    private fun drawBolt(canvas: Canvas, x: Float, y: Float, size: Float, a: Float) {
        setA(fill, C_GREEN, a * 0.22f)
        canvas.drawCircle(x + size / 2f, y + size / 2f, size / 2f, fill)
        setA(fill, C_GREEN, a)
        val u = size / 24f
        bolt.reset()
        bolt.moveTo(x + 13.5f * u, y + 4f * u)
        bolt.lineTo(x + 7f * u, y + 13.5f * u)
        bolt.lineTo(x + 11.5f * u, y + 13.5f * u)
        bolt.lineTo(x + 10.5f * u, y + 20f * u)
        bolt.lineTo(x + 17f * u, y + 10.5f * u)
        bolt.lineTo(x + 12.5f * u, y + 10.5f * u)
        bolt.close()
        canvas.drawPath(bolt, fill)
    }

    private fun drawEq(canvas: Canvas, rightX: Float, cy: Float, playing: Boolean, a: Float) {
        val bw = dp(3f)
        val gap = dp(2.5f)
        setA(fill, C_GREEN, a)
        for (i in 0 until 4) {
            val x = rightX - (4 - i) * bw - (3 - i) * gap
            val amp = if (playing) 0.5f + 0.5f * sin(phase * (7f + i * 2.1f) + i * 1.7f) else 0.15f
            val bh = dp(4f) + dp(12f) * amp
            rect2.set(x, cy - bh / 2f, x + bw, cy + bh / 2f)
            canvas.drawRoundRect(rect2, bw / 2f, bw / 2f, fill)
        }
    }

    private fun drawMedia(canvas: Canvas, c: IslandContent, l0: Float, r0: Float, iconBottom: Float, a: Float) {
        val pad = dp(16f)
        val barL = l0 + pad
        val barR = r0 - pad
        val barY = iconBottom + dp(14f)
        val dur = c.mediaDur
        if (dur > 0L) {
            val pos = mediaPosition(c)
            drawBar(canvas, barL, barR, barY, dp(4f), pos.toFloat() / dur, Color.WHITE, a * 0.9f)
            setA(smallPaint, C_GRAY, a)
            smallPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(posText(pos), barL, barY + dp(18f), smallPaint)
            smallPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText(remText(dur - pos), barR, barY + dp(18f), smallPaint)
            seekHit.set(barL, barY - dp(12f), barR, barY + dp(14f))
        } else {
            seekHit.setEmpty()
        }
        drawControls(canvas, c, (l0 + r0) / 2f, barY + dp(42f), a)
    }

    private fun drawControls(canvas: Canvas, c: IslandContent, cx: Float, cy: Float, a: Float) {
        val s = dp(11f)
        val gap = min(dp(96f), expW * 0.2f)
        setA(fill, Color.WHITE, a)

        val px = cx - gap
        val nx = cx + gap
        ctrl.reset()
        ctrl.moveTo(px + s, cy - s); ctrl.lineTo(px, cy); ctrl.lineTo(px + s, cy + s); ctrl.close()
        ctrl.moveTo(px, cy - s); ctrl.lineTo(px - s, cy); ctrl.lineTo(px, cy + s); ctrl.close()
        ctrl.moveTo(nx - s, cy - s); ctrl.lineTo(nx, cy); ctrl.lineTo(nx - s, cy + s); ctrl.close()
        ctrl.moveTo(nx, cy - s); ctrl.lineTo(nx + s, cy); ctrl.lineTo(nx, cy + s); ctrl.close()
        canvas.drawPath(ctrl, fill)

        if (c.playing) {
            val bw = s * 0.62f
            val rr = dp(1.5f)
            rect2.set(cx - s * 0.95f, cy - s, cx - s * 0.95f + bw, cy + s)
            canvas.drawRoundRect(rect2, rr, rr, fill)
            rect2.set(cx + s * 0.95f - bw, cy - s, cx + s * 0.95f, cy + s)
            canvas.drawRoundRect(rect2, rr, rr, fill)
        } else {
            ctrl.reset()
            ctrl.moveTo(cx - s * 0.8f, cy - s * 1.15f)
            ctrl.lineTo(cx + s * 1.1f, cy)
            ctrl.lineTo(cx - s * 0.8f, cy + s * 1.15f)
            ctrl.close()
            canvas.drawPath(ctrl, fill)
        }

        val half = dp(26f)
        prevHit.set(px - half, cy - half, px + half, cy + half)
        playHit.set(cx - half, cy - half, cx + half, cy + half)
        nextHit.set(nx - half, cy - half, nx + half, cy + half)
    }

    private fun drawActions(canvas: Canvas, c: IslandContent, l0: Float, r0: Float, top: Float, a: Float) {
        val pad = dp(16f)
        val gap = dp(8f)
        val n = min(c.actions.size, 3)
        val bw = (r0 - l0 - pad * 2 - gap * (n - 1)) / n
        val bh = dp(34f)
        for (i in 0 until n) {
            val x = l0 + pad + i * (bw + gap)
            val hit = actionHits[i]
            hit.set(x, top, x + bw, top + bh)
            setA(fill, Color.WHITE, a * 0.14f)
            canvas.drawRoundRect(hit, bh / 2f, bh / 2f, fill)
            setA(actionPaint, Color.WHITE, a)
            val label = actionLabels.getOrNull(i) ?: c.actions[i].label
            canvas.drawText(label, x + bw / 2f, top + bh / 2f + actionPaint.textSize * 0.35f, actionPaint)
        }
        actionCount = n
    }

    // =====================================================================================
    //  Panel (island diketuk saat tidak dipakai)
    // =====================================================================================

    fun setPanel(p: PanelState) {
        panel = p
        val favSize = dp(40f).toInt()
        for (f in p.favs) {
            if (!favBmps.containsKey(f.pkg)) favBmps[f.pkg] = f.icon?.let { roundIcon(it, favSize, 0.26f) }
        }
        val m = p.music
        if (m == null) {
            musicBmp = null
            musicKey = ""
        } else if (m.key != musicKey) {
            musicKey = m.key
            val art = m.art
            musicBmp = if (art != null) roundIcon(BitmapDrawable(resources, art), dp(36f).toInt(), 0.2f) else null
        }
        val sb = StringBuilder()
        sb.append(if (p.charging) "⚡ " else "🔋 ").append(p.battery).append('%')
        if (p.alarm != null) sb.append("    ⏰ ").append(p.alarm)
        panelInfo = sb.toString()
        layoutPanelText()
        invalidate()
    }

    private fun layoutPanelText() {
        val m = panel?.music ?: return
        val musicW = (expW - dp(32f)) * 0.55f
        val tw = musicW - dp(46f) - dp(44f)
        musicTitle = TextUtils.ellipsize(m.title, musicTitlePaint, tw, TextUtils.TruncateAt.END).toString()
        musicArtist = TextUtils.ellipsize(m.artist, musicArtistPaint, tw, TextUtils.TruncateAt.END).toString()
    }

    private fun addHit(l: Float, t: Float, r: Float, b: Float, code: Int) {
        if (panelCount >= panelHits.size) return
        panelHits[panelCount].set(l, t, r, b)
        panelCodes[panelCount] = code
        panelCount++
    }

    private fun updateClock() {
        val now = System.currentTimeMillis()
        val min = now / 60_000L
        if (min != clockMin) {
            clockMin = min
            val d = Date(now)
            clockStr = clockFmt.format(d)
            dateStr = dateFmt.format(d)
        }
    }

    private fun roundButton(canvas: Canvas, cx: Float, cy: Float, r: Float, glyph: String, active: Boolean, enabled: Boolean, a: Float) {
        val ea = if (enabled) a else a * 0.35f
        setA(fill, Color.WHITE, ea * (if (active) 0.9f else 0.13f))
        canvas.drawCircle(cx, cy, r, fill)
        glyphPaint.textSize = r * 0.85f
        setA(glyphPaint, Color.WHITE, ea)
        canvas.drawText(glyph, cx, cy + glyphPaint.textSize * 0.36f, glyphPaint)
    }

    private fun chip(canvas: Canvas, left: Float, cy: Float, w: Float, label: String, code: Int, a: Float) {
        val h = dp(34f)
        rect2.set(left, cy - h / 2f, left + w, cy + h / 2f)
        setA(fill, Color.WHITE, a * 0.14f)
        canvas.drawRoundRect(rect2, h / 2f, h / 2f, fill)
        setA(actionPaint, Color.WHITE, a)
        canvas.drawText(label, left + w / 2f, cy + actionPaint.textSize * 0.35f, actionPaint)
        addHit(rect2.left, rect2.top - dp(4f), rect2.right, rect2.bottom + dp(4f), code)
    }

    private fun drawPanel(canvas: Canvas, cx: Float, a: Float) {
        val p = panel ?: return
        val l0 = cx - expW / 2f
        val r0 = l0 + expW
        val pad = dp(16f)
        panelCount = 0
        updateClock()

        // --- baris 1: jam, tanggal, baterai, alarm
        setA(clockPaint, Color.WHITE, a)
        canvas.drawText(clockStr, l0 + pad, pad + dp(38f), clockPaint)
        setA(datePaint, Color.WHITE, a)
        canvas.drawText(dateStr, r0 - pad, pad + dp(18f), datePaint)
        setA(infoPaint, C_GRAY, a)
        canvas.drawText(panelInfo, r0 - pad, pad + dp(38f), infoPaint)
        addHit(l0 + pad, pad, l0 + pad + dp(150f), pad + dp(48f), PanelCode.CLOCK)

        // --- baris 2: tombol cepat
        val by = dp(106f)
        val slot = (expW - pad * 2) / 5f
        val br = dp(22f)
        fun btn(i: Int, glyph: String, active: Boolean, enabled: Boolean, code: Int) {
            val bx = l0 + pad + slot * (i + 0.5f)
            roundButton(canvas, bx, by, br, glyph, active, enabled, a)
            addHit(bx - slot / 2f, by - dp(28f), bx + slot / 2f, by + dp(28f), code)
        }
        btn(0, "🔦", p.torch, p.hasTorch, PanelCode.TORCH)
        btn(1, "📸", false, p.canGlobal, PanelCode.SHOT)
        btn(2, "🔒", false, p.canGlobal, PanelCode.LOCK)
        btn(3, if (p.vibrate) "📳" else "🔔", p.vibrate, true, PanelCode.RINGER)
        btn(4, "🗂️", false, p.canGlobal, PanelCode.RECENTS)

        // --- baris 3: aplikasi favorit
        val fy = dp(164f)
        val favs = p.favs
        if (favs.isEmpty()) {
            val label = "+  Pilih aplikasi favorit"
            val w = actionPaint.measureText(label) + dp(36f)
            chip(canvas, cx - w / 2f, fy, w, label, PanelCode.FAV_SETUP, a)
        } else {
            val n = min(favs.size, Prefs.MAX_FAVS)
            val fslot = min((expW - pad * 2) / Prefs.MAX_FAVS, dp(76f))
            val start = cx - fslot * n / 2f
            val half = dp(20f)
            for (i in 0 until n) {
                val fx = start + fslot * (i + 0.5f)
                rect2.set(fx - half, fy - half, fx + half, fy + half)
                val bmp = favBmps[favs[i].pkg]
                if (bmp != null) {
                    bmpPaint.alpha = (255 * a.coerceIn(0f, 1f)).toInt()
                    canvas.drawBitmap(bmp, null, rect2, bmpPaint)
                } else {
                    setA(fill, PLACEHOLDER, a)
                    canvas.drawRoundRect(rect2, half * 0.5f, half * 0.5f, fill)
                }
                addHit(fx - fslot / 2f, fy - dp(26f), fx + fslot / 2f, fy + dp(26f), PanelCode.FAV0 + i)
            }
        }

        // --- baris 4: lagu terakhir + timer cepat
        val dy = dp(216f)
        val chipW = dp(54f)
        val gap = dp(8f)
        val m = p.music
        if (m != null) {
            val left = l0 + pad
            val musicW = (expW - pad * 2) * 0.55f
            rect2.set(left, dy - dp(18f), left + dp(36f), dy + dp(18f))
            val art = musicBmp
            if (art != null) {
                bmpPaint.alpha = (255 * a.coerceIn(0f, 1f)).toInt()
                canvas.drawBitmap(art, null, rect2, bmpPaint)
            } else {
                setA(fill, PLACEHOLDER, a)
                canvas.drawRoundRect(rect2, dp(7f), dp(7f), fill)
            }
            setA(musicTitlePaint, Color.WHITE, a)
            canvas.drawText(musicTitle, left + dp(46f), dy - dp(2f), musicTitlePaint)
            setA(musicArtistPaint, C_GRAY, a)
            canvas.drawText(musicArtist, left + dp(46f), dy + dp(14f), musicArtistPaint)
            addHit(left, dy - dp(22f), left + musicW - dp(44f), dy + dp(22f), PanelCode.MUSIC_OPEN)

            val px = left + musicW - dp(18f)
            val pr = dp(17f)
            setA(fill, Color.WHITE, a * 0.9f)
            canvas.drawCircle(px, dy, pr, fill)
            setA(fill, Color.BLACK, a)
            val s = dp(6f)
            playPath.reset()
            playPath.moveTo(px - s * 0.7f, dy - s)
            playPath.lineTo(px + s, dy)
            playPath.lineTo(px - s * 0.7f, dy + s)
            playPath.close()
            canvas.drawPath(playPath, fill)
            addHit(px - dp(24f), dy - dp(24f), px + dp(24f), dy + dp(24f), PanelCode.MUSIC_PLAY)
        }

        if (p.timerRunning) {
            val label = "Batal timer"
            val w = actionPaint.measureText(label) + dp(32f)
            val left = if (m != null) r0 - pad - w else cx - w / 2f
            chip(canvas, left, dy, w, label, PanelCode.T_CANCEL, a)
        } else {
            val chipsW = chipW * 3 + gap * 2
            val label = "⏱  Timer cepat"
            val labelW = if (m != null) 0f else labelPaint.measureText(label) + dp(12f)
            var x = if (m != null) r0 - pad - chipsW else cx - (labelW + chipsW) / 2f
            if (m == null) {
                setA(labelPaint, C_GRAY, a)
                canvas.drawText(label, x, dy + labelPaint.textSize * 0.35f, labelPaint)
                x += labelW
            }
            chip(canvas, x, dy, chipW, "1m", PanelCode.T1, a)
            chip(canvas, x + chipW + gap, dy, chipW, "5m", PanelCode.T5, a)
            chip(canvas, x + (chipW + gap) * 2, dy, chipW, "10m", PanelCode.T10, a)
        }
    }

    // =====================================================================================
    //  Waktu
    // =====================================================================================

    private fun fmt(totalSec: Long): String {
        val s = max(totalSec, 0L)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.US, "%d:%02d", m, sec)
    }

    private fun chronoText(c: IslandContent): String {
        val now = System.currentTimeMillis()
        val ms = if (c.countDown) c.chronoBase - now + 999L else now - c.chronoBase
        val s = ms / 1000L
        if (s != chronoS) {
            chronoS = s
            chronoStr = fmt(s)
        }
        return chronoStr
    }

    private fun mediaPosition(c: IslandContent): Long {
        var p = c.mediaPos
        if (p < 0L) return 0L
        if (c.playing) p += ((SystemClock.elapsedRealtime() - c.mediaPosAt) * c.mediaSpeed).toLong()
        return p.coerceIn(0L, max(c.mediaDur, 0L))
    }

    private fun posText(ms: Long): String {
        val s = ms / 1000L
        if (s != posS) {
            posS = s
            posStr = fmt(s)
        }
        return posStr
    }

    private fun remText(ms: Long): String {
        val s = ms / 1000L
        if (s != remS) {
            remS = s
            remStr = "-" + fmt(s)
        }
        return remStr
    }

    // =====================================================================================
    //  Sentuhan (diteruskan dari window sentuh, [dx] = selisih posisi kedua window)
    // =====================================================================================

    fun handleTouch(e: MotionEvent, dx: Float): Boolean {
        val x = e.x + dx
        val y = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = x
                downY = y
                touchRect.set(islandRect)
                touchRect.inset(-dp(8f), -dp(8f))
                downOnIsland = !islandRect.isEmpty && touchRect.contains(x, y)
                longFired = false
                removeCallbacks(longPress)
                if (downOnIsland) {
                    if (mode == Mode.EXPANDED) {
                        pX.target = 0.985f
                        pY.target = 0.985f
                    } else {
                        // squash: melebar & memendek, lalu memantul balik saat dilepas
                        pX.target = 1.04f
                        pY.target = 0.88f
                        postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                    }
                    notifiedSettled = false
                    kick()
                    cb.onIslandHaptic(false)
                }
                return downOnIsland
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(x - downX) > slop || abs(y - downY) > slop) removeCallbacks(longPress)
                return downOnIsland
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                pX.target = 1f
                pY.target = 1f
                kick()
                if (!downOnIsland) return false
                downOnIsland = false
                if (longFired) return true
                val ddx = x - downX
                val ddy = y - downY
                if (ddy < -dp(18f) && abs(ddy) > abs(ddx)) {
                    cb.onIslandSwipeUp()
                } else if (ddy > dp(18f) && abs(ddy) > abs(ddx) && mode == Mode.COMPACT) {
                    cb.onIslandTap() // tarik ke bawah = buka
                } else if (abs(ddx) < slop && abs(ddy) < slop) {
                    handleTap(x, y)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                pX.target = 1f
                pY.target = 1f
                kick()
                downOnIsland = false
                return true
            }
        }
        return downOnIsland
    }

    private fun handleTap(x: Float, y: Float) {
        val c = expC
        if (mode == Mode.EXPANDED && c != null && c.kind == Kind.PANEL) {
            if (eS.value > 0.5f) {
                for (i in 0 until panelCount) {
                    if (panelHits[i].contains(x, y)) {
                        cb.onPanel(panelCodes[i])
                        return
                    }
                }
            }
            cb.onIslandInteract()
            return
        }
        if (mode == Mode.EXPANDED && c != null && aS.value > 0.5f && eS.value > 0.5f) {
            for (i in 0 until actionCount) {
                if (actionHits[i].contains(x, y)) {
                    val act = c.actions.getOrNull(i)
                    if (act != null) {
                        act.perform()
                        cb.onIslandActionRun()
                    }
                    return
                }
            }
            if (c.kind == Kind.MEDIA) {
                if (!seekHit.isEmpty && seekHit.contains(x, y) && c.mediaDur > 0L) {
                    val f = ((x - seekHit.left) / seekHit.width()).coerceIn(0f, 1f)
                    c.onSeek?.invoke((f * c.mediaDur).toLong())
                    cb.onIslandInteract()
                    return
                }
                when {
                    prevHit.contains(x, y) -> { cb.onIslandInteract(); c.onPrev?.invoke(); return }
                    playHit.contains(x, y) -> { cb.onIslandInteract(); c.onToggle?.invoke(); return }
                    nextHit.contains(x, y) -> { cb.onIslandInteract(); c.onNext?.invoke(); return }
                }
            }
        }
        cb.onIslandTap()
    }

    // =====================================================================================
    //  util
    // =====================================================================================

    private fun dp(v: Float) = v * resources.displayMetrics.density
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private fun smooth(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun setA(p: Paint, base: Int, a: Float) {
        val na = (Color.alpha(base) * a.coerceIn(0f, 1f)).toInt()
        p.color = (base and 0x00FFFFFF) or (na shl 24)
    }

    private companion object {
        const val PANEL_H = 252f
        const val MAX_EXP_H = 252f
        const val HALO_LAYERS = 7
    }
}
