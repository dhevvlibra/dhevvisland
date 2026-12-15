package com.dhevv.island

import android.content.Context

object Prefs {
    const val TOP = "topDp"
    const val PILL_W = "pillW"
    const val PILL_H = "pillH"
    const val SHOW_IDLE = "showIdle"
    const val ENABLED = "enabled"
    const val SHOW_FPS = "showFps"

    private val defInt = mapOf(TOP to 6, PILL_W to 110, PILL_H to 30)

    private fun sp(c: Context) = c.getSharedPreferences("island", Context.MODE_PRIVATE)

    fun int(c: Context, k: String): Int = sp(c).getInt(k, defInt[k] ?: 0)
    fun bool(c: Context, k: String, def: Boolean = false): Boolean = sp(c).getBoolean(k, def)
    fun setInt(c: Context, k: String, v: Int) = sp(c).edit().putInt(k, v).apply()
    fun setBool(c: Context, k: String, v: Boolean) = sp(c).edit().putBoolean(k, v).apply()
}
