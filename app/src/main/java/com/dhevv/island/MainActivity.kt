package com.dhevv.island

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.LayoutTransition
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewAnimationUtils
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Layar pengaturan: hitam elegan, 4 tab.
 *  Beranda  : pratinjau island hidup, status & langkah persiapan, cara pakai
 *  Fitur    : setiap fitur dengan penjelasan lengkap, opsi, dan tombol coba
 *  Tampilan : ukuran, pill, efek
 *  Lainnya  : tes di layar, performa, mode cadangan, diagnostik, tentang
 */
class MainActivity : Activity() {

    private val h = Handler(Looper.getMainLooper())
    private lateinit var page: LinearLayout
    private lateinit var headerChip: FrameLayout
    private var tab = 0
    private var preview: IslandView? = null
    private var previewToken = 0
    private var diagList: LinearLayout? = null
    private var silentDemo = false
    private val longNames = listOf("Tidak", "Screenshot", "Senter", "Kunci", "Panel", "Senyap", "AI")
    private lateinit var host: FrameLayout
    private var scroll: ScrollView? = null
    private var toggle: ThemeToggle? = null
    private var switching = false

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
            h.postDelayed(this, 300L)
        }
    }

    private fun dp(v: Float) = Ui.dp(this, v)

    // =====================================================================================
    //  Kerangka
    // =====================================================================================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.load(this)
        tab = intent.getIntExtra(EXTRA_TAB, 0).coerceIn(0, 3)
        host = FrameLayout(this)
        val sc = buildScreen()
        host.addView(sc, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        scroll = sc
        setContentView(host)
        Ui.applyBars(this)
        refreshHeader()
    }

    /** Membangun seluruh layar dengan palet aktif (dipakai lagi saat ganti mode gelap/terang). */
    private fun buildScreen(): ScrollView {
        val root = Ui.vbox(this)
        root.setPadding(dp(20f), dp(26f), dp(20f), dp(40f))

        val head = Ui.hbox(this)
        val titles = Ui.vbox(this)
        titles.addView(Ui.text(this, "Dhev Island", 30f, Ui.TEXT, true))
        titles.addView(Ui.text(this, "Dynamic Island untuk tablet kamu", 14f, Ui.TEXT2))
        head.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        headerChip = FrameLayout(this)
        head.addView(headerChip)
        val tg = ThemeToggle(this).apply {
            background = Ui.ripple(this@MainActivity, Ui.CARD2, 20f, Ui.LINE)
            setOnClickListener { switchTheme(this) }
        }
        toggle = tg
        head.addView(tg, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(10f)
        })
        root.addView(head)

        val tabs = Ui.segmented(this, listOf("Beranda", "Fitur", "Tampilan", "Lainnya"), tab) { showTab(it) }
        root.addView(tabs, Ui.lp().apply { topMargin = dp(18f) })

        page = Ui.vbox(this)
        page.layoutTransition = LayoutTransition().apply { enableTransitionType(LayoutTransition.CHANGING) }
        root.addView(page, Ui.lp().apply { topMargin = dp(6f) })

        val sc = ScrollView(this).apply {
            setBackgroundColor(Ui.BG)
            isVerticalScrollBarEnabled = false
        }
        val w = minOf(dp(760f), resources.displayMetrics.widthPixels)
        sc.addView(root, FrameLayout.LayoutParams(w, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        showTab(tab)
        return sc
    }

    /**
     * Ganti mode gelap/terang dengan transisi lingkaran yang mengembang dari tombol di kanan atas.
     * Layar baru dibangun di atas layar lama (posisi gulir sama), lalu dibuka perlahan.
     */
    private fun switchTheme(btn: ThemeToggle) {
        if (switching) return
        val old = scroll ?: return
        switching = true
        val fromBar = Ui.BG
        val y = old.scrollY
        val loc = IntArray(2)
        val hostLoc = IntArray(2)
        btn.getLocationInWindow(loc)
        host.getLocationInWindow(hostLoc)
        val cx = loc[0] - hostLoc[0] + btn.width / 2
        val cy = loc[1] - hostLoc[1] + btn.height / 2
        val fromMorph = btn.morph

        Ui.dark = !Ui.dark
        Prefs.setBool(this, Prefs.UI_DARK, Ui.dark)
        val sc = buildScreen()
        refreshHeader()
        val newToggle = toggle
        newToggle?.morph = fromMorph
        sc.visibility = View.INVISIBLE
        host.addView(sc, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        scroll = sc

        sc.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                sc.viewTreeObserver.removeOnGlobalLayoutListener(this)
                sc.scrollTo(0, y)
                val r = Math.hypot(
                    maxOf(cx, host.width - cx).toDouble(),
                    maxOf(cy, host.height - cy).toDouble(),
                ).toFloat()
                val ease = PathInterpolator(0.32f, 0f, 0.15f, 1f)
                val reveal = ViewAnimationUtils.createCircularReveal(sc, cx, cy, 0f, r).apply {
                    duration = 620L
                    interpolator = ease
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            host.removeView(old)
                            window.decorView.setBackgroundColor(Ui.BG)
                            switching = false
                        }
                    })
                }
                sc.visibility = View.VISIBLE
                reveal.start()

                // ikon matahari <-> bulan berubah bentuk
                ValueAnimator.ofFloat(fromMorph, if (Ui.dark) 1f else 0f).apply {
                    duration = 560L
                    interpolator = PathInterpolator(0.34f, 1.4f, 0.4f, 1f)
                    addUpdateListener { newToggle?.morph = it.animatedValue as Float }
                    start()
                }
                // warna status bar & navigasi ikut berpindah halus
                val toBar = Ui.BG
                ValueAnimator.ofArgb(fromBar, toBar).apply {
                    duration = 620L
                    interpolator = ease
                    addUpdateListener {
                        val col = it.animatedValue as Int
                        val flip = it.animatedFraction > 0.45f
                        Ui.applyBars(this@MainActivity, col, if (flip) !Ui.dark else Ui.dark)
                    }
                    start()
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        if (Island.listener == null && Island.listenerAllowed(this)) Island.rebindListener(this)
        refreshHeader()
        if (tab == 0 || tab == 3) showTab(tab) // status / diagnostik bisa berubah
    }

    private fun refreshHeader() {
        headerChip.removeAllViews()
        val on = Island.overlay != null
        headerChip.addView(Ui.statusChip(this, on, if (on) "Aktif" else "Belum aktif"))
    }

    private fun showTab(i: Int) {
        tab = i
        page.removeAllViews()
        preview = null
        diagList = null
        when (i) {
            0 -> buildHome()
            1 -> buildFeatures()
            2 -> buildLook()
            else -> buildMore()
        }
    }

    // =====================================================================================
    //  Beranda
    // =====================================================================================

    private fun buildHome() {
        // --- pratinjau
        page.addView(Ui.section(this, "Pratinjau langsung"))
        val card = Ui.card(this)
        val stage = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                if (Ui.dark) intArrayOf(Color.rgb(34, 30, 44), Color.rgb(16, 15, 20), Color.rgb(10, 10, 12))
                else intArrayOf(Color.rgb(214, 210, 232), Color.rgb(232, 230, 240), Color.rgb(244, 244, 248)),
            ).apply { cornerRadius = dp(18f).toFloat() }
        }
        val iv = IslandView(this, PreviewCallbacks)
        stage.addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
            topMargin = dp(14f)
        })
        iv.addOnLayoutChangeListener { v, l, _, r, _, ol, _, orr, _ ->
            if (r - l != orr - ol && r - l > 0) {
                val cw = (r - l).toFloat()
                val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                (v as IslandView).setScreen(cw, if (land) cw * 0.6f else cw * 1.6f)
            }
        }
        preview = iv
        if (Prefs.bool(this, Prefs.AI_HYPER, false)) iv.setMascot(true, animate = false)
        card.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(250f)).apply {
            setMargins(dp(8f), dp(6f), dp(8f), 0)
        })
        card.addView(Ui.text(this, "Ketuk salah satu untuk melihat animasinya di sini, tanpa mengganggu layar.", 13f, Ui.TEXT2).apply {
            setPadding(dp(16f), dp(12f), dp(16f), dp(8f))
        })
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((label, what) in listOf(
            "Panel" to "panel", "Notifikasi" to "notif", "Musik" to "media",
            "Panggilan" to "call", "Navigasi" to "nav", "Ojol" to "live", "Fokus" to "pomo",
            "Senyap" to "silent", "Rekaman" to "rec", "Unduhan" to "dl", "Internet" to "net", "Charging" to "charge",
        )) {
            chips.addView(Ui.pill(this, label, what == "panel") { previewDemo(what) }, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8f)
            })
        }
        val hs = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
            setPadding(dp(16f), 0, dp(8f), dp(14f))
            clipToPadding = false
        }
        card.addView(hs)
        page.addView(card)

        // --- persiapan
        val a11y = Island.a11yActive
        val allowed = Island.listenerAllowed(this)
        val listener = allowed && Island.listener != null
        val notifPerm = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val battery = getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) == true
        val done = listOf(a11y, listener, notifPerm, battery).count { it }

        page.addView(Ui.section(this, "Persiapan  ·  $done dari 4 selesai"))
        val setup = Ui.card(this)
        setup.addView(setupRow("♿", Ui.BLUE, "Mode Aksesibilitas", "Wajib. Island tampil di atas status bar, bisa ditap, animasinya paling mulus, dan jarang dimatikan HyperOS. Aplikasi ini tidak membaca isi layar.", a11y) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        if (!a11y) {
            setup.addView(Ui.text(this, "Tombolnya abu-abu? Ketuk di sini → ⋮ → Izinkan setelan terbatas, lalu coba lagi.", 12.5f, Ui.ORANGE).apply {
                setPadding(dp(66f), 0, dp(16f), dp(8f))
                setOnClickListener {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
            })
        }
        setup.addView(Ui.divider(this))
        if (allowed && !listener) {
            setup.addView(setupRow("🔔", Ui.RED, "Akses notifikasi terputus", "Izinnya sudah ada, tapi HyperOS belum menyambungkannya, jadi musik & notifikasi tidak masuk ke island. Ketuk Atur untuk menyambung ulang. Kalau tetap terputus: matikan lalu nyalakan lagi akses notifikasi Dhev Island, dan aktifkan Mulai otomatis di Info aplikasi.", false) {
                reconnect()
            })
        } else {
            setup.addView(setupRow("🔔", Ui.RED, "Akses notifikasi", "Wajib. Supaya island bisa membaca notifikasi, panggilan, timer, unduhan, dan musik dari semua aplikasi.", listener) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            })
        }
        setup.addView(Ui.divider(this))
        setup.addView(setupRow("💬", Ui.ORANGE, "Notifikasi aplikasi ini", "Dipakai untuk notifikasi kecil saat mode cadangan berjalan (Android 13+).", notifPerm) {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        })
        setup.addView(Ui.divider(this))
        setup.addView(setupRow("🔋", Ui.GREEN, "Bebas dari penghemat baterai", "Disarankan. Mencegah HyperOS mematikan island saat layar mati lama.", battery) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        })
        page.addView(setup)

        // --- layar
        @Suppress("DEPRECATION")
        val d = windowManager.defaultDisplay
        val maxHz = d.supportedModes.maxOf { it.refreshRate }
        val hzOk = d.refreshRate >= maxHz - 1f
        val now = String.format(Locale.US, "%.0f", d.refreshRate)
        val max = String.format(Locale.US, "%.0f", maxHz)
        page.addView(Ui.section(this, "Layar"))
        val disp = Ui.card(this)
        disp.addView(
            Ui.row(
                this, "⚡", Ui.PURPLE, "Refresh rate $now Hz",
                if (hzOk) "Sudah maksimal. Animasi island berjalan semulus mungkin."
                else "Maksimal $max Hz. Island meminta refresh tertinggi saat beranimasi, tapi untuk hasil terbaik atur Pengaturan → Layar → Kecepatan refresh → $max Hz.",
                null,
            )
        )
        page.addView(disp)

        // --- cara pakai
        page.addView(Ui.section(this, "Cara pakai"))
        val how = Ui.card(this)
        val steps = listOf(
            Triple("👆", "Ketuk island yang sedang diam", "Membuka panel: jam, baterai, alarm, tombol cepat, dan lagu terakhir. Geser panel ke kiri untuk favorit & timer."),
            Triple("👇", "Tarik island ke bawah", "Membuka isi yang sedang berjalan, misalnya musik, timer, atau panggilan."),
            Triple("☝️", "Geser island ke atas", "Menutup island kapan saja."),
            Triple("✊", "Tekan lama island", "Aksi cepat pilihanmu (bawaan: screenshot). Bisa diganti di tab Fitur → Panel cepat."),
        )
        steps.forEachIndexed { i, (e, t, s) ->
            if (i > 0) how.addView(Ui.divider(this))
            how.addView(Ui.row(this, e, Ui.GRAY, t, s, null))
        }
        page.addView(how)
    }

    private fun setupRow(emoji: String, color: Int, title: String, desc: String, ok: Boolean, action: () -> Unit): View {
        val trailing = if (ok) {
            Ui.text(this, "✓", 18f, Ui.GREEN, true)
        } else {
            Ui.text(this, "Atur", 13f, Ui.ON_INV, true).apply {
                background = Ui.rounded(this@MainActivity, Ui.INV, 14f)
                setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
            }
        }
        return Ui.row(this, emoji, color, title, desc, trailing, if (ok) null else action)
    }

    // =====================================================================================
    //  Fitur
    // =====================================================================================

    private class Feature(
        val emoji: String,
        val color: Int,
        val title: String,
        val short: String,
        val detail: String,
        val pref: String?,
        val test: String?,
        val defOn: Boolean = true,
        val onToggle: ((Boolean) -> Unit)? = null,
        val extras: ((LinearLayout) -> Unit)? = null,
    )

    private fun buildFeatures() {
        buildAiCard()
        val features = listOf(
            Feature(
                "🔔", Ui.RED, "Notifikasi", "Semua aplikasi, dengan foto pengirim, tombol aksi, dan balas langsung.",
                "Setiap notifikasi baru membuka island selama beberapa detik. Untuk chat seperti WhatsApp, Telegram, " +
                    "dan Instagram, island menampilkan foto pengirim dengan ikon aplikasinya di pojok, pesan terakhir, " +
                    "serta tombol dari aplikasinya (misalnya Balas atau Tandai dibaca). Tombol Balas membuka kotak ketik " +
                    "kecil sehingga kamu bisa membalas tanpa membuka aplikasinya.\n\nKetuk island untuk membuka aplikasinya, " +
                    "geser ke atas untuk menutup.",
                null, "notif",
            ) { box ->
                box.addView(toggleRow("Tampilkan juga notifikasi senyap", "Notifikasi tanpa suara biasanya dilewati supaya island tidak ramai.", Prefs.SHOW_SILENT, false))
                box.addView(Ui.divider(this, 16f))
                box.addView(toggleRow("Sembunyikan isi pesan", "Privasi: island hanya menulis \"Pesan baru dari …\" tanpa isinya.", Prefs.HIDE_CONTENT, false))
                box.addView(Ui.divider(this, 16f))
                box.addView(
                    Ui.slider(
                        this, "Lama tampil", "Berapa detik island terbuka untuk setiap notifikasi.", 2, 15,
                        Prefs.int(this, Prefs.NOTIF_SEC), " detik", { Prefs.setInt(this, Prefs.NOTIF_SEC, it) },
                    )
                )
                box.addView(Ui.divider(this, 16f))
                box.addView(linkRow("Pilih aplikasi yang tampil", "Matikan aplikasi yang tidak ingin muncul di island.") {
                    startActivity(Intent(this, AppsActivity::class.java))
                })
            },
            Feature(
                "🎵", Ui.PINK, "Musik & video", "Spotify, YouTube, YT Music, dan pemutar lain.",
                "Saat musik atau video diputar, island berubah jadi compact dengan sampul di kiri dan equalizer bergerak di kanan. " +
                    "Setiap lagu baru, island terbuka sebentar. Tarik atau ketuk island untuk membuka kontrol lengkap: " +
                    "sebelumnya, putar/jeda, berikutnya, dan progress bar yang bisa diketuk untuk lompat ke bagian lagu. " +
                    "Saat dijeda lebih dari 20 detik, island kembali diam.",
                Prefs.F_MEDIA, "media",
            ),
            Feature(
                "📞", Ui.GREEN, "Panggilan", "Panggilan masuk dengan Jawab/Tolak, dan durasi saat berlangsung.",
                "Panggilan masuk dari telepon biasa, WhatsApp, Telegram, dan aplikasi lain membuka island lengkap dengan foto " +
                    "penelepon serta tombol dari aplikasinya (Jawab / Tolak). Saat panggilan berlangsung, island menampilkan " +
                    "durasinya terus-menerus. Panggilan tak terjawab tampil sebagai notifikasi biasa.",
                Prefs.F_CALL, "call",
            ),
            Feature(
                "🎙", Ui.RED, "Rekaman", "Tanda merah dan durasi saat mikrofon dipakai merekam.",
                "Saat aplikasi apa pun merekam suara atau video (perekam suara, kamera, voice note, perekam layar), island " +
                    "menampilkan ikon mikrofon merah dan lama rekaman. Asisten suara dan panggilan tidak dihitung. Kalau aplikasi " +
                    "perekam mengubah mode dering secara otomatis, pop-up mode dering tidak ikut muncul.",
                Prefs.F_RECORD, "rec",
            ),
            Feature(
                "⏱", Ui.ORANGE, "Timer & stopwatch", "Hitung mundur dan stopwatch tampil live di island.",
                "Timer, stopwatch, dan aplikasi lain yang menampilkan penghitung waktu di notifikasinya tampil terus di island " +
                    "dengan waktu yang berjalan. Ada juga timer cepat 1, 5, dan 10 menit di halaman 2 panel; saat selesai, " +
                    "island berbunyi, bergetar, dan menampilkan \"Timer selesai\".",
                Prefs.F_TIMER, "timer",
            ),
            Feature(
                "⬇️", Ui.BLUE, "Unduhan & progres", "Unduhan, upload, dan instalasi dengan cincin progres.",
                "Notifikasi yang punya progress bar (unduhan Chrome, upload Drive, update Play Store, kirim file) tampil sebagai " +
                    "cincin progres di island. Saat selesai, island kembali diam dengan sendirinya.",
                Prefs.F_PROGRESS, "dl",
            ),
            Feature(
                "🔕", Ui.PURPLE, "Mode dering", "Pemberitahuan saat berganti dering, getar, atau senyap.",
                "Saat mode dering berganti (dering, getar, atau senyap), island melebar jadi pill kecil dengan ikon lonceng dan " +
                    "nama modenya, lalu bergoyang cepat ke kanan-kiri dan meredam halus seperti menggeleng. Lonceng ikut " +
                    "berayun seperti berbunyi; saat senyap lonceng dicoret dan berwarna merah.",
                Prefs.F_RINGER, "silent",
            ),
            Feature(
                "🎧", Ui.TEAL, "Headset & Bluetooth", "Earbuds, headset, dan speaker tersambung atau terputus.",
                "Saat perangkat audio tersambung atau terputus, island menampilkan namanya, misalnya \"Galaxy Buds2 · Terhubung\". " +
                    "Berlaku untuk Bluetooth, kabel, dan USB.",
                Prefs.F_DEVICE, null,
                extras = { box ->
                    val sw = IosSwitch(this)
                    sw.setChecked(Prefs.feature(this, Prefs.F_EARBATT) && btGranted(), false)
                    sw.onChange = { on ->
                        Prefs.setBool(this, Prefs.F_EARBATT, on)
                        if (on && !btGranted() && Build.VERSION.SDK_INT >= 31) {
                            requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), REQ_BT)
                        }
                    }
                    box.addView(Ui.row(
                        this, null, 0, "Baterai earphone",
                        "Setelah earbuds Bluetooth tersambung, island menampilkan cincin baterainya seperti AirPods di iPhone. " +
                            "Butuh izin Perangkat di sekitar. Tidak semua earphone mengirim info baterai ke HP.",
                        sw,
                    ))
                },
            ),
            Feature(
                "🟢", Ui.GREEN, "Titik privasi", "Titik hijau saat kamera dipakai, oranye saat mikrofon dipakai.",
                "Seperti di iPhone: saat ada aplikasi yang memakai kamera, muncul titik hijau kecil di island; saat mikrofon " +
                    "dipakai, titiknya oranye. Saat island diam titiknya ada di dalam pill, saat ada aktivitas titiknya di " +
                    "sebelah kanan island. Senter dari island tidak dihitung.",
                Prefs.F_PRIVACY, null,
                onToggle = { on -> if (!on) Island.overlay?.onPrivacy(false, false) },
            ),
            Feature(
                "🌙", Ui.PURPLE, "Mode fokus", "Pemberitahuan saat Jangan Ganggu dinyalakan atau dimatikan.",
                "Saat Jangan Ganggu nyala atau mati (dari Control Center, jadwal, atau aplikasi lain), island melebar sebentar " +
                    "dengan ikon bulan dan statusnya. Kalau berubahnya bersamaan dengan mode senyap, cukup satu pemberitahuan yang tampil.",
                Prefs.F_FOCUS, null,
            ),
            Feature(
                "✨", Ui.PINK, "Detail ala iPhone", "Island membelah seperti cairan, tarik melar, dan transisi blur.",
                "Sentuhan kecil yang bikin island terasa seperti iPhone:\n\n• Sudut continuous: lengkungan sudut menyatu halus dengan sisi lurus.\n" +
                    "• Pantulan jelly: island sedikit menyempit lalu memantul saat melebar.\n" +
                    "• Island membelah: kalau ada 2 aktivitas (misalnya musik dan timer), yang kedua jadi bulatan kecil di kanan yang " +
                    "memisah dan menyatu seperti tetesan air. Ketuk bulatan untuk membukanya, geser island ke kiri/kanan untuk menukar.\n" +
                    "• Tarik melar: island ikut melar mengikuti jari dan memantul kembali; tarik ke bawah untuk membuka.\n" +
                    "• Transisi blur: isi island muncul dari buram jadi tajam saat berganti atau melebar.",
                null, null,
                extras = { box ->
                    box.addView(toggleRow("Island membelah", "Aktivitas kedua tampil sebagai bulatan kecil di kanan.", Prefs.F_SPLIT, true, live = true))
                    box.addView(Ui.divider(this, 16f))
                    box.addView(toggleRow("Tarik melar & geser", "Island mengikuti jari seperti karet.", Prefs.F_DRAG, true, live = true))
                    box.addView(Ui.divider(this, 16f))
                    box.addView(toggleRow("Transisi blur", "Isi muncul dari buram jadi tajam (Android 12 ke atas).", Prefs.F_BLURFX, true, live = true))
                    box.addView(Ui.divider(this, 16f))
                    box.addView(Ui.pill(this, "Coba island membelah (musik + timer)", true) { testOnScreen("split") },
                        Ui.lp().apply { setMargins(dp(16f), dp(12f), dp(16f), dp(12f)) })
                },
            ),
            Feature(
                "🔋", Ui.GREEN, "Baterai", "Animasi saat dicas dan peringatan baterai lemah.",
                "Saat charger dicolok, island menampilkan petir hijau dan persen baterai. Saat baterai turun ke 20% dan 10%, " +
                    "island memberi peringatan merah.",
                Prefs.F_BATTERY, "charge",
                extras = { box ->
                    box.addView(toggleRow("Gelombang saat dicas", "Air hijau bergelombang naik sesuai persen baterai di dalam island.", Prefs.F_CHARGE_FX, true, live = true))
                },
            ),
            Feature(
                "🧭", Ui.BLUE, "Navigasi", "Belokan, jarak, dan nama jalan dari Google Maps / Waze.",
                "Saat navigasi berjalan, island menampilkan panah belokan dan jarak ke belokan berikutnya terus-menerus, " +
                    "tanpa perlu membuka Maps. Tarik island untuk melihat instruksi lengkapnya, ketuk untuk kembali ke Maps. " +
                    "Datanya diambil dari notifikasi navigasi, jadi Maps harus diizinkan menampilkan notifikasi.",
                Prefs.F_NAV, "nav",
            ),
            Feature(
                "🛵", Ui.GREEN, "Ojol & pesanan", "Status Gojek, Grab, ShopeeFood, Maxim, dan kurir paket.",
                "Notifikasi status yang menetap dari aplikasi ojol, makanan, dan kurir (misalnya \"Driver menuju lokasimu\" " +
                    "atau \"Pesanan sedang diantar\") tampil sebagai live activity dengan titik hijau. Kalau aplikasinya " +
                    "memberi progres, island menampilkan cincin progres. Lengkap tidaknya info tergantung notifikasi aplikasinya; " +
                    "cek Lainnya → Diagnostik kalau ada yang tidak muncul.",
                Prefs.F_LIVE, "live",
            ),
            Feature(
                "📶", Ui.TEAL, "Kecepatan internet", "Kecepatan unduh & unggah di island.",
                "Menampilkan kecepatan internet langsung di island. \"Saat unduh besar\" hanya muncul kalau unduhan lebih " +
                    "dari 500 KB/s selama beberapa detik, lalu hilang sendiri. \"Selalu\" membuat island terus menampilkannya.",
                null, "net",
                extras = { box ->
                    box.addView(Ui.segmented(this, listOf("Mati", "Saat unduh besar", "Selalu"), Prefs.int(this, Prefs.NET_MODE).coerceIn(0, 2)) {
                        Prefs.setInt(this, Prefs.NET_MODE, it)
                    }, Ui.lp().apply { setMargins(dp(16f), dp(10f), dp(16f), dp(10f)) })
                },
            ),
            Feature(
                "🍅", Ui.RED, "Fokus (Pomodoro)", "Sesi fokus lalu istirahat, dengan hitung mundur di island.",
                "Mulai dari panel (geser ke halaman 2 → Mulai fokus). Island menghitung mundur waktu fokus; saat selesai " +
                    "island berbunyi, bergetar, lalu otomatis masuk waktu istirahat. Selama fokus, notifikasi biasa bisa " +
                    "ditahan supaya tidak mengganggu. Panggilan tetap muncul.",
                null, "pomo",
                extras = { box ->
                    box.addView(Ui.slider(this, "Lama fokus", null, 5, 90, Prefs.int(this, Prefs.POMO_FOCUS), " menit", { Prefs.setInt(this, Prefs.POMO_FOCUS, it) }))
                    box.addView(Ui.divider(this, 16f))
                    box.addView(Ui.slider(this, "Lama istirahat", null, 1, 30, Prefs.int(this, Prefs.POMO_BREAK), " menit", { Prefs.setInt(this, Prefs.POMO_BREAK, it) }))
                    box.addView(Ui.divider(this, 16f))
                    box.addView(toggleRow("Tahan notifikasi saat fokus", "Notifikasi chat & aplikasi tidak membuka island selama sesi fokus.", Prefs.POMO_HOLD, true))
                },
            ),
            Feature(
                "📅", Ui.RED, "Agenda", "Acara kalender di panel dan pengingat 10 menit sebelumnya.",
                "Panel halaman 3 menampilkan acara 24 jam ke depan dari kalender (Google Calendar, Kalender Xiaomi, dll). " +
                    "10 menit sebelum acara dimulai, island memberi pengingat lalu menghitung mundur sampai acaranya mulai. " +
                    "Butuh izin membaca kalender.",
                Prefs.F_AGENDA, null, defOn = false,
                onToggle = { on ->
                    if (on && !Agenda.allowed(this)) requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), REQ_CAL)
                },
            ),
            Feature(
                "⏳", Ui.ORANGE, "Hitung mundur acara", "Misalnya pertandingan atau konser, sampai ${Prefs.MAX_COUNTDOWNS} acara.",
                "Acara terdekat tampil di panel halaman 3. Satu jam sebelum waktunya, hitung mundur tampil live di island; " +
                    "saat waktunya tiba island berbunyi dan menampilkan \"Sudah dimulai!\". Acara yang sudah lewat terhapus sendiri.",
                null, null,
                extras = { box -> fillCountdowns(box) },
            ),
            Feature(
                "🙈", Ui.GRAY, "Sembunyikan otomatis", "Saat main game, nonton layar penuh, atau di aplikasi pilihan.",
                "Island menghilang selama kamu main game atau menonton video layar penuh, lalu muncul lagi setelahnya. " +
                    "Kamu juga bisa memilih aplikasi tertentu. Panggilan masuk tetap muncul. Deteksi layar penuh memakai " +
                    "status bar; kalau di aplikasi tertentu tidak terdeteksi, tambahkan aplikasinya ke daftar.",
                null, null,
                extras = { box ->
                    box.addView(toggleRow("Saat layar penuh", "Video, foto, atau aplikasi yang menyembunyikan status bar.", Prefs.HIDE_FULLSCREEN, true))
                    box.addView(Ui.divider(this, 16f))
                    box.addView(toggleRow("Saat main game", "Aplikasi yang terdaftar sebagai game di sistem.", Prefs.HIDE_GAMES, true))
                    box.addView(Ui.divider(this, 16f))
                    box.addView(linkRow("Pilih aplikasi", "Island disembunyikan setiap kali aplikasi ini dibuka.") {
                        startActivity(Intent(this, AppsActivity::class.java).putExtra(AppsActivity.EXTRA_HIDE, true))
                    })
                },
            ),
            Feature(
                "✨", Ui.GRAY, "Panel cepat", "Ketuk island yang diam: jam, tombol cepat, musik, favorit, timer.",
                "Ketuk island saat sedang tidak dipakai untuk membuka panel. Halaman 1 berisi jam, tanggal, baterai, alarm berikutnya, " +
                    "lima tombol cepat (senter, screenshot, kunci layar, senyap/getar, kalender), dan lagu terakhir. Geser ke kiri " +
                    "untuk halaman 2 (aplikasi favorit, Recent apps, Pengaturan, timer cepat, fokus) dan halaman 3 (agenda & hitung " +
                    "mundur). Panel menutup sendiri setelah 8 detik tanpa sentuhan.",
                null, "panel",
            ) { box ->
                box.addView(linkRow("Aplikasi favorit", "Pilih sampai ${Prefs.MAX_FAVS} aplikasi untuk halaman 2 panel.") {
                    startActivity(Intent(this, AppsActivity::class.java).putExtra(AppsActivity.EXTRA_FAV, true))
                })
                box.addView(Ui.divider(this, 16f))
                box.addView(Ui.text(this, "Tekan lama island", 15.5f, Ui.TEXT, true).apply { setPadding(dp(16f), dp(12f), dp(16f), dp(8f)) })
                box.addView(Ui.segmented(this, longNames, Prefs.int(this, Prefs.LONG_ACTION).coerceIn(0, 6)) {
                    Prefs.setInt(this, Prefs.LONG_ACTION, it)
                }, Ui.lp().apply { setMargins(dp(16f), 0, dp(16f), dp(10f)) })
                box.addView(Ui.divider(this, 16f))
                box.addView(Ui.text(this, "Ketuk dua kali island", 15.5f, Ui.TEXT, true).apply { setPadding(dp(16f), dp(12f), dp(16f), dp(2f)) })
                box.addView(Ui.text(this, "Berlaku saat island diam atau compact. Kalau dipakai, ketukan biasa sedikit tertunda supaya bisa membedakan ketuk dua kali.", 12.5f, Ui.TEXT3).apply {
                    setPadding(dp(16f), 0, dp(16f), dp(8f))
                })
                box.addView(Ui.segmented(this, listOf("Tidak", "Senter", "Musik", "Screenshot", "Kunci", "Favorit", "Senyap", "AI"), Prefs.int(this, Prefs.DOUBLE_ACTION).coerceIn(0, 7)) {
                    Prefs.setInt(this, Prefs.DOUBLE_ACTION, it)
                }, Ui.lp().apply { setMargins(dp(16f), 0, dp(16f), dp(10f)) })
                box.addView(Ui.text(this, "Senyap = ganti cepat antara senyap dan dering (di HyperOS mungkin diminta izin Jangan Ganggu sekali). AI = buka obrolan dengan teman AI.", 12.5f, Ui.TEXT3).apply {
                    setPadding(dp(16f), 0, dp(16f), dp(10f))
                })
                box.addView(Ui.divider(this, 16f))
                box.addView(Ui.text(this, "Tombol lonceng di panel", 15.5f, Ui.TEXT, true).apply { setPadding(dp(16f), dp(12f), dp(16f), dp(2f)) })
                box.addView(Ui.text(this, "Lonceng di panel mengganti dering ke mode ini, lalu kembali ke dering saat diketuk lagi.", 12.5f, Ui.TEXT3).apply {
                    setPadding(dp(16f), 0, dp(16f), dp(8f))
                })
                box.addView(Ui.segmented(this, listOf("Senyap", "Getar"), Prefs.int(this, Prefs.BELL_MODE).coerceIn(0, 1)) {
                    Prefs.setInt(this, Prefs.BELL_MODE, it)
                }, Ui.lp().apply { setMargins(dp(16f), 0, dp(16f), dp(10f)) })
                box.addView(Ui.divider(this, 16f))
                box.addView(toggleRow("Getar halus", "Getaran kecil setiap kali island disentuh.", Prefs.HAPTIC, true))
            },
        )

        page.addView(Ui.section(this, "Fitur island"))
        page.addView(Ui.text(this, "Ketuk fitur untuk melihat cara kerjanya dan pengaturan tambahannya.", 13f, Ui.TEXT2).apply {
            setPadding(dp(6f), 0, 0, dp(10f))
        })
        val card = Ui.card(this)
        card.layoutTransition = LayoutTransition().apply { enableTransitionType(LayoutTransition.CHANGING) }
        features.forEachIndexed { i, f ->
            if (i > 0) card.addView(Ui.divider(this))
            card.addView(featureView(f))
        }
        page.addView(card)
    }

    private fun featureView(f: Feature): View {
        val box = Ui.vbox(this)
        val detail = Ui.vbox(this).apply {
            visibility = View.GONE
            setPadding(0, 0, 0, dp(12f))
        }
        val arrow = Ui.text(this, "›", 24f, Ui.TEXT3)
        val trailing = Ui.hbox(this)
        val pref = f.pref
        if (pref != null) {
            val sw = IosSwitch(this)
            sw.setChecked(Prefs.bool(this, pref, f.defOn), false)
            sw.onChange = {
                Prefs.setBool(this, pref, it)
                f.onToggle?.invoke(it)
            }
            trailing.addView(sw)
        }
        trailing.addView(arrow, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(12f) })
        val head = Ui.row(this, f.emoji, f.color, f.title, f.short, trailing) {
            val open = detail.visibility != View.VISIBLE
            detail.visibility = if (open) View.VISIBLE else View.GONE
            arrow.animate().rotation(if (open) 90f else 0f).setDuration(200).start()
        }
        box.addView(head)

        detail.addView(Ui.text(this, f.detail, 14f, Ui.TEXT2).apply {
            setPadding(dp(66f), 0, dp(18f), dp(8f))
        })
        val extras = Ui.vbox(this)
        f.extras?.invoke(extras)
        if (extras.childCount > 0) {
            extras.background = Ui.rounded(this, Ui.CARD2, 16f)
            extras.setPadding(0, dp(4f), 0, dp(4f))
            detail.addView(extras, Ui.lp().apply { setMargins(dp(14f), dp(6f), dp(14f), dp(6f)) })
        }
        val test = f.test
        if (test != null) {
            val row = Ui.hbox(this).apply { setPadding(dp(66f), dp(6f), dp(16f), 0) }
            row.addView(Ui.pill(this, "Coba di layar", true) { testOnScreen(test) })
            row.addView(Ui.pill(this, "Pratinjau", false) { showTabAndPreview(test) }, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8f)
            })
            detail.addView(row)
        }
        box.addView(detail)
        return box
    }

    private fun showTabAndPreview(what: String) {
        showTab(0)
        h.postDelayed({ previewDemo(what) }, 350L)
    }

    private fun btGranted(): Boolean = Build.VERSION.SDK_INT < 31 ||
        checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun toggleRow(title: String, desc: String, key: String, def: Boolean, live: Boolean = false): View {
        val sw = IosSwitch(this)
        sw.setChecked(Prefs.bool(this, key, def), false)
        sw.onChange = {
            Prefs.setBool(this, key, it)
            if (live) Island.overlay?.applyPrefs()
            preview?.applyPrefs()
        }
        return Ui.row(this, null, 0, title, desc, sw)
    }

    // -------------------------------------------------------------------- teman AI

    private fun buildAiCard() {
        page.addView(Ui.section(this, "Teman AI"))
        val card = Ui.card(this)

        val hero = Ui.hbox(this)
        hero.setPadding(dp(16f), dp(14f), dp(16f), dp(12f))
        hero.addView(ImageView(this).apply { setImageBitmap(Ai.makeAvatar(dp(52f))) }, LinearLayout.LayoutParams(dp(52f), dp(52f)))
        val hc = Ui.vbox(this)
        hc.addView(Ui.text(this, Ai.name(this), 19f, Ui.TEXT, true))
        hc.addView(Ui.text(this, "Maskot AI hyperaktif yang tinggal di island. Pakai Groq, langsung dari aplikasi, tanpa Termux.", 13f, Ui.TEXT2).apply {
            setPadding(0, dp(2f), 0, 0)
        })
        hero.addView(hc, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(14f) })
        card.addView(hero)
        card.addView(Ui.pill(this, "💬  Ngobrol sekarang", true) {
            val o = Island.overlay
            if (o != null) o.openChat(null) else toast("Nyalakan island dulu (Beranda → langkah setup), obrolannya tinggal di dalam island")
        }, Ui.lp().apply { setMargins(dp(16f), 0, dp(16f), dp(14f)) })
        card.addView(Ui.divider(this, 16f))

        // --- mode hyperaktif
        val sub = Ui.vbox(this)
        val hyper = IosSwitch(this).apply { contentDescription = "Mode hyperaktif" }
        hyper.setChecked(Prefs.bool(this, Prefs.AI_HYPER, false), false)
        sub.visibility = if (hyper.checked) View.VISIBLE else View.GONE
        hyper.onChange = { on ->
            val o = Island.overlay
            if (o != null) o.setHyper(on) else Prefs.setBool(this, Prefs.AI_HYPER, on)
            preview?.let { if (on) it.mascotWake() else it.mascotSleep() }
            sub.visibility = if (on) View.VISIBLE else View.GONE
            if (o == null) toast(if (on) "Nyalakan island dulu supaya ${Ai.name(this)} bisa nyapa" else "Mode hyperaktif dimatikan")
        }
        card.addView(Ui.row(
            this, "⚡", Ui.ORANGE, "Mode hyperaktif",
            "${Ai.name(this)} muncul sebagai sepasang mata di island, nyapa, lalu nyeletuk sendiri: komentarin lagu, ingetin baterai, " +
                "heboh pas kamu main game, nyapa pagi, atau iseng saat sepi. Dinyalakan = say hi, dimatikan = say goodbye.",
            hyper,
        ))
        sub.addView(Ui.divider(this, 16f))
        sub.addView(Ui.text(this, "Seberapa hyperaktif", 15.5f, Ui.TEXT, true).apply { setPadding(dp(16f), dp(12f), dp(16f), dp(2f)) })
        val lvDesc = Ui.text(this, "", 12.5f, Ui.TEXT3).apply { setPadding(dp(16f), 0, dp(16f), dp(8f)) }
        val lvTexts = listOf(
            "Kalem: jarang nyeletuk, paling sering tiap ~25 menit.",
            "Normal: nyeletuk sesekali, paling sering tiap ~9 menit.",
            "Heboh: rame banget, bisa tiap ~3 menit. Lebih cepat menghabiskan jatah AI.",
        )
        lvDesc.text = lvTexts[Prefs.int(this, Prefs.AI_LEVEL).coerceIn(0, 2)]
        sub.addView(lvDesc)
        sub.addView(Ui.segmented(this, listOf("Kalem", "Normal", "Heboh"), Prefs.int(this, Prefs.AI_LEVEL).coerceIn(0, 2)) {
            Prefs.setInt(this, Prefs.AI_LEVEL, it)
            lvDesc.text = lvTexts[it]
        }, Ui.lp().apply { setMargins(dp(16f), 0, dp(16f), dp(12f)) })
        sub.addView(Ui.divider(this, 16f))
        sub.addView(toggleRow("Jam tenang", "Diam dari jam 22.00 sampai 06.00, kecuali baterai kritis.", Prefs.AI_QUIET, true))
        sub.addView(Ui.divider(this, 16f))
        sub.addView(toggleRow("Kirim judul lagu ke AI", "Supaya komentarnya nyambung. Isi notifikasi tidak pernah dikirim. Kalau mati, pakai kalimat bawaan.", Prefs.AI_SHARE, true))
        card.addView(sub)
        card.addView(Ui.divider(this, 16f))

        // --- koneksi Groq
        val keyVal = Ui.valueText(this, maskKey())
        card.addView(Ui.row(this, "🔑", Ui.PURPLE, "API key Groq", "Gratis. Buat di console.groq.com → API Keys, lalu tempel di sini.", keyVal) {
            keyDialog { keyVal.text = maskKey() }
        })
        card.addView(Ui.divider(this, 16f))
        card.addView(Ui.text(this, "Model utama", 15.5f, Ui.TEXT, true).apply { setPadding(dp(16f), dp(12f), dp(16f), dp(2f)) })
        card.addView(Ui.text(this, "Jatah gratis Groq dihitung per model per hari. Kalau jatah model ini habis, otomatis pindah ke model lain.", 12.5f, Ui.TEXT3).apply {
            setPadding(dp(16f), 0, dp(16f), dp(8f))
        })
        card.addView(Ui.segmented(this, Ai.MODEL_NAMES, Prefs.int(this, Prefs.AI_MODEL).coerceIn(0, 2)) {
            Prefs.setInt(this, Prefs.AI_MODEL, it)
        }, Ui.lp().apply { setMargins(dp(16f), 0, dp(16f), dp(12f)) })
        card.addView(Ui.divider(this, 16f))
        val quota = Ui.valueText(this, Ai.quotaText(this))
        card.addView(Ui.row(this, null, 0, "Sisa jatah hari ini", "Angka dari Groq, diperbarui setiap kali AI dipakai. ? = belum diketahui.", null))
        card.addView(quota.apply { setPadding(dp(16f), 0, dp(16f), dp(12f)) })
        card.addView(Ui.divider(this, 16f))
        val testOut = Ui.text(this, "", 13f, Ui.TEXT2).apply {
            setPadding(dp(16f), 0, dp(16f), 0)
            visibility = View.GONE
        }
        val testBtn = Ui.pill(this, "Tes koneksi") {}
        testBtn.setOnClickListener {
            if (!Ai.hasKey(this)) {
                toast("Isi API key Groq dulu")
                return@setOnClickListener
            }
            testBtn.text = "Menghubungi…"
            Ai.test(this) { ok, msg ->
                testBtn.text = "Tes koneksi"
                testOut.visibility = View.VISIBLE
                testOut.setTextColor(if (ok) Ui.GREEN else Ui.RED)
                testOut.text = msg
                quota.text = Ai.quotaText(this)
            }
        }
        card.addView(testBtn, Ui.lp().apply { setMargins(dp(16f), dp(12f), dp(16f), dp(8f)) })
        card.addView(testOut, Ui.lp().apply { bottomMargin = dp(12f) })
        card.addView(Ui.divider(this, 16f))
        card.addView(toggleRow("Bacakan jawaban", "Jawaban di layar obrolan dibacakan dengan suara (TTS bahasa Indonesia).", Prefs.AI_TTS, false))
        card.addView(Ui.divider(this, 16f))
        val nameVal = Ui.valueText(this, Ai.name(this))
        card.addView(Ui.row(this, null, 0, "Nama teman AI", "Nama yang dipakai saat nyapa dan ngobrol.", nameVal) {
            nameDialog { nameVal.text = Ai.name(this) }
        })
        card.addView(Ui.text(this, "Cara pakai: ketuk celetukan di island untuk membalas, atau atur Tekan lama / Ketuk dua kali → AI di kartu Panel. " +
            "Pesan yang kamu ketik dikirim ke Groq untuk diproses, jadi jangan kirim data pribadi yang sensitif.", 12.5f, Ui.TEXT3).apply {
            setPadding(dp(16f), dp(10f), dp(16f), dp(12f))
        })
        page.addView(card)
    }

    private fun maskKey(): String {
        val k = Ai.key(this)
        return if (k.isEmpty()) "Belum diisi" else "••••" + k.takeLast(4)
    }

    private fun keyDialog(done: () -> Unit) {
        val input = EditText(this).apply {
            hint = "gsk_…"
            setText(Ai.key(this@MainActivity))
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.TEXT3)
            isSingleLine = true
        }
        val wrap = FrameLayout(this).apply {
            setPadding(dp(20f), dp(8f), dp(20f), 0)
            addView(input)
        }
        AlertDialog.Builder(this, Ui.dialogTheme)
            .setTitle("API key Groq")
            .setMessage("Buat key gratis di console.groq.com → API Keys, salin, lalu tempel di sini. Key hanya disimpan di tablet ini.")
            .setView(wrap)
            .setNegativeButton("Batal", null)
            .setNeutralButton("Buat key") { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://console.groq.com/keys")))
                } catch (_: Exception) {
                    toast("Buka console.groq.com/keys di browser")
                }
            }
            .setPositiveButton("Simpan") { _, _ ->
                Prefs.setStr(this, Prefs.AI_KEY, input.text.toString().trim())
                done()
            }
            .show()
    }

    private fun nameDialog(done: () -> Unit) {
        val input = EditText(this).apply {
            setText(Ai.name(this@MainActivity))
            setTextColor(Ui.TEXT)
            isSingleLine = true
        }
        val wrap = FrameLayout(this).apply {
            setPadding(dp(20f), dp(8f), dp(20f), 0)
            addView(input)
        }
        AlertDialog.Builder(this, Ui.dialogTheme)
            .setTitle("Nama teman AI")
            .setView(wrap)
            .setNegativeButton("Batal", null)
            .setPositiveButton("Simpan") { _, _ ->
                Prefs.setStr(this, Prefs.AI_NAME, input.text.toString().trim().take(20))
                done()
            }
            .show()
    }

    private fun linkRow(title: String, desc: String, action: () -> Unit): View =
        Ui.row(this, null, 0, title, desc, Ui.chevron(this), action)

    // =====================================================================================
    //  Tampilan
    // =====================================================================================

    private fun buildLook() {
        page.addView(Ui.section(this, "Kecepatan animasi"))
        val sp = Ui.card(this)
        sp.addView(Ui.text(this, "Seberapa cepat island membuka dan menutup. \"Sangat halus\" bergerak pelan dan lembut, \"Kilat\" langsung sigap. Karakter pantulannya tetap sama.", 13f, Ui.TEXT2).apply {
            setPadding(dp(16f), dp(12f), dp(16f), dp(10f))
        })
        sp.addView(Ui.segmented(this, listOf("Sangat halus", "Halus", "Normal", "Cepat", "Kilat"), Prefs.int(this, Prefs.ANIM_SPEED).coerceIn(0, 4)) {
            Prefs.setInt(this, Prefs.ANIM_SPEED, it)
            Island.overlay?.applyPrefs()
            testOnScreen("notif")
        }, Ui.lp().apply { setMargins(dp(16f), 0, dp(16f), dp(14f)) })
        page.addView(sp)

        page.addView(Ui.section(this, "Tema island"))
        val th = Ui.card(this)
        th.addView(toggleRow("Pakai tema", "Garis cahaya di pinggir island saat terbuka. Pill diam tetap hitam polos.", Prefs.THEME_ON, false, live = true))
        th.addView(Ui.divider(this, 16f))
        th.addView(Ui.text(this, "Gaya", 15.5f, Ui.TEXT, true).apply { setPadding(dp(16f), dp(12f), dp(16f), dp(8f)) })
        th.addView(Ui.segmented(this, listOf("Cahaya putih", "Warna konten", "Pelangi"), Prefs.int(this, Prefs.THEME_STYLE).coerceIn(0, 2)) {
            Prefs.setInt(this, Prefs.THEME_STYLE, it)
            Island.overlay?.applyPrefs()
            testOnScreen("notif")
        }, Ui.lp().apply { setMargins(dp(16f), 0, dp(16f), dp(6f)) })
        th.addView(Ui.text(this, "Warna konten: hijau untuk panggilan, merah untuk rekaman, warna sampul untuk musik, dan seterusnya.", 12.5f, Ui.TEXT3).apply {
            setPadding(dp(16f), 0, dp(16f), dp(10f))
        })
        th.addView(Ui.divider(this, 16f))
        th.addView(toggleRow("Kilau saat ada isi baru", "Pita cahaya menyapu pinggiran island sekali setiap ada notifikasi atau live activity baru.", Prefs.THEME_SHIMMER, true, live = true))
        th.addView(Ui.divider(this, 16f))
        th.addView(toggleRow("Warna dari sampul lagu", "Equalizer, progress bar, dan garis tema mengikuti warna sampul lagu.", Prefs.THEME_ALBUM, true, live = true))
        page.addView(th)

        page.addView(Ui.section(this, "Lebar saat terbuka"))
        val size = Ui.card(this)
        size.addView(Ui.text(this, "Dalam persen lebar layar. Island otomatis memakai angka yang sesuai saat tablet diputar. Lepas slider untuk melihat hasilnya di layar.", 13f, Ui.TEXT2).apply {
            setPadding(dp(16f), dp(12f), dp(16f), 0)
        })
        size.addView(liveSlider("Potret", "Saat tablet berdiri.", Prefs.EXP_PORT, 40, 95, "%", "notif"))
        size.addView(Ui.divider(this, 16f))
        size.addView(liveSlider("Lanskap", "Saat tablet miring.", Prefs.EXP_LAND, 25, 80, "%", "notif"))
        page.addView(size)

        page.addView(Ui.section(this, "Pill"))
        val pill = Ui.card(this)
        pill.addView(toggleRow("Tampilkan pill saat diam", "Pill hitam kecil di sekitar kamera. Kalau dimatikan, island baru muncul saat ada sesuatu dan panel tidak bisa dibuka.", Prefs.SHOW_IDLE, true, live = true))
        pill.addView(Ui.divider(this, 16f))
        pill.addView(liveSlider("Jarak dari atas", "Geser sampai pill pas menutupi kamera depan.", Prefs.TOP, 0, 80, " dp", null))
        pill.addView(Ui.divider(this, 16f))
        pill.addView(liveSlider("Lebar pill", null, Prefs.PILL_W, 60, 220, " dp", null))
        pill.addView(Ui.divider(this, 16f))
        pill.addView(liveSlider("Tinggi pill", null, Prefs.PILL_H, 20, 44, " dp", null))
        page.addView(pill)

        page.addView(Ui.section(this, "Efek"))
        val fx = Ui.card(this)
        val blurOk = Build.VERSION.SDK_INT >= 31 && try {
            windowManager.isCrossWindowBlurEnabled
        } catch (_: Exception) {
            false
        }
        fx.addView(liveSlider("Blur latar", "Layar di belakang menjadi buram halus saat island terbuka. 0 = mati.", Prefs.BLUR, 0, 100, "%", "notif"))
        fx.addView(
            Ui.text(
                this,
                if (blurOk) "✓ Tablet ini mendukung blur sekarang."
                else "Blur sedang tidak tersedia (hemat baterai aktif atau tidak didukung). Bayangan tetap berjalan.",
                12.5f, if (blurOk) Ui.GREEN else Ui.ORANGE,
            ).apply { setPadding(dp(16f), 0, dp(16f), dp(10f)) }
        )
        fx.addView(Ui.divider(this, 16f))
        fx.addView(liveSlider("Bayangan", "Halo gelap lembut di sekeliling island supaya tetap jelas di wallpaper terang.", Prefs.SHADOW, 0, 100, "%", "notif"))
        page.addView(fx)
    }

    private fun liveSlider(title: String, desc: String?, key: String, min: Int, max: Int, unit: String, demo: String?): View =
        Ui.slider(this, title, desc, min, max, Prefs.int(this, key).coerceIn(min, max), unit, {
            Prefs.setInt(this, key, it)
            Island.overlay?.applyPrefs()
        }, { if (demo != null) testOnScreen(demo) })

    // =====================================================================================
    //  Lainnya
    // =====================================================================================

    private fun buildMore() {
        page.addView(Ui.section(this, "Tes di layar"))
        val test = Ui.card(this)
        test.addView(Ui.text(this, "Menjalankan island sungguhan di atas layar, persis seperti saat dipakai.", 13f, Ui.TEXT2).apply {
            setPadding(dp(16f), dp(12f), dp(16f), dp(8f))
        })
        val items = listOf(
            "Panel" to "panel", "Notifikasi" to "notif", "Musik" to "media", "Panggilan" to "call",
            "Rekaman" to "rec", "Timer" to "timer", "Unduhan" to "dl", "Senyap" to "silent",
            "Navigasi" to "nav", "Ojol" to "live", "Fokus" to "pomo", "Internet" to "net",
        )
        for (rowItems in items.chunked(4)) {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(12f), dp(4f), dp(12f), dp(4f))
            }
            for ((label, what) in rowItems) {
                r.addView(Ui.pill(this, label, false) { testOnScreen(what) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(dp(4f), 0, dp(4f), 0)
                })
            }
            test.addView(r)
        }
        test.addView(View(this), Ui.lp(h = dp(10f)))
        page.addView(test)

        page.addView(Ui.section(this, "Performa"))
        val perf = Ui.card(this)
        perf.addView(toggleRow("Tampilkan FPS", "Setelah setiap animasi, muncul pesan kecil berisi fps rata-rata dan frame terlama. Untuk mengecek kemulusan.", Prefs.SHOW_FPS, false))
        page.addView(perf)

        page.addView(Ui.section(this, "Mode cadangan"))
        val fb = Ui.card(this)
        fb.addView(Ui.text(this, "Kalau mode Aksesibilitas tidak bisa dipakai, island bisa berjalan lewat izin \"tampil di atas aplikasi lain\". Kekurangannya: island berada di bawah status bar, tombol screenshot/kunci/Recent tidak tersedia, dan lebih mudah dimatikan sistem.", 13f, Ui.TEXT2).apply {
            setPadding(dp(16f), dp(12f), dp(16f), dp(10f))
        })
        val fbRow = Ui.hbox(this).apply { setPadding(dp(16f), 0, dp(16f), dp(14f)) }
        fbRow.addView(Ui.pill(this, "Izin overlay", false) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        fbRow.addView(Ui.pill(this, "Aktifkan", true) { startFallback() }, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8f) })
        fbRow.addView(Ui.pill(this, "Matikan island", false) { stopIsland() }, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8f) })
        fb.addView(fbRow)
        page.addView(fb)

        page.addView(Ui.section(this, "Diagnostik"))
        val diag = Ui.card(this)
        diag.addView(Ui.text(this, "Catatan apa yang dideteksi island dan keputusannya. Kalau ada aplikasi yang tidak muncul seperti seharusnya, screenshot bagian ini.", 13f, Ui.TEXT2).apply {
            setPadding(dp(16f), dp(12f), dp(16f), dp(8f))
        })
        val list = Ui.vbox(this).apply { setPadding(dp(16f), 0, dp(16f), dp(6f)) }
        diagList = list
        fillDiag()
        diag.addView(list)
        val dRow = Ui.hbox(this).apply { setPadding(dp(16f), dp(4f), dp(16f), dp(14f)) }
        dRow.addView(Ui.pill(this, "Segarkan", false) { fillDiag() })
        dRow.addView(Ui.pill(this, "Sambungkan ulang", false) { reconnect() }, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8f) })
        dRow.addView(Ui.pill(this, "Hapus", false) {
            Island.events.clear()
            fillDiag()
        }, Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8f) })
        diag.addView(dRow)
        page.addView(diag)

        page.addView(Ui.section(this, "Tentang"))
        val about = Ui.card(this)
        val ver = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        } catch (_: Exception) {
            "?"
        }
        about.addView(Ui.row(this, "🏝", if (Ui.dark) Color.rgb(40, 40, 46) else Color.rgb(60, 60, 68), "Dhev Island", "Versi $ver", null))
        page.addView(about)
    }

    private fun fillDiag() {
        val list = diagList ?: return
        list.removeAllViews()
        val lis = Island.listener != null
        list.addView(Ui.text(this, (if (lis) "✓" else "✗") + "  Akses notifikasi tersambung", 13f, if (lis) Ui.GREEN else Ui.ORANGE, true).apply {
            setPadding(0, dp(2f), 0, dp(2f))
        })
        list.addView(Ui.text(this, "♪  Musik: " + Island.mediaStatus, 13f, Ui.TEXT, true).apply {
            setPadding(0, dp(2f), 0, dp(8f))
        })
        if (Island.events.isEmpty()) {
            list.addView(Ui.text(this, "Belum ada catatan. Coba kirim notifikasi atau putar musik.", 13f, Ui.TEXT3).apply {
                setPadding(0, dp(4f), 0, dp(4f))
            })
            return
        }
        for (e in Island.events.take(20)) {
            list.addView(Ui.text(this, e, 12.5f, Ui.TEXT2).apply {
                typeface = Typeface.MONOSPACE
                setPadding(0, dp(3f), 0, dp(3f))
            })
        }
    }

    /** Sambung ulang pembaca notifikasi; kalau tetap gagal, buka pengaturannya. */
    private fun reconnect() {
        if (!Island.listenerAllowed(this)) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            return
        }
        toast("Menyambungkan ulang akses notifikasi…")
        Island.rebindListener(this, hard = true)
        h.postDelayed({
            if (Island.listener != null) {
                toast("Tersambung ✓")
                showTab(tab)
            } else {
                toast("Masih terputus. Matikan lalu nyalakan lagi akses notifikasi Dhev Island.")
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }, 2500L)
    }

    private fun fillCountdowns(box: LinearLayout) {
        val fmt = SimpleDateFormat("EEE, d MMM yyyy · HH.mm", Locale("id", "ID"))
        val list = Prefs.countdowns(this)
        if (list.isEmpty()) {
            box.addView(Ui.text(this, "Belum ada acara.", 13.5f, Ui.TEXT3).apply { setPadding(dp(16f), dp(12f), dp(16f), dp(4f)) })
        }
        list.forEachIndexed { i, cd ->
            if (i > 0) box.addView(Ui.divider(this, 16f))
            val del = Ui.text(this, "Hapus", 14f, Ui.RED, true).apply {
                setPadding(dp(10f), dp(6f), dp(4f), dp(6f))
                setOnClickListener {
                    Prefs.saveCountdowns(this@MainActivity, Prefs.countdowns(this@MainActivity).filter { it.at != cd.at || it.name != cd.name })
                    showTab(1)
                }
            }
            box.addView(Ui.row(this, null, 0, cd.name, fmt.format(Date(cd.at)), del))
        }
        val add = Ui.hbox(this).apply { setPadding(dp(16f), dp(8f), dp(16f), dp(12f)) }
        add.addView(Ui.pill(this, "+  Tambah acara", true) { addCountdown() })
        box.addView(add)
    }

    private fun addCountdown() {
        if (Prefs.countdowns(this).size >= Prefs.MAX_COUNTDOWNS) {
            toast("Maksimal ${Prefs.MAX_COUNTDOWNS} acara. Hapus salah satu dulu.")
            return
        }
        val input = EditText(this).apply {
            hint = "Nama acara, mis. Persib vs Persija"
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.TEXT3)
            isSingleLine = true
        }
        val wrap = FrameLayout(this).apply {
            setPadding(dp(20f), dp(8f), dp(20f), 0)
            addView(input)
        }
        val theme = Ui.dialogTheme
        AlertDialog.Builder(this, theme)
            .setTitle("Hitung mundur baru")
            .setView(wrap)
            .setNegativeButton("Batal", null)
            .setPositiveButton("Pilih tanggal") { _, _ ->
                val name = input.text.toString().trim().ifEmpty { "Acara" }
                val now = Calendar.getInstance()
                DatePickerDialog(this, theme, { _, y, m, d ->
                    TimePickerDialog(this, theme, { _, hh, mm ->
                        val t = Calendar.getInstance().apply {
                            set(y, m, d, hh, mm, 0)
                            set(Calendar.MILLISECOND, 0)
                        }.timeInMillis
                        if (t <= System.currentTimeMillis()) {
                            toast("Waktunya sudah lewat")
                        } else {
                            Prefs.saveCountdowns(this, (Prefs.countdowns(this) + CountdownItem(name, t)).sortedBy { it.at })
                            toast("\"$name\" ditambahkan")
                            showTab(1)
                        }
                    }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), true).show()
                }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH)).show()
            }
            .show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_BT) {
            val ok = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            if (!ok) toast("Izin Perangkat di sekitar ditolak, baterai earphone tidak bisa dibaca")
            showTab(tab)
            return
        }
        if (requestCode == REQ_CAL) {
            val ok = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            Prefs.setBool(this, Prefs.F_AGENDA, ok)
            if (!ok) toast("Izin kalender ditolak, Agenda tetap mati")
            showTab(tab)
        }
    }

    private fun startFallback() {
        if (Island.a11yActive) {
            toast("Mode Aksesibilitas sudah aktif, tidak perlu mode cadangan")
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            toast("Izinkan tampil di atas aplikasi lain dulu")
            return
        }
        Prefs.setBool(this, Prefs.ENABLED, true)
        startForegroundService(Intent(this, IslandService::class.java))
        h.postDelayed({ refreshHeader() }, 700)
    }

    private fun stopIsland() {
        Prefs.setBool(this, Prefs.ENABLED, false)
        stopService(Intent(this, IslandService::class.java))
        if (Island.a11yActive) {
            toast("Mode Aksesibilitas: matikan Dhev Island dari menu Aksesibilitas")
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        h.postDelayed({ refreshHeader() }, 400)
    }

    // =====================================================================================
    //  Pratinjau di dalam aplikasi
    // =====================================================================================

    private object PreviewCallbacks : IslandView.Callbacks {
        override fun onIslandTap() {}
        override fun onIslandSwipeUp() {}
        override fun onIslandInteract() {}
        override fun onIslandActionRun() {}
        override fun onIslandAnimStart() {}
        override fun onIslandSettled() {}
        override fun onIslandStats(fps: Float, worstMs: Float) {}
        override fun onIslandLongPress() {}
        override fun onIslandHaptic(strong: Boolean) {}
        override fun onPanel(code: Int) {}
        override fun onPanelSeek(fraction: Float) {}
        override fun doubleTapEnabled(): Boolean = false
        override fun onIslandDoubleTap() {}
    }

    private fun sample(what: String): IslandContent? {
        val icon = getDrawable(R.drawable.ic_launcher)
        return when (what) {
            "notif" -> IslandContent(
                kind = Kind.NOTIFICATION, icon = icon, title = "Nizan",
                text = "Bro, jadi nonton Persib malam ini? Aku udah booking tempat di depan layar besar.",
                key = "p" + System.nanoTime(),
                actions = listOf(IslandAction("Balas") {}, IslandAction("Tandai dibaca") {}),
            )
            "media" -> IslandContent(
                kind = Kind.MEDIA, icon = icon, title = "Night Changes", text = "One Direction", key = "p-media",
                playing = true, mediaPos = 96_000L, mediaDur = 226_000L, mediaPosAt = SystemClock.elapsedRealtime(),
            )
            "call" -> IslandContent(
                kind = Kind.CALL, icon = icon, title = "Leya", text = "Panggilan suara masuk · WhatsApp", key = "p-call",
                actions = listOf(IslandAction("Tolak") {}, IslandAction("Jawab") {}),
            )
            "rec" -> IslandContent(
                kind = Kind.TIMER, icon = null, glyph = "🎙", title = "Sedang merekam", text = "Mikrofon sedang dipakai aplikasi",
                key = "p-rec", accent = C_RED, chronoBase = System.currentTimeMillis() - 12_000L,
            )
            "timer" -> IslandContent(
                kind = Kind.TIMER, icon = null, glyph = "⏱", title = "Timer 5 menit", text = "Timer cepat",
                key = "p-timer", accent = C_ORANGE, chronoBase = System.currentTimeMillis() + 300_000L, countDown = true,
            )
            "dl" -> IslandContent(
                kind = Kind.PROGRESS, icon = icon, title = "Mengunduh video_liburan.mp4", text = "64%  ·  Chrome",
                key = "p-dl", accent = C_BLUE, progress = 0.64f,
            )
            "silent" -> {
                silentDemo = !silentDemo
                if (silentDemo) {
                    IslandContent(kind = Kind.RINGER, icon = null, glyph = "🔕", title = "Senyap", text = "",
                        key = "p-silent" + System.nanoTime(), accent = C_RED, variant = 2)
                } else {
                    IslandContent(kind = Kind.RINGER, icon = null, glyph = "🔔", title = "Dering", text = "",
                        key = "p-ring" + System.nanoTime(), accent = C_GRAY, variant = 0)
                }
            }
            "nav" -> IslandContent(
                kind = Kind.NAV, icon = null, glyph = "↱", title = "200 m", text = "Belok kanan ke Jl. Asia Afrika",
                key = "p-nav", accent = C_BLUE,
            )
            "live" -> IslandContent(
                kind = Kind.LIVE, icon = icon, title = "Driver menuju lokasimu", text = "Budi · Honda Beat · D 1234 ABC · 3 menit",
                key = "p-live", accent = C_GREEN, progress = 0.4f,
            )
            "net" -> IslandContent(
                kind = Kind.NET, icon = null, glyph = "📶", title = "↓ 12.4 MB/s", text = "↑ 320 KB/s  ·  Kecepatan internet",
                key = "p-net", accent = C_TEAL,
            )
            "pomo" -> IslandContent(
                kind = Kind.TIMER, icon = null, glyph = "🍅", title = "Fokus", text = "25 menit · notifikasi ditahan",
                key = "p-pomo", accent = C_RED, chronoBase = System.currentTimeMillis() + 25 * 60_000L, countDown = true,
            )
            "charge" -> IslandContent(
                kind = Kind.CHARGING, icon = null, title = "Mengisi daya", text = "62%", key = "p-charge", progress = 0.62f,
            )
            else -> null
        }
    }

    private fun previewDemo(what: String) {
        val v = preview ?: return
        val my = ++previewToken
        fun later(ms: Long, block: () -> Unit) {
            h.postDelayed({ if (my == previewToken && preview === v) block() }, ms)
        }
        if (what == "panel") {
            v.setPanel(
                PanelState(
                    battery = 55, charging = false, alarm = "06:30", torch = false, hasTorch = true, vibrate = false,
                    canGlobal = true, favs = emptyList(),
                    music = Island.lastMedia ?: LastMedia("", "Night Changes", "One Direction", null),
                    timerRunning = false,
                ),
                resetPage = true,
            )
            v.show(Mode.EXPANDED, IslandContent(kind = Kind.PANEL, icon = null, title = "", text = "", key = "p-panel"))
            later(5000L) { v.show(Mode.IDLE, null) }
            return
        }
        val c = sample(what) ?: return
        val live = c.kind == Kind.MEDIA || c.kind == Kind.TIMER || c.kind == Kind.PROGRESS ||
            c.kind == Kind.NAV || c.kind == Kind.LIVE || c.kind == Kind.NET
        if (live) {
            v.show(Mode.COMPACT, c)
            later(1500L) { v.show(Mode.EXPANDED, c) }
            later(5000L) { v.show(Mode.COMPACT, c) }
            later(7000L) { v.show(Mode.IDLE, null) }
        } else {
            v.show(Mode.EXPANDED, c)
            later(if (c.kind == Kind.RINGER) 2200L else 4000L) { v.show(Mode.IDLE, null) }
        }
    }

    // =====================================================================================
    //  Tes di layar (island sungguhan)
    // =====================================================================================

    private fun testOnScreen(what: String) {
        val o = Island.overlay
        if (o == null) {
            toast("Island belum aktif. Selesaikan langkah Persiapan di Beranda.")
            return
        }
        when (what) {
            "split" -> {
                testOnScreen("media")
                h.postDelayed({ testOnScreen("timer") }, 900L)
            }
            "panel" -> o.openPanel()
            "notif" -> sample("notif")?.let { o.onNotification(it) }
            "call" -> sample("call")?.let { o.onIncomingCall(it) }
            "media" -> {
                o.onMedia(
                    IslandContent(
                        kind = Kind.MEDIA, icon = getDrawable(R.drawable.ic_launcher), title = "Night Changes",
                        text = "One Direction", key = "test-media", id = IslandOverlay.MEDIA_ID, playing = true,
                        mediaPos = 42_000L, mediaDur = 215_000L, mediaPosAt = SystemClock.elapsedRealtime(),
                    )
                )
                h.removeCallbacks(clearTestMedia)
                h.postDelayed(clearTestMedia, 15_000L)
            }
            "rec" -> {
                o.onRecording(System.currentTimeMillis(), true)
                h.postDelayed({ Island.overlay?.onRecordingStopped() }, 12_000L)
            }
            "timer" -> {
                o.onLive(
                    IslandContent(
                        kind = Kind.TIMER, icon = getDrawable(R.drawable.ic_launcher), title = "Timer", text = "Tes timer 1 menit",
                        key = "test-timer", accent = C_ORANGE,
                        chronoBase = System.currentTimeMillis() + 60_000L, countDown = true,
                    )
                )
                h.removeCallbacks(clearTestTimer)
                h.postDelayed(clearTestTimer, 60_000L)
            }
            "dl" -> {
                h.removeCallbacks(dlStep)
                dlProgress = 0
                h.post(dlStep)
            }
            "charge" -> sample("charge")?.let { o.onCharging(it) }
            "silent" -> sample("silent")?.let { o.onSystem(it, 2200L) }
            "pomo" -> o.extras.startFocus()
            "nav", "live", "net" -> sample(what)?.let { c ->
                val id = "test-$what"
                o.onLive(
                    IslandContent(
                        kind = c.kind, icon = c.icon, glyph = c.glyph, title = c.title, text = c.text, key = id, id = id,
                        accent = c.accent, progress = c.progress,
                    )
                )
                h.postDelayed({ Island.overlay?.removeLive(id) }, 12_000L)
            }
        }
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    companion object {
        private const val REQ_CAL = 2
        private const val REQ_BT = 3
        const val EXTRA_TAB = "tab"
    }
}
