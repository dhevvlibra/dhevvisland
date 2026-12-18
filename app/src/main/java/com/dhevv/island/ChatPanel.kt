package com.dhevv.island

import android.Manifest
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.Choreographer
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Obrolan dengan teman AI yang benar-benar DI DALAM island: jendela obrolan tinggal di lapisan
 * yang sama dengan island (di atas status bar). Island yang sedang tampil melebar ke bawah jadi
 * kotak obrolan dengan pegas yang sama, lalu menyusut kembali jadi island saat ditutup.
 */
class ChatPanel(private val ctx: Context, private val host: IslandOverlay) {

    private val h = Handler(Looper.getMainLooper())
    private var root: Root? = null
    private lateinit var shape: IslandShape
    private lateinit var content: LinearLayout
    private lateinit var list: LinearLayout
    /** Gelembung yang sedang tampil (maks. 2: pesan terakhir kamu + jawaban terakhir). */
    private val shown = ArrayList<View>()
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var eyes: EyesAvatar
    private lateinit var mic: GlassIcon
    private lateinit var sendBtn: TextView
    private lateinit var dim: View
    private var typing: View? = null
    private var typingAnim: ValueAnimator? = null
    private var micAnim: ValueAnimator? = null
    private var waiting = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var closing = false
    private var topPx = 0
    private var imeBottom = 0
    private var recognizer: SpeechRecognizer? = null
    private var listening = false

    val isOpen: Boolean get() = root != null

    private fun dp(v: Float) = Ui.dp(ctx, v)

    // ------------------------------------------------------------------ buka

    fun show(seed: String?) {
        val r0 = root
        if (r0 != null) {
            if (seed != null) addSeed(seed)
            return
        }
        closing = false
        waiting = false
        topPx = dp(Prefs.int(ctx, Prefs.TOP).toFloat())
        val r = Root(ctx)
        root = r
        dim = View(ctx).apply {
            setBackgroundColor(Color.argb(60, 0, 0, 0))
            alpha = 0f
            setOnClickListener { close() }
        }
        r.addView(dim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        shape = IslandShape(ctx, host.speedFactor())
        shape.targetW = chatWidth()
        content = buildContent()
        shape.addView(content)
        r.addView(shape, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = topPx
        })

        // keyboard: kotak obrolan memendek supaya tetap di atas keyboard
        r.setOnApplyWindowInsetsListener { _, ins ->
            imeBottom = if (Build.VERSION.SDK_INT >= 30) {
                ins.getInsets(WindowInsets.Type.ime()).bottom
            } else {
                @Suppress("DEPRECATION")
                ins.systemWindowInsetBottom
            }
            applyMaxHeight()
            ins
        }
        r.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob -> if (b - t != ob - ot) applyMaxHeight() }

        setStatus()
        for (m in Ai.history.filter { it.role != "system" }.takeLast(MAX_SHOWN)) addBubble(m.role == "user", m.text, animate = false)
        if (seed != null) addSeed(seed, animate = false)
        if (!Ai.hasKey(ctx)) {
            addBubble(false, "Haii dap! Aku belum bisa ngobrol karena API key Groq belum diisi 🥺 Isi dulu di Dhev Island → Fitur → Teman AI ya.", animate = false)
            list.addView(chip("Buka pengaturan") {
                close()
                try {
                    ctx.startActivity(Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, 1).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) })
        } else if (list.childCount == 0) {
            addBubble(false, "Haii dap! 👋 Mau ngobrolin apa nih? Ketik atau pencet 🎤 buat ngomong.", animate = false)
        }

        // mulai dari bentuk island yang sedang tampil, lalu melebar ke bawah
        val from = host.shapeNow()
        shape.startFrom(from[0], from[1], from[2])
        content.alpha = 0f
        r.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                r.viewTreeObserver.removeOnPreDrawListener(this)
                host.chatHandoff(true)
                shape.open()
                dim.animate().alpha(1f).setDuration(300L).start()
                scrollEnd()
                return true
            }
        })
        if (!host.addChatWindow(r)) {
            root = null
            return
        }
        android.util.Log.i("DhevAI", "chat open")
        h.postDelayed({
            if (root != null) {
                val a = IntArray(2)
                val b = IntArray(2)
                input.getLocationOnScreen(a)
                sendBtn.getLocationOnScreen(b)
                android.util.Log.i("DhevAI", "pos input ${a[0] + input.width / 2} ${a[1] + input.height / 2} send ${b[0] + sendBtn.width / 2} ${b[1] + sendBtn.height / 2}")
            }
        }, 1800L)
        if (Prefs.bool(ctx, Prefs.AI_TTS, false)) {
            tts = TextToSpeech(ctx) { st ->
                if (st == TextToSpeech.SUCCESS) {
                    tts?.language = Locale("id", "ID")
                    ttsReady = true
                }
            }
        }
    }

    /** Lebar sama dengan island saat terbuka (mengikuti pengaturan lebar potret / lanskap). */
    private fun chatWidth(): Int {
        val dm = ctx.resources.displayMetrics
        val sw = dm.widthPixels.toFloat()
        val land = ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val pct = Prefs.int(ctx, if (land) Prefs.EXP_LAND else Prefs.EXP_PORT) / 100f
        val maxW = sw - dp(24f)
        return (sw * pct).coerceIn(min(dp(360f).toFloat(), maxW), maxW).roundToInt()
    }

    private fun applyMaxHeight() {
        val r = root ?: return
        val rh = if (r.height > 0) r.height else ctx.resources.displayMetrics.heightPixels
        val avail = rh - topPx - imeBottom - dp(16f)
        shape.maxH = avail
        shape.requestLayout()
        scrollEnd()
    }

    /** Akar jendela: tombol kembali menutup obrolan. */
    private inner class Root(c: Context) : FrameLayout(c) {
        override fun dispatchKeyEvent(e: KeyEvent): Boolean {
            if (e.keyCode == KeyEvent.KEYCODE_BACK) {
                if (e.action == KeyEvent.ACTION_UP) close()
                return true
            }
            return super.dispatchKeyEvent(e)
        }
    }

    // ------------------------------------------------------------------ isi island obrolan

    private fun buildContent(): LinearLayout {
        val c = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(14f), dp(12f), dp(8f))
        }
        eyes = EyesAvatar(ctx)
        head.addView(eyes, LinearLayout.LayoutParams(dp(38f), dp(38f)))
        val titles = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(label(Ai.name(ctx), 16f, Color.WHITE, true))
        status = label("", 12.5f, Color.rgb(152, 152, 160), false)
        titles.addView(status)
        head.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12f) })
        head.addView(GlassIcon(ctx, GlassIcon.BROOM).apply {
            contentDescription = "Hapus obrolan"
            setOnClickListener {
                Ai.history.clear()
                for (v in shown.toList()) blurOut(v)
                shown.clear()
                addBubble(false, "Oke, obrolan dihapus! Mulai dari awal yuk ✨", animate = true)
            }
        }, LinearLayout.LayoutParams(dp(38f), dp(38f)))
        head.addView(circle("✕", false) { close() }, LinearLayout.LayoutParams(dp(36f), dp(36f)).apply { marginStart = dp(8f) })
        c.addView(head)

        list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(2f), dp(14f), dp(8f))
        }
        c.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(6f), dp(12f), dp(14f))
        }
        input = EditText(ctx).apply {
            hint = "Ngobrol sama ${Ai.name(ctx)}…"
            setHintTextColor(Color.rgb(110, 110, 118))
            setTextColor(Color.WHITE)
            textSize = 15f
            background = Ui.rounded(ctx, Color.rgb(28, 28, 31), 22f, Color.rgb(44, 44, 50))
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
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
        mic = GlassIcon(ctx, GlassIcon.MIC).apply {
            contentDescription = "Ngomong"
            setOnClickListener { toggleListen() }
        }
        row.addView(mic, LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { marginStart = dp(8f) })
        sendBtn = circle("↑", true) { send() }
        row.addView(sendBtn, LinearLayout.LayoutParams(dp(42f), dp(42f)).apply { marginStart = dp(8f) })
        c.addView(row)
        return c
    }

    /** Membalas celetukan: celetukannya masuk ke obrolan supaya AI tahu konteksnya. */
    private fun addSeed(seed: String, animate: Boolean = true) {
        if (Ai.history.lastOrNull()?.text == seed) return
        Ai.history.add(Ai.Msg("assistant", seed))
        addBubble(false, seed, animate = animate)
    }

    private fun setStatus(t: String? = null) {
        status.text = t ?: if (Ai.hasKey(ctx)) {
            "Online · Groq" + (if (Ai.lastModel.isNotEmpty()) " · " + Ai.modelName(Ai.lastModel) else "")
        } else {
            "Belum tersambung"
        }
    }

    // ------------------------------------------------------------------ kirim & terima

    private fun send() {
        val t = input.text.toString().trim()
        if (t.isEmpty() || waiting || closing) return
        android.util.Log.i("DhevAI", "send: $t")
        if (!Ai.hasKey(ctx)) {
            Toast.makeText(ctx, "Isi API key Groq dulu di pengaturan", Toast.LENGTH_SHORT).show()
            return
        }
        input.setText("")
        addBubble(true, t, animate = true)
        waiting = true
        showTyping()
        setStatus("lagi mikir…")
        eyes.mood(2, 1400L)
        eyes.thinking(true)
        Ai.chat(ctx, t) { reply, err ->
            waiting = false
            if (root == null) return@chat
            hideTyping()
            eyes.thinking(false)
            setStatus()
            if (reply != null) {
                addBubble(false, reply, animate = true)
                eyes.mood(1, 2600L)
                speak(reply)
            } else {
                addBubble(false, "Waduh… $err", animate = true)
                eyes.mood(2, 1600L)
            }
        }
    }

    private fun speak(t: String) {
        val e = tts ?: return
        if (!ttsReady) return
        val clean = t.replace(Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}\\x{200D}]"), "")
        e.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "dhev-ai")
    }

    // ------------------------------------------------------------------ suara (langsung, teks muncul sambil ngomong)

    private fun toggleListen() {
        if (listening) {
            recognizer?.stopListening()
            return
        }
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val r = root ?: return
            host.setChatPassive(r, true)
            MicPermActivity.onResult = { ok ->
                root?.let { host.setChatPassive(it, false) }
                if (ok) h.postDelayed({ toggleListen() }, 250L) else Toast.makeText(ctx, "Izin mikrofon ditolak", Toast.LENGTH_SHORT).show()
            }
            try {
                ctx.startActivity(Intent(ctx, MicPermActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
                host.setChatPassive(r, false)
            }
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            Toast.makeText(ctx, "Pengenalan suara tidak tersedia (butuh aplikasi Google)", Toast.LENGTH_LONG).show()
            return
        }
        val sr = recognizer ?: SpeechRecognizer.createSpeechRecognizer(ctx).also { recognizer = it }
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                setStatus("lagi dengerin… ngomong aja")
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {
                val k = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                mic.scaleX = 1f + 0.18f * k
                mic.scaleY = 1f + 0.18f * k
            }

            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                stopListenUi()
                if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT && error != SpeechRecognizer.ERROR_CLIENT) {
                    Toast.makeText(ctx, "Suara gagal dikenali (kode $error)", Toast.LENGTH_SHORT).show()
                }
            }

            override fun onResults(results: Bundle?) {
                stopListenUi()
                val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!t.isNullOrBlank()) {
                    input.setText(t)
                    send()
                }
            }

            override fun onPartialResults(partial: Bundle?) {
                val t = partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!t.isNullOrBlank()) {
                    input.setText(t)
                    input.setSelection(t.length)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        Island.aiListening = true
        listening = true
        hideKeyboard()
        eyes.mood(2, 1200L)
        micAnim = ValueAnimator.ofFloat(0.65f, 1f).apply {
            duration = 650L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { mic.active = it.animatedValue as Float }
            start()
        }
        try {
            sr.startListening(i)
        } catch (_: Exception) {
            stopListenUi()
        }
    }

    private fun stopListenUi() {
        listening = false
        micAnim?.cancel()
        micAnim = null
        if (root == null) return
        mic.scaleX = 1f
        mic.scaleY = 1f
        ValueAnimator.ofFloat(mic.active, 0f).apply {
            duration = 220L
            addUpdateListener { mic.active = it.animatedValue as Float }
            start()
        }
        setStatus()
        h.postDelayed({ Island.aiListening = false }, 1500L)
    }

    // ------------------------------------------------------------------ gelembung

    private fun addBubble(me: Boolean, text: String, animate: Boolean) {
        val tv = label(text, 15f, if (me) Color.BLACK else Color.WHITE, false).apply {
            background = Ui.rounded(ctx, if (me) Color.WHITE else Color.rgb(38, 38, 42), 18f)
            setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
            maxWidth = (shape.targetW * 0.8f).toInt()
            if (me) {
                // pesanmu cukup ringkas: maksimal 2 baris
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            } else {
                // jawaban maksimal 4 baris; kalau lebih, geser di dalam gelembung (tidak memanjang ke bawah)
                maxLines = 4
                movementMethod = android.text.method.ScrollingMovementMethod()
                isVerticalFadingEdgeEnabled = true
                setFadingEdgeLength(dp(14f))
            }
        }
        val wrap = LinearLayout(ctx).apply {
            gravity = if (me) Gravity.END else Gravity.START
            addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        push(wrap, animate)
    }

    /** Masukkan gelembung baru; gelembung paling lama keluar dengan blur supaya yang tampil tetap 2. */
    private fun push(v: View, animate: Boolean) {
        list.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6f)
        })
        shown.add(v)
        while (shown.size > MAX_SHOWN) {
            val old = shown.removeAt(0)
            if (animate) blurOut(old) else list.removeView(old)
        }
        if (animate) blurIn(v)
    }

    private fun setBlur(v: View, r: Float) {
        if (Build.VERSION.SDK_INT < 31) return
        v.setRenderEffect(if (r < 0.5f) null else android.graphics.RenderEffect.createBlurEffect(r, r, Shader.TileMode.DECAL))
    }

    /** Muncul: dari buram + transparan + sedikit di bawah, jadi tajam. */
    private fun blurIn(v: View) {
        v.alpha = 0f
        v.translationY = dp(12f).toFloat()
        v.scaleX = 0.97f
        v.scaleY = 0.97f
        setBlur(v, 26f)
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420L
            startDelay = 60L
            interpolator = PathInterpolator(0.2f, 0.8f, 0.25f, 1f)
            addUpdateListener {
                val p = it.animatedValue as Float
                v.alpha = min(1f, p * 1.4f)
                v.translationY = dp(12f) * (1f - p)
                v.scaleX = 0.97f + 0.03f * p
                v.scaleY = v.scaleX
                setBlur(v, 26f * (1f - p))
            }
            start()
        }
    }

    /** Keluar: makin buram, memudar, naik sedikit, lalu tempatnya menutup halus. */
    private fun blurOut(v: View) {
        val startH = v.height
        val lp = v.layoutParams as? ViewGroup.MarginLayoutParams
        val startM = lp?.topMargin ?: 0
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 380L
            interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
            addUpdateListener {
                val p = it.animatedValue as Float
                v.alpha = 1f - p
                v.translationY = -dp(8f) * p
                setBlur(v, 24f * p)
                val k = ((p - 0.3f) / 0.7f).coerceIn(0f, 1f)
                if (startH > 0 && lp != null) {
                    lp.height = (startH * (1f - k)).roundToInt()
                    lp.topMargin = (startM * (1f - k)).roundToInt()
                    v.layoutParams = lp
                }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    list.removeView(v)
                }
            })
            start()
        }
    }

    private fun showTyping() {
        val tv = label("•  •  •", 16f, Color.rgb(170, 170, 178), true).apply {
            background = Ui.rounded(ctx, Color.rgb(38, 38, 42), 18f)
            setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
        }
        val wrap = LinearLayout(ctx).apply { addView(tv) }
        typing = wrap
        push(wrap, animate = true)
        typingAnim = ValueAnimator.ofFloat(0f, 3f).apply {
            duration = 900L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                val k = (it.animatedValue as Float).toInt().coerceIn(0, 2)
                tv.text = listOf("●  •  •", "•  ●  •", "•  •  ●")[k]
            }
            start()
        }
    }

    /** Indikator mengetik keluar dengan blur, digantikan jawaban. */
    private fun hideTyping() {
        typingAnim?.cancel()
        typingAnim = null
        typing?.let {
            shown.remove(it)
            blurOut(it)
        }
        typing = null
    }

    private fun scrollEnd() {}

    private fun label(s: String, sp: Float, color: Int, bold: Boolean): TextView = TextView(ctx).apply {
        text = s
        textSize = sp
        setTextColor(color)
        if (bold) typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        setLineSpacing(0f, 1.15f)
    }

    private fun circle(s: String, filled: Boolean, onClick: () -> Unit): TextView =
        label(s, 16f, if (filled) Color.BLACK else Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(Color.argb(60, 255, 255, 255)),
                Ui.rounded(ctx, if (filled) Color.WHITE else Color.rgb(38, 38, 42), 22f), null,
            )
            setOnClickListener { onClick() }
        }

    private fun chip(s: String, onClick: () -> Unit): TextView = label(s, 14f, Color.BLACK, true).apply {
        background = Ui.rounded(ctx, Color.WHITE, 18f)
        setPadding(dp(16f), dp(9f), dp(16f), dp(9f))
        setOnClickListener { onClick() }
    }

    private fun hideKeyboard() {
        try {
            (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------------ tutup

    /** Isi memudar, lalu kotak obrolan menyusut kembali jadi island dan island asli mengambil alih. */
    fun close() {
        val r = root ?: return
        if (closing) return
        closing = true
        recognizer?.cancel()
        stopListenUi()
        hideKeyboard()
        dim.animate().alpha(0f).setDuration(260L).start()
        content.animate().alpha(0f).setDuration(110L).withEndAction {
            val to = host.restShape()
            shape.closeTo(to[0], to[1], to[2]) {
                host.chatHandoff(false)
                // beri satu frame supaya island asli sudah tergambar sebelum kotak obrolan dilepas
                h.postDelayed({ remove(r) }, 32L)
            }
        }.start()
    }

    /** Tutup seketika (island dimatikan / layanan berhenti). */
    fun dismissNow() {
        val r = root ?: return
        host.chatHandoff(false)
        remove(r)
    }

    private fun remove(r: View) {
        typingAnim?.cancel()
        micAnim?.cancel()
        shape.stop()
        try {
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
        tts?.shutdown()
        tts = null
        ttsReady = false
        Island.aiListening = false
        host.removeChatWindow(r)
        root = null
        closing = false
        android.util.Log.i("DhevAI", "chat closed")
    }

    // =====================================================================================

    /** ScrollView yang tingginya mengikuti isi sampai batas tertentu. */
    private class MaxScroll(c: Context, var maxH: Int) : ScrollView(c) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
        }
    }

    /**
     * Wadah berbentuk island: hitam, garis tipis, sudut membulat, ukurannya digerakkan pegas yang
     * sama dengan island. Isi diukur di lebar akhir lalu dipotong oleh bentuk yang sedang tumbuh,
     * jadi terasa seperti island yang melebar (bukan jendela baru).
     */
    private class IslandShape(c: Context, f: Float) : FrameLayout(c) {
        var targetW = 0
        var maxH = Int.MAX_VALUE
        private val d = c.resources.displayMetrics.density
        private val wS = Spring(0f, 300f * f * f, 27f * f, 0.4f)
        private val hS = Spring(0f, 300f * f * f, 27f * f, 0.4f)
        private val rS = Spring(0f, 300f * f * f, 30f * f, 0.2f)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(48, 255, 255, 255)
            strokeWidth = max(1f, d)
        }
        private val rect = RectF()
        private val shapePath = Path()
        private var opening = false
        private var closing = false
        private var startH = 0f
        private var onClosed: (() -> Unit)? = null
        private var last = 0L
        private var running = false

        private val frame = object : Choreographer.FrameCallback {
            override fun doFrame(t: Long) {
                val dt = if (last == 0L) 1f / 60f else ((t - last) / 1e9f).coerceIn(0f, 0.05f)
                last = t
                wS.step(dt)
                hS.step(dt)
                rS.step(dt)
                val child = getChildAt(0)
                if (child != null && opening && !closing) {
                    // isi muncul saat island sudah cukup besar (sama seperti isi notifikasi)
                    val pw = (wS.value / max(wS.target, 1f)).coerceIn(0f, 1.1f)
                    val ph = ((hS.value - startH) / max(hS.target - startH, 1f)).coerceIn(0f, 1.1f)
                    val p = min(pw, ph)
                    child.alpha = smooth(0.5f, 0.95f, p)
                    val s = 0.9f + 0.1f * min(p, 1f)
                    child.pivotX = child.width / 2f
                    child.pivotY = 0f
                    child.scaleX = s
                    child.scaleY = s
                }
                requestLayout()
                invalidateOutline()
                invalidate()
                val done = wS.isSettled && hS.isSettled && rS.isSettled
                if (done) {
                    running = false
                    last = 0L
                    if (closing) {
                        val cb = onClosed
                        onClosed = null
                        cb?.invoke()
                    } else {
                        child?.apply {
                            alpha = 1f
                            scaleX = 1f
                            scaleY = 1f
                        }
                    }
                } else {
                    Choreographer.getInstance().postFrameCallback(this)
                }
            }
        }

        init {
            setWillNotDraw(false)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) {
                    if (Build.VERSION.SDK_INT >= 33) {
                        // potong isi dengan bentuk sudut iOS yang sama dengan island
                        rect.set(0f, 0f, v.width.toFloat(), v.height.toFloat())
                        Squircle.build(shapePath, rect, rS.value)
                        o.setPath(shapePath)
                    } else {
                        o.setRoundRect(0, 0, v.width, v.height, rS.value)
                    }
                }
            }
            elevation = 14f * d
        }

        fun startFrom(w: Float, h: Float, r: Float) {
            wS.snap(w)
            hS.snap(h)
            rS.snap(r)
            startH = h
        }

        fun open() {
            opening = true
            requestLayout()
            kick()
        }

        fun closeTo(w: Float, h: Float, r: Float, done: () -> Unit) {
            closing = true
            onClosed = done
            wS.target = w
            hS.target = h
            rS.target = r
            kick()
        }

        fun stop() {
            Choreographer.getInstance().removeFrameCallback(frame)
            running = false
        }

        private fun kick() {
            if (running) return
            running = true
            last = 0L
            Choreographer.getInstance().postFrameCallback(frame)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val child = getChildAt(0)
            if (child != null) {
                child.measure(
                    MeasureSpec.makeMeasureSpec(targetW, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(max(maxH, 1), MeasureSpec.AT_MOST),
                )
                if (opening && !closing) {
                    val tw = targetW.toFloat()
                    val th = min(child.measuredHeight, maxH).toFloat()
                    if (tw != wS.target || th != hS.target) {
                        wS.target = tw
                        hS.target = th
                        rS.target = 32f * d
                        kick() // isi bertambah / keyboard muncul: island ikut memanjang / memendek halus
                    }
                }
            }
            setMeasuredDimension(max(wS.value.roundToInt(), 1), max(hS.value.roundToInt(), 1))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val child = getChildAt(0) ?: return
            val left = ((r - l) - targetW) / 2
            child.layout(left, 0, left + targetW, child.measuredHeight)
        }

        override fun onDraw(canvas: Canvas) {
            val r = rS.value
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            Squircle.build(shapePath, rect, r)
            canvas.drawPath(shapePath, fill)
            canvas.drawPath(shapePath, line)
        }

        private fun smooth(e0: Float, e1: Float, x: Float): Float {
            val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }
    }

    /** Avatar maskot di kepala obrolan: mata kedip, senyum, kaget, dan lirik saat berpikir. */
    private class EyesAvatar(c: Context) : View(c) {
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
        private val eye = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val r = RectF()
        private val p = Path()
        private var blink = 1f
        private var happy = 0f
        private var wow = 0f
        private var look = 0f
        private var thinkAnim: ValueAnimator? = null
        private val rnd = java.util.Random()
        private val tick = object : Runnable {
            override fun run() {
                if (thinkAnim == null) doBlink()
                postDelayed(this, 1800L + rnd.nextInt(3000))
            }
        }
        private val reset = Runnable {
            anim(happy, 0f, 260L) { happy = it }
            anim(wow, 0f, 260L) { wow = it }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            postDelayed(tick, 1200L)
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(tick)
            removeCallbacks(reset)
            thinkAnim?.cancel()
            super.onDetachedFromWindow()
        }

        private fun anim(from: Float, to: Float, ms: Long, set: (Float) -> Unit) {
            ValueAnimator.ofFloat(from, to).apply {
                duration = ms
                interpolator = PathInterpolator(0.3f, 0f, 0.2f, 1f)
                addUpdateListener {
                    set(it.animatedValue as Float)
                    invalidate()
                }
                start()
            }
        }

        private fun doBlink() {
            anim(1f, 0f, 80L) { blink = it }
            postDelayed({ anim(0f, 1f, 110L) { blink = it } }, 90L)
        }

        fun mood(m: Int, ms: Long) {
            anim(happy, if (m == 1) 1f else 0f, 200L) { happy = it }
            anim(wow, if (m == 2) 1f else 0f, 160L) { wow = it }
            removeCallbacks(reset)
            postDelayed(reset, ms)
        }

        /** Saat menunggu jawaban: mata melirik kiri-kanan. */
        fun thinking(on: Boolean) {
            thinkAnim?.cancel()
            thinkAnim = null
            if (on) {
                thinkAnim = ValueAnimator.ofFloat(-1f, 1f).apply {
                    duration = 650L
                    repeatMode = ValueAnimator.REVERSE
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = PathInterpolator(0.45f, 0f, 0.55f, 1f)
                    addUpdateListener {
                        look = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            } else {
                anim(look, 0f, 200L) { look = it }
            }
        }

        override fun onDraw(canvas: Canvas) {
            val s = min(width, height).toFloat()
            if (bg.shader == null) bg.shader = LinearGradient(0f, 0f, s, s, Color.rgb(175, 82, 222), Color.rgb(255, 55, 140), Shader.TileMode.CLAMP)
            canvas.drawCircle(s / 2f, s / 2f, s / 2f, bg)
            val ew = s * 0.13f * (1f + 0.3f * wow)
            val eh0 = s * 0.30f * (1f + 0.2f * wow)
            val cy = s * 0.5f
            for (side in intArrayOf(-1, 1)) {
                val cx = s / 2f + side * s * 0.16f + look * s * 0.07f
                if (happy < 0.99f) {
                    val hh = max(eh0 * blink, ew * 0.5f)
                    eye.alpha = (255 * (1f - happy)).toInt()
                    r.set(cx - ew / 2f, cy - hh / 2f, cx + ew / 2f, cy + hh / 2f)
                    canvas.drawRoundRect(r, ew / 2f, ew / 2f, eye)
                }
                if (happy > 0.01f) {
                    arc.strokeWidth = s * 0.075f
                    arc.alpha = (255 * happy).toInt()
                    p.reset()
                    p.moveTo(cx - s * 0.08f, cy + s * 0.04f)
                    p.quadTo(cx, cy - s * 0.12f * happy, cx + s * 0.08f, cy + s * 0.04f)
                    canvas.drawPath(p, arc)
                }
            }
        }
    }


    /**
     * Tombol kaca persegi membulat dengan ikon garis putih (mic / sapu), sesuai desain:
     * isi gelap bergradasi, pinggiran putih tipis yang lebih terang di atas & bawah.
     * active = 0..1 warna merah saat mic sedang mendengarkan.
     */
    private class GlassIcon(c: Context, private val kind: Int) : View(c) {
        var active = 0f
            set(v) {
                field = v
                invalidate()
            }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val red = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val ic = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val rr = RectF()
        private val p = Path()
        private var sizeFor = -1
        private var press = 1f
        private var pressAnim: ValueAnimator? = null

        init {
            isClickable = true
        }

        override fun setPressed(pressed: Boolean) {
            super.setPressed(pressed)
            pressAnim?.cancel()
            pressAnim = ValueAnimator.ofFloat(press, if (pressed) 0.9f else 1f).apply {
                duration = if (pressed) 90L else 220L
                interpolator = PathInterpolator(0.3f, 0f, 0.2f, 1.3f)
                addUpdateListener {
                    press = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        private fun shaders(s: Float) {
            if (sizeFor == s.toInt()) return
            sizeFor = s.toInt()
            fill.shader = LinearGradient(
                0f, 0f, 0f, s, intArrayOf(Color.rgb(52, 52, 56), Color.rgb(24, 24, 27), Color.rgb(12, 12, 14)),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
            )
            red.shader = LinearGradient(
                0f, 0f, 0f, s, intArrayOf(Color.rgb(255, 96, 86), Color.rgb(214, 40, 32), Color.rgb(150, 20, 16)),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
            )
            rim.shader = LinearGradient(
                0f, 0f, 0f, s, intArrayOf(Color.argb(150, 255, 255, 255), Color.argb(30, 255, 255, 255), Color.argb(95, 255, 255, 255)),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
            )
        }

        override fun onDraw(canvas: Canvas) {
            val s = min(width, height).toFloat()
            shaders(s)
            canvas.save()
            canvas.translate((width - s) / 2f, (height - s) / 2f)
            canvas.scale(press, press, s / 2f, s / 2f)
            val r = s * 0.3f
            rr.set(0f, 0f, s, s)
            canvas.drawRoundRect(rr, r, r, fill)
            if (active > 0.01f) {
                red.alpha = (255 * active.coerceIn(0f, 1f)).toInt()
                canvas.drawRoundRect(rr, r, r, red)
            }
            rim.strokeWidth = max(1f, s * 0.028f)
            val i = rim.strokeWidth / 2f
            rr.inset(i, i)
            canvas.drawRoundRect(rr, r - i, r - i, rim)

            // ikon dalam grid 24 unit, ukuran ~55% tombol
            val u = s * 0.56f / 24f
            canvas.translate(s / 2f - 12f * u, s / 2f - 12f * u)
            canvas.scale(u, u)
            ic.strokeWidth = 1.7f
            if (kind == MIC) {
                rr.set(8.6f, 2.4f, 15.4f, 14.6f)
                canvas.drawRoundRect(rr, 3.4f, 3.4f, ic)
                p.reset()
                p.arcTo(5.2f, 4.6f, 18.8f, 17.8f, 0f, 180f, true)
                canvas.drawPath(p, ic)
                canvas.drawLine(12f, 17.8f, 12f, 21f, ic)
                canvas.drawLine(8.6f, 21f, 15.4f, 21f, ic)
            } else {
                canvas.rotate(35f, 12f, 12f)
                canvas.drawLine(12f, 1.6f, 12f, 8.8f, ic) // gagang
                rr.set(8.8f, 8.8f, 15.2f, 11.2f) // ikatan
                canvas.drawRoundRect(rr, 0.9f, 0.9f, ic)
                p.reset() // sabut mengembang
                p.moveTo(9.0f, 11.2f)
                p.lineTo(15.0f, 11.2f)
                p.cubicTo(15.6f, 14.6f, 16.6f, 17.8f, 17.8f, 20.6f)
                p.quadTo(12f, 22.4f, 6.2f, 20.6f)
                p.cubicTo(7.4f, 17.8f, 8.4f, 14.6f, 9.0f, 11.2f)
                p.close()
                canvas.drawPath(p, ic)
                canvas.drawLine(10.4f, 15.4f, 9.4f, 19.6f, ic)
                canvas.drawLine(12f, 15.4f, 12f, 20.2f, ic)
                canvas.drawLine(13.6f, 15.4f, 14.6f, 19.6f, ic)
            }
            canvas.restore()
        }

        companion object {
            const val MIC = 0
            const val BROOM = 1
        }
    }

    companion object {
        const val MAX_SHOWN = 2
    }
}
