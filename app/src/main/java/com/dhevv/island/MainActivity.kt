package com.dhevv.island

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var status: TextView
    private val longNames = arrayOf("Tidak ada", "Screenshot", "Senter", "Kunci layar", "Buka panel")
    private val bgColor = Color.argb(255, 11, 11, 15)
    private val handler = Handler(Looper.getMainLooper())
    private val clearTestMedia = Runnable { Island.overlay?.onMedia(null) }
    private val clearTestTimer = Runnable { Island.overlay?.removeLive("test-timer") }
    private var dlProgress = 0
    private val dlStep = object : Runnable {
        override fun run() {
            val o = Island.overlay ?: return
            dlProgress += 4
            if (dlProgress >= 100) {
                o.removeLive("test-dl")
                return
            }
            o.onLive(
                IslandContent(
                    kind = Kind.PROGRESS, icon = getDrawable(R.drawable.ic_launcher),
                    title = "Mengunduh video_liburan.mp4", text = "$dlProgress%  ·  Chrome",
                    key = "test-dl", accent = C_BLUE, progress = dlProgress / 100f,
                )
            )
            handler.postDelayed(this, 300L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bgColor
        window.navigationBarColor = bgColor

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }

        root.addView(TextView(this).apply {
            text = "Dynamic Island"
            textSize = 28f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(label("Untuk semua aplikasi: notifikasi & balas cepat, musik, panggilan, timer, unduhan, dan event sistem."))

        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            setPadding(0, dp(16), 0, dp(8))
        }
        root.addView(status)

        // ------------------------------------------------------------ setup
        root.addView(header("1. MODE TERBAIK (disarankan)"))
        root.addView(label(
            "Lewat Aksesibilitas: island tampil di atas status bar dan bisa ditap. " +
                "Kalau tombolnya tidak bisa dinyalakan: Info aplikasi → ⋮ → Izinkan setelan terbatas."
        ))
        root.addView(button("Buka Aksesibilitas → aktifkan Dhev Island") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(button("Buka Info aplikasi (setelan terbatas)") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        })

        root.addView(header("2. IZIN WAJIB"))
        root.addView(button("Izinkan akses notifikasi (semua aplikasi & musik)") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        root.addView(button("Izinkan notifikasi aplikasi ini (Android 13+)") {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        })
        root.addView(button("Bebaskan dari penghemat baterai") {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        })

        // ------------------------------------------------------------ fitur
        root.addView(header("FITUR"))
        root.addView(toggle("Musik & video (semua pemutar)", Prefs.F_MEDIA, true))
        root.addView(toggle("Panggilan masuk & panggilan berjalan", Prefs.F_CALL, true))
        root.addView(toggle("Timer, stopwatch & perekam", Prefs.F_TIMER, true))
        root.addView(toggle("Unduhan, upload & instalasi", Prefs.F_PROGRESS, true))
        root.addView(toggle("Mode dering / getar / senyap", Prefs.F_RINGER, true))
        root.addView(toggle("Headset & earbuds Bluetooth", Prefs.F_DEVICE, true))
        root.addView(toggle("Charging & baterai lemah", Prefs.F_BATTERY, true))
        root.addView(toggle("Tampilkan juga notifikasi senyap", Prefs.SHOW_SILENT, false))
        root.addView(toggle("Sembunyikan isi pesan (privasi)", Prefs.HIDE_CONTENT, false))
        root.addView(button("Pilih aplikasi yang tampil…") {
            startActivity(Intent(this, AppsActivity::class.java))
        })

        // ------------------------------------------------------------ panel
        root.addView(header("PANEL & SENTUHAN"))
        root.addView(label(
            "Ketuk island saat sedang tidak dipakai untuk membuka panel: jam, baterai, tombol cepat, " +
                "aplikasi favorit, lagu terakhir, dan timer cepat."
        ))
        root.addView(button("Pilih aplikasi favorit (maks ${Prefs.MAX_FAVS})…") {
            startActivity(Intent(this, AppsActivity::class.java).putExtra(AppsActivity.EXTRA_FAV, true))
        })
        root.addView(Button(this).apply {
            isAllCaps = false
            text = "Tekan lama island: " + longNames[Prefs.int(this@MainActivity, Prefs.LONG_ACTION).coerceIn(0, 4)]
            setOnClickListener {
                val next = (Prefs.int(this@MainActivity, Prefs.LONG_ACTION) + 1) % longNames.size
                Prefs.setInt(this@MainActivity, Prefs.LONG_ACTION, next)
                text = "Tekan lama island: " + longNames[next]
            }
        })
        root.addView(toggle("Getar halus saat menyentuh island", Prefs.HAPTIC, true))
        root.addView(button("Tes panel") {
            val o = Island.overlay
            if (o == null) toast("Aktifkan island dulu") else o.openPanel()
        })

        // ------------------------------------------------------------ ukuran
        root.addView(header("UKURAN"))
        root.addView(label("Lebar saat island terbuka, dalam persen lebar layar. Otomatis pindah saat tablet diputar."))
        root.addView(slider("Lebar terbuka – potret", Prefs.EXP_PORT, 40, 95, "%") { test("notif") })
        root.addView(slider("Lebar terbuka – lanskap", Prefs.EXP_LAND, 25, 80, "%") { test("notif") })
        root.addView(header("EFEK"))
        root.addView(label("Blur: layar di belakang jadi buram halus saat island terbuka (Android 12+, mati otomatis saat hemat baterai). 0 = mati."))
        root.addView(slider("Blur latar saat terbuka", Prefs.BLUR, 0, 100, "%") { test("notif") })
        root.addView(slider("Bayangan di sekitar island", Prefs.SHADOW, 0, 100, "%") { test("notif") })
        root.addView(label(blurStatus()))
        root.addView(header("LAINNYA"))
        root.addView(slider("Lama notifikasi tampil", Prefs.NOTIF_SEC, 2, 15, " detik"))
        root.addView(toggle("Tampilkan pill hitam saat idle", Prefs.SHOW_IDLE, true, applyLive = true))
        root.addView(slider("Jarak dari atas", Prefs.TOP, 0, 80, " dp"))
        root.addView(slider("Lebar pill", Prefs.PILL_W, 60, 220, " dp"))
        root.addView(slider("Tinggi pill", Prefs.PILL_H, 20, 44, " dp"))

        // ------------------------------------------------------------ tes
        root.addView(header("TES"))
        root.addView(toggle("Tampilkan FPS setelah tiap animasi", Prefs.SHOW_FPS, false))
        root.addView(button("Tes notifikasi chat (dengan tombol)") { test("notif") })
        root.addView(button("Tes musik (hilang sendiri setelah 15 detik)") { test("media") })
        root.addView(button("Tes panggilan masuk") { test("call") })
        root.addView(button("Tes timer 1 menit") { test("timer") })
        root.addView(button("Tes unduhan") { test("dl") })
        root.addView(button("Tes charging") { test("charge") })

        // ------------------------------------------------------------ cadangan
        root.addView(header("MODE CADANGAN (kalau Aksesibilitas tidak bisa dipakai)"))
        root.addView(button("Izinkan tampil di atas aplikasi lain") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        root.addView(button("Aktifkan mode cadangan") {
            if (Island.a11yActive) {
                toast("Mode Aksesibilitas sudah aktif, tidak perlu mode cadangan")
                return@button
            }
            if (!Settings.canDrawOverlays(this)) {
                toast("Aktifkan izin tampil di atas aplikasi lain dulu")
                return@button
            }
            Prefs.setBool(this, Prefs.ENABLED, true)
            startForegroundService(Intent(this, IslandService::class.java))
            handler.postDelayed({ refreshStatus() }, 700)
        })
        root.addView(button("Matikan island") {
            Prefs.setBool(this, Prefs.ENABLED, false)
            stopService(Intent(this, IslandService::class.java))
            if (Island.a11yActive) {
                toast("Mode Aksesibilitas: matikan Dhev Island dari menu Aksesibilitas")
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            handler.postDelayed({ refreshStatus() }, 400)
        })

        root.addView(label(
            "Tips HyperOS:\n" +
                "• Layar → Kecepatan refresh → 120 Hz / Kustom, supaya animasi tidak turun fps.\n" +
                "• Info aplikasi → Mulai otomatis: ON, Hemat baterai: Tanpa batasan."
        ))

        val scroll = ScrollView(this).apply { setBackgroundColor(bgColor) }
        val w = minOf(dp(560), resources.displayMetrics.widthPixels)
        scroll.addView(root, FrameLayout.LayoutParams(w, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        val overlayOk = Settings.canDrawOverlays(this)
        val listeners = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: ""
        val listenerOk = listeners.contains(packageName)

        @Suppress("DEPRECATION")
        val d = windowManager.defaultDisplay
        val maxHz = d.supportedModes.maxOf { it.refreshRate }
        val hz = String.format(Locale.US, "%.0f Hz (maks %.0f Hz)", d.refreshRate, maxHz)

        status.text = "${tick(Island.a11yActive)}  Mode Aksesibilitas (terbaik)\n" +
            "${tick(listenerOk)}  Akses notifikasi (semua aplikasi & musik)\n" +
            "${tick(overlayOk)}  Izin overlay (mode cadangan)\n" +
            "${tick(Island.overlay != null)}  Island sedang tampil\n" +
            "Refresh rate layar sekarang: $hz"
    }

    private fun test(what: String) {
        val o = Island.overlay
        if (o == null) {
            toast("Aktifkan island dulu")
            return
        }
        val icon = getDrawable(R.drawable.ic_launcher)
        when (what) {
            "notif" -> o.onNotification(
                IslandContent(
                    kind = Kind.NOTIFICATION, icon = icon,
                    title = "Nizan", text = "Bro, jadi nonton Persib malam ini? Aku udah booking tempat di depan layar besar.",
                    key = "test-" + System.nanoTime(),
                    actions = listOf(
                        IslandAction("Balas") { toast("Tes: tombol Balas ditekan") },
                        IslandAction("Tandai dibaca") { toast("Tes: Tandai dibaca") },
                    ),
                )
            )
            "media" -> {
                o.onMedia(
                    IslandContent(
                        kind = Kind.MEDIA, icon = icon, title = "Lagu Contoh", text = "Artis Keren",
                        key = "test-media", id = IslandOverlay.MEDIA_ID, playing = true,
                        mediaPos = 42_000L, mediaDur = 215_000L, mediaPosAt = SystemClock.elapsedRealtime(),
                    )
                )
                handler.removeCallbacks(clearTestMedia)
                handler.postDelayed(clearTestMedia, 15_000L)
            }
            "call" -> o.onIncomingCall(
                IslandContent(
                    kind = Kind.CALL, icon = icon, title = "Leya", text = "Panggilan masuk · WhatsApp",
                    key = "test-call", accent = C_GREEN,
                    actions = listOf(
                        IslandAction("Tolak") { toast("Tes: Tolak") },
                        IslandAction("Jawab") { toast("Tes: Jawab") },
                    ),
                )
            )
            "timer" -> {
                o.onLive(
                    IslandContent(
                        kind = Kind.TIMER, icon = icon, title = "Timer", text = "Tes timer 1 menit",
                        key = "test-timer", accent = C_ORANGE,
                        chronoBase = System.currentTimeMillis() + 60_000L, countDown = true,
                    )
                )
                handler.removeCallbacks(clearTestTimer)
                handler.postDelayed(clearTestTimer, 60_000L)
            }
            "dl" -> {
                handler.removeCallbacks(dlStep)
                dlProgress = 0
                handler.post(dlStep)
            }
            "charge" -> o.onCharging(
                IslandContent(
                    kind = Kind.CHARGING, icon = null, title = "Mengisi daya", text = "62%",
                    key = "charging", progress = 0.62f,
                )
            )
        }
    }

    private fun blurStatus(): String {
        val ok = Build.VERSION.SDK_INT >= 31 && try {
            windowManager.isCrossWindowBlurEnabled
        } catch (_: Exception) {
            false
        }
        return if (ok) "✓ Tablet ini mendukung blur sekarang." else "✗ Blur sedang tidak tersedia (hemat baterai aktif atau perangkat tidak mendukung). Bayangan tetap jalan."
    }

    private fun tick(ok: Boolean) = if (ok) "✓" else "✗"

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    // ---------------------------------------------------------------- helper UI

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun header(t: String) = TextView(this).apply {
        text = t
        setTextColor(Color.WHITE)
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(22), 0, dp(4))
    }

    private fun label(t: String) = TextView(this).apply {
        text = t
        setTextColor(Color.argb(255, 170, 170, 182))
        textSize = 13f
        setPadding(0, dp(6), 0, dp(6))
    }

    private fun button(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun toggle(t: String, key: String, def: Boolean, applyLive: Boolean = false) = Switch(this).apply {
        text = t
        textSize = 15f
        setTextColor(Color.WHITE)
        setPadding(0, dp(8), 0, dp(8))
        isChecked = Prefs.bool(this@MainActivity, key, def)
        setOnCheckedChangeListener { _, checked ->
            Prefs.setBool(this@MainActivity, key, checked)
            if (applyLive) Island.overlay?.applyPrefs()
        }
    }

    /** [onRelease]: dipanggil saat slider dilepas (mis. untuk langsung pamer lebar baru). */
    private fun slider(title: String, key: String, min: Int, max: Int, unit: String, onRelease: (() -> Unit)? = null): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val cur = Prefs.int(this, key).coerceIn(min, max)
        val tv = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(0, dp(10), 0, 0)
            text = "$title: $cur$unit"
        }
        val sb = SeekBar(this).apply {
            this.max = max - min
            progress = cur - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    val v = p + min
                    tv.text = "$title: $v$unit"
                    if (fromUser) {
                        Prefs.setInt(this@MainActivity, key, v)
                        Island.overlay?.applyPrefs()
                    }
                }

                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {
                    onRelease?.invoke()
                }
            })
        }
        box.addView(tv)
        box.addView(sb)
        return box
    }
}
