package com.dhevv.island

import android.animation.ValueAnimator
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.Choreographer
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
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
 * Obrolan dengan teman AI DI DALAM island: island yang sedang tampil "melebar ke bawah" jadi
 * kotak obrolan (bentuk, warna, dan pegas animasinya sama dengan island), lalu menyusut kembali
 * jadi island saat ditutup. Pakai jendela aktivitas transparan supaya keyboard bisa dipakai.
 */
class ChatActivity : Activity() {

    private val h = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var shape: IslandShape
    private lateinit var content: LinearLayout
    private lateinit var list: LinearLayout
    private lateinit var scroll: MaxScroll
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var eyes: EyesAvatar
    private lateinit var dim: View
    private var typing: View? = null
    private var typingAnim: ValueAnimator? = null
    private var waiting = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var closing = false
    private var handedOff = false
    private var topPx = 0
    private var imeBottom = 0

    private fun dp(v: Float) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val win = window
        win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        win.decorView // siapkan jendela dulu
        if (Build.VERSION.SDK_INT >= 30) {
            win.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            win.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        }
        win.statusBarColor = Color.TRANSPARENT
        win.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 28) {
            win.attributes = win.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        }
        win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)

        topPx = dp(Prefs.int(this, Prefs.TOP).toFloat())
        val o = Island.overlay
        val speed = o?.speedFactor() ?: 1f

        root = FrameLayout(this)
        dim = View(this).apply {
            setBackgroundColor(Color.argb(70, 0, 0, 0))
            alpha = 0f
            setOnClickListener { close() }
        }
        root.addView(dim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        shape = IslandShape(this, speed)
        shape.targetW = chatWidth()
        content = buildContent()
        shape.addView(content)
        root.addView(shape, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = topPx
        })
        setContentView(root)

        // keyboard: kotak obrolan memendek supaya tetap di atas keyboard
        root.setOnApplyWindowInsetsListener { _, ins ->
            imeBottom = if (Build.VERSION.SDK_INT >= 30) {
                ins.getInsets(WindowInsets.Type.ime()).bottom
            } else {
                @Suppress("DEPRECATION")
                ins.systemWindowInsetBottom
            }
            applyMaxHeight()
            ins
        }
        root.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob -> if (b - t != ob - ot) applyMaxHeight() }

        // isi awal
        setStatus()
        for (m in Ai.history) if (m.role != "system") addBubble(m.role == "user", m.text, animate = false)
        handleSeed(intent)
        if (!Ai.hasKey(this)) {
            addBubble(false, "Haii dap! Aku belum bisa ngobrol karena API key Groq belum diisi 🥺 Isi dulu di Dhev Island → Fitur → Teman AI ya.", animate = false)
            list.addView(chip("Buka pengaturan") {
                startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, 1))
                close()
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) })
        } else if (list.childCount == 0) {
            addBubble(false, "Haii dap! 👋 Mau ngobrolin apa nih? Ketik atau pencet 🎤 buat ngomong.", animate = false)
        }
        scrollEnd()

        // mulai dari bentuk island yang sedang tampil, lalu melebar ke bawah
        val from = o?.shapeNow() ?: floatArrayOf(dp(Prefs.int(this, Prefs.PILL_W).toFloat()).toFloat(), dp(Prefs.int(this, Prefs.PILL_H).toFloat()).toFloat(), dp(15f).toFloat())
        shape.startFrom(from[0], from[1], from[2])
        content.alpha = 0f
        shape.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                shape.viewTreeObserver.removeOnPreDrawListener(this)
                Island.overlay?.chatHandoff(true)
                handedOff = true
                shape.open()
                dim.animate().alpha(1f).setDuration(300L).start()
                return true
            }
        })

        if (Prefs.bool(this, Prefs.AI_TTS, false)) {
            tts = TextToSpeech(this) { st ->
                if (st == TextToSpeech.SUCCESS) {
                    tts?.language = Locale("id", "ID")
                    ttsReady = true
                }
            }
        }
    }

    /** Lebar sama dengan island saat terbuka (mengikuti pengaturan lebar potret / lanskap). */
    private fun chatWidth(): Int {
        val dm = resources.displayMetrics
        val sw = dm.widthPixels.toFloat()
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val pct = Prefs.int(this, if (land) Prefs.EXP_LAND else Prefs.EXP_PORT) / 100f
        val maxW = sw - dp(24f)
        return (sw * pct).coerceIn(min(dp(360f).toFloat(), maxW), maxW).roundToInt()
    }

    private fun applyMaxHeight() {
        val rh = if (root.height > 0) root.height else resources.displayMetrics.heightPixels
        val avail = rh - topPx - imeBottom - dp(16f)
        shape.maxH = avail
        scroll.maxH = min((resources.displayMetrics.heightPixels * 0.5f).toInt(), avail - dp(150f)).coerceAtLeast(dp(90f))
        scroll.requestLayout()
        shape.requestLayout()
        scrollEnd()
    }

    // ------------------------------------------------------------------ isi island obrolan

    private fun buildContent(): LinearLayout {
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(14f), dp(12f), dp(8f))
        }
        eyes = EyesAvatar(this)
        head.addView(eyes, LinearLayout.LayoutParams(dp(38f), dp(38f)))
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(label(Ai.name(this), 16f, Color.WHITE, true))
        status = label("", 12.5f, Color.rgb(152, 152, 160), false)
        titles.addView(status)
        head.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12f) })
        head.addView(circle("🧹", false) {
            Ai.history.clear()
            list.removeAllViews()
            addBubble(false, "Oke, obrolan dihapus! Mulai dari awal yuk ✨", animate = true)
        }, LinearLayout.LayoutParams(dp(36f), dp(36f)))
        head.addView(circle("✕", false) { close() }, LinearLayout.LayoutParams(dp(36f), dp(36f)).apply { marginStart = dp(8f) })
        c.addView(head)

        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(2f), dp(14f), dp(8f))
        }
        scroll = MaxScroll(this, (resources.displayMetrics.heightPixels * 0.42f).toInt()).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(list)
        }
        c.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(6f), dp(12f), dp(14f))
        }
        input = EditText(this).apply {
            hint = "Ngobrol sama ${Ai.name(this@ChatActivity)}…"
            setHintTextColor(Color.rgb(110, 110, 118))
            setTextColor(Color.WHITE)
            textSize = 15f
            background = Ui.rounded(this@ChatActivity, Color.rgb(28, 28, 31), 22f, Color.rgb(44, 44, 50))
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
        row.addView(circle("🎤", false) { listen() }, LinearLayout.LayoutParams(dp(42f), dp(42f)).apply { marginStart = dp(8f) })
        row.addView(circle("↑", true) { send() }, LinearLayout.LayoutParams(dp(42f), dp(42f)).apply { marginStart = dp(8f) })
        c.addView(row)
        return c
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleSeed(intent)
        scrollEnd()
    }

    /** Membalas celetukan: celetukannya masuk ke obrolan supaya AI tahu konteksnya. */
    private fun handleSeed(i: Intent?) {
        val seed = i?.getStringExtra(EXTRA_SEED) ?: return
        i.removeExtra(EXTRA_SEED)
        if (Ai.history.lastOrNull()?.text == seed) return
        Ai.history.add(Ai.Msg("assistant", seed))
        addBubble(false, seed, animate = false)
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
        if (t.isEmpty() || waiting || closing) return
        if (!Ai.hasKey(this)) {
            Toast.makeText(this, "Isi API key Groq dulu di pengaturan", Toast.LENGTH_SHORT).show()
            return
        }
        input.setText("")
        addBubble(true, t, animate = true)
        waiting = true
        showTyping()
        setStatus("lagi mikir…")
        eyes.mood(2, 1400L)
        eyes.thinking(true)
        Ai.chat(this, t) { reply, err ->
            waiting = false
            hideTyping()
            eyes.thinking(false)
            setStatus()
            if (isFinishing) return@chat
            if (reply != null) {
                addBubble(false, reply, animate = true, typewriter = true)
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
        h.postDelayed({ Island.aiListening = false }, 1500L)
        val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (resultCode == RESULT_OK && !text.isNullOrBlank()) {
            input.setText(text)
            send()
        }
    }

    // ------------------------------------------------------------------ gelembung

    private fun addBubble(me: Boolean, text: String, animate: Boolean, typewriter: Boolean = false) {
        val tv = label(if (typewriter) "" else text, 15f, if (me) Color.BLACK else Color.WHITE, false).apply {
            background = Ui.rounded(this@ChatActivity, if (me) Color.WHITE else Color.rgb(38, 38, 42), 18f)
            setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
            maxWidth = (shape.targetW * 0.78f).toInt()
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
        val tv = label("•  •  •", 16f, Color.rgb(170, 170, 178), true).apply {
            background = Ui.rounded(this@ChatActivity, Color.rgb(38, 38, 42), 18f)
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

    private fun label(s: String, sp: Float, color: Int, bold: Boolean): TextView = TextView(this).apply {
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
                Ui.rounded(this@ChatActivity, if (filled) Color.WHITE else Color.rgb(38, 38, 42), 22f), null,
            )
            setOnClickListener { onClick() }
        }

    private fun chip(s: String, onClick: () -> Unit): TextView = label(s, 14f, Color.BLACK, true).apply {
        background = Ui.rounded(this@ChatActivity, Color.WHITE, 18f)
        setPadding(dp(16f), dp(9f), dp(16f), dp(9f))
        setOnClickListener { onClick() }
    }

    // ------------------------------------------------------------------ tutup

    /** Isi memudar, lalu kotak obrolan menyusut kembali jadi island dan island asli mengambil alih. */
    private fun close() {
        if (closing) return
        closing = true
        hideKeyboard()
        dim.animate().alpha(0f).setDuration(260L).start()
        content.animate().alpha(0f).setDuration(110L).withEndAction {
            val to = Island.overlay?.restShape()
                ?: floatArrayOf(dp(Prefs.int(this, Prefs.PILL_W).toFloat()).toFloat(), dp(Prefs.int(this, Prefs.PILL_H).toFloat()).toFloat(), dp(15f).toFloat())
            shape.closeTo(to[0], to[1], to[2]) { finishNow() }
        }.start()
    }

    private fun finishNow() {
        Island.overlay?.chatHandoff(false)
        handedOff = false
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun hideKeyboard() {
        try {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(input.windowToken, 0)
        } catch (_: Exception) {
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = close()

    override fun onStop() {
        super.onStop()
        // pindah aplikasi / layar mati: kembalikan island seketika
        if (!isChangingConfigurations && !Island.aiListening && !isFinishing) {
            Island.overlay?.chatHandoff(false)
            handedOff = false
            finish()
        }
    }

    override fun onDestroy() {
        typingAnim?.cancel()
        shape.stop()
        tts?.shutdown()
        Island.aiListening = false
        if (handedOff) Island.overlay?.chatHandoff(false)
        super.onDestroy()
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
                    o.setRoundRect(0, 0, v.width, v.height, rS.value)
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
            canvas.drawRoundRect(rect, r, r, fill)
            val i = line.strokeWidth / 2f
            rect.inset(i, i)
            canvas.drawRoundRect(rect, r, r, line)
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

    companion object {
        const val EXTRA_SEED = "seed"
        private const val REQ_SPEECH = 7
    }
}
