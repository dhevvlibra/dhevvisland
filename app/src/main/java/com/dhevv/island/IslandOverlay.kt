package com.dhevv.island

import android.accessibilityservice.AccessibilityService
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.BatteryManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.AlarmClock
import android.view.KeyEvent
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
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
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
    val extras = IslandExtras(ctx, this)

    /** Mode hyperaktif: maskot yang nyeletuk sendiri. */
    val buddy: Buddy by lazy {
        Buddy(ctx, object : Buddy.Host {
            override fun buddySay(text: String, mood: Int): Boolean = sayAi(text, mood)
            override fun buddyCanTalk(): Boolean = canBuddyTalk()
            override fun buddyView(): IslandView = view
        })
    }

    // ---- sembunyi otomatis
    private var fgPkg: String? = null
    private var fullscreen = false
    private var insetsWork = false
    private var hiddenState = false
    private var songSeen = ""
    private val gameCache = HashMap<String, Boolean>()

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

    // ---- panel, senter, timer, getar
    private val am = ctx.getSystemService(AudioManager::class.java)
    private val cam = ctx.getSystemService(CameraManager::class.java)
    private val vibrator = ctx.getSystemService(Vibrator::class.java)
    private var torchId: String? = null
    private var torchOn = false
    private var torchChangedAt = 0L
    private var lastPanel: PanelState? = null
    private var favKeys: List<String>? = null
    private var favCache: List<FavApp> = emptyList()
    private val likedKeys = HashSet<String>()
    private var timerEnd = 0L
    private var timerMin = 0
    private var ringtone: Ringtone? = null
    private val panelContent = IslandContent(kind = Kind.PANEL, icon = null, title = "", text = "", key = PANEL_ID, expandOnStart = false)
    private val timerDone = Runnable { finishTimer() }
    private val stopRingtone = Runnable { ringtone?.stop() }
    private val musicFallback = Runnable {
        if (!lives.containsKey(MEDIA_ID)) Island.lastMedia?.let { launchApp(it.pkg) }
    }
    private val torchCb = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchId) {
                torchOn = enabled
                torchChangedAt = SystemClock.elapsedRealtime()
                refreshPanel()
            }
        }
    }

    private val collapseRunnable = Runnable {
        temp = null
        showRest()
    }
    private val mediaExpire = Runnable { removeLive(MEDIA_ID) }
    private val dropRefresh = Runnable { setHighRefresh(false) }
    private val unblur = Runnable { setBlur(false) }
    private val blurOnTask = Runnable { if (view.mode == Mode.EXPANDED) setBlur(true) }
    private val refreshOnTask = Runnable { setHighRefresh(true) }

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
        extras.start()
        dm.registerDisplayListener(displayListener, handler)
        if (Build.VERSION.SDK_INT >= 30) {
            // status bar disembunyikan aplikasi lain = video / game layar penuh
            view.setOnApplyWindowInsetsListener { _, insets ->
                val visible = insets.isVisible(WindowInsets.Type.statusBars())
                if (visible && !insetsWork) {
                    insetsWork = true
                    Island.log("Deteksi layar penuh aktif")
                }
                val full = insetsWork && !visible
                if (full != fullscreen) {
                    fullscreen = full
                    handler.post { applyHide() }
                }
                insets
            }
        }
        torchId = findTorch()
        try {
            cam.registerTorchCallback(torchCb, handler)
        } catch (_: Exception) {
        }
        showRest()
        buddy.start()
        // pemicu tes dari adb (hanya pengirim dengan izin DUMP, yaitu shell / sistem)
        try {
            val f = IntentFilter("com.dhevv.island.TEST")
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(debugRx, f, "android.permission.DUMP", null, Context.RECEIVER_EXPORTED)
            } else {
                ctx.registerReceiver(debugRx, f, "android.permission.DUMP", null)
            }
        } catch (_: Exception) {
        }
        // listener notifikasi bisa tersambung lebih dulu dari island; tanpa ini musik yang sudah
        // diputar sebelum island menyala baru muncul saat lagu berganti
        handler.postDelayed({
            val l = Island.listener
            if (l != null) {
                l.refreshAll()
            } else if (Island.listenerAllowed(ctx)) {
                Island.log("Akses notifikasi belum tersambung → minta sambung ulang")
                Island.rebindListener(ctx)
                handler.postDelayed({
                    if (Island.listener == null && Island.listenerAllowed(ctx)) Island.rebindListener(ctx, hard = true)
                }, 4000L)
            }
        }, 300L)
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        if (!attached) return
        attached = false
        try {
            ctx.unregisterReceiver(debugRx)
        } catch (_: Exception) {
        }
        system.stop()
        extras.stop()
        buddy.stop()
        chat.dismissNow()
        ringtone?.stop()
        try {
            cam.unregisterTorchCallback(torchCb)
        } catch (_: Exception) {
        }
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
        if (extras.holding) {
            Island.log("Notifikasi ditahan (sedang fokus): " + c.title)
            return
        }
        showTemp(c, Prefs.int(ctx, Prefs.NOTIF_SEC).coerceIn(2, 15) * 1000L)
        buddy.onNotif()
    }

    fun onIncomingCall(c: IslandContent) = showTemp(c, 30_000L)

    fun onSystem(c: IslandContent, ms: Long = 2500L) {
        android.util.Log.i("DhevUI", "system ${c.title} ${c.text}")
        val t = temp
        if (t?.kind == Kind.CALL) return
        if (t?.kind == Kind.PANEL && c.kind == Kind.RINGER) {
            refreshPanel()
            return
        }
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
        if (t?.kind == Kind.PANEL && c.kind == Kind.MEDIA) {
            refreshPanel()
            return
        }
        // isi live yang sama & sedang tampil compact: cukup ganti isinya tanpa animasi ulang
        if (t == null && old != null && old.key == c.key && view.mode == Mode.COMPACT && top() === c) {
            view.updateCompact(c)
            return
        }
        // aktivitas kedua berubah isi (mis. timer berjalan): cukup perbarui bulatannya
        if (t == null && old != null && old.key == c.key && view.mode == Mode.COMPACT && top() !== c) {
            view.setSecondary(second())
            return
        }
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
        if (c.playing && c.title != songSeen) {
            songSeen = c.title
            val t = c.title
            val ar = c.text
            handler.postDelayed({ buddy.onSong(t, ar) }, 2500L)
        }
    }

    fun onRecording(start: Long, expand: Boolean) = if (Island.aiListening) Unit else onLive(
        IslandContent(
            kind = Kind.TIMER, icon = null, glyph = "🎙", title = "Sedang merekam",
            text = "Mikrofon sedang dipakai aplikasi", key = REC_ID, accent = C_RED,
            chronoBase = start, expandOnStart = expand,
        )
    )

    fun onRecordingStopped() = removeLive(REC_ID)

    /** Tutup isi sementara dengan id ini tanpa animasi kembali (dipakai saat panggilan diangkat). */
    fun dismissTemp(id: String) {
        if (temp?.id == id) {
            handler.removeCallbacks(collapseRunnable)
            temp = null
        }
    }

    /** Hapus live activity / tutup isi sementara dengan id ini (mis. notifikasinya dihapus). */
    fun removeLive(id: String) {
        val had = lives.remove(id) != null
        val t = temp
        if (t != null && t.id == id) {
            collapse()
        } else if (had && t == null) {
            showRest()
        } else if (had && t?.kind == Kind.PANEL) {
            refreshPanel()
        }
    }

    // ------------------------------------------------------------------ panel

    fun openPanel() {
        if (!attached) return
        val p = buildPanel()
        lastPanel = p
        view.setPanel(p, resetPage = true)
        showTemp(panelContent, PANEL_MS)
    }

    private fun refreshPanel() {
        if (temp?.kind != Kind.PANEL) return
        val p = buildPanel()
        lastPanel = p
        view.setPanel(p)
    }

    private val canGlobal: Boolean get() = a11y && Build.VERSION.SDK_INT >= 28

    fun refreshPanelPublic() = refreshPanel()

    /** Getar + bunyi pendek (timer fokus selesai, acara dimulai, pengingat agenda). */
    fun alert(strong: Boolean = true) {
        try {
            vibrator?.vibrate(
                if (strong) VibrationEffect.createWaveform(longArrayOf(0, 220, 140, 220), -1)
                else VibrationEffect.createOneShot(120L, VibrationEffect.DEFAULT_AMPLITUDE)
            )
        } catch (_: Exception) {
        }
        try {
            RingtoneManager.getRingtone(ctx, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))?.play()
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------------ sembunyi otomatis

    /** Dipanggil layanan Aksesibilitas setiap aplikasi di depan berganti (hanya nama paket). */
    fun setForegroundApp(pkg: String) {
        if (pkg == fgPkg) return
        fgPkg = pkg
        applyHide()
        buddy.onApp(pkg)
    }

    private fun isGame(pkg: String): Boolean = gameCache.getOrPut(pkg) {
        try {
            val ai = ctx.packageManager.getApplicationInfo(pkg, 0)
            @Suppress("DEPRECATION")
            ai.category == ApplicationInfo.CATEGORY_GAME || (ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0
        } catch (_: Exception) {
            false
        }
    }

    private fun applyHide() {
        if (!attached) return
        val p = fgPkg
        val byApp = p != null && (Prefs.hiddenApps(ctx).contains(p) || (Prefs.feature(ctx, Prefs.HIDE_GAMES) && isGame(p)))
        val hide = byApp || (fullscreen && Prefs.feature(ctx, Prefs.HIDE_FULLSCREEN))
        if (hide == hiddenState) return
        hiddenState = hide
        Island.log(if (hide) "Island disembunyikan" + (if (byApp) " ($p)" else " (layar penuh)") else "Island tampil lagi")
        view.setForceHidden(hide)
        val t = temp
        updateTouch(if (t != null) Mode.EXPANDED else if (top() != null) Mode.COMPACT else Mode.IDLE, t ?: top())
    }

    override fun doubleTapEnabled(): Boolean = Prefs.int(ctx, Prefs.DOUBLE_ACTION) != 0

    override fun onIslandDoubleTap() {
        haptic(true)
        when (Prefs.int(ctx, Prefs.DOUBLE_ACTION)) {
            1 -> toggleTorch()
            2 -> {
                val m = lives[MEDIA_ID]
                if (m?.onToggle != null) m.onToggle.invoke() else mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            }
            3 -> globalAfterCollapse(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT, 300L)
            4 -> globalAfterCollapse(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN, 150L)
            5 -> {
                val fav = Prefs.favorites(ctx).firstOrNull()
                if (fav != null) launchApp(fav) else Toast.makeText(ctx, "Belum ada aplikasi favorit", Toast.LENGTH_SHORT).show()
            }
            6 -> toggleSilent()
            7 -> openChat(null)
        }
    }

    private fun buildPanel(): PanelState {
        val bi = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bi?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = bi?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else 0
        val charging = (bi?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val alarm = try {
            ctx.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime
        } catch (_: Exception) {
            null
        }
        val pm = ctx.packageManager
        val favList = Prefs.favorites(ctx)
        if (favList != favKeys) {
            favKeys = favList
            favCache = favList.mapNotNull { pkg ->
                try {
                    val ai = pm.getApplicationInfo(pkg, 0)
                    FavApp(pkg, pm.getApplicationLabel(ai).toString(), pm.getApplicationIcon(ai))
                } catch (_: Exception) {
                    null
                }
            }
        }
        val favs = favCache
        return PanelState(
            battery = pct,
            charging = charging,
            alarm = alarm?.let { SimpleDateFormat("HH:mm", Locale.US).format(Date(it)) },
            torch = torchOn,
            hasTorch = torchId != null,
            vibrate = am.ringerMode != AudioManager.RINGER_MODE_NORMAL,
            canGlobal = canGlobal,
            favs = favs,
            music = Island.lastMedia,
            timerRunning = timerEnd > 0L,
            media = lives[MEDIA_ID],
            liked = lives[MEDIA_ID]?.let { likedKeys.contains(it.key) } ?: false,
            timerEnd = timerEnd,
            focusPhase = extras.focusPhase,
            focusEnd = extras.focusEnd,
            agenda = if (Agenda.enabled(ctx)) extras.agendaCache else emptyList(),
            agendaAllowed = Agenda.enabled(ctx),
            countdown = Prefs.countdowns(ctx).firstOrNull { it.at > System.currentTimeMillis() },
            ringer = when (am.ringerMode) {
                AudioManager.RINGER_MODE_VIBRATE -> 1
                AudioManager.RINGER_MODE_SILENT -> 2
                else -> 0
            },
        )
    }

    override fun onPanel(code: Int) {
        haptic(false)
        extend()
        when (code) {
            PanelCode.CLOCK -> {
                launch(Intent(AlarmClock.ACTION_SHOW_ALARMS))
                collapse()
            }
            PanelCode.TORCH -> toggleTorch()
            PanelCode.SHOT -> globalAfterCollapse(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT, 550L, 230L)
            PanelCode.LOCK -> globalAfterCollapse(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN, 250L, 260L)
            PanelCode.RECENTS -> globalAfterCollapse(AccessibilityService.GLOBAL_ACTION_RECENTS, 0L)
            PanelCode.CALENDAR -> handler.postDelayed({
                launch(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR))
                collapse()
            }, 230L)
            PanelCode.SETTINGS -> {
                launch(Intent(ctx, MainActivity::class.java))
                collapse()
            }
            PanelCode.M_TOGGLE -> {
                val m = lives[MEDIA_ID]
                if (m?.onToggle != null) m.onToggle.invoke() else playLastMusic()
            }
            PanelCode.M_PREV -> {
                val m = lives[MEDIA_ID]
                if (m?.onPrev != null) m.onPrev.invoke() else mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            }
            PanelCode.M_NEXT -> {
                val m = lives[MEDIA_ID]
                if (m?.onNext != null) m.onNext.invoke() else mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
            }
            PanelCode.M_LIKE -> likeCurrent()
            PanelCode.FOCUS -> {
                temp = null
                extras.startFocus()
            }
            PanelCode.FOCUS_STOP -> extras.stopFocus()
            PanelCode.AGENDA -> {
                Agenda.openCalendar(ctx)
                collapse()
            }
            PanelCode.COUNTDOWN -> {
                launch(Intent(ctx, MainActivity::class.java))
                collapse()
            }
            PanelCode.RINGER -> toggleRinger()
            PanelCode.FAV_SETUP -> {
                launch(Intent(ctx, AppsActivity::class.java).putExtra(AppsActivity.EXTRA_FAV, true))
                collapse()
            }
            PanelCode.MUSIC_OPEN -> {
                Island.lastMedia?.let { launchApp(it.pkg) }
                collapse()
            }
            PanelCode.T1 -> startTimer(1)
            PanelCode.T5 -> startTimer(5)
            PanelCode.T10 -> startTimer(10)
            PanelCode.T_CANCEL -> cancelTimer()
            else -> if (code >= PanelCode.FAV0) {
                lastPanel?.favs?.getOrNull(code - PanelCode.FAV0)?.let { launchApp(it.pkg) }
                collapse()
            }
        }
    }

    private fun globalAfterCollapse(action: Int, delayMs: Long, showFirst: Long = 0L) {
        if (!canGlobal) {
            Toast.makeText(ctx, "Fitur ini butuh mode Aksesibilitas", Toast.LENGTH_SHORT).show()
            return
        }
        // showFirst: beri waktu animasi tombol aktif terlihat dulu sebelum panel menutup
        handler.postDelayed({
            collapse()
            handler.postDelayed({ (ctx as? AccessibilityService)?.performGlobalAction(action) }, delayMs)
        }, showFirst)
    }

    private fun findTorch(): String? = try {
        cam.cameraIdList.firstOrNull { id ->
            cam.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
    } catch (_: Exception) {
        null
    }

    private fun toggleTorch() {
        val id = torchId ?: return
        try {
            cam.setTorchMode(id, !torchOn)
        } catch (_: Exception) {
            Toast.makeText(ctx, "Senter sedang dipakai aplikasi lain", Toast.LENGTH_SHORT).show()
        }
    }

    /** Tombol lonceng di panel: dering <-> senyap (atau getar, sesuai pengaturan). */
    private fun toggleRinger() {
        val target = if (Prefs.int(ctx, Prefs.BELL_MODE) == 1) AudioManager.RINGER_MODE_VIBRATE else AudioManager.RINGER_MODE_SILENT
        setRinger(if (am.ringerMode == AudioManager.RINGER_MODE_NORMAL) target else AudioManager.RINGER_MODE_NORMAL)
        handler.postDelayed({ refreshPanel() }, 150L)
    }

    /** Senyap <-> dering (untuk tahan lama & ketuk dua kali). */
    private fun toggleSilent() {
        setRinger(if (am.ringerMode == AudioManager.RINGER_MODE_NORMAL) AudioManager.RINGER_MODE_SILENT else AudioManager.RINGER_MODE_NORMAL)
        handler.postDelayed({ refreshPanel() }, 150L)
    }

    private fun setRinger(mode: Int) {
        try {
            am.ringerMode = mode
            if (mode == AudioManager.RINGER_MODE_SILENT && am.ringerMode != AudioManager.RINGER_MODE_SILENT) {
                // beberapa ROM menolak tanpa izin; coba lewat getar dulu
                am.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                am.ringerMode = AudioManager.RINGER_MODE_SILENT
            }
        } catch (_: SecurityException) {
            Toast.makeText(ctx, "Izinkan akses Jangan Ganggu untuk Dhev Island", Toast.LENGTH_LONG).show()
            try {
                ctx.startActivity(
                    Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            } catch (_: Exception) {
            }
        } catch (_: Exception) {
            Toast.makeText(ctx, "Tidak bisa mengubah mode dering", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onPanelSeek(fraction: Float) {
        extend()
        val m = lives[MEDIA_ID] ?: return
        if (m.mediaDur > 0L) m.onSeek?.invoke((fraction * m.mediaDur).toLong())
    }

    private fun mediaKey(code: Int) {
        try {
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        } catch (_: Exception) {
        }
    }

    /** ♡: pakai tombol "suka" bawaan pemutar musik (kalau pemutarnya menyediakannya). */
    private fun likeCurrent() {
        val m = lives[MEDIA_ID]
        if (m == null) {
            Toast.makeText(ctx, "Putar lagu dulu", Toast.LENGTH_SHORT).show()
            return
        }
        val ok = m.onLike?.invoke() ?: false
        if (ok) {
            if (!likedKeys.add(m.key)) likedKeys.remove(m.key)
            refreshPanel()
        } else {
            Toast.makeText(ctx, "Aplikasi musik ini tidak menyediakan tombol suka", Toast.LENGTH_SHORT).show()
        }
    }

    private fun playLastMusic() {
        // tombol "play" dikirim ke pemutar terakhir; kalau tidak ada yang merespons, buka aplikasinya
        try {
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
        } catch (_: Exception) {
        }
        handler.removeCallbacks(musicFallback)
        handler.postDelayed(musicFallback, 1500L)
    }

    // ------------------------------------------------------------------ teman AI

    /** Nyalakan / matikan mode hyperaktif (dengan sapaan / pamit). */
    fun setHyper(on: Boolean) = buddy.setEnabled(on)

    /** Buka obrolan. seed = celetukan yang sedang dibalas (jadi konteks). */
    fun openChat(seed: String?) {
        if (!attached) return
        handler.removeCallbacks(collapseRunnable)
        chat.show(seed)
    }

    /** Kotak obrolan yang tinggal di lapisan yang sama dengan island (di atas status bar). */
    val chat: ChatPanel by lazy { ChatPanel(ctx, this) }

    /** Jendela obrolan: layar penuh transparan, bisa fokus (untuk keyboard), di atas status bar. */
    fun addChatWindow(v: View): Boolean {
        val p = WindowManager.LayoutParams()
        baseParams(p, "DhevIslandChat")
        p.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        p.width = WindowManager.LayoutParams.MATCH_PARENT
        p.height = WindowManager.LayoutParams.MATCH_PARENT
        p.y = 0
        p.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING or WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
        if (Build.VERSION.SDK_INT >= 30) p.fitInsetsTypes = 0
        val strength = Prefs.int(ctx, Prefs.BLUR).coerceIn(0, 100)
        if (strength > 0 && blurSupported()) {
            p.flags = p.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            if (Build.VERSION.SDK_INT >= 31) p.blurBehindRadius = (dp(40f) * strength / 100f).toInt().coerceAtLeast(1)
        }
        return try {
            wm.addView(v, p)
            true
        } catch (e: Exception) {
            Island.log("Obrolan gagal dibuka: " + e.message)
            false
        }
    }

    fun removeChatWindow(v: View) {
        try {
            wm.removeView(v)
        } catch (_: Exception) {
        }
    }

    /** Saat mic dipakai / dialog izin tampil: jendela obrolan sementara tidak menangkap sentuhan & fokus. */
    fun setChatPassive(v: View, passive: Boolean) {
        val p = v.layoutParams as? WindowManager.LayoutParams ?: return
        val f = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        p.flags = if (passive) p.flags or f else p.flags and f.inv()
        update(v, p)
    }

    private var chatOpen = false

    /** Bentuk island saat ini (layar obrolan mulai tumbuh dari sini). */
    fun shapeNow(): FloatArray = view.shapeNow()

    /** Bentuk island setelah obrolan ditutup (layar obrolan menyusut ke sini). */
    fun restShape(): FloatArray = view.restShape()

    fun speedFactor(): Float = view.speedFactor()

    /**
     * Serah terima dengan layar obrolan. on = island disembunyikan seketika (kotak obrolan yang
     * bentuknya sama persis menggantikan), off = island muncul lagi seketika di bentuk istirahatnya.
     */
    fun chatHandoff(on: Boolean) {
        if (chatOpen == on) return
        chatOpen = on
        if (on) {
            view.setHandoff(true)
            if (temp != null) collapse()
            setBlur(false)
        } else {
            view.setHandoff(false)
        }
        val t = temp
        updateTouch(if (t != null) Mode.EXPANDED else if (top() != null) Mode.COMPACT else Mode.IDLE, t ?: top())
    }

    /** Ekspresi maskot (dipakai layar obrolan). */
    fun mascotMood(mood: Int, ms: Long = 2200L) = view.mascotMood(mood, ms)

    private fun canBuddyTalk(): Boolean {
        if (!attached || hiddenState || chatOpen || temp != null || extras.holding) return false
        val t = top()
        return t == null || (t.kind != Kind.CALL && t.id != REC_ID && t.kind != Kind.NAV)
    }

    /** Tampilkan celetukan / ucapan teman AI di island. */
    private fun sayAi(text: String, mood: Int): Boolean {
        if (!attached || hiddenState) return false
        val t = temp
        if (t != null && (t.kind == Kind.CALL || t.kind == Kind.PANEL)) return false
        val ms = (4500L + text.length * 35L).coerceAtMost(8000L)
        val c = IslandContent(
            kind = Kind.NOTIFICATION, icon = Ai.avatar(ctx), title = Ai.name(ctx), text = text,
            key = AI_ID + SystemClock.uptimeMillis(), id = AI_ID, accent = Ai.PURPLE,
            actions = listOf(IslandAction("Balas 💬") { openChat(text) }),
            onOpen = { openChat(text) },
        )
        view.mascotMood(mood, ms + 2500L)
        showTemp(c, ms)
        android.util.Log.i("DhevAI", "say: $text")
        return true
    }

    private fun launch(i: Intent) {
        try {
            ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }

    private fun launchApp(pkg: String) {
        ctx.packageManager.getLaunchIntentForPackage(pkg)?.let { launch(it) }
    }

    // ------------------------------------------------------------------ timer cepat

    private fun startTimer(min: Int) {
        timerMin = min
        timerEnd = System.currentTimeMillis() + min * 60_000L
        handler.removeCallbacks(timerDone)
        handler.postDelayed(timerDone, min * 60_000L)
        temp = null
        onLive(
            IslandContent(
                kind = Kind.TIMER, icon = null, glyph = "⏱", title = "Timer $min menit",
                text = "Timer cepat", key = TIMER_ID, accent = C_ORANGE,
                chronoBase = timerEnd, countDown = true,
                actions = listOf(IslandAction("Batal") { cancelTimer() }),
            )
        )
    }

    private fun cancelTimer() {
        handler.removeCallbacks(timerDone)
        timerEnd = 0L
        removeLive(TIMER_ID)
        refreshPanel()
    }

    private fun finishTimer() {
        timerEnd = 0L
        removeLive(TIMER_ID)
        try {
            vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 300, 200, 300, 200, 300), -1))
        } catch (_: Exception) {
        }
        try {
            ringtone?.stop()
            ringtone = RingtoneManager.getRingtone(ctx, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
            ringtone?.play()
            handler.removeCallbacks(stopRingtone)
            handler.postDelayed(stopRingtone, 8000L)
        } catch (_: Exception) {
        }
        temp = null
        showTemp(
            IslandContent(
                kind = Kind.TIMER, icon = null, glyph = "⏰", title = "Timer selesai",
                text = "$timerMin menit sudah lewat", key = "timer-done", accent = C_ORANGE,
                actions = listOf(IslandAction("Tutup") { ringtone?.stop() }),
            ),
            15_000L,
        )
    }

    // ------------------------------------------------------------------ getar halus

    private fun haptic(strong: Boolean) {
        if (!Prefs.feature(ctx, Prefs.HAPTIC)) return
        try {
            val v = vibrator ?: return
            if (Build.VERSION.SDK_INT >= 29) {
                v.vibrate(VibrationEffect.createPredefined(if (strong) VibrationEffect.EFFECT_HEAVY_CLICK else VibrationEffect.EFFECT_TICK))
            } else {
                v.vibrate(VibrationEffect.createOneShot(if (strong) 25L else 8L, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (_: Exception) {
        }
    }

    private fun extend() {
        if (temp != null) {
            handler.removeCallbacks(collapseRunnable)
            handler.postDelayed(collapseRunnable, if (temp?.kind == Kind.PANEL) PANEL_MS else 5000L)
        }
    }

    // ------------------------------------------------------------------ state

    private fun rank(c: IslandContent): Int = when (c.kind) {
        Kind.CALL -> 6
        Kind.NAV -> 5
        Kind.TIMER -> if (c.id == REC_ID) 7 else 4
        Kind.MEDIA -> if (c.playing) 3 else 1
        Kind.LIVE, Kind.PROGRESS -> 2
        Kind.NET -> 1
        else -> 0
    }

    /** Aktivitas yang dipilih lewat geser kiri/kanan (selama tidak ada yang lebih penting). */
    private var pinned: String? = null

    private fun bestOf(exclude: IslandContent?): IslandContent? {
        var best: IslandContent? = null
        for (c in lives.values) {
            if (c === exclude) continue
            val b = best
            if (b == null || rank(c) > rank(b) || (rank(c) == rank(b) && c.since > b.since)) best = c
        }
        return best
    }

    private fun top(): IslandContent? {
        val best = bestOf(null)
        val p = pinned?.let { lives[it] }
        if (p != null && best != null && p !== best && rank(best) < 6) return p
        return best
    }

    /** Aktivitas kedua (tampil sebagai bulatan kecil di kanan island). */
    private fun second(): IslandContent? {
        if (!Prefs.feature(ctx, Prefs.F_SPLIT)) return null
        val t = top() ?: return null
        return bestOf(t)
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
        view.setSecondary(second())
        updateTouch(mode, c)
        handler.removeCallbacks(unblur)
        handler.removeCallbacks(blurOnTask)
        if (mode == Mode.EXPANDED) handler.post(blurOnTask) else if (blurOn) handler.postDelayed(unblur, 180L)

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
        val hidden = chatOpen || (mode == Mode.IDLE && !view.idleVisible()) || (hiddenState && !(mode == Mode.EXPANDED && c?.kind == Kind.CALL))
        val m = dp(6f)
        val extra = if (mode == Mode.COMPACT && second() != null) view.secondaryExtra() * 2f else 0f
        val w = if (hidden) 1 else (view.targetW(mode, c) + m * 2 + extra).toInt()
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
        val want = !chatOpen && on && strength > 0 && Build.VERSION.SDK_INT >= 31 && blurSupported()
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
        when (view.mode) {
            Mode.EXPANDED -> {
                val t = temp
                if (t?.kind == Kind.PANEL) {
                    extend()
                    return
                }
                (t ?: top())?.onOpen?.invoke()
                collapse()
            }
            Mode.COMPACT -> {
                val t = top()
                if (t != null) showTemp(t, 6000L)
            }
            Mode.IDLE -> openPanel()
        }
    }

    override fun onIslandLongPress() {
        haptic(true)
        when (Prefs.int(ctx, Prefs.LONG_ACTION)) {
            1 -> if (canGlobal) {
                handler.postDelayed({ (ctx as? AccessibilityService)?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT) }, 300L)
            } else {
                toggleTorch()
            }
            2 -> toggleTorch()
            3 -> if (canGlobal) (ctx as? AccessibilityService)?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
            4 -> openPanel()
            5 -> toggleSilent()
            6 -> openChat(null)
            else -> {}
        }
    }

    override fun onIslandHaptic(strong: Boolean) = haptic(strong)

    override fun onIslandSwipeUp() = collapse()

    override fun onSecondaryTap() {
        val s = second() ?: return
        haptic(false)
        showTemp(s, 6000L)
    }

    override fun onIslandSwap(dir: Int) {
        val s = second() ?: return
        pinned = s.id
        showRest()
    }

    private val debugRx = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.getStringExtra("code")) {
                "split" -> {
                    onMedia(IslandContent(
                        kind = Kind.MEDIA, icon = ctx.applicationInfo.loadIcon(ctx.packageManager), title = "Tes lagu", text = "Dhev",
                        key = "test-media", id = MEDIA_ID, playing = true,
                        mediaPos = 10_000L, mediaDur = 200_000L, mediaPosAt = SystemClock.elapsedRealtime(),
                    ))
                    handler.postDelayed({
                        onLive(IslandContent(
                            kind = Kind.TIMER, icon = ctx.applicationInfo.loadIcon(ctx.packageManager), title = "Timer", text = "Tes",
                            key = "test-timer", accent = C_ORANGE, chronoBase = System.currentTimeMillis() + 60_000L, countDown = true,
                        ))
                    }, 800L)
                }
                "swap" -> onIslandSwap(1)
                "sec" -> onSecondaryTap()
                "clear" -> {
                    removeLive("test-timer")
                    onMedia(null)
                }
            }
            android.util.Log.i("DhevUI", "test ${i.getStringExtra("code")} top=${top()?.title} second=${second()?.title}")
        }
    }

    /** Titik privasi dari SystemWatcher (kamera / mikrofon sedang dipakai). */
    fun onPrivacy(cam: Boolean, mic: Boolean) {
        if (!attached) return
        // senter island sendiri bisa membuat kamera "sibuk" di sebagian HP
        val camReal = cam && !torchOn && SystemClock.elapsedRealtime() - torchChangedAt > 1500L
        android.util.Log.i("DhevUI", "privacy cam=$camReal mic=$mic")
        view.setPrivacy(camReal, mic)
    }

    override fun onIslandInteract() = extend()

    override fun onIslandActionRun() = collapse()

    override fun onIslandAnimStart() {
        handler.removeCallbacks(dropRefresh)
        if (!highRefresh) {
            handler.removeCallbacks(refreshOnTask)
            handler.post(refreshOnTask)
        }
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
        const val PANEL_ID = "panel"
        const val TIMER_ID = "dhev-timer"
        const val REC_ID = "recording"
        const val AI_ID = "dhev-ai"
        const val PANEL_MS = 8000L
    }
}
