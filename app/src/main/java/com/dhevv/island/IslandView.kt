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
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class Mode { IDLE, COMPACT, EXPANDED }

private val GREEN = Color.argb(255, 48, 209, 88)
private val GRAY = Color.argb(255, 180, 180, 188)
private val STROKE = Color.argb(48, 255, 255, 255)
private val PLACEHOLDER = Color.argb(255, 58, 58, 68)

/**
 * View island.
 *
 * Semua gerakan digerakkan spring fisika di Choreographer: satu langkah per vsync layar,
 * jadi animasinya jalan di refresh rate layar (60/90/120 Hz), bukan pakai timer.
 *
 * Supaya tiap frame tetap ringan (target < 2 ms):
 *  - tidak ada clipPath per frame (pakai clipRect yang murah)
 *  - ikon aplikasi dirender sekali ke bitmap, tiap frame cuma drawBitmap
 *  - teks di-layout sekali saat konten berganti
 *  - tidak ada alokasi objek di onDraw
 *
 * Konten compact dan expanded punya lapisan sendiri, dan konten expanded ikut "membesar"
 * bersama bentuk island (skala 0.88 -> 1, turun sedikit, fade masuk di paruh kedua gerakan).
 */
class IslandView(context: Context, private val cb: Callbacks) : View(context) {

    interface Callbacks {
        fun onIslandTap()
        fun onIslandSwipeUp()
        fun onIslandInteract()
        fun onIslandAnimStart()
        fun onIslandSettled()
        fun onIslandStats(fps: Float, worstMs: Float)
    }

    var mode = Mode.IDLE
        private set

    // ---------- konten ----------
    private var expC: IslandContent? = null       // lapisan expanded
    private var expPending: IslandContent? = null // menunggu crossfade
    private var cmpC: IslandContent? = null       // lapisan compact
    private var initialized = false
    private var phase = 0f

    // ---------- dimensi (px) ----------
    private var pillW = 0f
    private var pillH = 0f
    private var compactW = 0f
    private var compactH = 0f
    private var expW = 0f
    private var showIdle = true

    val smallW: Int get() = (compactW + dp(24f)).toInt()
    val smallH: Int get() = (compactH + dp(14f)).toInt()
    val bigW: Int get() = (expW + dp(40f)).toInt()
    val bigH: Int get() = (dp(MAX_EXP_H) + dp(24f)).toInt()

    // ---------- spring ----------
    // bentuk: damping ratio ~0.78 -> sedikit overshoot, kesan "kenyal" tapi tidak goyang lama
    private val wS = Spring(0f, 300f, 27f, 0.05f)
    private val hS = Spring(0f, 300f, 27f, 0.05f)
    // visibilitas lapisan (critically damped, cepat, tanpa overshoot)
    private val eS = Spring(0f, 900f, 60f, 0.002f)
    private val cS = Spring(0f, 900f, 60f, 0.002f)
    private val aS = Spring(1f, 700f, 53f, 0.002f)   // crossfade saat isi expanded berganti
    private val vS = Spring(1f, 500f, 45f, 0.002f)   // tampil/hilang seluruh island (pill idle off)
    private val pS = Spring(1f, 600f, 30f, 0.0005f)  // skala saat ditekan

    // ---------- gambar ----------
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.75f)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = sp(15f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = GRAY
        textSize = sp(13f)
    }
    private val percentPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = GREEN
        textSize = sp(14f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.RIGHT
    }
    private val islandRect = RectF()
    private val touchRect = RectF()
    private val rect2 = RectF()
    private val ctrl = Path()
    private val bolt = Path()
    private val prevHit = RectF()
    private val playHit = RectF()
    private val nextHit = RectF()
    private var titleLayout: StaticLayout? = null
    private var textLayout: StaticLayout? = null

    // ---------- touch ----------
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var downX = 0f
    private var downY = 0f
    private var downOnIsland = false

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
            }
        }
    }

    init {
        applyPrefs()
    }

    // =====================================================================================
    //  API
    // =====================================================================================

    fun applyPrefs() {
        val c = context
        pillW = dp(Prefs.int(c, Prefs.PILL_W).toFloat())
        pillH = dp(Prefs.int(c, Prefs.PILL_H).toFloat())
        showIdle = Prefs.bool(c, Prefs.SHOW_IDLE, true)
        compactW = pillW + dp(110f)
        compactH = max(pillH + dp(6f), dp(36f))
        val screenW = resources.displayMetrics.widthPixels.toFloat()
        expW = min(dp(380f), screenW - dp(32f))
        expC?.let { buildLayouts(it) }
        retarget()
        if (!initialized) {
            initialized = true
            wS.snap(wS.target)
            hS.snap(hS.target)
            vS.snap(vS.target)
        }
    }

    fun idleVisible() = showIdle

    fun targetW(m: Mode): Float = when (m) {
        Mode.IDLE -> if (showIdle) pillW else pillW * 0.8f
        Mode.COMPACT -> compactW
        Mode.EXPANDED -> expW
    }

    fun targetH(m: Mode, c: IslandContent?): Float = when (m) {
        Mode.IDLE -> if (showIdle) pillH else pillH * 0.8f
        Mode.COMPACT -> compactH
        Mode.EXPANDED -> expHFor(c)
    }

    /** Tampilkan [c] dalam mode [newMode]. */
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
            // isi baru saat sedang terbuka: crossfade + "denyut" kecil seperti iOS
            expPending = c
            aS.target = 0f
            wS.velocity += dp(200f)
            hS.velocity += dp(80f)
        }
    }

    // =====================================================================================
    //  Animasi
    // =====================================================================================

    private fun expHFor(c: IslandContent?): Float = dp(
        when (c?.kind) {
            Kind.MEDIA -> 136f
            Kind.CHARGING -> 76f
            else -> 92f
        }
    )

    private fun retarget() {
        wS.target = targetW(mode)
        hS.target = targetH(mode, expPending ?: expC)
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
        if (inFrame) return // doFrame akan menjadwalkan frame berikutnya sendiri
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
            aS.isSettled && vS.isSettled && pS.isSettled && expPending == null

    private fun busy(): Boolean {
        if (!springsSettled()) return true
        val c = cmpC
        return c != null && c.kind == Kind.MEDIA && c.playing && mode == Mode.COMPACT
    }

    private fun tick(dt: Float) {
        wS.step(dt)
        hS.step(dt)
        eS.step(dt)
        cS.step(dt)
        aS.step(dt)
        vS.step(dt)
        pS.step(dt)
        phase += dt
        if (phase > 1000f) phase = 0f

        val p = expPending
        if (p != null && aS.value < 0.06f) {
            expC = p
            expPending = null
            buildLayouts(p)
            aS.target = 1f
        }
        // lepas konten yang sudah tidak terlihat
        if (mode != Mode.EXPANDED && expPending == null && eS.isSettled) expC = null
        if (mode != Mode.COMPACT && cS.isSettled) cmpC = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        kick()
    }

    override fun onDetachedFromWindow() {
        Choreographer.getInstance().removeFrameCallback(frameCb)
        scheduled = false
        super.onDetachedFromWindow()
    }

    // =====================================================================================
    //  Persiapan konten (sekali per konten, bukan per frame)
    // =====================================================================================

    private fun iconSize(k: Kind) = dp(if (k == Kind.MEDIA) 52f else 40f)

    private fun prepare(c: IslandContent) {
        if (c.prepared) return
        c.prepared = true
        val d = c.icon ?: return
        c.iconSmall = roundIcon(d, dp(22f).toInt())
        c.iconBig = roundIcon(d, iconSize(c.kind).toInt())
    }

    private fun roundIcon(d: Drawable, size: Int): Bitmap? = try {
        val s = max(size, 1)
        val src = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, s, s)
        d.draw(Canvas(src))
        val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        p.shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val rr = s * 0.26f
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
        val extra = if (c.kind == Kind.CHARGING) dp(96f) else 0f
        val wText = (expW - pad * 2 - iconSize(c.kind) - dp(12f) - extra).toInt()
        titleLayout = makeLayout(c.title, titlePaint, wText, 1)
        textLayout = makeLayout(c.text, textPaint, wText, if (c.kind == Kind.NOTIFICATION) 2 else 1)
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
        val ps = pS.value
        canvas.scale(ps, ps, cx, 0f)
        setA(bg, Color.BLACK, vis)
        setA(stroke, STROKE, vis)
        canvas.drawRoundRect(islandRect, r, r, bg)
        canvas.drawRoundRect(islandRect, r, r, stroke)
        canvas.clipRect(islandRect) // scissor, murah (beda dengan clipPath)

        val cc = cmpC
        if (cc != null) {
            val gate = smooth(compactW * 0.62f, compactW * 0.96f, w)
            val a = cS.value.coerceIn(0f, 1f) * gate * vis
            if (a > 0.01f) drawCompact(canvas, cc, left, w, h, a)
        }

        val ec = expC
        if (ec != null) {
            val eh = expHFor(ec)
            val pe = (h - compactH) / max(eh - compactH, 1f) // progres bentuk 0..1
            val a = eS.value.coerceIn(0f, 1f) * smooth(0.55f, 0.97f, pe) *
                aS.value.coerceIn(0f, 1f) * vis
            if (a > 0.01f) {
                val pc = pe.coerceIn(0f, 1.05f)
                // skala 0.88 -> 1, tapi tidak pernah lebih lebar dari island saat itu (tidak ada yang "nongol")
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

    private fun drawCompact(canvas: Canvas, c: IslandContent, left: Float, w: Float, h: Float, a: Float) {
        val cy = min(h, compactH) / 2f
        val base = dp(22f)
        val sz = base * (0.78f + 0.22f * a) // ikon sedikit "pop" saat muncul
        drawIcon(canvas, c, false, left + dp(12f) + (base - sz) / 2f, cy - sz / 2f, sz, a)
        val right = left + w
        when (c.kind) {
            Kind.MEDIA -> drawEq(canvas, right - dp(14f), cy, c.playing, a)
            Kind.CHARGING -> {
                setA(percentPaint, GREEN, a)
                canvas.drawText(c.text, right - dp(14f), cy + percentPaint.textSize * 0.35f, percentPaint)
            }
            Kind.NOTIFICATION -> {}
        }
    }

    private fun drawExpanded(canvas: Canvas, c: IslandContent, cx: Float, a: Float) {
        val l0 = cx - expW / 2f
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
            setA(textPaint, GRAY, a)
            canvas.save()
            canvas.translate(tx, pad + (tl?.height ?: 0) + dp(2f))
            xl.draw(canvas)
            canvas.restore()
        }
        when (c.kind) {
            Kind.MEDIA -> drawControls(canvas, c, cx, pad + isz + dp(32f), a)
            Kind.CHARGING -> drawBattery(canvas, l0 + expW - pad, pad + isz / 2f, c.progress, a)
            Kind.NOTIFICATION -> {}
        }
    }

    private fun drawIcon(canvas: Canvas, c: IslandContent, big: Boolean, x: Float, y: Float, size: Float, a: Float) {
        if (c.kind == Kind.CHARGING) {
            drawBolt(canvas, x, y, size, a)
            return
        }
        rect2.set(x, y, x + size, y + size)
        val bmp = if (big) c.iconBig else c.iconSmall
        if (bmp == null) {
            setA(fill, PLACEHOLDER, a)
            canvas.drawRoundRect(rect2, size * 0.26f, size * 0.26f, fill)
            return
        }
        bmpPaint.alpha = (255 * a.coerceIn(0f, 1f)).toInt()
        canvas.drawBitmap(bmp, null, rect2, bmpPaint)
    }

    private fun drawBolt(canvas: Canvas, x: Float, y: Float, size: Float, a: Float) {
        setA(fill, GREEN, a * 0.22f)
        canvas.drawCircle(x + size / 2f, y + size / 2f, size / 2f, fill)
        setA(fill, GREEN, a)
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
        setA(fill, GREEN, a)
        for (i in 0 until 4) {
            val x = rightX - (4 - i) * bw - (3 - i) * gap
            val amp = if (playing) 0.5f + 0.5f * sin(phase * (7f + i * 2.1f) + i * 1.7f) else 0.15f
            val bh = dp(4f) + dp(12f) * amp
            rect2.set(x, cy - bh / 2f, x + bw, cy + bh / 2f)
            canvas.drawRoundRect(rect2, bw / 2f, bw / 2f, fill)
        }
    }

    private fun drawBattery(canvas: Canvas, rightX: Float, cy: Float, progress: Float, a: Float) {
        val bw = dp(80f)
        val bh = dp(8f)
        rect2.set(rightX - bw, cy - bh / 2f, rightX, cy + bh / 2f)
        setA(fill, Color.WHITE, a * 0.18f)
        canvas.drawRoundRect(rect2, bh / 2f, bh / 2f, fill)
        rect2.set(rightX - bw, cy - bh / 2f, rightX - bw + max(bw * progress.coerceIn(0f, 1f), bh), cy + bh / 2f)
        setA(fill, GREEN, a)
        canvas.drawRoundRect(rect2, bh / 2f, bh / 2f, fill)
    }

    private fun drawControls(canvas: Canvas, c: IslandContent, cx: Float, cy: Float, a: Float) {
        val s = dp(11f)
        val gap = dp(64f)
        setA(fill, Color.WHITE, a)

        val px = cx - gap
        val nx = cx + gap
        ctrl.reset()
        // prev
        ctrl.moveTo(px + s, cy - s); ctrl.lineTo(px, cy); ctrl.lineTo(px + s, cy + s); ctrl.close()
        ctrl.moveTo(px, cy - s); ctrl.lineTo(px - s, cy); ctrl.lineTo(px, cy + s); ctrl.close()
        // next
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
                if (downOnIsland) {
                    pS.target = 0.965f
                    notifiedSettled = false
                    kick()
                }
                return downOnIsland
            }
            MotionEvent.ACTION_UP -> {
                pS.target = 1f
                kick()
                if (!downOnIsland) return false
                downOnIsland = false
                val ddx = x - downX
                val ddy = y - downY
                if (ddy < -dp(18f) && abs(ddy) > abs(ddx)) {
                    cb.onIslandSwipeUp()
                } else if (abs(ddx) < slop && abs(ddy) < slop) {
                    handleTap(x, y)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                pS.target = 1f
                kick()
                downOnIsland = false
                return true
            }
        }
        return downOnIsland
    }

    private fun handleTap(x: Float, y: Float) {
        val c = expC
        if (mode == Mode.EXPANDED && c != null && c.kind == Kind.MEDIA && aS.value > 0.5f && eS.value > 0.5f) {
            cb.onIslandInteract()
            when {
                prevHit.contains(x, y) -> { c.onPrev?.invoke(); return }
                playHit.contains(x, y) -> { c.onToggle?.invoke(); return }
                nextHit.contains(x, y) -> { c.onNext?.invoke(); return }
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
        const val MAX_EXP_H = 136f
    }
}
