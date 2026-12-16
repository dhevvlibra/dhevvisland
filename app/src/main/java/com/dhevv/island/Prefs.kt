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
    const val HAPTIC = "fHaptic"
    const val LONG_ACTION = "longAction" // 0 tidak ada, 1 screenshot, 2 senter, 3 kunci layar, 4 buka panel

    private const val EXCLUDED = "excluded"
    private const val FAVS = "favs"
    const val MAX_FAVS = 6

    private val defInt = mapOf(
        TOP to 6, PILL_W to 110, PILL_H to 30,
        EXP_PORT to 58, EXP_LAND to 44, NOTIF_SEC to 5,
        SHADOW to 60, BLUR to 50, LONG_ACTION to 1,
    )

    private fun sp(c: Context) = c.getSharedPreferences("island", Context.MODE_PRIVATE)

    fun int(c: Context, k: String): Int = sp(c).getInt(k, defInt[k] ?: 0)
    fun bool(c: Context, k: String, def: Boolean = false): Boolean = sp(c).getBoolean(k, def)
    fun feature(c: Context, k: String): Boolean = sp(c).getBoolean(k, true)
    fun setInt(c: Context, k: String, v: Int) = sp(c).edit().putInt(k, v).apply()
    fun setBool(c: Context, k: String, v: Boolean) = sp(c).edit().putBoolean(k, v).apply()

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

    fun excluded(c: Context): Set<String> = sp(c).getStringSet(EXCLUDED, null)?.toSet() ?: emptySet()

    fun setExcluded(c: Context, pkg: String, excluded: Boolean) {
        val s = excluded(c).toMutableSet()
        if (excluded) s.add(pkg) else s.remove(pkg)
        sp(c).edit().putStringSet(EXCLUDED, s).apply()
    }
}
