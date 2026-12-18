package com.dhevv.island

import android.content.Context

object Prefs {
    // ukuran
    const val TOP = "topDp"
    const val PILL_W = "pillW"
    const val PILL_H = "pillH"
    const val EXP_PORT = "expPort"   // lebar terbuka saat potret, % lebar layar
    const val EXP_LAND = "expLand"   // lebar terbuka saat lanskap, % lebar layar
    const val NOTIF_SEC = "notifSec"
    const val SHADOW = "shadow"       // bayangan di sekitar island, 0..100
    const val BLUR = "blur"           // blur layar di belakang saat terbuka, 0..100 (0 = mati)

    // umum
    const val SHOW_IDLE = "showIdle"
    const val ENABLED = "enabled"
    const val SHOW_FPS = "showFps"
    const val SHOW_SILENT = "showSilent"
    const val HIDE_CONTENT = "hideContent"

    // fitur (default semua ON)
    const val F_MEDIA = "fMedia"
    const val F_PROGRESS = "fProgress"
    const val F_TIMER = "fTimer"
    const val F_CALL = "fCall"
    const val F_RINGER = "fRinger"
    const val F_DEVICE = "fDevice"
    const val F_BATTERY = "fBattery"
    const val F_RECORD = "fRecord"
    const val F_NAV = "fNav"
    const val F_LIVE = "fLive"
    const val F_CHARGE_FX = "fChargeFx"
    const val F_PRIVACY = "fPrivacy"       // titik hijau kamera / oranye mikrofon
    const val F_FOCUS = "fFocus"           // popup mode Jangan Ganggu nyala / mati
    const val F_EARBATT = "fEarBatt"       // baterai earphone Bluetooth (butuh izin perangkat sekitar)
    const val F_DRAG = "fDrag"             // tarik melar & geser
    const val F_SPLIT = "fSplit"           // bulatan aktivitas kedua
    const val F_BLURFX = "fBlurFx"         // isi berganti dengan blur
    const val F_AGENDA = "fAgendaOn"       // default MATI (butuh izin kalender)
    const val HIDE_FULLSCREEN = "fHideFull"
    const val HIDE_GAMES = "fHideGames"
    const val POMO_HOLD = "fPomoHold"
    const val THEME_ON = "themeOn"         // default MATI
    const val THEME_SHIMMER = "fThemeShimmer"
    const val THEME_ALBUM = "fThemeAlbum"
    const val THEME_STYLE = "themeStyle"   // 0 cahaya putih, 1 warna konten, 2 pelangi
    const val ANIM_SPEED = "animSpeed"     // 0 sangat halus .. 4 kilat
    const val NET_MODE = "netMode"         // 0 mati, 1 saat unduh besar, 2 selalu
    const val DOUBLE_ACTION = "doubleAction" // 0 tidak ada, 1 senter, 2 putar/jeda, 3 screenshot, 4 kunci, 5 favorit pertama
    const val POMO_FOCUS = "pomoFocus"
    const val BELL_MODE = "bellMode"       // tombol lonceng di panel: 0 senyap, 1 getar
    const val UI_DARK = "uiDark"

    // teman AI (Groq)
    const val AI_KEY = "aiKey"
    const val AI_NAME = "aiName"
    const val AI_MODEL = "aiModel"        // 0..2 indeks Ai.MODELS (model utama)
    const val AI_HYPER = "aiHyper"        // mode hyperaktif, default MATI
    const val AI_LEVEL = "aiLevel"        // 0 kalem, 1 normal, 2 heboh
    const val AI_QUIET = "aiQuiet"        // jam tenang 22.00-06.00, default NYALA
    const val AI_SHARE = "aiShare"        // boleh kirim judul lagu & nama aplikasi ke AI, default NYALA
    const val AI_TTS = "aiTts"            // bacakan jawaban, default MATI
    const val POMO_BREAK = "pomoBreak"
    const val HAPTIC = "fHaptic"
    const val LONG_ACTION = "longAction" // 0 tidak ada, 1 screenshot, 2 senter, 3 kunci layar, 4 buka panel

    private const val EXCLUDED = "excluded"
    private const val FAVS = "favs"
    const val MAX_FAVS = 6

    private val defInt = mapOf(
        TOP to 6, PILL_W to 110, PILL_H to 30,
        EXP_PORT to 58, EXP_LAND to 44, NOTIF_SEC to 5,
        SHADOW to 60, BLUR to 50, LONG_ACTION to 1,
        ANIM_SPEED to 2, POMO_FOCUS to 25, POMO_BREAK to 5, AI_LEVEL to 1,
    )

    private fun sp(c: Context) = c.getSharedPreferences("island", Context.MODE_PRIVATE)

    fun int(c: Context, k: String): Int = sp(c).getInt(k, defInt[k] ?: 0)
    fun bool(c: Context, k: String, def: Boolean = false): Boolean = sp(c).getBoolean(k, def)
    fun feature(c: Context, k: String): Boolean = sp(c).getBoolean(k, true)
    fun setInt(c: Context, k: String, v: Int) = sp(c).edit().putInt(k, v).apply()
    fun setBool(c: Context, k: String, v: Boolean) = sp(c).edit().putBoolean(k, v).apply()
    fun str(c: Context, k: String, def: String = ""): String = sp(c).getString(k, def) ?: def
    fun setStr(c: Context, k: String, v: String) = sp(c).edit().putString(k, v).apply()
    fun long(c: Context, k: String): Long = sp(c).getLong(k, 0L)
    fun setLong(c: Context, k: String, v: Long) = sp(c).edit().putLong(k, v).apply()

    fun favorites(c: Context): List<String> =
        (sp(c).getString(FAVS, "") ?: "").split(',').filter { it.isNotBlank() }

    /** @return false kalau sudah penuh ([MAX_FAVS]). */
    fun setFavorite(c: Context, pkg: String, on: Boolean): Boolean {
        val l = favorites(c).toMutableList()
        if (on) {
            if (pkg in l) return true
            if (l.size >= MAX_FAVS) return false
            l.add(pkg)
        } else {
            l.remove(pkg)
        }
        sp(c).edit().putString(FAVS, l.joinToString(",")).apply()
        return true
    }

    // ---- aplikasi tempat island disembunyikan
    private const val HIDE_APPS = "hideApps"

    fun hiddenApps(c: Context): Set<String> = sp(c).getStringSet(HIDE_APPS, null)?.toSet() ?: emptySet()

    fun setHiddenApp(c: Context, pkg: String, hide: Boolean) {
        val s = hiddenApps(c).toMutableSet()
        if (hide) s.add(pkg) else s.remove(pkg)
        sp(c).edit().putStringSet(HIDE_APPS, s).apply()
    }

    // ---- hitung mundur acara (maks 3)
    private const val COUNTDOWNS = "countdowns"
    const val MAX_COUNTDOWNS = 3

    fun countdowns(c: Context): List<CountdownItem> =
        (sp(c).getString(COUNTDOWNS, "") ?: "").split('\u001E').mapNotNull { e ->
            val p = e.split('\u001F')
            if (p.size == 2) p[1].toLongOrNull()?.let { CountdownItem(p[0], it) } else null
        }.sortedBy { it.at }

    fun saveCountdowns(c: Context, list: List<CountdownItem>) {
        val s = list.take(MAX_COUNTDOWNS).joinToString("\u001E") { it.name.replace('\u001E', ' ').replace('\u001F', ' ') + "\u001F" + it.at }
        sp(c).edit().putString(COUNTDOWNS, s).apply()
    }

    fun excluded(c: Context): Set<String> = sp(c).getStringSet(EXCLUDED, null)?.toSet() ?: emptySet()

    fun setExcluded(c: Context, pkg: String, excluded: Boolean) {
        val s = excluded(c).toMutableSet()
        if (excluded) s.add(pkg) else s.remove(pkg)
        sp(c).edit().putStringSet(EXCLUDED, s).apply()
    }
}
