package com.dhevv.island

import android.animation.ValueAnimator
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * Layar obrolan dengan teman AI. Muncul sebagai kartu yang turun dari island,
 * jadi maskot di island tetap kelihatan di atasnya (ikut kaget & senyum saat menjawab).
 */
class ChatActivity : Activity() {

    private val h = Handler(Looper.getMainLooper())
    private lateinit var card: LinearLayout
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var dim: View
    private var typing: View? = null
    private var typingAnim: ValueAnimator? = null
    private var waiting = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var closing = false

    private fun dp(v: Float) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.load(this)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)

        val root = FrameLayout(this)
        dim = View(this).apply {
            setBackgroundColor(Color.argb(if (Ui.dark) 150 else 90, 0, 0, 0))
            alpha = 0f
            setOnClickListener { close() }
        }
        root.addView(dim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        card = Ui.vbox(this).apply {
            background = Ui.rounded(this@ChatActivity, Ui.CARD, 28f, Ui.LINE)
            elevation = dp(16f).toFloat()
            isClickable = true
        }
        val sbId = resources.getIdentifier("status_bar_height", "dimen", "android")
        val sb = if (sbId > 0) resources.getDimensionPixelSize(sbId) else 0
        val topGap = maxOf(dp(8f), dp((Prefs.int(this, Prefs.TOP) + Prefs.int(this, Prefs.PILL_H) + 12).toFloat()) - sb)
        val w = minOf(resources.displayMetrics.widthPixels - dp(24f), dp(640f))
        root.addView(card, FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = topGap
        })

        // --- kepala: avatar, nama, status, tombol
        val head = Ui.hbox(this)
        head.setPadding(dp(16f), dp(14f), dp(10f), dp(10f))
        head.addView(ImageView(this).apply { setImageBitmap(Ai.makeAvatar(dp(40f))) }, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        val titles = Ui.vbox(this)
        titles.addView(Ui.text(this, Ai.name(this), 17f, Ui.TEXT, true))
        status = Ui.text(this, "", 12.5f, Ui.TEXT2)
        titles.addView(status)
        head.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12f) })
        head.addView(iconBtn("🧹") {
            Ai.history.clear()
            list.removeAllViews()
            addBubble(false, "Oke, obrolan dihapus! Mulai dari awal yuk ✨", animate = true)
        })
        head.addView(iconBtn("✕") { close() }, LinearLayout.LayoutParams(dp(40f), dp(40f)).apply { marginStart = dp(4f) })
        card.addView(head)
        card.addView(Ui.divider(this, 0f))

        // --- daftar pesan
        list = Ui.vbox(this)
        list.setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
        val maxH = (resources.displayMetrics.heightPixels * 0.46f).toInt()
        scroll = MaxScroll(this, maxH).apply {
            isVerticalScrollBarEnabled = false
            addView(list)
        }
        card.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // --- input
        val row = Ui.hbox(this)
        row.setPadding(dp(12f), dp(8f), dp(12f), dp(14f))
        input = EditText(this).apply {
            hint = "Ngobrol sama ${Ai.name(this@ChatActivity)}…"
            setHintTextColor(Ui.TEXT3)
            setTextColor(Ui.TEXT)
            textSize = 15.5f
            background = Ui.rounded(this@ChatActivity, Ui.CARD2, 22f)
            setPadding(dp(16f), dp(11f), dp(16f), dp(11f))
            maxLines = 4
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, id, ev ->
                if (id == EditorInfo.IME_ACTION_SEND || (ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)) {
                    send()
                    true
                } else {
                    false
                }
            }
        }
        row.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(roundBtn("🎤", false) { listen() }, LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { marginStart = dp(8f) })
        row.addView(roundBtn("↑", true) { send() }, LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { marginStart = dp(8f) })
        card.addView(row)

        setContentView(root)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))

        // --- isi awal
        setStatus()
        for (m in Ai.history) if (m.role != "system") addBubble(m.role == "user", m.text, animate = false)
        handleSeed(intent)
        if (!Ai.hasKey(this)) {
            addBubble(false, "Haii dap! Aku belum bisa ngobrol karena API key Groq belum diisi 🥺 Isi dulu di Dhev Island → Fitur → Teman AI ya.", animate = true)
            list.addView(Ui.pill(this, "Buka pengaturan", true) {
                startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, 1))
                close()
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) })
        } else if (list.childCount == 0) {
            addBubble(false, "Haii dap! 👋 Mau ngobrolin apa nih? Ketik atau pencet 🎤 buat ngomong.", animate = true)
        }
        scrollEnd()

        // --- animasi masuk: kartu turun dari island
        card.alpha = 0f
        card.translationY = -dp(36f).toFloat()
        card.scaleX = 0.94f
        card.scaleY = 0.94f
        card.pivotY = 0f
        card.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
            .setDuration(380L).setInterpolator(PathInterpolator(0.2f, 0.9f, 0.25f, 1.04f)).start()
        dim.animate().alpha(1f).setDuration(260L).start()

        if (Prefs.bool(this, Prefs.AI_TTS, false)) {
            tts = TextToSpeech(this) { st ->
                if (st == TextToSpeech.SUCCESS) {
                    tts?.language = Locale("id", "ID")
                    ttsReady = true
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleSeed(intent)
        scrollEnd()
    }

    /** Membalas celetukan: masukkan celetukannya ke obrolan supaya AI tahu konteksnya. */
    private fun handleSeed(i: Intent?) {
        val seed = i?.getStringExtra(EXTRA_SEED) ?: return
        i.removeExtra(EXTRA_SEED)
        if (Ai.history.lastOrNull()?.text == seed) return
        Ai.history.add(Ai.Msg("assistant", seed))
        addBubble(false, seed, animate = true)
        input.requestFocus()
    }

    private fun setStatus(t: String? = null) {
        status.text = t ?: if (Ai.hasKey(this)) {
            "Online · Groq" + (if (Ai.lastModel.isNotEmpty()) " · " + Ai.modelName(Ai.lastModel) else "")
        } else {
            "Belum tersambung"
        }
    }

    // ------------------------------------------------------------------ kirim & terima

    private fun send() {
        val t = input.text.toString().trim()
        if (t.isEmpty() || waiting) return
        if (!Ai.hasKey(this)) {
            Toast.makeText(this, "Isi API key Groq dulu di pengaturan", Toast.LENGTH_SHORT).show()
            return
        }
        input.setText("")
        addBubble(true, t, animate = true)
        waiting = true
        showTyping()
        setStatus("lagi mikir…")
        Island.overlay?.mascotMood(2, 1500L)
        Ai.chat(this, t) { reply, err ->
            waiting = false
            hideTyping()
            setStatus()
            if (isFinishing) return@chat
            if (reply != null) {
                addBubble(false, reply, animate = true, typewriter = true)
                Island.overlay?.mascotMood(1, 2600L)
                speak(reply)
            } else {
                addBubble(false, "Waduh… $err", animate = true)
            }
        }
    }

    private fun speak(t: String) {
        val e = tts ?: return
        if (!ttsReady) return
        val clean = t.replace(Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}\\x{200D}]"), "")
        e.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "dhev-ai")
    }

    private fun listen() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Ngomong ke ${Ai.name(this@ChatActivity)}…")
        }
        try {
            Island.aiListening = true
            startActivityForResult(i, REQ_SPEECH)
        } catch (_: ActivityNotFoundException) {
            Island.aiListening = false
            Toast.makeText(this, "Pengenalan suara tidak tersedia di perangkat ini", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_SPEECH) return
        // beri jeda supaya callback rekaman sempat selesai sebelum bar rekaman diizinkan lagi
        h.postDelayed({ Island.aiListening = false }, 1500L)
        val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (resultCode == RESULT_OK && !text.isNullOrBlank()) {
            input.setText(text)
            send()
        }
    }

    // ------------------------------------------------------------------ gelembung

    private fun addBubble(me: Boolean, text: String, animate: Boolean, typewriter: Boolean = false) {
        val tv = Ui.text(this, if (typewriter) "" else text, 15f, if (me) Ui.ON_INV else Ui.TEXT).apply {
            background = Ui.rounded(this@ChatActivity, if (me) Ui.INV else Ui.CARD2, 18f)
            setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
            maxWidth = (card.layoutParams?.width ?: dp(600f)).let { (it * 0.78f).toInt() }
            setTextIsSelectable(!typewriter)
        }
        val wrap = LinearLayout(this).apply {
            gravity = if (me) Gravity.END else Gravity.START
            addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        list.addView(wrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6f)
        })
        if (animate) {
            wrap.alpha = 0f
            wrap.translationY = dp(10f).toFloat()
            wrap.animate().alpha(1f).translationY(0f).setDuration(240L).setInterpolator(PathInterpolator(0.2f, 0.9f, 0.3f, 1f)).start()
        }
        if (typewriter) {
            val dur = (text.length * 16L).coerceIn(250L, 1400L)
            ValueAnimator.ofInt(0, text.length).apply {
                duration = dur
                addUpdateListener {
                    tv.text = text.substring(0, it.animatedValue as Int)
                    scrollEnd()
                }
                start()
            }
            h.postDelayed({ tv.setTextIsSelectable(true) }, dur + 50L)
        }
        scrollEnd()
    }

    private fun showTyping() {
        val tv = Ui.text(this, "•  •  •", 16f, Ui.TEXT2, true).apply {
            background = Ui.rounded(this@ChatActivity, Ui.CARD2, 18f)
            setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
        }
        val wrap = LinearLayout(this).apply { addView(tv) }
        list.addView(wrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6f)
        })
        typing = wrap
        typingAnim = ValueAnimator.ofFloat(0f, 3f).apply {
            duration = 900L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                val k = (it.animatedValue as Float).toInt().coerceIn(0, 2)
                tv.text = listOf("●  •  •", "•  ●  •", "•  •  ●")[k]
            }
            start()
        }
        scrollEnd()
    }

    private fun hideTyping() {
        typingAnim?.cancel()
        typingAnim = null
        typing?.let { list.removeView(it) }
        typing = null
    }

    private fun scrollEnd() {
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun iconBtn(s: String, onClick: () -> Unit): TextView = Ui.text(this, s, 16f, Ui.TEXT2, true).apply {
        gravity = Gravity.CENTER
        background = Ui.ripple(this@ChatActivity, Color.TRANSPARENT, 20f)
        layoutParams = LinearLayout.LayoutParams(dp(40f), dp(40f))
        setOnClickListener { onClick() }
    }

    private fun roundBtn(s: String, filled: Boolean, onClick: () -> Unit): TextView =
        Ui.text(this, s, 18f, if (filled) Ui.ON_INV else Ui.TEXT, true).apply {
            gravity = Gravity.CENTER
            background = Ui.ripple(this@ChatActivity, if (filled) Ui.INV else Ui.CARD2, 22f)
            setOnClickListener { onClick() }
        }

    // ------------------------------------------------------------------ tutup

    private fun close() {
        if (closing) return
        closing = true
        card.animate().alpha(0f).translationY(-dp(28f).toFloat()).scaleX(0.95f).scaleY(0.95f)
            .setDuration(220L).setInterpolator(PathInterpolator(0.4f, 0f, 1f, 1f)).withEndAction {
                finish()
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }.start()
        dim.animate().alpha(0f).setDuration(220L).start()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = close()

    override fun onDestroy() {
        typingAnim?.cancel()
        tts?.shutdown()
        Island.aiListening = false
        super.onDestroy()
    }

    /** ScrollView yang tingginya mengikuti isi sampai batas tertentu. */
    private class MaxScroll(c: android.content.Context, private val maxH: Int) : ScrollView(c) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
        }
    }

    companion object {
        const val EXTRA_SEED = "seed"
        private const val REQ_SPEECH = 7
    }
}
