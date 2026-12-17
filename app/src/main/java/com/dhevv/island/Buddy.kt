package com.dhevv.island

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import java.util.Calendar

/**
 * Otak mode hyperaktif: maskot yang nyeletuk sendiri saat ada kejadian
 * (lagu baru, baterai, buka aplikasi, sapaan waktu, notif rame, atau iseng saat sepi).
 *
 * Hemat kuota: kebanyakan celetukan dari bank kalimat lokal (gratis & instan),
 * hanya sebagian yang dibuat AI. Kalau AI gagal / jatah habis, otomatis pakai kalimat lokal.
 */
class Buddy(private val ctx: Context, private val host: Host) {

    interface Host {
        /** Tampilkan celetukan di island. false kalau island lagi sibuk / tersembunyi. */
        fun buddySay(text: String, mood: Int): Boolean
        fun buddyCanTalk(): Boolean
        fun buddyView(): IslandView
    }

    private val h = Handler(Looper.getMainLooper())
    private var running = false
    private var lastSay = 0L
    private val lastByKind = HashMap<String, Long>()
    private val recent = ArrayDeque<String>()
    private var dayKey = -1
    private var saidToday = 0
    private var aiToday = 0
    private var lastSong = ""
    private var lastBattery = -1
    private var lastPlugged = false
    private var screenOffAt = 0L
    private val notifTimes = ArrayDeque<Long>()
    private var pending = false

    val enabled: Boolean get() = Prefs.bool(ctx, Prefs.AI_HYPER, false)
    private val name: String get() = Ai.name(ctx)

    // ------------------------------------------------------------------ hidup / mati

    fun start() {
        if (running || !enabled) return
        running = true
        host.buddyView().setMascot(true, animate = false)
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(rx, f, Context.RECEIVER_NOT_EXPORTED) else ctx.registerReceiver(rx, f)
        scheduleChatter()
    }

    fun stop() {
        if (!running) return
        running = false
        h.removeCallbacksAndMessages(null)
        try {
            ctx.unregisterReceiver(rx)
        } catch (_: Exception) {
        }
    }

    /** Dipanggil dari pengaturan: nyalakan dengan sapaan, matikan dengan pamit. */
    fun setEnabled(on: Boolean) {
        if (on == running) return
        Prefs.setBool(ctx, Prefs.AI_HYPER, on)
        val v = host.buddyView()
        if (on) {
            start()
            v.mascotWake()
            h.postDelayed({ forceSay(pick(HI), 1) }, 1100L)
        } else {
            stop()
            forceSay(pick(BYE), 1)
            // setelah pesan pamit menutup, mata merem pelan lalu hilang
            Handler(Looper.getMainLooper()).postDelayed({ v.mascotSleep() }, 4300L)
        }
    }

    // ------------------------------------------------------------------ kejadian

    fun onSong(title: String, artist: String) {
        if (!running || title.isBlank()) return
        val id = "$title|$artist"
        if (id == lastSong) return
        lastSong = id
        if (!ready("song", 6 * 60_000L)) return
        val t = title.take(40)
        val viaAi = Prefs.feature(ctx, Prefs.AI_SHARE) && Ai.hasKey(ctx) && aiAllowed() && Math.random() < 0.65
        if (viaAi) {
            ask("dap baru muter lagu \u201C$t\u201D" + (if (artist.isNotBlank()) " dari $artist" else "") + ". Komentarin lagunya dengan heboh.", 1) {
                fill(pick(SONG), t)
            }
        } else {
            say(fill(pick(SONG), t), 1)
        }
    }

    fun onApp(pkg: String) {
        if (!running || pkg == ctx.packageName) return
        val line = appLine(pkg) ?: return
        if (!ready("app", 15 * 60_000L)) return
        if (Math.random() > chance()) return
        say(line, 1)
    }

    fun onNotif() {
        if (!running) return
        val now = System.currentTimeMillis()
        notifTimes.addLast(now)
        while (notifTimes.isNotEmpty() && now - notifTimes.first() > 120_000L) notifTimes.removeFirst()
        if (notifTimes.size >= 6 && ready("burst", 30 * 60_000L)) {
            notifTimes.clear()
            // tunggu notif terakhir selesai tampil
            h.postDelayed({ say(pick(BURST), 2) }, 7000L)
        }
    }

    private val rx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> screenOffAt = System.currentTimeMillis()
                Intent.ACTION_USER_PRESENT -> onUnlock()
                Intent.ACTION_BATTERY_CHANGED -> onBattery(i)
            }
        }
    }

    private fun onBattery(i: Intent) {
        val lvl = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (lvl < 0 || scale <= 0) return
        val pct = lvl * 100 / scale
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val prev = lastBattery
        val wasPlugged = lastPlugged
        lastBattery = pct
        lastPlugged = plugged
        if (prev < 0) return
        when {
            plugged && !wasPlugged -> if (ready("plug", 20 * 60_000L)) h.postDelayed({ say(pick(PLUG), 1) }, 4200L)
            !plugged && pct <= 10 && prev > 10 -> say(fill(pick(BATT10), "$pct"), 2, important = true)
            !plugged && pct <= 20 && prev > 20 -> say(fill(pick(BATT20), "$pct"), 2, important = true)
            plugged && pct >= 100 && prev < 100 -> say(pick(FULL), 1)
        }
    }

    private fun onUnlock() {
        val away = if (screenOffAt > 0L) System.currentTimeMillis() - screenOffAt else 0L
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val part = when (hour) {
            in 4..10 -> 0
            in 11..14 -> 1
            in 15..17 -> 2
            else -> 3
        }
        // sapaan sekali per bagian hari, atau "selamat datang" kalau lama ditinggal
        val key = "greet$part" + Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
        h.postDelayed({
            when {
                (lastByKind[key] ?: 0L) == 0L && ready(key, 0L) -> say(pick(GREET[part]), 1)
                away > 90 * 60_000L && ready("back", 60 * 60_000L) -> say(fill(pick(BACK), ""), 1)
            }
        }, 1800L)
    }

    // ------------------------------------------------------------------ iseng saat sepi

    private fun scheduleChatter() {
        h.removeCallbacks(chatter)
        val base = when (Prefs.int(ctx, Prefs.AI_LEVEL)) {
            0 -> 45 * 60_000L
            2 -> 9 * 60_000L
            else -> 20 * 60_000L
        }
        h.postDelayed(chatter, base + (Math.random() * base * 0.6).toLong())
    }

    private val chatter = Runnable {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (running && pm.isInteractive && ready("chat", 0L)) {
            val now = Calendar.getInstance()
            val jam = String.format("%02d:%02d", now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE))
            if (Ai.hasKey(ctx) && aiAllowed()) {
                val topic = TOPICS[(Math.random() * TOPICS.size).toInt()]
                ask("Sekarang jam $jam dan island lagi sepi. Nyeletuk iseng: $topic.", 1) { pick(IDLE) }
            } else {
                say(pick(IDLE), 1)
            }
        }
        if (running) scheduleChatter()
    }

    // ------------------------------------------------------------------ inti

    private fun resetDay() {
        val d = Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
        if (d != dayKey) {
            dayKey = d
            saidToday = 0
            aiToday = 0
        }
    }

    private fun quiet(): Boolean {
        if (!Prefs.bool(ctx, Prefs.AI_QUIET, true)) return false
        val hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return hr >= 22 || hr < 6
    }

    private fun cooldown(): Long = when (Prefs.int(ctx, Prefs.AI_LEVEL)) {
        0 -> 25 * 60_000L
        2 -> 3 * 60_000L
        else -> 9 * 60_000L
    }

    private fun dailyCap(): Int = when (Prefs.int(ctx, Prefs.AI_LEVEL)) {
        0 -> 12
        2 -> 70
        else -> 32
    }

    private fun aiAllowed(): Boolean {
        resetDay()
        val cap = when (Prefs.int(ctx, Prefs.AI_LEVEL)) {
            0 -> 6
            2 -> 30
            else -> 15
        }
        return aiToday < cap
    }

    private fun chance(): Double = when (Prefs.int(ctx, Prefs.AI_LEVEL)) {
        0 -> 0.15
        2 -> 0.7
        else -> 0.35
    }

    /** Boleh nyeletuk sekarang? (jeda global + jeda per jenis + batas harian + jam tenang) */
    private fun ready(kind: String, kindGap: Long, important: Boolean = false): Boolean {
        if (!running || pending) return false
        resetDay()
        val now = System.currentTimeMillis()
        if (!important) {
            if (quiet()) return false
            if (saidToday >= dailyCap()) return false
            if (now - lastSay < cooldown()) return false
        }
        val lk = lastByKind[kind] ?: 0L
        if (kindGap > 0L && now - lk < kindGap) return false
        if (!host.buddyCanTalk()) return false
        lastByKind[kind] = now
        return true
    }

    private fun ask(situation: String, mood: Int, fallback: () -> String) {
        pending = true
        aiToday++
        Ai.quip(ctx, situation, recent.toList()) { r ->
            pending = false
            say(r?.takeIf { it.isNotBlank() } ?: fallback(), mood)
        }
    }

    private fun say(text: String, mood: Int, important: Boolean = false) {
        if (!running) return
        if (!important && !host.buddyCanTalk()) return
        if (host.buddySay(text, mood)) {
            lastSay = System.currentTimeMillis()
            saidToday++
            recent.addLast(text)
            while (recent.size > 5) recent.removeFirst()
        }
    }

    /** Untuk sapaan & pamit: tampil walau island sedang menampilkan hal lain. */
    private fun forceSay(text: String, mood: Int) {
        host.buddySay(text, mood)
    }

    private fun pick(list: List<String>): String = fill(list[(Math.random() * list.size).toInt()], "")

    private fun fill(s: String, x: String): String = s.replace("{n}", name).replace("{x}", x)

    private fun appLine(pkg: String): String? {
        val game = try {
            val ai = ctx.packageManager.getApplicationInfo(pkg, 0)
            @Suppress("DEPRECATION")
            ai.category == ApplicationInfo.CATEGORY_GAME || (ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0
        } catch (_: Exception) {
            false
        }
        val list = when {
            game -> GAME
            pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b" -> listOf("Ciee bales chat siapa tuh 👀", "WA lagi? Salamin ke dia dari {n} ya 😆")
            pkg.startsWith("com.zhiliaoapp") || pkg.startsWith("com.ss.android.ugc") -> listOf("Scroll TikTok lagi? Inget waktu ya dap 😜", "FYP hari ini lucu nggak? 🤭")
            pkg == "com.instagram.android" -> listOf("Ngepoin IG siapa nih? 👀", "Jangan lupa posting karya kerenmu dap 📸")
            pkg == "com.google.android.youtube" -> listOf("Nonton apa nih? Ajak-ajak dong 🍿", "YouTube time! {n} ikut nonton dari atas 📺")
            pkg == "com.spotify.music" || pkg.contains("music") -> listOf("Mau dengerin apa? {n} siap joget 🕺", "Puter yang enak dong dap 🎧")
            pkg == "com.adobe.psmobile" || pkg.startsWith("com.adobe") || pkg == "com.canva.editor" || pkg.startsWith("com.lemon.lv") ->
                listOf("Mode desainer ON! Bikin yang keren ya dap 🎨", "Wih ngedit! Semangat, hasilnya pasti kece ✨")
            pkg == "com.android.chrome" -> listOf("Mau browsing apa dap? 🔎", "Jangan kebanyakan buka tab ya 😆")
            pkg == "org.telegram.messenger" -> listOf("Telegram! Ada kabar apa nih? 📨")
            pkg == "com.android.settings" -> listOf("Ngoprek pengaturan ya? Hati-hati 😆")
            else -> null
        }
        return list?.let { pick(it) }
    }

    companion object {
        val HI = listOf(
            "Haaaii dap!! 👋 {n} udah bangun, siap nemenin seharian!",
            "Yuhuu! {n} ON! Siap rusuh di pojok atas 😆✨",
            "Halo halo dap! {n} masuk, jangan kangen ya 💜",
        )
        val BYE = listOf(
            "Dadah dap… {n} tidur dulu ya 😴💤",
            "Oke deh, {n} pamit. Panggil lagi kalau kangen 👋",
            "Yaah dimatiin… dadah dap! Jaga diri ya 💜",
        )
        val SONG = listOf(
            "Lagu \u201C{x}\u201D! {n} ikut joget nih 🕺🎶",
            "Wih selera dap boleh juga, \u201C{x}\u201D 🔥",
            "Volume naikin dap! \u201C{x}\u201D enak banget 🎧",
            "Ehh ini lagu favorit {n} juga! 💃",
        )
        val GAME = listOf(
            "Wih mabar nih? Semangat dap, jangan rage ya 🎮🔥",
            "Game time! {n} jadi suporter dari atas 📣",
            "Gas push rank dap! {n} doain menang 🏆",
        )
        val PLUG = listOf("Asik dicas! Nyam nyam listrik ⚡😋", "Makasih dap, {n} lagi makan setrum ⚡", "Ngecas dulu, biar kuat nemenin seharian 🔋")
        val FULL = listOf("Baterai 100%! Full power, ayo gas! 💪", "Udah penuh nih dap, cabut aja casannya 🔌")
        val BATT20 = listOf("Dap!! baterai tinggal {x}%, cas dulu dong 🔋😵", "Baterai {x}%… {n} mulai lemes nih 🥲")
        val BATT10 = listOf("{x}%!!! {n} pusing nih dap 😵‍💫 colokin cepet!", "Darurat! Baterai {x}%, selamatkan {n} 🆘")
        val BURST = listOf("Wih rame banget notifnya, artis ya dap? 😆📩", "Notif masuk terus, dap lagi viral? 🤩")
        val BACK = listOf("Eh dap balik! {n} kangen tau 🥺", "Akhirnya dibuka lagi! {n} bosen sendirian 😤")
        val GREET = listOf(
            listOf("Pagi dap! ☀️ Udah sarapan belum?", "Selamat pagi! Semangat hari ini ya dap 💪"),
            listOf("Siang dap! Jangan lupa makan ya 🍛", "Siang-siang gini enaknya es teh 🧋"),
            listOf("Sore dap~ ngopi dulu yuk ☕", "Sore! Udah capek belum hari ini? 🌇"),
            listOf("Malem dap 🌙 jangan begadang mulu ya", "Malam! Waktunya santai dap 🛋️"),
        )
        val IDLE = listOf(
            "Dap, minum air dulu yuk 💧",
            "Fun fact: gurita punya 3 jantung 🐙",
            "Bosen nih… ajak {n} ngobrol dong 🥺",
            "Udah stretching belum dap? 🙆",
            "Fun fact: madu nggak bisa basi 🍯",
            "Kedip-kedip… {n} masih di sini kok 👀",
            "Istirahatin mata bentar, liat yang jauh 20 detik ya 👁️",
            "Fun fact: pisang itu termasuk buah beri 🍌",
        )
        val TOPICS = listOf(
            "fakta unik yang bikin kaget", "ajakan istirahat atau minum air", "tebak-tebakan receh singkat",
            "semangat buat desainer dan content creator", "fakta lucu soal hewan", "pengingat jaga postur duduk",
            "candaan soal begadang", "fakta unik soal luar angkasa",
        )
    }
}
