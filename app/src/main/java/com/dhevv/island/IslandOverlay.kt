package com.dhevv.island

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import java.util.Locale

/**
 * Mengurus window + "otak" state island.
 *
 * Dua window:
 *  - window GAMBAR: tidak bisa disentuh. Di mode Aksesibilitas ukurannya TETAP (tidak pernah di-resize),
 *    jadi tidak ada frame yang hilang gara-gara window berubah ukuran di awal animasi.
 *  - window SENTUH: transparan & kosong, ukurannya mengikuti island. Murah untuk di-resize
 *    dan tidak memengaruhi window gambar.
 *
 * [a11y] = true  -> TYPE_ACCESSIBILITY_OVERLAY (tampil di atas status bar, mode terbaik)
 * [a11y] = false -> TYPE_APPLICATION_OVERLAY (cadangan). Android memblokir sentuhan yang menembus
 *                   overlay biasa, jadi window gambar dikecilkan lagi saat island menciut.
 */
class IslandOverlay(private val ctx: Context, private val a11y: Boolean) : IslandView.Callbacks {

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val dm = ctx.getSystemService(DisplayManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val view = IslandView(ctx, this)
    private val touchView = TouchView(ctx)
    private val lp = WindowManager.LayoutParams()
    private val tlp = WindowManager.LayoutParams()

    private var attached = false
    private var big = false
    private var deferring = false
    private var token = 0
    private var highRefresh = false
    private var bestModeId = 0
    private var bestRate = 0f
    private var media: IslandContent? = null
    private var temp: IslandContent? = null

    private val collapseRunnable = Runnable {
        temp = null
        showRest()
    }
    private val mediaExpire = Runnable {
        media = null
        if (temp == null) showRest()
    }
    private val dropRefresh = Runnable { setHighRefresh(false) }

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_POWER_CONNECTED) return
            val bi = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = bi?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = bi?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val pct = if (level >= 0 && scale > 0) level * 100 / scale else 0
            onCharging(
                IslandContent(
                    kind = Kind.CHARGING,
                    icon = null,
                    title = "Mengisi daya",
                    text = "$pct%",
                    key = "charging",
                    progress = pct / 100f,
                )
            )
        }
    }

    // ------------------------------------------------------------------ lifecycle

    fun start() {
        if (attached) return
        view.applyPrefs()
        findBestMode()

        big = a11y
        baseParams(lp, "DhevIsland")
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        lp.width = if (big) view.bigW else view.smallW
        lp.height = if (big) view.bigH else view.smallH

        baseParams(tlp, "DhevIslandTouch")
        tlp.flags = tlp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        tlp.width = 1
        tlp.height = 1

        try {
            wm.addView(view, lp)
            wm.addView(touchView, tlp)
        } catch (_: Exception) {
            try {
                wm.removeView(view)
            } catch (_: Exception) {
            }
            return
        }
        attached = true

        val f = IntentFilter(Intent.ACTION_POWER_CONNECTED)
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(powerReceiver, f, Context.RECEIVER_NOT_EXPORTED)
        } else {
            ctx.registerReceiver(powerReceiver, f)
        }
        showRest()
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        if (!attached) return
        attached = false
        try {
            ctx.unregisterReceiver(powerReceiver)
        } catch (_: Exception) {
        }
        try {
            wm.removeView(touchView)
        } catch (_: Exception) {
        }
        try {
            wm.removeView(view)
        } catch (_: Exception) {
        }
    }

    /** Dipanggil setelah slider/switch pengaturan berubah. */
    fun applyPrefs() {
        if (!attached) return
        view.applyPrefs()
        lp.y = topPx()
        lp.width = if (big) view.bigW else view.smallW
        lp.height = if (big) view.bigH else view.smallH
        update(view, lp)
        val t = temp
        if (t != null) present(Mode.EXPANDED, t) else showRest()
    }

    // ------------------------------------------------------------------ event masuk

    fun onNotification(c: IslandContent) = showTemp(c, 4500L)

    fun onCharging(c: IslandContent) = showTemp(c, 3500L)

    fun onMedia(c: IslandContent?) {
        val prev = media
        media = c
        handler.removeCallbacks(mediaExpire)
        if (c != null && !c.playing) handler.postDelayed(mediaExpire, 20_000L)

        val t = temp
        when {
            // lagu baru mulai -> expand sebentar
            c != null && c.playing && (prev == null || prev.key != c.key) -> showTemp(c, 3500L)
            // media sedang expand -> update isinya (play/pause, dll)
            t != null && t.kind == Kind.MEDIA -> {
                if (c == null) {
                    collapse()
                } else {
                    temp = c
                    present(Mode.EXPANDED, c)
                }
            }
            t == null -> showRest()
        }
    }

    // ------------------------------------------------------------------ state

    private fun showTemp(c: IslandContent, ms: Long) {
        temp = c
        handler.removeCallbacks(collapseRunnable)
        present(Mode.EXPANDED, c)
        handler.postDelayed(collapseRunnable, ms)
    }

    private fun showRest() {
        val m = media
        if (m != null) present(Mode.COMPACT, m) else present(Mode.IDLE, null)
    }

    private fun collapse() {
        handler.removeCallbacks(collapseRunnable)
        temp = null
        showRest()
    }

    private fun present(mode: Mode, c: IslandContent?) {
        if (!attached) return
        updateTouch(mode, c)

        if (mode == Mode.EXPANDED && !big) {
            // Mode cadangan: besarkan window dulu, animasi baru mulai SETELAH window selesai
            // berubah ukuran. Jadi frame pertama animasi tidak "loncat".
            setBig(true)
            deferring = true
            val my = ++token
            val startAnim = Runnable {
                if (deferring && my == token) {
                    deferring = false
                    view.show(mode, c)
                }
            }
            view.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(
                    v: View, l: Int, t: Int, r: Int, b: Int,
                    ol: Int, ot: Int, orr: Int, ob: Int,
                ) {
                    v.removeOnLayoutChangeListener(this)
                    v.post(startAnim)
                }
            })
            handler.postDelayed(startAnim, 80L) // cadangan kalau layout tidak terjadi
            return
        }
        token++
        deferring = false
        view.show(mode, c)
    }

    private fun setBig(b: Boolean) {
        if (a11y || !attached || big == b) return
        big = b
        lp.width = if (b) view.bigW else view.smallW
        lp.height = if (b) view.bigH else view.smallH
        update(view, lp)
    }

    private fun updateTouch(mode: Mode, c: IslandContent?) {
        if (!attached) return
        val hidden = mode == Mode.IDLE && !view.idleVisible()
        val m = dp(6f)
        val w = if (hidden) 1 else (view.targetW(mode) + m * 2).toInt()
        val h = if (hidden) 1 else (view.targetH(mode, c) + m).toInt()
        val nt = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val flags = if (hidden) tlp.flags or nt else tlp.flags and nt.inv()
        val y = topPx()
        if (w == tlp.width && h == tlp.height && flags == tlp.flags && y == tlp.y) return
        tlp.width = w
        tlp.height = h
        tlp.flags = flags
        tlp.y = y
        update(touchView, tlp)
    }

    // ------------------------------------------------------------------ refresh rate

    private fun findBestMode() {
        val d = dm.getDisplay(Display.DEFAULT_DISPLAY) ?: return
        val cur = d.mode
        var best = cur
        for (m in d.supportedModes) {
            if (m.physicalWidth == cur.physicalWidth &&
                m.physicalHeight == cur.physicalHeight &&
                m.refreshRate > best.refreshRate
            ) {
                best = m
            }
        }
        bestModeId = best.modeId
        bestRate = best.refreshRate
    }

    /** Minta layar ke refresh rate tertinggi selama animasi, lalu lepas lagi supaya hemat baterai. */
    private fun setHighRefresh(on: Boolean) {
        if (!attached || bestModeId == 0 || highRefresh == on) return
        if (on) {
            val now = dm.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate ?: 0f
            if (now >= bestRate - 1f) return // layar sudah di refresh maksimal, tidak perlu minta
        }
        highRefresh = on
        lp.preferredDisplayModeId = if (on) bestModeId else 0
        lp.preferredRefreshRate = if (on) bestRate else 0f
        update(view, lp)
    }

    // ------------------------------------------------------------------ callback dari view

    override fun onIslandTap() {
        val c = temp ?: media
        if (view.mode == Mode.EXPANDED) {
            c?.onOpen?.invoke()
            collapse()
        } else if (view.mode == Mode.COMPACT) {
            val m = media
            if (m != null) showTemp(m, 6000L)
        }
    }

    override fun onIslandSwipeUp() = collapse()

    override fun onIslandInteract() {
        if (temp != null) {
            handler.removeCallbacks(collapseRunnable)
            handler.postDelayed(collapseRunnable, 5000L)
        }
    }

    override fun onIslandAnimStart() {
        handler.removeCallbacks(dropRefresh)
        setHighRefresh(true)
    }

    override fun onIslandSettled() {
        if (!deferring && view.mode != Mode.EXPANDED) setBig(false)
        handler.removeCallbacks(dropRefresh)
        handler.postDelayed(dropRefresh, 1200L)
    }

    override fun onIslandStats(fps: Float, worstMs: Float) {
        if (!Prefs.bool(ctx, Prefs.SHOW_FPS)) return
        val msg = String.format(Locale.US, "Animasi island: %.0f fps · frame terlama %.1f ms", fps, worstMs)
        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------------ util

    private fun baseParams(p: WindowManager.LayoutParams, title: String) {
        p.type = if (a11y) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
        p.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        p.format = PixelFormat.TRANSLUCENT
        p.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        p.y = topPx()
        p.title = title
        if (Build.VERSION.SDK_INT >= 28) {
            p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun update(v: View, p: WindowManager.LayoutParams) {
        try {
            wm.updateViewLayout(v, p)
        } catch (_: Exception) {
        }
    }

    private fun dp(v: Float) = v * ctx.resources.displayMetrics.density

    private fun topPx() = (Prefs.int(ctx, Prefs.TOP) * ctx.resources.displayMetrics.density).toInt()

    /** Window sentuh: kosong, tidak menggambar apa pun, cuma meneruskan sentuhan ke island. */
    private inner class TouchView(c: Context) : View(c) {
        init {
            setWillNotDraw(true)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean =
            view.handleTouch(event, (view.width - width) / 2f)
    }
}
