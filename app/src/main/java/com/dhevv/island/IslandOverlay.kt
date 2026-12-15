package com.dhevv.island

import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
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
 * - temp  : isi sementara yang terbuka sebentar (notifikasi, panggilan masuk, event sistem)
 * - lives : "live activity" yang bertahan (musik, timer, panggilan berjalan, unduhan).
 *           Yang prioritasnya paling tinggi tampil sebagai compact.
 *
 * Dua window:
 *  - window GAMBAR: tidak bisa disentuh. Di mode Aksesibilitas ukurannya tetap
 *    (hanya berubah saat layar diputar), jadi animasi tidak patah gara-gara resize.
 *  - window SENTUH: transparan & kosong, ukurannya mengikuti island.
 */
class IslandOverlay(private val ctx: Context, private val a11y: Boolean) : IslandView.Callbacks {

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val dm = ctx.getSystemService(DisplayManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val view = IslandView(ctx, this)
    private val touchView = TouchView(ctx)
    private val lp = WindowManager.LayoutParams()
    private val tlp = WindowManager.LayoutParams()
    private val system = SystemWatcher(ctx, this)

    private var attached = false
    private var big = false
    private var deferring = false
    private var token = 0
    private var highRefresh = false
    private var blurOn = false
    private var bestModeId = 0
    private var bestRate = 0f
    private var screenW = 0
    private var screenH = 0

    private val lives = LinkedHashMap<String, IslandContent>()
    private var temp: IslandContent? = null

    private val collapseRunnable = Runnable {
        temp = null
        showRest()
    }
    private val mediaExpire = Runnable { removeLive(MEDIA_ID) }
    private val dropRefresh = Runnable { setHighRefresh(false) }
    private val unblur = Runnable { setBlur(false) }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) onScreenChanged()
        }
    }

    // ------------------------------------------------------------------ lifecycle

    fun start() {
        if (attached) return
        readScreen()
        view.setScreen(screenW.toFloat(), screenH.toFloat())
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
        system.start()
        dm.registerDisplayListener(displayListener, handler)
        showRest()
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        if (!attached) return
        attached = false
        system.stop()
        try {
            dm.unregisterDisplayListener(displayListener)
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
        resizeWindows()
        refresh()
    }

    // ------------------------------------------------------------------ rotasi layar

    @Suppress("DEPRECATION")
    private fun readScreen(): Boolean {
        val d = dm.getDisplay(Display.DEFAULT_DISPLAY) ?: return false
        val m = DisplayMetrics()
        d.getRealMetrics(m)
        if (m.widthPixels == screenW && m.heightPixels == screenH) return false
        screenW = m.widthPixels
        screenH = m.heightPixels
        return true
    }

    private fun onScreenChanged() {
        if (!attached || !readScreen()) return
        view.setScreen(screenW.toFloat(), screenH.toFloat()) // lebar baru dianimasikan dengan spring
        resizeWindows()
        refresh()
    }

    private fun resizeWindows() {
        lp.y = topPx()
        lp.width = if (big) view.bigW else view.smallW
        lp.height = if (big) view.bigH else view.smallH
        update(view, lp)
    }

    private fun refresh() {
        val t = temp
        if (t != null) present(Mode.EXPANDED, t) else showRest()
    }

    // ------------------------------------------------------------------ event masuk

    fun onNotification(c: IslandContent) {
        if (temp?.kind == Kind.CALL) return // jangan timpa panggilan masuk
        showTemp(c, Prefs.int(ctx, Prefs.NOTIF_SEC).coerceIn(2, 15) * 1000L)
    }

    fun onIncomingCall(c: IslandContent) = showTemp(c, 30_000L)

    fun onSystem(c: IslandContent, ms: Long = 2500L) {
        if (temp?.kind == Kind.CALL) return
        showTemp(c, ms)
    }

    fun onCharging(c: IslandContent) = onSystem(c, 3500L)

    /** Tambah / update live activity. */
    fun onLive(c: IslandContent) {
        val old = lives[c.id]
        c.since = old?.since ?: SystemClock.elapsedRealtime()
        if (old != null && old.key == c.key && old.prepared && old.icon === c.icon) {
            // pakai ulang bitmap ikon, update progres jadi murah
            c.prepared = true
            c.iconSmall = old.iconSmall
            c.iconBig = old.iconBig
            c.badgeBmp = old.badgeBmp
        }
        lives[c.id] = c
        val t = temp
        when {
            c.expandOnStart && (old == null || old.key != c.key) && t?.kind != Kind.CALL -> showTemp(c, 3500L)
            t != null && t.id == c.id -> {
                temp = c
                present(Mode.EXPANDED, c)
            }
            t == null -> showRest()
        }
    }

    fun onMedia(c: IslandContent?) {
        handler.removeCallbacks(mediaExpire)
        if (c == null) {
            removeLive(MEDIA_ID)
            return
        }
        if (!c.playing) handler.postDelayed(mediaExpire, 20_000L)
        onLive(c)
    }

    /** Hapus live activity / tutup isi sementara dengan id ini (mis. notifikasinya dihapus). */
    fun removeLive(id: String) {
        val had = lives.remove(id) != null
        val t = temp
        if (t != null && t.id == id) {
            collapse()
        } else if (had && t == null) {
            showRest()
        }
    }

    // ------------------------------------------------------------------ state

    private fun rank(c: IslandContent): Int = when (c.kind) {
        Kind.CALL -> 5
        Kind.TIMER -> 4
        Kind.MEDIA -> if (c.playing) 3 else 1
        Kind.PROGRESS -> 2
        else -> 0
    }

    private fun top(): IslandContent? {
        var best: IslandContent? = null
        for (c in lives.values) {
            val b = best
            if (b == null || rank(c) > rank(b) || (rank(c) == rank(b) && c.since > b.since)) best = c
        }
        return best
    }

    private fun showTemp(c: IslandContent, ms: Long) {
        temp = c
        handler.removeCallbacks(collapseRunnable)
        present(Mode.EXPANDED, c)
        handler.postDelayed(collapseRunnable, ms)
    }

    private fun showRest() {
        val t = top()
        if (t != null) present(Mode.COMPACT, t) else present(Mode.IDLE, null)
    }

    private fun collapse() {
        handler.removeCallbacks(collapseRunnable)
        temp = null
        showRest()
    }

    private fun present(mode: Mode, c: IslandContent?) {
        if (!attached) return
        updateTouch(mode, c)
        handler.removeCallbacks(unblur)
        if (mode == Mode.EXPANDED) setBlur(true) else if (blurOn) handler.postDelayed(unblur, 180L)

        if (mode == Mode.EXPANDED && !big) {
            // Mode cadangan: besarkan window dulu, animasi mulai SETELAH window selesai berubah ukuran.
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
            handler.postDelayed(startAnim, 80L)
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
        val w = if (hidden) 1 else (view.targetW(mode, c) + m * 2).toInt()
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

    // ------------------------------------------------------------------ blur layar

    /**
     * Blur seluruh layar di belakang island saat terbuka (Android 12+, kalau HP mendukung blur
     * dan tidak sedang hemat baterai). Dipasangkan dengan peredupan tipis seperti contoh resmi Android;
     * munculnya di-fade oleh sistem.
     */
    private fun setBlur(on: Boolean) {
        if (!attached) return
        val strength = Prefs.int(ctx, Prefs.BLUR).coerceIn(0, 100)
        val want = on && strength > 0 && Build.VERSION.SDK_INT >= 31 && blurSupported()
        if (want == blurOn) return
        blurOn = want
        val flags = WindowManager.LayoutParams.FLAG_BLUR_BEHIND or WindowManager.LayoutParams.FLAG_DIM_BEHIND
        if (want) {
            lp.flags = lp.flags or flags
            lp.dimAmount = 0.04f + 0.10f * strength / 100f
            if (Build.VERSION.SDK_INT >= 31) lp.blurBehindRadius = (dp(40f) * strength / 100f).toInt().coerceAtLeast(1)
        } else {
            lp.flags = lp.flags and flags.inv()
            lp.dimAmount = 0f
            if (Build.VERSION.SDK_INT >= 31) lp.blurBehindRadius = 0
        }
        update(view, lp)
    }

    private fun blurSupported(): Boolean = try {
        Build.VERSION.SDK_INT >= 31 && wm.isCrossWindowBlurEnabled
    } catch (_: Exception) {
        false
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

    private fun setHighRefresh(on: Boolean) {
        if (!attached || bestModeId == 0 || highRefresh == on) return
        if (on) {
            val now = dm.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate ?: 0f
            if (now >= bestRate - 1f) return
        }
        highRefresh = on
        lp.preferredDisplayModeId = if (on) bestModeId else 0
        lp.preferredRefreshRate = if (on) bestRate else 0f
        update(view, lp)
    }

    // ------------------------------------------------------------------ callback dari view

    override fun onIslandTap() {
        if (view.mode == Mode.EXPANDED) {
            (temp ?: top())?.onOpen?.invoke()
            collapse()
        } else if (view.mode == Mode.COMPACT) {
            val t = top()
            if (t != null) showTemp(t, 6000L)
        }
    }

    override fun onIslandSwipeUp() = collapse()

    override fun onIslandInteract() {
        if (temp != null) {
            handler.removeCallbacks(collapseRunnable)
            handler.postDelayed(collapseRunnable, 5000L)
        }
    }

    override fun onIslandActionRun() = collapse()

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

    private inner class TouchView(c: Context) : View(c) {
        init {
            setWillNotDraw(true)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean =
            view.handleTouch(event, (view.width - width) / 2f)
    }

    companion object {
        const val MEDIA_ID = "media"
    }
}
