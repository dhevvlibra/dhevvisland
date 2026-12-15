package com.dhevv.island

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** Pilih aplikasi mana saja yang boleh tampil di island (default: semua). */
class AppsActivity : Activity() {

    companion object {
        const val EXTRA_FAV = "fav"
    }

    private val bgColor = Color.argb(255, 11, 11, 15)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bgColor
        window.navigationBarColor = bgColor
        val favMode = intent.getBooleanExtra(EXTRA_FAV, false)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }
        root.addView(TextView(this).apply {
            text = if (favMode) "Aplikasi favorit" else "Pilih aplikasi"
            textSize = 26f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = if (favMode) {
                "Pilih maksimal ${Prefs.MAX_FAVS} aplikasi. Muncul di panel saat island diketuk ketika sedang tidak dipakai."
            } else {
                "Matikan aplikasi yang tidak mau muncul di island. Berlaku untuk notifikasi, musik, timer, dan unduhan."
            }
            textSize = 13f
            setTextColor(Color.argb(255, 170, 170, 182))
            setPadding(0, dp(8), 0, dp(12))
        })
        val loading = TextView(this).apply {
            text = "Memuat daftar aplikasi…"
            setTextColor(Color.WHITE)
        }
        root.addView(loading)

        val scroll = ScrollView(this).apply { setBackgroundColor(bgColor) }
        val w = minOf(dp(560), resources.displayMetrics.widthPixels)
        scroll.addView(root, FrameLayout.LayoutParams(w, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        setContentView(scroll)

        Thread {
            val pm = packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = pm.queryIntentActivities(launcher, 0)
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                .distinctBy { it.first }
                .filter { it.first != packageName }
                .sortedBy { it.second.lowercase() }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                root.removeView(loading)
                val excluded = Prefs.excluded(this)
                val favs = Prefs.favorites(this)
                for ((pkg, label) in apps) {
                    root.addView(Switch(this).apply {
                        text = label
                        textSize = 15f
                        setTextColor(Color.WHITE)
                        setPadding(0, dp(10), 0, dp(10))
                        isChecked = if (favMode) pkg in favs else pkg !in excluded
                        setOnCheckedChangeListener { sw, on ->
                            if (favMode) {
                                if (!Prefs.setFavorite(this@AppsActivity, pkg, on)) {
                                    sw.isChecked = false
                                    Toast.makeText(this@AppsActivity, "Maksimal ${Prefs.MAX_FAVS} aplikasi favorit", Toast.LENGTH_SHORT).show()
                                }
                            } else {
                                Prefs.setExcluded(this@AppsActivity, pkg, !on)
                            }
                        }
                    })
                }
            }
        }.start()
    }
}
