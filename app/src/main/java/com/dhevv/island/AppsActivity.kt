package com.dhevv.island

import android.app.Activity
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Daftar aplikasi bergaya hitam elegan.
 *  - mode biasa  : aplikasi mana yang boleh tampil di island (default semua)
 *  - mode favorit: pilih sampai [Prefs.MAX_FAVS] aplikasi untuk panel
 */
class AppsActivity : Activity() {

    companion object {
        const val EXTRA_FAV = "fav"
        const val EXTRA_HIDE = "hide"
    }

    private class App(val pkg: String, val label: String, val row: View)

    private val rows = ArrayList<App>()
    private lateinit var counter: TextView
    private var favMode = false
    private var hideMode = false

    private fun dp(v: Float) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Ui.BG
        window.navigationBarColor = Ui.BG
        favMode = intent.getBooleanExtra(EXTRA_FAV, false)
        hideMode = !favMode && intent.getBooleanExtra(EXTRA_HIDE, false)

        val root = Ui.vbox(this)
        root.setPadding(dp(20f), dp(26f), dp(20f), dp(40f))

        root.addView(Ui.text(this, "‹  Kembali", 15f, Ui.BLUE, true).apply {
            setPadding(0, 0, 0, dp(14f))
            setOnClickListener { finish() }
        })
        root.addView(
            Ui.text(
                this,
                when {
                    favMode -> "Aplikasi favorit"
                    hideMode -> "Sembunyikan di aplikasi"
                    else -> "Aplikasi yang tampil"
                },
                28f, Ui.TEXT, true,
            )
        )
        root.addView(
            Ui.text(
                this,
                when {
                    favMode -> "Pilih sampai ${Prefs.MAX_FAVS} aplikasi. Muncul di halaman 2 panel (ketuk island yang diam, lalu geser ke kiri)."
                    hideMode -> "Island menghilang setiap kali aplikasi yang dinyalakan di sini sedang dibuka, lalu muncul lagi saat kamu keluar. Panggilan masuk tetap tampil."
                    else -> "Matikan aplikasi yang tidak ingin muncul di island. Berlaku untuk notifikasi, musik, timer, panggilan, dan unduhan."
                },
                14f, Ui.TEXT2,
            ).apply { setPadding(0, dp(6f), 0, dp(14f)) }
        )

        val search = EditText(this).apply {
            hint = "Cari aplikasi"
            setHintTextColor(Ui.TEXT3)
            setTextColor(Ui.TEXT)
            textSize = 15f
            isSingleLine = true
            background = Ui.rounded(this@AppsActivity, Ui.CARD2, 14f)
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
        }
        root.addView(search, Ui.lp())

        counter = Ui.text(this, "", 12.5f, Ui.TEXT3, true).apply { setPadding(dp(6f), dp(16f), 0, dp(8f)) }
        root.addView(counter)

        val card = Ui.card(this)
        val loading = Ui.text(this, "Memuat daftar aplikasi…", 14f, Ui.TEXT2).apply {
            setPadding(dp(16f), dp(16f), dp(16f), dp(16f))
        }
        card.addView(loading)
        root.addView(card)

        val scroll = ScrollView(this).apply { setBackgroundColor(Ui.BG) }
        val w = minOf(dp(760f), resources.displayMetrics.widthPixels)
        scroll.addView(root, FrameLayout.LayoutParams(w, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        setContentView(scroll)

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim()?.lowercase().orEmpty()
                for (r in rows) {
                    r.row.visibility = if (q.isEmpty() || r.label.lowercase().contains(q)) View.VISIBLE else View.GONE
                }
            }
        })

        Thread {
            val pm = packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = pm.queryIntentActivities(launcher, 0)
                .distinctBy { it.activityInfo.packageName }
                .filter { it.activityInfo.packageName != packageName }
                .map {
                    val icon: Drawable? = try {
                        it.loadIcon(pm)
                    } catch (_: Exception) {
                        null
                    }
                    Triple(it.activityInfo.packageName, it.loadLabel(pm).toString(), icon)
                }
                .sortedBy { it.second.lowercase() }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                card.removeView(loading)
                populate(card, apps)
            }
        }.start()
    }

    private fun populate(card: LinearLayout, apps: List<Triple<String, String, Drawable?>>) {
        val excluded = Prefs.excluded(this)
        val favs = Prefs.favorites(this)
        val hidden = Prefs.hiddenApps(this)
        apps.forEachIndexed { i, (pkg, label, icon) ->
            val sw = IosSwitch(this)
            sw.setChecked(
                when {
                    favMode -> pkg in favs
                    hideMode -> pkg in hidden
                    else -> pkg !in excluded
                },
                false,
            )
            sw.onChange = { on ->
                if (hideMode) {
                    Prefs.setHiddenApp(this, pkg, on)
                } else if (favMode) {
                    if (!Prefs.setFavorite(this, pkg, on)) {
                        sw.setChecked(false, true)
                        Toast.makeText(this, "Maksimal ${Prefs.MAX_FAVS} aplikasi favorit", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Prefs.setExcluded(this, pkg, !on)
                }
                updateCounter()
            }

            val row = Ui.hbox(this).apply {
                setPadding(dp(16f), dp(10f), dp(14f), dp(10f))
                minimumHeight = dp(58f)
            }
            row.addView(ImageView(this).apply { setImageDrawable(icon) }, LinearLayout.LayoutParams(dp(36f), dp(36f)))
            row.addView(
                Ui.text(this, label, 15.5f, Ui.TEXT, true).apply { maxLines = 1 },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(14f)
                    marginEnd = dp(10f)
                },
            )
            row.addView(sw)

            val wrap = Ui.vbox(this)
            if (i > 0) wrap.addView(Ui.divider(this, 66f))
            wrap.addView(row)
            card.addView(wrap)
            rows.add(App(pkg, label, wrap))
        }
        updateCounter()
    }

    private fun updateCounter() {
        counter.text = if (favMode) {
            "FAVORIT  ·  ${Prefs.favorites(this).size} DARI ${Prefs.MAX_FAVS}"
        } else if (hideMode) {
            "${Prefs.hiddenApps(this).count { h -> rows.any { it.pkg == h } }} APLIKASI DISEMBUNYIKAN"
        } else {
            val off = Prefs.excluded(this).count { ex -> rows.any { it.pkg == ex } }
            "${rows.size - off} DARI ${rows.size} APLIKASI TAMPIL"
        }
    }
}
