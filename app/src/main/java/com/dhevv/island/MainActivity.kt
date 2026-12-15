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
    private val bgColor = Color.argb(255, 11, 11, 15)
    private val handler = Handler(Looper.getMainLooper())
    private val clearTestMedia = Runnable { Island.overlay?.onMedia(null) }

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
        root.addView(label("Island animasi spring untuk Redmi Pad 2 Pro: notifikasi, musik, dan charging."))

        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            setPadding(0, dp(16), 0, dp(8))
        }
        root.addView(status)

        // ------------------------------------------------------------ mode terbaik
        root.addView(label("1. MODE TERBAIK (disarankan)"))
        root.addView(label(
            "Lewat Aksesibilitas: island tampil di atas status bar dan bisa ditap, window-nya tidak " +
                "di-resize jadi tidak ada patah di awal animasi, dan jarang dimatikan HyperOS. " +
                "Kalau tombolnya abu-abu/tidak bisa dinyalakan, buka Info aplikasi → ⋮ (pojok kanan atas) → " +
                "Izinkan setelan terbatas, lalu coba lagi."
        ))
        root.addView(button("Buka Aksesibilitas → aktifkan Dhev Island") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(button("Buka Info aplikasi (setelan terbatas)") {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        })

        root.addView(label("2. IZIN WAJIB"))
        root.addView(button("Izinkan akses notifikasi (notif & musik)") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        root.addView(button("Izinkan notifikasi aplikasi ini (Android 13+)") {
            if (Build.VERSION.SDK_INT >= 33) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            }
        })
        root.addView(button("Bebaskan dari penghemat baterai") {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        })

        // ------------------------------------------------------------ mode cadangan
        root.addView(label("MODE CADANGAN (kalau Aksesibilitas tidak bisa dipakai)"))
        root.addView(button("Izinkan tampil di atas aplikasi lain") {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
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

        // ------------------------------------------------------------ tes
        root.addView(label("TES ANIMASI"))
        root.addView(Switch(this).apply {
            text = "Tampilkan FPS setelah tiap animasi"
            setTextColor(Color.WHITE)
            isChecked = Prefs.bool(this@MainActivity, Prefs.SHOW_FPS)
            setOnCheckedChangeListener { _, checked -> Prefs.setBool(this@MainActivity, Prefs.SHOW_FPS, checked) }
        })
        root.addView(button("Tes notifikasi") { test(Kind.NOTIFICATION) })
        root.addView(button("Tes musik (hilang sendiri setelah 10 detik)") { test(Kind.MEDIA) })
        root.addView(button("Tes charging") { test(Kind.CHARGING) })

        // ------------------------------------------------------------ tampilan
        root.addView(label("TAMPILAN"))
        root.addView(Switch(this).apply {
            text = "Tampilkan pill hitam saat idle"
            setTextColor(Color.WHITE)
            isChecked = Prefs.bool(this@MainActivity, Prefs.SHOW_IDLE, true)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setBool(this@MainActivity, Prefs.SHOW_IDLE, checked)
                Island.overlay?.applyPrefs()
            }
        })
        root.addView(slider("Jarak dari atas", Prefs.TOP, 0, 80))
        root.addView(slider("Lebar pill", Prefs.PILL_W, 60, 220))
        root.addView(slider("Tinggi pill", Prefs.PILL_H, 20, 44))

        root.addView(label(
            "Tips HyperOS:\n" +
                "• Pengaturan → Layar → Kecepatan refresh → pilih 120 Hz / Kustom. Mode \"Dinamis\" bisa " +
                "menurunkan refresh rate dan bikin animasi terasa patah.\n" +
                "• Info aplikasi → Mulai otomatis: ON, Hemat baterai: Tanpa batasan.\n" +
                "• Kunci aplikasi ini di menu Recent (khusus mode cadangan)."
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
            "${tick(listenerOk)}  Akses notifikasi (notif & musik)\n" +
            "${tick(overlayOk)}  Izin overlay (mode cadangan)\n" +
            "${tick(Island.overlay != null)}  Island sedang tampil\n" +
            "Refresh rate layar sekarang: $hz"
    }

    private fun test(kind: Kind) {
        val o = Island.overlay
        if (o == null) {
            toast("Aktifkan island dulu")
            return
        }
        when (kind) {
            Kind.NOTIFICATION -> o.onNotification(
                IslandContent(
                    kind = Kind.NOTIFICATION,
                    icon = getDrawable(R.drawable.ic_launcher),
                    title = "Tes Dynamic Island",
                    text = "Kalau gerakannya terasa mulus, berarti beres.",
                    key = "test-" + System.nanoTime(),
                )
            )
            Kind.MEDIA -> {
                o.onMedia(
                    IslandContent(
                        kind = Kind.MEDIA,
                        icon = getDrawable(R.drawable.ic_launcher),
                        title = "Lagu Contoh",
                        text = "Artis Keren",
                        key = "test-media",
                        playing = true,
                    )
                )
                handler.removeCallbacks(clearTestMedia)
                handler.postDelayed(clearTestMedia, 10_000L)
            }
            Kind.CHARGING -> o.onCharging(
                IslandContent(
                    kind = Kind.CHARGING,
                    icon = null,
                    title = "Mengisi daya",
                    text = "62%",
                    key = "charging",
                    progress = 0.62f,
                )
            )
        }
    }

    private fun tick(ok: Boolean) = if (ok) "✓" else "✗"

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    // ---------------------------------------------------------------- helper UI

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun label(t: String) = TextView(this).apply {
        text = t
        setTextColor(Color.argb(255, 170, 170, 182))
        textSize = 13f
        setPadding(0, dp(16), 0, dp(6))
    }

    private fun button(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun slider(title: String, key: String, min: Int, max: Int): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val cur = Prefs.int(this, key)
        val tv = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(0, dp(10), 0, 0)
            text = "$title: $cur dp"
        }
        val sb = SeekBar(this).apply {
            this.max = max - min
            progress = cur - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    val v = p + min
                    tv.text = "$title: $v dp"
                    if (fromUser) {
                        Prefs.setInt(this@MainActivity, key, v)
                        Island.overlay?.applyPrefs()
                    }
                }

                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        box.addView(tv)
        box.addView(sb)
        return box
    }
}
