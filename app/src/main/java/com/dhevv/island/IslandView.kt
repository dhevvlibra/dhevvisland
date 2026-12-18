package com.dhevv.island

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.SweepGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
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
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.tanh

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
        fun onPanelSeek(fraction: Float)
        fun doubleTapEnabled(): Boolean
        fun onIslandDoubleTap()

        /** Bulatan aktivitas kedua diketuk. */
        fun onSecondaryTap() {}

        /** Island digeser ke kiri (-1) / kanan (1) saat ada 2 aktivitas: tukar aktivitas utama. */
        fun onIslandSwap(dir: Int) {}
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

    // disembunyikan otomatis (game / layar penuh / aplikasi pilihan)
    private var forceHidden = false

    // kecepatan animasi (1 = normal) dan tema
    private var speed = 1f
    private var themeOn = false
    private var themeStyle = 0
    private var themeShimmer = true
    private var themeAlbum = true
    private var chargeFx = true
    private var shimmerAt = 0L
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shimmerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shaderM = Matrix()
    private val shimmerShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(Color.TRANSPARENT, Color.argb(235, 255, 255, 255), Color.TRANSPARENT),
        floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
    )
    private val rainbowShader = SweepGradient(
        0f, 0f,
        intArrayOf(
            Color.rgb(255, 69, 58), Color.rgb(255, 159, 10), Color.rgb(255, 214, 10), Color.rgb(48, 209, 88),
            Color.rgb(64, 200, 224), Color.rgb(10, 132, 255), Color.rgb(191, 90, 242), Color.rgb(255, 69, 58),
        ),
        null,
    )
    private val wavePath = Path()
    private val wavePath2 = Path()

    // ketuk dua kali
    private var lastTapAt = 0L
    private val singleTap = Runnable { cb.onIslandTap() }

    // goyang kanan-kiri saat mode dering berubah (uptimeMillis mulai; 0 = tidak aktif)
    private var wiggleAt = 0L
    private val ringerW: Float get() = pillW + dp(190f)

    val smallW: Int get() = (pillW + dp(156f) + dp(24f) + dp(96f)).toInt()
    val smallH: Int get() = (compactH + dp(24f)).toInt()
    val bigW: Int
        get() {
            val w = max(expW, panelW) + dp(60f) // ruang untuk overshoot + bayangan
            return (if (screenW > 0f) min(w, screenW) else w).toInt()
        }
    val bigH: Int get() = (max(dp(MAX_EXP_H), panelH()) + dp(40f)).toInt()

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
    // Layout panel mengikuti desain 1500 x 405 "px desain"; uPx = berapa px layar per px desain.
    private var panel: PanelState? = null
    private var panelW = 0f
    private var uPx = 0.5f
    private val pageS = Spring(0f, 380f, 36f, 0.002f)   // geser halaman panel (0 / 1)
    private val tS = Spring(0f, 420f, 41f, 0.002f)      // bentuk "tab + panel"
    private val bmpCache = HashMap<String, Bitmap?>()
    private var artBmp: Bitmap? = null
    private var artKey = "\u0000"
    private var musicTitle = ""
    private var musicArtist = ""
    private var pctStr = ""
    private var alarmStr = ""
    private val panelHits = Array(32) { RectF() }
    private val panelCodes = IntArray(32)
    private var panelCount = 0
    private val panelSeek = RectF()
    private val clockFmt = SimpleDateFormat("HH:mm", Locale.US)
    private val dateFmt = SimpleDateFormat("EEE, d MMMM", Locale("id", "ID"))
    private var clockMin = Long.MIN_VALUE
    private var clockStr = ""
    private var dateStr = ""
    private val clockPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val datePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val pctPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val mTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val mArtistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val chipPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val bigTimerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val divPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val cardStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val iconFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val btnFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val btnStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    // tombol pintasan: kaca gelap (belum aktif) -> kaca terang bercahaya (aktif)
    private var btnBaseSh: Shader? = null
    private var btnActSh: Shader? = null
    private var btnBloomSh: Shader? = null
    private var btnRimSh: Shader? = null
    private var btnRimActSh: Shader? = null
    private val btnS = Array(5) { Spring(0f, 420f, 36f, 0.002f) }   // 0 = belum aktif, 1 = aktif
    private val popS = Array(5) { Spring(1f, 700f, 18f, 0.0005f) }  // "pop" saat ditekan
    private val momentary = BooleanArray(5)
    // ---- maskot mode hyperaktif: sepasang mata di pill saat island diam
    private var mascotOn = false
    private val mascS = Spring(0f, 240f, 26f, 0.003f)   // tampil / hilang
    private val blinkS = Spring(1f, 1500f, 62f, 0.01f)  // 1 melek, 0 merem
    private val lookS = Spring(0f, 200f, 21f, 0.003f)   // -1 lirik kiri .. 1 kanan
    private val happyS = Spring(0f, 320f, 26f, 0.003f)  // mata senyum ^ ^
    private val wowS = Spring(0f, 520f, 20f, 0.003f)    // kaget, mata membesar
    private val sleepS = Spring(0f, 90f, 19f, 0.003f)   // menutup pelan (tidur)
    private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val eyeLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val eyePath = Path()
    private val eyeRect = RectF()
    private val rnd = java.util.Random()
    private val blinkOpen = Runnable {
        blinkS.target = 1f
        notifiedSettled = false
        kick()
    }
    private val moodReset = Runnable {
        happyS.target = 0f
        wowS.target = 0f
        notifiedSettled = false
        kick()
    }
    private val lookBack = Runnable {
        lookS.target = 0f
        notifiedSettled = false
        kick()
    }
    private val mascotTick = object : Runnable {
        override fun run() {
            if (!mascotOn) return
            if (mode == Mode.IDLE && sleepS.target < 0.5f) {
                val r = rnd.nextFloat()
                when {
                    r < 0.55f -> blink()
                    r < 0.8f -> {
                        lookS.target = if (rnd.nextBoolean()) -1f else 1f
                        removeCallbacks(lookBack)
                        postDelayed(lookBack, 700L + rnd.nextInt(700))
                        notifiedSettled = false
                        kick()
                    }
                    else -> {
                        blink()
                        postDelayed({ blink() }, 230L)
                    }
                }
            }
            postDelayed(this, 1800L + rnd.nextInt(3400))
        }
    }

    // ---- detail ala iOS
    private val islandPath = Path()
    private val pathB = Path()
    private val rectB = RectF()

    // aktivitas kedua: bulatan terpisah di kanan yang membelah / menyatu seperti cairan
    private var secC: IslandContent? = null
    private var secWanted = false
    private val secS = Spring(0f, 150f, 13.5f, 0.002f)
    private val secRect = RectF()
    private val gooPath = Path()
    private var downOnSec = false

    // tarik melar & geser (karet)
    private var dragging = false
    private val dragY = Spring(0f, 360f, 16f, 0.3f)
    private val dragX = Spring(0f, 360f, 16f, 0.3f)

    // titik privasi (hijau kamera / oranye mikrofon)
    private val privS = Spring(0f, 420f, 22f, 0.002f)
    private var privColor = Color.rgb(52, 199, 89)
    private val privPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // isi compact berganti dengan blur
    private var cmpOld: IslandContent? = null
    private val swapS = Spring(1f, 260f, 30f, 0.002f)

    // lapisan blur (RenderNode, Android 12+)
    private val blurNodes = arrayOfNulls<Any>(4)
    var blurFx = true
    private var dragFx = true

    private val releaseMomentary = Runnable {
        for (i in 0 until 5) if (momentary[i]) {
            momentary[i] = false
            if (i == 1 || i == 2 || i == 4) btnS[i].target = 0f
        }
        notifiedSettled = false
        kick()
    }
    private val ip = Path()
    private val shapePath = Path()
    private val pathA = Path()
    private val pathB = Path()
    private val rectU = RectF()
    private val bodyRect = RectF()
    private val tabRect = RectF()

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
    private val pressFx = Runnable {
        if (!downOnIsland) return@Runnable
        if (mode == Mode.EXPANDED) {
            pX.target = 0.985f
            pY.target = 0.985f
        } else {
            // squash: melebar & memendek, lalu memantul balik saat dilepas
            pX.target = 1.04f
            pY.target = 0.88f
        }
        notifiedSettled = false
        kick()
    }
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
        speed = SPEEDS[Prefs.int(c, Prefs.ANIM_SPEED).coerceIn(0, SPEEDS.size - 1)]
        themeOn = Prefs.bool(c, Prefs.THEME_ON, false)
        themeStyle = Prefs.int(c, Prefs.THEME_STYLE).coerceIn(0, 2)
        themeShimmer = Prefs.feature(c, Prefs.THEME_SHIMMER)
        themeAlbum = Prefs.feature(c, Prefs.THEME_ALBUM)
        chargeFx = Prefs.feature(c, Prefs.F_CHARGE_FX)
        blurFx = Prefs.feature(c, Prefs.F_BLURFX)
        dragFx = Prefs.feature(c, Prefs.F_DRAG)
        compactH = max(pillH + dp(6f), dp(36f))

        val sw = if (screenW > 0f) screenW else resources.displayMetrics.widthPixels.toFloat()
        val sh = if (screenH > 0f) screenH else resources.displayMetrics.heightPixels.toFloat()
        val landscape = sw > sh
        val pct = Prefs.int(c, if (landscape) Prefs.EXP_LAND else Prefs.EXP_PORT) / 100f
        val maxW = sw - dp(24f)
        expW = (sw * pct).coerceIn(min(dp(340f), maxW), maxW)

        layoutPanel(sw)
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

    /** Sembunyikan island (mis. saat game / video layar penuh). Panggilan masuk tetap tampil. */
    fun setForceHidden(h: Boolean) {
        if (forceHidden == h) return
        forceHidden = h
        retarget()
    }

    private fun callShowing(): Boolean = mode == Mode.EXPANDED && (expPending ?: expC)?.kind == Kind.CALL

    fun hiddenNow(): Boolean = forceHidden && !callShowing()

    fun targetW(m: Mode, c: IslandContent?): Float = when (m) {
        Mode.IDLE -> if (showIdle) pillW else pillW * 0.8f
        Mode.COMPACT -> compactWFor(c)
        Mode.EXPANDED -> expWFor(c)
    }

    fun targetH(m: Mode, c: IslandContent?): Float = when (m) {
        Mode.IDLE -> if (showIdle) pillH else pillH * 0.8f
        Mode.COMPACT -> compactH
        Mode.EXPANDED -> expHFor(c)
    }

    fun show(newMode: Mode, c: IslandContent?) {
        val prevMode = mode
        val prevCmp = cmpC
        if (newMode == Mode.COMPACT && prevMode == Mode.COMPACT && c != null && prevCmp != null && prevCmp.key != c.key && cS.value > 0.5f) {
            cmpOld = prevCmp
            swapS.snap(0f)
            swapS.target = 1f
        }
        mode = newMode
        if (c != null) {
            when (newMode) {
                Mode.EXPANDED -> {
                    val prevKey = (expPending ?: expC)?.key
                    if (prevKey != c.key && c.kind != Kind.PANEL) triggerShimmer()
                    setExpanded(c)
                    if (c.kind == Kind.RINGER) wiggleAt = SystemClock.uptimeMillis() + 170L // tunggu island melebar dulu
                }
                Mode.COMPACT -> {
                    if (cmpC?.key != c.key && mode != Mode.COMPACT) triggerShimmer()
                    prepare(c)
                    cmpC = c
                }
                Mode.IDLE -> {}
            }
        }
        retarget()
        scheduleSec()
    }

    /** Ganti isi compact tanpa animasi ulang (update progres / kecepatan internet tiap detik). */
    fun updateCompact(c: IslandContent) {
        if (mode != Mode.COMPACT) return
        prepare(c)
        cmpC = c
        invalidate()
    }

    private fun triggerShimmer() {
        if (!themeOn || !themeShimmer) return
        shimmerAt = SystemClock.uptimeMillis() + 120L
    }

    private fun shimmering(): Boolean = shimmerAt > 0L && SystemClock.uptimeMillis() - shimmerAt < SHIMMER_MS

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

    private fun compactWFor(c: IslandContent?): Float = pillW + dp(
        when {
            c == null -> 110f
            c.kind == Kind.NET -> 200f
            isChrono(c.kind) || c.kind == Kind.NAV -> 156f
            else -> 110f
        }
    )

    private fun baseHFor(c: IslandContent?): Float = if (c?.kind == Kind.PANEL) panelH()
    else if (c?.kind == Kind.RINGER) max(compactH + dp(8f), dp(44f))
    else dp(
        when (c?.kind) {
            Kind.MEDIA -> 156f
            Kind.NOTIFICATION, Kind.NAV, null -> 92f
            Kind.LIVE -> if ((c?.progress ?: -1f) >= 0f) 108f else 92f
            Kind.PROGRESS -> 96f
            else -> 76f
        }
    )

    private fun hasActionRow(c: IslandContent?) = c != null && c.kind != Kind.MEDIA && c.actions.isNotEmpty()

    private fun expHFor(c: IslandContent?): Float = baseHFor(c) + if (hasActionRow(c)) dp(46f) else 0f

    private fun iconSize(k: Kind) = dp(
        when (k) {
            Kind.MEDIA -> 52f
            Kind.NOTIFICATION, Kind.NAV, Kind.LIVE -> 44f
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
        // kecepatan: kekakuan x f², redaman x f -> waktu animasi / f dengan karakter pantulan yang sama
        val f = speed
        val f2 = f * f
        if (closing) {
            wS.stiffness = 190f * f2; wS.damping = 25f * f
            hS.stiffness = 190f * f2; hS.damping = 25f * f
            eS.stiffness = 240f * f2; eS.damping = 31f * f
        } else {
            wS.stiffness = 300f * f2; wS.damping = 27f * f
            hS.stiffness = 300f * f2; hS.damping = 27f * f
            eS.stiffness = 900f * f2; eS.damping = 60f * f
        }
        wS.target = tw
        hS.target = th
        eS.target = if (mode == Mode.EXPANDED) 1f else 0f
        cS.target = if (mode == Mode.COMPACT) 1f else 0f
        vS.target = if ((mode == Mode.IDLE && !showIdle) || hiddenNow()) 0f else 1f
        tS.target = if (mode == Mode.EXPANDED && (expPending ?: expC)?.kind == Kind.PANEL) 1f else 0f
        secS.target = if (secWanted && mode == Mode.COMPACT && !hiddenNow()) 1f else 0f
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
            aS.isSettled && vS.isSettled && pX.isSettled && pY.isSettled &&
            pageS.isSettled && tS.isSettled && expPending == null

    private fun wiggleT(): Float = (SystemClock.uptimeMillis() - wiggleAt) / 1000f

    private fun wiggling(): Boolean = wiggleAt > 0L && wiggleT() < WIGGLE_SEC

    private fun busy(): Boolean {
        if (!springsSettled()) return true
        if (wiggling()) return true
        if (shimmering()) return true
        if (!secS.isSettled || !privS.isSettled || !swapS.isSettled || (!dragging && (!dragX.isSettled || !dragY.isSettled))) return true
        if (!mascS.isSettled || !blinkS.isSettled || !lookS.isSettled || !happyS.isSettled || !wowS.isSettled || !sleepS.isSettled) return true
        if (mode == Mode.EXPANDED && expC?.kind == Kind.PANEL) {
            for (i in 0 until 5) if (!btnS[i].isSettled || !popS[i].isSettled) return true
        }
        if (mode == Mode.EXPANDED && chargeFx && expC?.kind == Kind.CHARGING) return true
        if (mode == Mode.COMPACT) {
            val c = cmpC
            if (c != null && c.kind == Kind.MEDIA && c.playing) return true
        }
        if (mode == Mode.EXPANDED) {
            val c = expC
            if (c != null && c.kind == Kind.MEDIA && c.playing && c.mediaDur > 0) return true
            val pm = panel?.media
            if (c != null && c.kind == Kind.PANEL && pm != null && pm.playing && pm.mediaDur > 0 && pageS.value < 0.5f) return true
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
        pageS.step(dt)
        tS.step(dt)
        secS.step(dt)
        if (!secWanted && secS.isSettled && secS.value < 0.02f) secC = null
        if (!dragging) {
            dragX.step(dt)
            dragY.step(dt)
        }
        privS.step(dt)
        swapS.step(dt)
        if (swapS.isSettled && swapS.value > 0.98f) cmpOld = null
        for (i in 0 until 5) {
            btnS[i].step(dt)
            popS[i].step(dt)
        }
        mascS.step(dt)
        blinkS.step(dt)
        lookS.step(dt)
        happyS.step(dt)
        wowS.step(dt)
        sleepS.step(dt)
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
        if (mascotOn) {
            removeCallbacks(mascotTick)
            postDelayed(mascotTick, 1600L)
        }
        kick()
    }

    override fun onDetachedFromWindow() {
        Choreographer.getInstance().removeFrameCallback(frameCb)
        removeCallbacks(secTick)
        removeCallbacks(longPress)
        removeCallbacks(pressFx)
        removeCallbacks(mascotTick)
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
        if (c.kind == Kind.MEDIA) c.iconBig?.let { c.artColor = dominantColor(it) }
        if (c.kind == Kind.NAV) {
            c.compactLabel = TextUtils.ellipsize(c.title, sidePaint, dp(74f), TextUtils.TruncateAt.END).toString()
        }
    }

    /** Warna dominan sampul (dicerahkan) untuk equalizer, progress, dan tema "warna konten". */
    private fun dominantColor(b: Bitmap): Int = try {
        val sm = Bitmap.createScaledBitmap(b, 8, 8, true)
        var r = 0L
        var g = 0L
        var bl = 0L
        var n = 0L
        for (x in 0 until 8) for (y in 0 until 8) {
            val p = sm.getPixel(x, y)
            if (Color.alpha(p) < 128) continue
            r += Color.red(p); g += Color.green(p); bl += Color.blue(p); n++
        }
        if (n == 0L) 0 else {
            val hsv = FloatArray(3)
            Color.RGBToHSV((r / n).toInt(), (g / n).toInt(), (bl / n).toInt(), hsv)
            hsv[1] = max(hsv[1], 0.55f)
            hsv[2] = max(hsv[2], 0.9f)
            Color.HSVToColor(hsv)
        }
    } catch (_: Exception) {
        0
    }

    private fun accentOf(c: IslandContent): Int =
        if (themeOn && themeAlbum && c.kind == Kind.MEDIA && c.artColor != 0) c.artColor else c.accent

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
        val twoLines = c.kind == Kind.NOTIFICATION || c.kind == Kind.NAV || c.kind == Kind.LIVE
        textLayout = makeLayout(c.text, textPaint, wText, if (twoLines) 2 else 1)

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
        // jelly: saat melebar cepat ke bawah island sedikit menyempit lalu memantul (squash & stretch)
        val jv = (hS.velocity / dp(2600f)).coerceIn(-1f, 1f)
        val st = dragY.value
        val w = max(wS.value, 0f) * (1f - 0.035f * jv) + st * 0.35f
        val h = max(hS.value, 0f) + st * 0.55f
        if (handoff || vis < 0.01f || w < 1f || h < 1f) {
            islandRect.setEmpty()
            return
        }
        val cx = width / 2f + dragX.value
        val left = cx - w / 2f
        islandRect.set(left, 0f, left + w, h)
        val tsv = tS.value.coerceIn(0f, 1f)
        val r = min(h / 2f, dp(34f) + (max(U(80f), dp(34f)) - dp(34f)) * tsv)
        lastR = r

        canvas.save()
        if (wiggling()) {
            // goyang seperti menggeleng: sinus cepat yang meredam halus
            val t = wiggleT()
            if (t > 0f) canvas.translate(dp(5.5f) * exp(-t / 0.2f) * sin(2f * Math.PI.toFloat() * 7.5f * t), 0f)
        }
        canvas.scale(pX.value, pY.value, cx, 0f)
        drawHalo(canvas, left, 0f, w, h, r, vis)
        setA(bg, Color.BLACK, vis)
        setA(stroke, STROKE, vis)
        Squircle.build(islandPath, islandRect, r)
        drawSecondary(canvas, left, w, h, vis)
        canvas.drawPath(islandPath, bg)
        canvas.drawPath(islandPath, stroke)
        if (themeOn) drawThemeBorder(canvas, cx, w, h, r, vis)
        if (shimmering()) drawShimmer(canvas, w, r, vis)
        drawPrivacy(canvas, left, w, h, vis)
        canvas.clipRect(islandRect)

        val cc = cmpC
        if (cc != null) {
            val cw = compactWFor(cc)
            val gate = smooth(cw * 0.62f, cw * 0.96f, w)
            val base = cS.value.coerceIn(0f, 1f) * gate
            val sw = swapS.value.coerceIn(0f, 1f)
            val old = cmpOld
            if (old != null && sw < 0.99f) {
                // isi lama makin buram & memudar, isi baru muncul dari buram
                val ao = base * (1f - sw) * vis
                if (ao > 0.01f) blurred(0, canvas, dp(9f) * sw) { drawCompact(it, old, left, w, h, ao) }
            }
            val k = base * (if (old != null) sw else 1f)
            val a = k * vis
            if (a > 0.01f) blurred(1, canvas, dp(9f) * (1f - k)) { drawCompact(it, cc, left, w, h, a) }
        }

        val ec = expC
        if (ec != null) {
            val eh = expHFor(ec)
            val pe = (h - compactH) / max(eh - compactH, 1f)
            val a = eS.value.coerceIn(0f, 1f) * smooth(0.55f, 0.97f, pe) *
                aS.value.coerceIn(0f, 1f) * vis
            if (a > 0.01f && ec.kind == Kind.CHARGING && chargeFx) {
                canvas.save()
                Squircle.build(wavePath, islandRect, r)
                canvas.clipPath(wavePath)
                drawWave(canvas, left, left + w, h, ec.progress, a)
                canvas.restore()
            }
            if (a > 0.01f) {
                val pc = pe.coerceIn(0f, 1.05f)
                val s = min(0.88f + 0.12f * pc, (w - dp(6f)) / expWFor(ec)).coerceAtLeast(0.6f)
                canvas.save()
                canvas.translate(0f, -dp(6f) * (1f - min(pc, 1f)))
                canvas.scale(s, s, cx, 0f)
                // isi terbuka muncul dari buram jadi tajam (dan sebaliknya saat menutup / berganti)
                val k = a / max(vis, 0.01f)
                blurred(2, canvas, dp(12f) * (1f - k)) { drawExpanded(it, ec, cx, a) }
                canvas.restore()
            }
        }
        val ms = mascS.value
        if (ms > 0.01f && cmpC == null) {
            val gate = 1f - smooth(pillH * 1.08f, pillH * 1.7f, h)
            val idleGate = if (expC == null) 1f else 1f - eS.value.coerceIn(0f, 1f)
            val ma = ms.coerceIn(0f, 1f) * gate * idleGate * vis
            if (ma > 0.01f) drawMascot(canvas, cx, h, ma)
        }
        canvas.restore()
    }

    /**
     * Bayangan lembut di sekeliling island: beberapa lapis rounded-rect transparan yang menumpuk,
     * jadi makin dekat island makin gelap. Jauh lebih ringan daripada blur bayangan sungguhan,
     * dan ikut membesar/mengecil bersama spring island.
     */
    private fun drawHalo(canvas: Canvas, left: Float, top: Float, w: Float, h: Float, r: Float, vis: Float) {
        val grow = ((h - compactH) / dp(60f)).coerceIn(0f, 1f)
        val strength = shadow * vis * max(grow, 0.35f * cS.value.coerceIn(0f, 1f))
        if (strength < 0.01f) return
        setA(haloPaint, Color.BLACK, 0.11f * strength)
        val step = dp(3f)
        for (i in 1..HALO_LAYERS) {
            val g = step * i
            rect2.set(left - g, top, left + w + g, h + g)
            canvas.drawRoundRect(rect2, r + g, r + g, haloPaint)
        }
    }

    /** Tema: garis cahaya di pinggir island (putih / warna konten / pelangi). Tidak tampil di pill diam. */
    private fun drawThemeBorder(canvas: Canvas, cx: Float, w: Float, h: Float, r: Float, vis: Float) {
        val grow = ((w - pillW) / dp(40f)).coerceIn(0f, 1f)
        val k = vis * grow
        if (k < 0.01f) return
        val c = expPending ?: expC ?: cmpC
        if (themeStyle == 2) {
            shaderM.reset()
            shaderM.postRotate((SystemClock.uptimeMillis() % 6000L) * 0.06f)
            shaderM.postTranslate(cx, h / 2f)
            rainbowShader.setLocalMatrix(shaderM)
            glowPaint.shader = rainbowShader
            glowPaint.color = Color.WHITE
        } else {
            glowPaint.shader = null
            glowPaint.color = if (themeStyle == 1 && c != null) accentOf(c) else Color.WHITE
        }
        glowPaint.strokeWidth = dp(5f)
        glowPaint.alpha = (255 * 0.14f * k).toInt()
        canvas.drawPath(islandPath, glowPaint)
        glowPaint.strokeWidth = dp(1.6f)
        glowPaint.alpha = (255 * 0.8f * k).toInt()
        rect2.set(islandRect)
        rect2.inset(dp(0.8f), dp(0.8f))
        Squircle.build(pathB, rect2, max(r - dp(0.8f), 0f))
        canvas.drawPath(pathB, glowPaint)
    }

    /** Kilau: pita cahaya menyapu pinggiran island sekali saat ada isi baru. */
    private fun drawShimmer(canvas: Canvas, w: Float, r: Float, vis: Float) {
        val t = ((SystemClock.uptimeMillis() - shimmerAt) / SHIMMER_MS.toFloat()).coerceIn(0f, 1f)
        if (t <= 0f) return
        val e = t * t * (3f - 2f * t)
        val band = w * 0.4f
        val x = islandRect.left - band + (w + band * 2f) * e
        shaderM.reset()
        shaderM.postScale(band, 1f)
        shaderM.postTranslate(x, 0f)
        shimmerShader.setLocalMatrix(shaderM)
        shimmerPaint.shader = shimmerShader
        shimmerPaint.strokeWidth = dp(2.2f)
        shimmerPaint.alpha = (255 * vis * (1f - t * 0.3f)).toInt()
        rect2.set(islandRect)
        rect2.inset(dp(1.1f), dp(1.1f))
        Squircle.build(pathB, rect2, max(r - dp(1.1f), 0f))
        canvas.drawPath(pathB, shimmerPaint)
    }

    /** Gelombang hijau yang naik sesuai persen baterai (animasi charging). */
    private fun drawWave(canvas: Canvas, l0: Float, r0: Float, h: Float, progress: Float, a: Float) {
        val level = h * (1f - (0.12f + 0.88f * progress.coerceIn(0f, 1f)))
        val t = SystemClock.uptimeMillis() / 1000f
        for (layer in 0 until 2) {
            val amp = dp(if (layer == 0) 4f else 3f)
            val len = dp(if (layer == 0) 90f else 64f)
            val ph = t * (if (layer == 0) 2.6f else -2f) + layer * 1.7f
            wavePath2.reset()
            wavePath2.moveTo(l0, h)
            var x = l0
            while (x <= r0 + dp(8f)) {
                wavePath2.lineTo(x, level + amp * sin((x - l0) / len * 2f * Math.PI.toFloat() + ph))
                x += dp(8f)
            }
            wavePath2.lineTo(r0, h)
            wavePath2.close()
            setA(fill, C_GREEN, a * (if (layer == 0) 0.22f else 0.14f))
            canvas.drawPath(wavePath2, fill)
        }
    }

    private fun drawCompact(canvas: Canvas, c: IslandContent, left: Float, w: Float, h: Float, a: Float) {
        val cy = min(h, compactH) / 2f
        val base = dp(22f)
        val sz = base * (0.78f + 0.22f * a)
        drawIcon(canvas, c, false, left + dp(12f) + (base - sz) / 2f, cy - sz / 2f, sz, a)
        val right = left + w - dp(14f)
        when (c.kind) {
            Kind.MEDIA -> drawEq(canvas, right, cy, c.playing, a, accentOf(c))
            Kind.NAV -> sideText(canvas, c.compactLabel ?: c.title, right, cy, Color.WHITE, a)
            Kind.NET -> sideText(canvas, c.title, right, cy, c.accent, a)
            Kind.LIVE -> if (c.progress >= 0f) {
                drawRing(canvas, right - dp(9f), cy, dp(8f), c.progress, c.accent, a)
            } else {
                setA(fill, c.accent, a * 0.3f)
                canvas.drawCircle(right - dp(6f), cy, dp(6.5f), fill)
                setA(fill, c.accent, a)
                canvas.drawCircle(right - dp(6f), cy, dp(3.8f), fill)
            }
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
        if (c.kind == Kind.RINGER) {
            actionCount = 0
            drawRinger(canvas, c, cx, a)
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
            Kind.DEVICE -> if (c.progress >= 0f) drawRing(canvas, r0 - pad - dp(17f), pad + isz / 2f, dp(15f), c.progress, c.accent, a)
            Kind.PROGRESS -> drawBar(canvas, l0 + pad, r0 - pad, pad + isz + dp(12f), dp(6f), c.progress, c.accent, a)
            Kind.LIVE -> if (c.progress >= 0f) drawBar(canvas, l0 + pad, r0 - pad, pad + isz + dp(30f), dp(6f), c.progress, c.accent, a)
            Kind.TIMER, Kind.CALL -> if (c.chronoBase > 0L) {
                setA(bigPaint, c.accent, a)
                canvas.drawText(chronoText(c), r0 - pad, pad + isz / 2f + bigPaint.textSize * 0.36f, bigPaint)
            }
            else -> {}
        }
        actionCount = 0
        if (hasActionRow(c)) drawActions(canvas, c, l0, r0, baseHFor(c) - dp(2f), a)
    }

    /** Pill mode dering: lonceng (berdering) / getar / lonceng dicoret di kiri, nama mode di kanan. */
    private fun drawRinger(canvas: Canvas, c: IslandContent, cx: Float, a: Float) {
        val w = ringerW
        val l0 = cx - w / 2f
        val cy = baseHFor(c) / 2f
        val r = dp(15f)
        val icx = l0 + dp(7f) + r
        val col = when (c.variant) {
            2 -> C_RED
            1 -> C_ORANGE
            else -> Color.rgb(72, 72, 78)
        }
        setA(fill, col, a)
        canvas.drawCircle(icx, cy, r, fill)

        val size = dp(19f)
        val t = wiggleT()
        val ang = if (wiggling() && t > 0f) 26f * exp(-t / 0.28f) * sin(2f * Math.PI.toFloat() * 6f * t) else 0f
        setA(iconPaint, Color.WHITE, a)
        setA(iconFill, Color.WHITE, a)
        canvas.save()
        canvas.rotate(ang, icx, cy - size * 0.38f) // berayun dari gantungan lonceng
        drawLineIcon(canvas, if (c.variant == 1) 5 else 3, icx, cy, size)
        canvas.restore()
        if (c.variant == 2) {
            val d = size * 0.44f
            iconPaint.strokeWidth = dp(3.6f)
            setA(iconPaint, col, a)
            canvas.drawLine(icx - d, cy - d, icx + d, cy + d, iconPaint)
            iconPaint.strokeWidth = dp(1.8f)
            setA(iconPaint, Color.WHITE, a)
            canvas.drawLine(icx - d, cy - d, icx + d, cy + d, iconPaint)
        }
        setA(sidePaint, if (c.variant == 0) Color.WHITE else col, a)
        canvas.drawText(c.title, l0 + w - dp(16f), cy + sidePaint.textSize * 0.35f, sidePaint)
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

    private fun drawEq(canvas: Canvas, rightX: Float, cy: Float, playing: Boolean, a: Float, color: Int = C_GREEN) {
        val bw = dp(3f)
        val gap = dp(2.5f)
        setA(fill, color, a)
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
            drawBar(canvas, barL, barR, barY, dp(4f), pos.toFloat() / dur, if (themeOn && themeAlbum && c.artColor != 0) c.artColor else Color.WHITE, a * 0.9f)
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
    //  Panel (island diketuk saat tidak dipakai / saat musik jalan)
    //  Layout = desain 1500 x 405 px, diskalakan dengan U(). Halaman 2 (geser ke kiri):
    //  aplikasi favorit, Recent, Pengaturan, timer cepat.
    // =====================================================================================

    private fun U(v: Float) = v * uPx

    private fun panelTop() = 0f

    private fun panelH() = panelTop() + U(405f)

    private fun expWFor(c: IslandContent?) = when (c?.kind) {
        Kind.PANEL -> panelW
        Kind.RINGER -> ringerW
        else -> expW
    }

    private fun blend(c1: Int, c2: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun ch(a: Int, b: Int) = (a + (b - a) * k).toInt()
        return Color.argb(
            ch(Color.alpha(c1), Color.alpha(c2)), ch(Color.red(c1), Color.red(c2)),
            ch(Color.green(c1), Color.green(c2)), ch(Color.blue(c1), Color.blue(c2)),
        )
    }

    /** Ukuran teks, shader tombol, dsb. dihitung ulang saat lebar layar berubah. */
    private fun layoutPanel(sw: Float) {
        panelW = min(sw - dp(32f), dp(720f))
        uPx = panelW / 1500f
        clockPaint.textSize = U(92f)
        datePaint.textSize = U(34f)
        pctPaint.textSize = U(34f)
        mTitlePaint.textSize = U(30f)
        mArtistPaint.textSize = U(26f)
        labelPaint.textSize = U(28f)
        chipPaint.textSize = U(27f)
        bigTimerPaint.textSize = U(70f)
        divPaint.strokeWidth = max(dp(1f), U(2f))
        cardStroke.strokeWidth = max(dp(1f), U(2f))
        btnStroke.strokeWidth = max(dp(1f), U(2.5f))

        val bw = U(138f)
        val bh = U(132f)
        btnBaseSh = LinearGradient(
            0f, 0f, 0f, bh, intArrayOf(Color.rgb(46, 46, 49), Color.rgb(24, 24, 27), Color.rgb(13, 13, 15)),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
        btnActSh = LinearGradient(
            0f, 0f, 0f, bh, intArrayOf(Color.rgb(100, 100, 105), Color.rgb(58, 58, 62), Color.rgb(42, 42, 46)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        btnBloomSh = RadialGradient(
            bw / 2f, bh * 1.04f, bw * 0.62f,
            intArrayOf(Color.argb(190, 255, 255, 255), Color.argb(60, 255, 255, 255), Color.TRANSPARENT),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
        )
        btnRimSh = LinearGradient(
            0f, 0f, 0f, bh, intArrayOf(Color.argb(95, 255, 255, 255), Color.argb(26, 255, 255, 255), Color.argb(46, 255, 255, 255)),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
        btnRimActSh = LinearGradient(
            0f, 0f, 0f, bh, intArrayOf(Color.argb(180, 255, 255, 255), Color.argb(70, 255, 255, 255), Color.argb(215, 255, 255, 255)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        bmpCache.clear()
        artKey = "\u0000"
        panel?.let { preparePanelBitmaps(it) }
        layoutPanelText()
    }

    fun setPanel(p: PanelState, resetPage: Boolean = false) {
        panel = p
        btnS[0].target = if (p.torch) 1f else 0f
        btnS[3].target = if (p.ringer != 0) 1f else 0f
        if (resetPage) {
            pageS.snap(0f)
            for (i in 0 until 5) {
                momentary[i] = false
                if (i == 1 || i == 2 || i == 4) btnS[i].target = 0f
                btnS[i].snap(btnS[i].target)
                popS[i].snap(1f)
            }
        }
        preparePanelBitmaps(p)
        pctStr = "${p.battery}%"
        alarmStr = p.alarm ?: "--:--"
        layoutPanelText()
        invalidate()
        if (mode == Mode.EXPANDED) {
            notifiedSettled = false
            kick()
        }
    }

    private fun preparePanelBitmaps(p: PanelState) {
        val favSize = U(96f).toInt()
        for (f in p.favs) {
            val k = "fav:" + f.pkg
            if (!bmpCache.containsKey(k)) bmpCache[k] = f.icon?.let { roundIcon(it, favSize, 0.24f) }
        }
        val m = p.media
        val last = p.music
        val key = m?.key ?: last?.key ?: ""
        if (key != artKey) {
            artKey = key
            val size = U(160f).toInt()
            val lastArt = last?.art
            artBmp = when {
                m != null -> m.icon?.let { roundIcon(it, size, 0.15f) }
                lastArt != null -> roundIcon(BitmapDrawable(resources, lastArt), size, 0.15f)
                else -> null
            }
        }
    }

    private var agendaLines: List<Pair<String, String>> = emptyList()
    private var countdownName = ""
    private val hhmm = SimpleDateFormat("HH:mm", Locale.US)

    private fun layoutPanelText() {
        val p = panel ?: return
        agendaLines = p.agenda.take(3).map {
            (if (it.allDay) "Seharian" else hhmm.format(Date(it.begin))) to
                TextUtils.ellipsize(it.title, mArtistPaint, U(830f - 260f), TextUtils.TruncateAt.END).toString()
        }
        countdownName = p.countdown?.let { TextUtils.ellipsize(it.name, mArtistPaint, U(500f), TextUtils.TruncateAt.END).toString() } ?: ""
        val m = p.media
        val last = p.music
        val t = m?.title ?: last?.title ?: "Belum ada musik"
        val ar = m?.text ?: last?.artist ?: "Putar lagu dari aplikasi apa pun"
        musicTitle = TextUtils.ellipsize(t, mTitlePaint, U(1370f - 1107f), TextUtils.TruncateAt.END).toString()
        musicArtist = TextUtils.ellipsize(ar, mArtistPaint, U(1440f - 1107f), TextUtils.TruncateAt.END).toString()
    }

    private fun addHit(l: Float, t: Float, r: Float, b: Float, code: Int) {
        if (panelCount >= panelHits.size) return
        panelHits[panelCount].set(l, t, r, b)
        panelCodes[panelCount] = code
        panelCount++
    }

    private fun updateClock() {
        val now = System.currentTimeMillis()
        val minute = now / 60_000L
        if (minute != clockMin) {
            clockMin = minute
            val d = Date(now)
            clockStr = clockFmt.format(d)
            dateStr = dateFmt.format(d)
        }
    }

    private fun drawPanel(canvas: Canvas, cx: Float, a: Float) {
        val p = panel ?: return
        panelCount = 0
        panelSeek.setEmpty()
        updateClock()
        val top = panelTop()
        val off = -pageS.value * panelW
        val bl = cx - panelW / 2f
        for (i in 0 until PAGES) {
            val ox = bl + off + i * panelW
            if (ox > bl - panelW + 1f && ox < bl + panelW - 1f) {
                when (i) {
                    0 -> drawPage0(canvas, p, ox, top, a)
                    1 -> drawPage1(canvas, p, ox, top, a)
                    else -> drawPage2(canvas, p, ox, top, a)
                }
            }
        }
        // indikator halaman
        val dy = top + U(385f)
        for (i in 0 until PAGES) {
            val near = (1f - abs(pageS.value - i)).coerceIn(0f, 1f)
            setA(fill, Color.WHITE, a * (0.3f + 0.55f * near))
            canvas.drawCircle(cx + (i - (PAGES - 1) / 2f) * U(22f), dy, U(5f), fill)
        }
    }

    private fun drawPage0(canvas: Canvas, p: PanelState, ox: Float, oy: Float, a: Float) {
        fun x(v: Float) = ox + U(v)
        fun y(v: Float) = oy + U(v)

        // jam & tanggal
        setA(clockPaint, Color.WHITE, a)
        canvas.drawText(clockStr, x(92f), y(130f), clockPaint)
        setA(datePaint, C_GRAY, a)
        canvas.drawText(dateStr, x(92f), y(177f), datePaint)
        addHit(x(80f), y(40f), x(455f), y(195f), PanelCode.CLOCK)

        // pemisah tipis
        setA(divPaint, Color.WHITE, a * 0.18f)
        canvas.drawLine(x(473f), y(78f), x(473f), y(152f), divPaint)
        canvas.drawLine(x(673f), y(78f), x(673f), y(152f), divPaint)

        // baterai
        drawBatteryIcon(canvas, x(516f), y(92f), U(30f), U(46f), p, a)
        setA(pctPaint, Color.WHITE, a)
        canvas.drawText(pctStr, x(566f), y(128f), pctPaint)

        // alarm berikutnya
        glyphPaint.textSize = U(40f)
        setA(glyphPaint, Color.WHITE, a)
        canvas.drawText("⏰", x(729f), y(115f) + glyphPaint.textSize * 0.36f, glyphPaint)
        setA(pctPaint, if (p.alarm != null) Color.WHITE else C_GRAY, a)
        canvas.drawText(alarmStr, x(764f), y(128f), pctPaint)
        addHit(x(690f), y(70f), x(870f), y(160f), PanelCode.CLOCK)

        // 5 tombol kaca
        for (i in 0 until 5) {
            val l = x(63f + i * 159f)
            val t = y(220f)
            val enabled = when (i) {
                0 -> p.hasTorch
                1, 2 -> p.canGlobal
                else -> true
            }
            glassButton(canvas, i, l, t, enabled, p.ringer, a)
            val code = when (i) {
                0 -> PanelCode.TORCH
                1 -> PanelCode.SHOT
                2 -> PanelCode.LOCK
                3 -> PanelCode.RINGER
                else -> PanelCode.CALENDAR
            }
            addHit(l - U(8f), t - U(8f), l + U(146f), t + U(140f), code)
        }

        drawMusicCard(canvas, p, ox, oy, a)
    }

    /** Tombol kaca dengan transisi halus belum aktif -> aktif (latar, cahaya bawah, pinggiran, ikon). */
    private fun glassButton(canvas: Canvas, i: Int, l: Float, t: Float, enabled: Boolean, ringer: Int, a: Float) {
        val w = U(138f)
        val h = U(132f)
        val r = U(32f)
        val p = btnS[i].value.coerceIn(0f, 1f)
        val pop = popS[i].value
        val ea = a * (if (enabled) 1f else 0.4f)
        val al = (255 * ea.coerceIn(0f, 1f)).toInt()
        canvas.save()
        canvas.translate(l + w / 2f, t + h / 2f)
        canvas.scale(pop, pop)
        canvas.translate(-w / 2f, -h / 2f)
        rectU.set(0f, 0f, w, h)
        btnFill.shader = btnBaseSh
        btnFill.alpha = al
        canvas.drawRoundRect(rectU, r, r, btnFill)
        if (p > 0.01f) {
            btnFill.shader = btnActSh
            btnFill.alpha = (al * p).toInt()
            canvas.drawRoundRect(rectU, r, r, btnFill)
            btnFill.shader = btnBloomSh
            canvas.drawRoundRect(rectU, r, r, btnFill)
        }
        rectU.inset(btnStroke.strokeWidth / 2f, btnStroke.strokeWidth / 2f)
        btnStroke.shader = btnRimSh
        btnStroke.alpha = (al * (1f - p)).toInt()
        canvas.drawRoundRect(rectU, r, r, btnStroke)
        if (p > 0.01f) {
            btnStroke.shader = btnRimActSh
            btnStroke.alpha = (al * p).toInt()
            canvas.drawRoundRect(rectU, r, r, btnStroke)
        }

        val size = U(70f)
        val cx = w / 2f
        val cy = h / 2f
        when (i) {
            2 -> drawLockMorph(canvas, cx, cy, size, p, ea)
            4 -> {
                setA(iconPaint, Color.WHITE, ea)
                setA(iconFill, Color.WHITE, ea)
                drawLineIcon(canvas, 4, cx, cy, size)
            }
            else -> {
                // ikon garis memudar keluar, ikon penuh muncul sambil sedikit membesar
                if (p < 0.99f) {
                    setA(iconPaint, Color.WHITE, ea * (1f - p))
                    setA(iconFill, Color.WHITE, ea * (1f - p))
                    drawLineIcon(canvas, i, cx, cy, size * (1f - 0.08f * p))
                }
                if (p > 0.01f) {
                    val type = if (i == 3) (if (ringer == 1) 5 else 6) else i
                    drawFilledIcon(canvas, type, cx, cy, size * (0.86f + 0.14f * p), ea * p)
                }
            }
        }
        canvas.restore()
    }

    /** Gembok: belum aktif = terkunci garis; aktif = terbuka dan terisi. Shackle terangkat & kaki kanan terlepas. */
    // ---- serah terima ke layar obrolan: island "berubah" jadi kotak obrolan
    private var handoff = false
    private var lastR = 0f

    /** Island disembunyikan seketika karena digantikan kotak obrolan yang bentuknya sama persis. */
    fun setHandoff(on: Boolean) {
        handoff = on
        notifiedSettled = false
        invalidate()
        kick()
    }

    /** Bentuk island saat ini: lebar, tinggi, radius (px). */
    fun shapeNow(): FloatArray = floatArrayOf(max(wS.value, 1f), max(hS.value, 1f), if (lastR > 0f) lastR else hS.value / 2f)

    /** Bentuk yang sedang dituju island (dipakai saat obrolan menutup kembali ke island). */
    fun restShape(): FloatArray {
        val h = max(hS.target, 1f)
        return floatArrayOf(max(wS.target, 1f), h, min(h / 2f, dp(34f)))
    }

    /** Faktor kecepatan animasi dari pengaturan. */
    fun speedFactor(): Float = speed

    // =====================================================================================
    //  Detail ala iOS: aktivitas kedua, titik privasi, blur isi
    // =====================================================================================

    /** Aktivitas kedua (null = tidak ada). Tampil sebagai bulatan kecil di kanan island. */
    fun setSecondary(c: IslandContent?) {
        if (c != null) {
            if (secC?.key != c.key) prepare(c)
            secC = c
        }
        secWanted = c != null
        secS.target = if (secWanted && mode == Mode.COMPACT && !hiddenNow()) 1f else 0f
        notifiedSettled = false
        kick()
    }

    /** Lebar tambahan (satu sisi) yang dipakai bulatan aktivitas kedua. */
    fun secondaryExtra(): Float = dp(7f) + compactH

    /** Titik privasi: hijau saat kamera dipakai, oranye saat mikrofon dipakai. */
    fun setPrivacy(cam: Boolean, mic: Boolean) {
        if (cam || mic) privColor = if (cam) Color.rgb(52, 199, 89) else Color.rgb(255, 149, 0)
        privS.target = if (cam || mic) 1f else 0f
        notifiedSettled = false
        kick()
    }

    private fun drawSecondary(canvas: Canvas, left: Float, w: Float, h: Float, vis: Float) {
        val sc = secC ?: return
        val s = secS.value
        if (s < 0.01f) {
            secRect.setEmpty()
            return
        }
        val ch = compactH
        val sc1 = s.coerceIn(0f, 1f)
        val r1 = min(h, ch) / 2f
        val c1x = left + w - r1
        val c1y = r1
        val r2 = ch / 2f * (0.42f + 0.58f * sc1)
        val c2x = (left + w - ch / 2f) + (dp(7f) + ch) * s
        val c2y = ch / 2f
        // jembatan cairan antara island & bulatan (metaball)
        if (metaball(gooPath, c1x, c1y, r1, c2x, c2y, r2)) canvas.drawPath(gooPath, bg)
        canvas.drawCircle(c2x, c2y, r2, bg)
        if (sc1 > 0.9f) {
            val sa = stroke.alpha
            stroke.alpha = (sa * (sc1 - 0.9f) * 10f).toInt()
            canvas.drawCircle(c2x, c2y, r2, stroke)
            stroke.alpha = sa
        }
        val ca = smooth(0.6f, 1f, s) * vis
        if (ca > 0.01f) {
            val sz = r2 * 1.25f
            blurred(3, canvas, dp(6f) * (1f - smooth(0.6f, 1f, s))) {
                drawIcon(it, sc, false, c2x - sz / 2f, c2y - sz / 2f, sz, ca)
            }
        }
        secRect.set(c2x - r2 - dp(6f), 0f, c2x + r2 + dp(6f), ch + dp(6f))
    }

    private fun drawPrivacy(canvas: Canvas, left: Float, w: Float, h: Float, vis: Float) {
        val p = privS.value
        if (p < 0.01f) return
        val ch = compactH
        val shown = 1f - smooth(ch * 1.25f, ch * 1.9f, h) // disembunyikan saat island terbuka besar
        val a = p.coerceIn(0f, 1f) * shown * vis
        if (a < 0.01f) return
        val inside = cmpC == null && secC == null && h < ch * 1.2f
        val x = if (inside) {
            left + w - h / 2f
        } else {
            left + w + dp(10f) + (if (secC != null) secS.value.coerceIn(0f, 1f) * secondaryExtra() else 0f)
        }
        val y = min(h, ch) / 2f
        val rr = dp(3.3f) * p.coerceIn(0f, 1.25f)
        setA(privPaint, privColor, a * 0.28f)
        canvas.drawCircle(x, y, rr * 2.1f, privPaint)
        setA(privPaint, privColor, a)
        canvas.drawCircle(x, y, rr, privPaint)
    }

    /**
     * Bentuk "tetesan" yang menyambung dua lingkaran (metaball), dari tulisan Hiroyuki Sato.
     * false kalau lingkarannya sudah terlalu jauh / saling menutupi.
     */
    private fun metaball(p: Path, x1: Float, y1: Float, r1: Float, x2: Float, y2: Float, r2: Float): Boolean {
        val v = 0.5f
        val handle = 2.4f
        val d = hypot(x2 - x1, y2 - y1)
        if (r1 <= 0f || r2 <= 0f || d > r1 + r2 * 2.5f || d <= abs(r1 - r2)) return false
        val pi = Math.PI.toFloat()
        val u1 = if (d < r1 + r2) acos(((r1 * r1 + d * d - r2 * r2) / (2f * r1 * d)).coerceIn(-1f, 1f)) else 0f
        val u2 = if (d < r1 + r2) acos(((r2 * r2 + d * d - r1 * r1) / (2f * r2 * d)).coerceIn(-1f, 1f)) else 0f
        val ab = atan2(y2 - y1, x2 - x1)
        val spread = acos(((r1 - r2) / d).coerceIn(-1f, 1f))
        val a1 = ab + u1 + (spread - u1) * v
        val a2 = ab - u1 - (spread - u1) * v
        val a3 = ab + pi - u2 - (pi - u2 - spread) * v
        val a4 = ab - pi + u2 + (pi - u2 - spread) * v
        val p1x = x1 + r1 * cos(a1); val p1y = y1 + r1 * sin(a1)
        val p2x = x1 + r1 * cos(a2); val p2y = y1 + r1 * sin(a2)
        val p3x = x2 + r2 * cos(a3); val p3y = y2 + r2 * sin(a3)
        val p4x = x2 + r2 * cos(a4); val p4y = y2 + r2 * sin(a4)
        val total = r1 + r2
        val d2 = min(v * handle, hypot(p3x - p1x, p3y - p1y) / total) * min(1f, d * 2f / total)
        val h1 = r1 * d2
        val h2 = r2 * d2
        p.reset()
        p.moveTo(p1x, p1y)
        p.cubicTo(
            p1x + h1 * cos(a1 - pi / 2f), p1y + h1 * sin(a1 - pi / 2f),
            p3x + h2 * cos(a3 + pi / 2f), p3y + h2 * sin(a3 + pi / 2f),
            p3x, p3y,
        )
        p.lineTo(p4x, p4y)
        p.cubicTo(
            p4x + h2 * cos(a4 - pi / 2f), p4y + h2 * sin(a4 - pi / 2f),
            p2x + h1 * cos(a2 + pi / 2f), p2y + h1 * sin(a2 + pi / 2f),
            p2x, p2y,
        )
        p.close()
        return true
    }

    /** Gambar lewat lapisan yang diburamkan (Android 12+). Tanpa dukungan: gambar biasa. */
    private fun blurred(slot: Int, canvas: Canvas, radius: Float, draw: (Canvas) -> Unit) {
        if (!blurFx || radius < 0.6f || Build.VERSION.SDK_INT < 31 || !canvas.isHardwareAccelerated || width <= 0 || height <= 0) {
            draw(canvas)
            return
        }
        blurredApi31(slot, canvas, radius, draw)
    }

    @android.annotation.TargetApi(31)
    private fun blurredApi31(slot: Int, canvas: Canvas, radius: Float, draw: (Canvas) -> Unit) {
        val node = (blurNodes[slot] as? android.graphics.RenderNode)
            ?: android.graphics.RenderNode("islandBlur$slot").also { blurNodes[slot] = it }
        node.setPosition(0, 0, width, height)
        val rc = node.beginRecording(width, height)
        try {
            draw(rc)
        } finally {
            node.endRecording()
        }
        node.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.DECAL))
        canvas.drawRenderNode(node)
    }

    /** Cincin persen (baterai earphone), seperti cincin baterai AirPods di iPhone. */
    private fun drawRing(canvas: Canvas, cx: Float, cy: Float, r: Float, p: Float, color: Int, a: Float) {
        privPaint.style = Paint.Style.STROKE
        privPaint.strokeWidth = dp(3.5f)
        privPaint.strokeCap = Paint.Cap.ROUND
        setA(privPaint, Color.rgb(58, 58, 62), a)
        canvas.drawCircle(cx, cy, r, privPaint)
        setA(privPaint, color, a)
        rectB.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(rectB, -90f, 360f * p.coerceIn(0f, 1f), false, privPaint)
        privPaint.style = Paint.Style.FILL
    }

    /** Nyalakan / matikan maskot mata di pill. */
    fun setMascot(on: Boolean, animate: Boolean = true) {
        mascotOn = on
        mascS.target = if (on) 1f else 0f
        if (!animate) mascS.snap(mascS.target)
        removeCallbacks(mascotTick)
        if (on) postDelayed(mascotTick, 1600L)
        notifiedSettled = false
        kick()
    }

    /** Bangun dari tidur: mata membuka pelan lalu senyum. */
    fun mascotWake() {
        sleepS.snap(1f)
        setMascot(true)
        sleepS.target = 0f
        postDelayed({ mascotMood(1, 1800L) }, 450L)
    }

    /** Mata menutup pelan (tidur), lalu maskot menghilang. */
    fun mascotSleep(then: (() -> Unit)? = null) {
        happyS.target = 0f
        wowS.target = 0f
        lookS.target = 0f
        sleepS.target = 1f
        notifiedSettled = false
        kick()
        postDelayed({
            setMascot(false)
            postDelayed({ sleepS.snap(0f) }, 900L)
            then?.invoke()
        }, 1500L)
    }

    /** Ekspresi sesaat: 1 senang, 2 kaget, 0 normal. */
    fun mascotMood(mood: Int, ms: Long = 2200L) {
        if (!mascotOn) return
        happyS.target = if (mood == 1) 1f else 0f
        wowS.target = if (mood == 2) 1f else 0f
        removeCallbacks(moodReset)
        if (mood != 0) postDelayed(moodReset, ms)
        notifiedSettled = false
        kick()
    }

    private fun blink() {
        blinkS.target = 0f
        removeCallbacks(blinkOpen)
        postDelayed(blinkOpen, 95L)
        notifiedSettled = false
        kick()
    }

    /** Gambar mata maskot di tengah pill. */
    private fun drawMascot(canvas: Canvas, cx: Float, h: Float, a: Float) {
        val eh0 = h * 0.42f
        val ew = h * 0.2f
        val gap = h * 0.36f
        val look = lookS.value * h * 0.18f
        val wow = wowS.value.coerceIn(-0.2f, 1.3f)
        val happy = happyS.value.coerceIn(0f, 1f)
        val sleep = sleepS.value.coerceIn(0f, 1f)
        val open = blinkS.value.coerceIn(0f, 1f) * (1f - sleep)
        val ey = h / 2f
        for (side in intArrayOf(-1, 1)) {
            val ex = cx + side * gap * (1f + 0.12f * wow) + look
            val w = ew * (1f + 0.4f * wow)
            val hh = max(eh0 * (1f + 0.25f * wow) * open, w * 0.5f)
            if (happy < 0.99f) {
                setA(eyePaint, Color.WHITE, a * (1f - happy))
                eyeRect.set(ex - w / 2f, ey - hh / 2f, ex + w / 2f, ey + hh / 2f)
                canvas.drawRoundRect(eyeRect, w / 2f, w / 2f, eyePaint)
            }
            if (happy > 0.01f) {
                eyeLine.strokeWidth = ew * 0.62f
                setA(eyeLine, Color.WHITE, a * happy)
                val lift = eh0 * 0.42f * happy
                eyePath.reset()
                eyePath.moveTo(ex - ew * 1.05f, ey + eh0 * 0.16f)
                eyePath.quadTo(ex, ey + eh0 * 0.16f - lift * 2f, ex + ew * 1.05f, ey + eh0 * 0.16f)
                canvas.drawPath(eyePath, eyeLine)
                // pipi merona
                setA(eyePaint, Color.rgb(255, 110, 150), a * happy * 0.55f)
                canvas.drawCircle(ex + side * ew * 1.5f, ey + eh0 * 0.62f, ew * 0.5f, eyePaint)
            }
        }
    }

    /** Umpan balik langsung saat tombol diketuk: pop kenyal + pindah ke tampilan aktif. */
    private fun pressButton(i: Int) {
        popS[i].value = 0.9f
        popS[i].velocity = 0f
        if (i == 0 || i == 3) {
            btnS[i].target = if (btnS[i].target > 0.5f) 0f else 1f // langsung terasa, dikoreksi status asli setelahnya
        } else {
            momentary[i] = true
            btnS[i].target = 1f
            removeCallbacks(releaseMomentary)
            postDelayed(releaseMomentary, 700L)
        }
        notifiedSettled = false
        kick()
    }

    private fun drawLockMorph(canvas: Canvas, cx: Float, cy: Float, size: Float, p: Float, a: Float) {
        canvas.save()
        canvas.translate(cx - size / 2f, cy - size / 2f)
        canvas.scale(size / 24f, size / 24f)
        iconPaint.strokeWidth = 1.7f
        val lift = 2.2f * p
        setA(iconPaint, Color.WHITE, a)
        ip.reset()
        ip.moveTo(7.6f, 11f)
        ip.lineTo(7.6f, 7.7f - lift)
        ip.arcTo(7.6f, 3.3f - lift, 16.4f, 12.1f - lift, 180f, 180f, false)
        ip.lineTo(16.4f, 11f + (9.7f - lift - 11f) * p)
        canvas.drawPath(ip, iconPaint)
        rectU.set(5f, 11f, 19f, 21.6f)
        if (p < 0.99f) {
            setA(iconPaint, Color.WHITE, a * (1f - p))
            canvas.drawRoundRect(rectU, 2.6f, 2.6f, iconPaint)
        }
        if (p > 0.01f) {
            setA(iconFill, Color.WHITE, a * p)
            canvas.drawRoundRect(rectU, 2.6f, 2.6f, iconFill)
        }
        // lubang kunci: putih di gembok garis, gelap di gembok penuh
        val keyCol = blend(Color.WHITE, Color.rgb(20, 20, 22), p)
        setA(iconFill, keyCol, a)
        canvas.drawCircle(12f, 15.3f, 1.15f, iconFill)
        setA(iconPaint, keyCol, a)
        canvas.drawLine(12f, 15.6f, 12f, 18.1f, iconPaint)
        canvas.restore()
    }

    /** Ikon penuh (aktif). 0 senter, 1 kamera, 5 getar, 6 lonceng senyap (dicoret). */
    private fun drawFilledIcon(canvas: Canvas, type: Int, cx: Float, cy: Float, size: Float, a: Float) {
        canvas.save()
        canvas.translate(cx - size / 2f, cy - size / 2f)
        canvas.scale(size / 24f, size / 24f)
        iconPaint.strokeWidth = 1.7f
        setA(iconFill, Color.WHITE, a)
        setA(iconPaint, Color.WHITE, a)
        val dark = Color.rgb(22, 22, 24)
        when (type) {
            0 -> { // senter menyala
                canvas.drawLine(8f, 3.2f, 16f, 3.2f, iconPaint)
                ip.reset()
                ip.moveTo(7.6f, 5.6f); ip.lineTo(16.4f, 5.6f); ip.lineTo(15f, 10.4f); ip.lineTo(9f, 10.4f); ip.close()
                canvas.drawPath(ip, iconFill)
                rectU.set(9f, 10.4f, 15f, 22f)
                canvas.drawRoundRect(rectU, 1.8f, 1.8f, iconFill)
                setA(iconPaint, dark, a)
                canvas.drawLine(12f, 14f, 12f, 16.4f, iconPaint)
            }
            1 -> { // kamera
                rectU.set(2.6f, 7f, 21.4f, 19.6f)
                canvas.drawRoundRect(rectU, 3f, 3f, iconFill)
                ip.reset()
                ip.moveTo(7.6f, 7.4f); ip.lineTo(9.4f, 4.5f); ip.lineTo(14.6f, 4.5f); ip.lineTo(16.4f, 7.4f); ip.close()
                canvas.drawPath(ip, iconFill)
                setA(iconPaint, dark, a)
                iconPaint.strokeWidth = 1.9f
                canvas.drawCircle(12f, 13.2f, 3.6f, iconPaint)
                setA(iconFill, dark, a)
                canvas.drawCircle(18.1f, 9.7f, 0.8f, iconFill)
            }
            5 -> { // getar
                rectU.set(8f, 3.5f, 16f, 20.5f)
                canvas.drawRoundRect(rectU, 2f, 2f, iconFill)
                canvas.drawLine(4.6f, 8f, 4.6f, 16f, iconPaint)
                canvas.drawLine(19.4f, 8f, 19.4f, 16f, iconPaint)
                canvas.drawLine(1.8f, 10f, 1.8f, 14f, iconPaint)
                canvas.drawLine(22.2f, 10f, 22.2f, 14f, iconPaint)
            }
            else -> { // lonceng penuh, dicoret = senyap
                ip.reset()
                ip.moveTo(6f, 16.4f)
                ip.lineTo(6f, 11f)
                ip.cubicTo(6f, 7.4f, 8.6f, 5f, 12f, 5f)
                ip.cubicTo(15.4f, 5f, 18f, 7.4f, 18f, 11f)
                ip.lineTo(18f, 16.4f)
                ip.lineTo(19.6f, 18f)
                ip.lineTo(4.4f, 18f)
                ip.close()
                canvas.drawPath(ip, iconFill)
                ip.reset()
                ip.arcTo(9.8f, 16f, 14.2f, 21.4f, 0f, 180f, true)
                ip.close()
                canvas.drawPath(ip, iconFill)
                canvas.drawCircle(12f, 3.7f, 1.25f, iconFill)
                if (type == 6) {
                    iconPaint.strokeWidth = 2.6f
                    setA(iconPaint, dark, a)
                    canvas.drawLine(4.5f, 3.6f, 19.5f, 20.6f, iconPaint)
                    iconPaint.strokeWidth = 1.5f
                    setA(iconPaint, Color.WHITE, a)
                    canvas.drawLine(3.4f, 4.6f, 18.4f, 21.6f, iconPaint)
                }
            }
        }
        canvas.restore()
    }

    /** Ikon garis 24x24 (gaya sama dengan ikon dari desain). 0 senter, 1 kamera, 2 gembok, 3 lonceng, 4 kalender, 5 getar. */
    private fun drawLineIcon(canvas: Canvas, type: Int, cx: Float, cy: Float, size: Float) {
        canvas.save()
        canvas.translate(cx - size / 2f, cy - size / 2f)
        canvas.scale(size / 24f, size / 24f)
        iconPaint.strokeWidth = 1.7f
        val fillA = iconFill.alpha
        when (type) {
            0 -> { // senter
                canvas.drawLine(8f, 3.2f, 16f, 3.2f, iconPaint)
                ip.reset()
                ip.moveTo(7.6f, 5.6f); ip.lineTo(16.4f, 5.6f); ip.lineTo(15f, 10.4f); ip.lineTo(9f, 10.4f); ip.close()
                canvas.drawPath(ip, iconPaint)
                rectU.set(9f, 10.4f, 15f, 22f)
                canvas.drawRoundRect(rectU, 1.8f, 1.8f, iconPaint)
                canvas.drawLine(12f, 14f, 12f, 16.4f, iconPaint)
            }
            1 -> { // kamera
                rectU.set(2.6f, 7f, 21.4f, 19.6f)
                canvas.drawRoundRect(rectU, 3f, 3f, iconPaint)
                ip.reset()
                ip.moveTo(8f, 7f); ip.lineTo(9.6f, 4.5f); ip.lineTo(14.4f, 4.5f); ip.lineTo(16f, 7f)
                canvas.drawPath(ip, iconPaint)
                canvas.drawCircle(12f, 13.2f, 3.6f, iconPaint)
                canvas.drawCircle(18.1f, 9.7f, 0.75f, iconFill)
            }
            2 -> { // gembok
                ip.reset()
                ip.moveTo(7.6f, 11f)
                ip.lineTo(7.6f, 7.7f)
                ip.arcTo(7.6f, 3.3f, 16.4f, 12.1f, 180f, 180f, false)
                ip.lineTo(16.4f, 11f)
                canvas.drawPath(ip, iconPaint)
                rectU.set(5f, 11f, 19f, 21.6f)
                canvas.drawRoundRect(rectU, 2.6f, 2.6f, iconPaint)
                canvas.drawCircle(12f, 15.3f, 1.15f, iconFill)
                canvas.drawLine(12f, 15.6f, 12f, 18.1f, iconPaint)
            }
            3 -> { // lonceng
                ip.reset()
                ip.moveTo(6f, 16.4f)
                ip.lineTo(6f, 11f)
                ip.cubicTo(6f, 7.4f, 8.6f, 5f, 12f, 5f)
                ip.cubicTo(15.4f, 5f, 18f, 7.4f, 18f, 11f)
                ip.lineTo(18f, 16.4f)
                ip.lineTo(19.6f, 18f)
                ip.lineTo(4.4f, 18f)
                ip.close()
                canvas.drawPath(ip, iconPaint)
                ip.reset()
                ip.arcTo(9.8f, 16f, 14.2f, 21.4f, 0f, 180f, true)
                canvas.drawPath(ip, iconPaint)
                canvas.drawCircle(12f, 3.7f, 1.1f, iconPaint)
            }
            4 -> { // kalender
                rectU.set(3.5f, 5f, 20.5f, 20.6f)
                canvas.drawRoundRect(rectU, 3f, 3f, iconPaint)
                canvas.drawLine(8f, 3f, 8f, 7f, iconPaint)
                canvas.drawLine(16f, 3f, 16f, 7f, iconPaint)
                canvas.drawLine(3.5f, 9.6f, 20.5f, 9.6f, iconPaint)
                for (row in 0 until 2) for (col in 0 until 3) {
                    canvas.drawCircle(8f + col * 4f, 13.6f + row * 3.6f, 0.95f, iconFill)
                }
            }
            5 -> { // getar
                rectU.set(8f, 3.5f, 16f, 20.5f)
                canvas.drawRoundRect(rectU, 2f, 2f, iconPaint)
                canvas.drawLine(4.6f, 8f, 4.6f, 16f, iconPaint)
                canvas.drawLine(19.4f, 8f, 19.4f, 16f, iconPaint)
                canvas.drawLine(1.8f, 10f, 1.8f, 14f, iconPaint)
                canvas.drawLine(22.2f, 10f, 22.2f, 14f, iconPaint)
            }
        }
        canvas.restore()
    }

    /** Baterai tegak (14 x 24). Hijau penuh + petir saat dicas, garis putih + isi saat tidak. */
    private fun drawBatteryIcon(canvas: Canvas, l: Float, t: Float, w: Float, h: Float, p: PanelState, a: Float) {
        canvas.save()
        canvas.translate(l, t)
        canvas.scale(w / 14f, h / 24f)
        if (p.charging) {
            setA(iconFill, C_GREEN, a)
            rectU.set(0.8f, 3f, 13.2f, 23.2f)
            canvas.drawRoundRect(rectU, 2.6f, 2.6f, iconFill)
            rectU.set(4.4f, 0.8f, 9.6f, 3.6f)
            canvas.drawRoundRect(rectU, 1f, 1f, iconFill)
            setA(iconFill, Color.WHITE, a)
            ip.reset()
            ip.moveTo(8.3f, 6.4f); ip.lineTo(4.6f, 13.7f); ip.lineTo(7.1f, 13.7f)
            ip.lineTo(6.2f, 19.8f); ip.lineTo(9.7f, 12.1f); ip.lineTo(7.2f, 12.1f); ip.close()
            canvas.drawPath(ip, iconFill)
        } else {
            val col = if (p.battery <= 20) C_RED else Color.WHITE
            iconPaint.strokeWidth = 1.3f
            setA(iconPaint, Color.WHITE, a * 0.75f)
            rectU.set(0.8f, 3f, 13.2f, 23.2f)
            canvas.drawRoundRect(rectU, 2.6f, 2.6f, iconPaint)
            setA(iconFill, Color.WHITE, a * 0.75f)
            rectU.set(4.4f, 0.8f, 9.6f, 3.2f)
            canvas.drawRoundRect(rectU, 1f, 1f, iconFill)
            val lvl = (p.battery.coerceIn(0, 100) / 100f) * 17.6f
            setA(iconFill, col, a)
            rectU.set(2.6f, 21.4f - lvl, 11.4f, 21.4f)
            canvas.drawRoundRect(rectU, 1.4f, 1.4f, iconFill)
        }
        canvas.restore()
    }

    private fun drawMusicCard(canvas: Canvas, p: PanelState, ox: Float, oy: Float, a: Float) {
        fun x(v: Float) = ox + U(v)
        fun y(v: Float) = oy + U(v)
        drawCard(canvas, x(878f), y(52f), x(1455f), y(352f), a)

        val m = p.media
        val has = m != null || p.music != null
        // sampul
        rect2.set(x(918f), y(87f), x(1078f), y(247f))
        val art = artBmp
        if (art != null) {
            bmpPaint.alpha = (255 * a.coerceIn(0f, 1f)).toInt()
            canvas.drawBitmap(art, null, rect2, bmpPaint)
        } else {
            setA(fill, Color.WHITE, a * 0.1f)
            canvas.drawRoundRect(rect2, U(24f), U(24f), fill)
            glyphPaint.textSize = U(60f)
            setA(glyphPaint, Color.WHITE, a * 0.6f)
            canvas.drawText("♪", rect2.centerX(), rect2.centerY() + glyphPaint.textSize * 0.36f, glyphPaint)
        }
        if (has) addHit(x(910f), y(80f), x(1085f), y(255f), PanelCode.MUSIC_OPEN)

        // judul & artis
        setA(mTitlePaint, Color.WHITE, a)
        canvas.drawText(musicTitle, x(1107f), y(118f), mTitlePaint)
        setA(mArtistPaint, C_GRAY, a)
        canvas.drawText(musicArtist, x(1107f), y(156f), mArtistPaint)
        if (has) addHit(x(1100f), y(80f), x(1365f), y(170f), PanelCode.MUSIC_OPEN)

        // suka
        drawHeart(canvas, x(1405f), y(112f), U(40f), p.liked, a * (if (m != null) 1f else 0.4f))
        addHit(x(1370f), y(75f), x(1445f), y(150f), PanelCode.M_LIKE)

        // kontrol
        val cy = y(220f)
        val ea = if (has) a else a * 0.4f
        drawSkip(canvas, x(1150f), cy, U(17f), false, ea)
        addHit(x(1105f), cy - U(42f), x(1195f), cy + U(42f), PanelCode.M_PREV)
        val pcx = x(1265f)
        setA(fill, Color.WHITE, ea * 0.95f)
        canvas.drawCircle(pcx, cy, U(38f), fill)
        setA(fill, Color.BLACK, ea)
        if (m?.playing == true) {
            rect2.set(pcx - U(13f), cy - U(15f), pcx - U(4f), cy + U(15f))
            canvas.drawRoundRect(rect2, U(2.5f), U(2.5f), fill)
            rect2.set(pcx + U(4f), cy - U(15f), pcx + U(13f), cy + U(15f))
            canvas.drawRoundRect(rect2, U(2.5f), U(2.5f), fill)
        } else {
            ip.reset()
            ip.moveTo(pcx - U(10f), cy - U(16f))
            ip.lineTo(pcx + U(16f), cy)
            ip.lineTo(pcx - U(10f), cy + U(16f))
            ip.close()
            canvas.drawPath(ip, fill)
        }
        addHit(pcx - U(48f), cy - U(48f), pcx + U(48f), cy + U(48f), PanelCode.M_TOGGLE)
        drawSkip(canvas, x(1380f), cy, U(17f), true, ea)
        addHit(x(1335f), cy - U(42f), x(1425f), cy + U(42f), PanelCode.M_NEXT)

        // progress
        val pl = x(928f)
        val pr = x(1408f)
        val py = y(300f)
        val th = U(2.6f)
        setA(fill, Color.WHITE, a * 0.22f)
        rect2.set(pl, py - th, pr, py + th)
        canvas.drawRoundRect(rect2, th, th, fill)
        if (m != null && m.mediaDur > 0L) {
            val f = (mediaPosition(m).toFloat() / m.mediaDur).coerceIn(0f, 1f)
            val kx = pl + (pr - pl) * f
            setA(fill, Color.WHITE, a * 0.95f)
            rect2.set(pl, py - th, kx, py + th)
            canvas.drawRoundRect(rect2, th, th, fill)
            canvas.drawCircle(kx, py, U(10f), fill)
            panelSeek.set(pl, py - U(30f), pr, py + U(30f))
        }
    }

    private fun drawCard(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, a: Float) {
        rect2.set(l, t, r, b)
        setA(fill, Color.WHITE, a * 0.07f)
        canvas.drawRoundRect(rect2, U(58f), U(58f), fill)
        setA(cardStroke, Color.WHITE, a * 0.11f)
        canvas.drawRoundRect(rect2, U(58f), U(58f), cardStroke)
    }

    private fun drawSkip(canvas: Canvas, cx: Float, cy: Float, s: Float, next: Boolean, a: Float) {
        setA(fill, Color.WHITE, a)
        val dir = if (next) 1f else -1f
        val barX = cx + dir * s * 1.05f
        rect2.set(barX - U(2.8f), cy - s, barX + U(2.8f), cy + s)
        canvas.drawRoundRect(rect2, U(2.5f), U(2.5f), fill)
        ip.reset()
        ip.moveTo(cx - dir * s, cy - s)
        ip.lineTo(cx + dir * s * 0.8f, cy)
        ip.lineTo(cx - dir * s, cy + s)
        ip.close()
        canvas.drawPath(ip, fill)
    }

    private fun drawHeart(canvas: Canvas, cx: Float, cy: Float, size: Float, liked: Boolean, a: Float) {
        canvas.save()
        canvas.translate(cx - size / 2f, cy - size / 2f)
        canvas.scale(size / 24f, size / 24f)
        ip.reset()
        ip.moveTo(12f, 20.5f)
        ip.cubicTo(5f, 15.6f, 2.5f, 12.1f, 2.5f, 8.7f)
        ip.cubicTo(2.5f, 6f, 4.5f, 4f, 7.1f, 4f)
        ip.cubicTo(9f, 4f, 10.9f, 5.1f, 12f, 6.9f)
        ip.cubicTo(13.1f, 5.1f, 15f, 4f, 16.9f, 4f)
        ip.cubicTo(19.5f, 4f, 21.5f, 6f, 21.5f, 8.7f)
        ip.cubicTo(21.5f, 12.1f, 19f, 15.6f, 12f, 20.5f)
        ip.close()
        if (liked) {
            setA(iconFill, Color.rgb(255, 55, 95), a)
            canvas.drawPath(ip, iconFill)
        } else {
            iconPaint.strokeWidth = 1.8f
            setA(iconPaint, Color.WHITE, a)
            canvas.drawPath(ip, iconPaint)
        }
        canvas.restore()
    }

    private fun chipU(canvas: Canvas, l: Float, t: Float, w: Float, h: Float, label: String, code: Int, a: Float, enabled: Boolean = true) {
        val ea = if (enabled) a else a * 0.4f
        rect2.set(l, t, l + w, t + h)
        setA(fill, Color.WHITE, ea * 0.12f)
        canvas.drawRoundRect(rect2, h / 2f, h / 2f, fill)
        setA(chipPaint, Color.WHITE, ea)
        canvas.drawText(label, l + w / 2f, t + h / 2f + chipPaint.textSize * 0.35f, chipPaint)
        addHit(l, t - U(6f), l + w, t + h + U(6f), code)
    }

    private fun drawPage1(canvas: Canvas, p: PanelState, ox: Float, oy: Float, a: Float) {
        fun x(v: Float) = ox + U(v)
        fun y(v: Float) = oy + U(v)

        setA(labelPaint, C_GRAY, a)
        canvas.drawText("Aplikasi favorit", x(92f), y(88f), labelPaint)
        if (p.favs.isEmpty()) {
            chipU(canvas, x(92f), y(118f), U(420f), U(80f), "+  Pilih aplikasi favorit", PanelCode.FAV_SETUP, a)
        } else {
            for (i in 0 until min(p.favs.size, Prefs.MAX_FAVS)) {
                val l = x(92f + i * 124f)
                val t = y(112f)
                rect2.set(l, t, l + U(96f), t + U(96f))
                val bmp = bmpCache["fav:" + p.favs[i].pkg]
                if (bmp != null) {
                    bmpPaint.alpha = (255 * a.coerceIn(0f, 1f)).toInt()
                    canvas.drawBitmap(bmp, null, rect2, bmpPaint)
                } else {
                    setA(fill, PLACEHOLDER, a)
                    canvas.drawRoundRect(rect2, U(24f), U(24f), fill)
                }
                addHit(l - U(12f), t - U(12f), l + U(108f), t + U(108f), PanelCode.FAV0 + i)
            }
        }
        chipU(canvas, x(92f), y(250f), U(300f), U(76f), "Recent apps", PanelCode.RECENTS, a, p.canGlobal)
        chipU(canvas, x(412f), y(250f), U(300f), U(76f), "Pengaturan", PanelCode.SETTINGS, a)

        // kartu timer & fokus
        drawCard(canvas, x(878f), y(52f), x(1455f), y(352f), a)
        setA(mTitlePaint, Color.WHITE, a)
        canvas.drawText("Timer & fokus", x(918f), y(112f), mTitlePaint)
        if (p.timerEnd > 0L) {
            val s = (p.timerEnd - System.currentTimeMillis() + 999L) / 1000L
            setA(bigTimerPaint, C_ORANGE, a)
            canvas.drawText(fmt(s), x(918f), y(222f), bigTimerPaint)
            chipU(canvas, x(1225f), y(160f), U(190f), U(76f), "Batal", PanelCode.T_CANCEL, a)
        } else {
            val cw = U(150f)
            val gap = U(22f)
            chipU(canvas, x(918f), y(150f), cw, U(80f), "1 menit", PanelCode.T1, a)
            chipU(canvas, x(918f) + cw + gap, y(150f), cw, U(80f), "5 menit", PanelCode.T5, a)
            chipU(canvas, x(918f) + (cw + gap) * 2, y(150f), cw, U(80f), "10 menit", PanelCode.T10, a)
        }
        if (p.focusPhase > 0) {
            val s = (p.focusEnd - System.currentTimeMillis() + 999L) / 1000L
            val label = (if (p.focusPhase == 1) "Hentikan fokus  ·  " else "Hentikan istirahat  ·  ") + fmt(s)
            chipU(canvas, x(918f), y(258f), U(497f), U(76f), label, PanelCode.FOCUS_STOP, a)
        } else {
            chipU(canvas, x(918f), y(258f), U(497f), U(76f), "🍅  Mulai fokus (Pomodoro)", PanelCode.FOCUS, a)
        }
    }

    private fun fmtLong(ms: Long): String {
        val m = max(ms, 0L) / 60_000L
        val d = m / 1440
        val h = (m % 1440) / 60
        val mm = m % 60
        return when {
            d > 0 -> "$d hari $h jam"
            h > 0 -> "${h}j ${mm}m"
            else -> fmt(max(ms, 0L) / 1000L)
        }
    }

    /** Halaman 3: agenda kalender + hitung mundur acara. */
    private fun drawPage2(canvas: Canvas, p: PanelState, ox: Float, oy: Float, a: Float) {
        fun x(v: Float) = ox + U(v)
        fun y(v: Float) = oy + U(v)

        drawCard(canvas, x(63f), y(52f), x(855f), y(352f), a)
        setA(mTitlePaint, Color.WHITE, a)
        canvas.drawText("Agenda", x(103f), y(112f), mTitlePaint)
        if (!p.agendaAllowed) {
            setA(mArtistPaint, C_GRAY, a)
            canvas.drawText("Nyalakan Agenda di pengaturan island", x(103f), y(160f), mArtistPaint)
            chipU(canvas, x(103f), y(205f), U(330f), U(76f), "Buka pengaturan", PanelCode.SETTINGS, a)
        } else if (p.agenda.isEmpty()) {
            setA(mArtistPaint, C_GRAY, a)
            canvas.drawText("Tidak ada acara 24 jam ke depan", x(103f), y(160f), mArtistPaint)
        } else {
            for (i in 0 until min(3, agendaLines.size)) {
                val yy = y(170f + i * 62f)
                setA(mTitlePaint, Color.WHITE, a)
                canvas.drawText(agendaLines[i].first, x(103f), yy, mTitlePaint)
                setA(mArtistPaint, C_GRAY, a)
                canvas.drawText(agendaLines[i].second, x(260f), yy, mArtistPaint)
                addHit(x(80f), yy - U(40f), x(840f), yy + U(18f), PanelCode.AGENDA)
            }
        }

        drawCard(canvas, x(878f), y(52f), x(1455f), y(352f), a)
        setA(mTitlePaint, Color.WHITE, a)
        canvas.drawText("Hitung mundur", x(918f), y(112f), mTitlePaint)
        val cd = p.countdown
        if (cd == null) {
            setA(mArtistPaint, C_GRAY, a)
            canvas.drawText("Belum ada acara", x(918f), y(160f), mArtistPaint)
            chipU(canvas, x(918f), y(205f), U(260f), U(76f), "+  Tambah", PanelCode.COUNTDOWN, a)
        } else {
            setA(mArtistPaint, C_GRAY, a)
            canvas.drawText(countdownName, x(918f), y(156f), mArtistPaint)
            setA(bigTimerPaint, C_ORANGE, a)
            canvas.drawText(fmtLong(cd.at - System.currentTimeMillis()), x(918f), y(250f), bigTimerPaint)
            addHit(x(900f), y(70f), x(1440f), y(330f), PanelCode.COUNTDOWN)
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
                downOnSec = secC != null && secS.value > 0.8f && !secRect.isEmpty && secRect.contains(x, y)
                if (downOnSec) {
                    cb.onIslandHaptic(false)
                    return true
                }
                downOnIsland = !islandRect.isEmpty && touchRect.contains(x, y)
                longFired = false
                removeCallbacks(longPress)
                removeCallbacks(pressFx)
                if (downOnIsland) {
                    // efek tekan (gepeng/kenyal) hanya kalau jari ditahan; ketukan cepat langsung diproses
                    postDelayed(pressFx, PRESS_FX_MS)
                    if (mode != Mode.EXPANDED) postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                    cb.onIslandHaptic(false)
                }
                return downOnIsland
            }
            MotionEvent.ACTION_MOVE -> {
                if (downOnSec) return true
                val mdx = x - downX
                val mdy = y - downY
                if (abs(mdx) > slop || abs(mdy) > slop) {
                    removeCallbacks(longPress)
                    removeCallbacks(pressFx)
                    // island ikut tertarik seperti karet (kecuali saat panel, yang geser halaman)
                    if (dragFx && downOnIsland && !longFired && !(mode == Mode.EXPANDED && expC?.kind == Kind.PANEL)) {
                        dragging = true
                        val dy = if (mdy > 0f) dp(46f) * (1f - exp(-mdy / dp(110f))) else -dp(10f) * (1f - exp(mdy / dp(70f)))
                        dragY.snap(dy)
                        dragX.snap(dp(22f) * tanh(mdx / dp(90f)))
                        invalidate()
                    }
                }
                return downOnIsland
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                removeCallbacks(pressFx)
                pX.target = 1f
                pY.target = 1f
                releaseDrag()
                if (downOnSec) {
                    downOnSec = false
                    if (abs(x - downX) < slop * 2 && abs(y - downY) < slop * 2) cb.onSecondaryTap()
                    return true
                }
                if (!downOnIsland) return false
                downOnIsland = false
                if (longFired) return true
                val ddx = x - downX
                val ddy = y - downY
                if (mode == Mode.EXPANDED && expC?.kind == Kind.PANEL && abs(ddx) > dp(36f) && abs(ddx) > abs(ddy)) {
                    val cur = Math.round(pageS.target)
                    pageS.target = (cur + if (ddx < 0f) 1 else -1).coerceIn(0, PAGES - 1).toFloat()
                    notifiedSettled = false
                    kick()
                    cb.onIslandHaptic(false)
                    cb.onIslandInteract()
                    return true
                }
                if (abs(ddx) > dp(44f) && abs(ddx) > abs(ddy) * 1.2f) {
                    // geser ke samping: tukar aktivitas (kalau ada 2) atau singkirkan isi yang sedang terbuka
                    if (mode == Mode.COMPACT && secC != null && secS.value > 0.5f) {
                        cb.onIslandHaptic(false)
                        cb.onIslandSwap(if (ddx < 0f) -1 else 1)
                    } else if (mode == Mode.EXPANDED) {
                        cb.onIslandSwipeUp()
                    }
                } else if (ddy < -dp(18f) && abs(ddy) > abs(ddx)) {
                    cb.onIslandSwipeUp()
                } else if (ddy > dp(18f) && abs(ddy) > abs(ddx) && (mode == Mode.COMPACT || mode == Mode.IDLE)) {
                    cb.onIslandHaptic(false)
                    cb.onIslandTap() // tarik ke bawah = buka
                } else if (abs(ddx) < slop && abs(ddy) < slop) {
                    handleTap(x, y)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                removeCallbacks(pressFx)
                pX.target = 1f
                pY.target = 1f
                releaseDrag()
                downOnIsland = false
                downOnSec = false
                return true
            }
        }
        return downOnIsland
    }

    /** Lepas tarikan: island memantul kembali ke bentuknya seperti karet. */
    private fun releaseDrag() {
        if (dragging) {
            dragging = false
            dragX.target = 0f
            dragY.target = 0f
            dragX.velocity = 0f
            dragY.velocity = 0f
            notifiedSettled = false
        }
        kick()
    }

    private fun handleTap(x: Float, y: Float) {
        val c = expC
        if (mode == Mode.EXPANDED && c != null && c.kind == Kind.PANEL) {
            if (eS.value > 0.5f && !panelSeek.isEmpty && panelSeek.contains(x, y)) {
                cb.onPanelSeek(((x - panelSeek.left) / panelSeek.width()).coerceIn(0f, 1f))
                return
            }
            if (eS.value > 0.5f) {
                for (i in 0 until panelCount) {
                    if (panelHits[i].contains(x, y)) {
                        val code = panelCodes[i]
                        val bi = when (code) {
                            PanelCode.TORCH -> 0
                            PanelCode.SHOT -> 1
                            PanelCode.LOCK -> 2
                            PanelCode.RINGER -> 3
                            PanelCode.CALENDAR -> 4
                            else -> -1
                        }
                        if (bi >= 0) pressButton(bi)
                        cb.onPanel(code)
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
        if (mode != Mode.EXPANDED && cb.doubleTapEnabled()) {
            val now = SystemClock.uptimeMillis()
            if (now - lastTapAt < DOUBLE_MS) {
                removeCallbacks(singleTap)
                lastTapAt = 0L
                cb.onIslandDoubleTap()
            } else {
                lastTapAt = now
                postDelayed(singleTap, DOUBLE_MS)
            }
            return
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
        const val MAX_EXP_H = 160f
        const val WIGGLE_SEC = 0.9f
        const val SHIMMER_MS = 950L
        const val DOUBLE_MS = 260L
        const val PRESS_FX_MS = 110L
        const val PAGES = 3
        val SPEEDS = floatArrayOf(0.6f, 0.8f, 1f, 1.25f, 1.55f)
        const val HALO_LAYERS = 7
    }
}
