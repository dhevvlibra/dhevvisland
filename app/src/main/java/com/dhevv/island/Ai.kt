package com.dhevv.island

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.concurrent.Executors

/**
 * Teman AI lewat Groq (API gaya OpenAI). Langsung dari aplikasi, tanpa Termux.
 *
 * Tier gratis Groq dibatasi per model per hari, jadi ada 3 model yang dipakai bergantian:
 * kalau satu kena batas (HTTP 429), otomatis pindah ke model berikutnya sampai batasnya reset.
 */
object Ai {
    val MODELS = listOf("qwen/qwen3.8-27b", "openai/gpt-oss-120b", "openai/gpt-oss-20b")
    val MODEL_NAMES = listOf("Qwen 3.8", "GPT-OSS 120B", "GPT-OSS 20B")
    private const val URL_CHAT = "https://api.groq.com/openai/v1/chat/completions"
    const val PURPLE = 0xFFAF52DE.toInt()

    class Msg(val role: String, val text: String)

    /** Riwayat obrolan (hanya di memori, hilang kalau aplikasi ditutup paksa). */
    val history = ArrayList<Msg>()
    var lastModel = ""

    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var avatarBmp: Bitmap? = null

    fun key(c: Context) = Prefs.str(c, Prefs.AI_KEY).trim()
    fun hasKey(c: Context) = key(c).isNotEmpty()
    fun name(c: Context) = Prefs.str(c, Prefs.AI_NAME).trim().ifEmpty { "Dhevi" }

    private fun persona(c: Context): String {
        val n = name(c)
        val now = Calendar.getInstance()
        val jam = String.format("%02d:%02d", now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE))
        return "Kamu adalah $n, maskot AI yang tinggal di Dynamic Island (Dhev Island) di tablet Redmi Pad milik dap. " +
            "Kepribadianmu hyperaktif: ceria, heboh, gampang excited, suka bercanda dan nyeletuk, tapi tetap baik, jujur, dan membantu. " +
            "Pakai bahasa Indonesia santai (aku-kamu), panggil pengguna \"dap\". " +
            "Jawab SANGAT SINGKAT: maksimal 2 kalimat pendek (kira-kira 25 kata) karena tampil di layar island yang kecil. " +
            "Kalau dap minta penjelasan panjang, ringkas ke poin terpenting dan tawarkan lanjut. Boleh 1 emoji. " +
            "Jangan pakai markdown, heading, tabel, atau bullet. Sekarang jam $jam."
    }

    // ------------------------------------------------------------------ API publik

    /** Ngobrol (pakai riwayat). Hasil: (jawaban, null) atau (null, pesan error). */
    fun chat(c: Context, userText: String, done: (String?, String?) -> Unit) {
        history.add(Msg("user", userText))
        while (history.size > 16) history.removeAt(0)
        val msgs = ArrayList<Msg>()
        msgs.add(Msg("system", persona(c)))
        msgs.addAll(history)
        run(c, msgs, 700) { reply, err ->
            if (reply != null) history.add(Msg("assistant", reply)) else if (history.isNotEmpty()) history.removeAt(history.size - 1)
            done(reply, err)
        }
    }

    /** Satu celetukan singkat untuk mode hyperaktif (tanpa riwayat). */
    fun quip(c: Context, situation: String, recent: List<String>, done: (String?) -> Unit) {
        val avoid = if (recent.isEmpty()) "" else " Jangan mirip celetukan sebelumnya: " + recent.joinToString(" | ")
        val msgs = listOf(
            Msg("system", persona(c) + " Sekarang kamu sedang NYELETUK sendiri tanpa ditanya. Tulis SATU celetukan maksimal 16 kata, tanpa tanda kutip."),
            Msg("user", situation + avoid),
        )
        run(c, msgs, 380) { reply, _ -> done(reply?.take(160)) }
    }

    /** Tes koneksi: hasil teks untuk ditampilkan di pengaturan. */
    fun test(c: Context, done: (Boolean, String) -> Unit) {
        val msgs = listOf(Msg("system", persona(c)), Msg("user", "Sapa dap dengan heboh dalam satu kalimat pendek."))
        run(c, msgs, 300) { reply, err ->
            if (reply != null) done(true, "Tersambung lewat ${modelName(lastModel)} ✓\n\u201C$reply\u201D") else done(false, err ?: "Gagal")
        }
    }

    fun modelName(id: String): String = MODEL_NAMES.getOrNull(MODELS.indexOf(id)) ?: id

    /** Sisa jatah harian per model (dari header Groq), -1 kalau belum diketahui. */
    fun remaining(c: Context, i: Int): Int {
        val id = MODELS[i]
        val until = Prefs.long(c, "aiUntil_$id")
        if (until > System.currentTimeMillis()) return 0
        val at = Prefs.long(c, "aiRemAt_$id")
        if (at == 0L || System.currentTimeMillis() - at > 24 * 3600_000L) return -1
        return Prefs.int(c, "aiRem_$id")
    }

    fun quotaText(c: Context): String = MODELS.indices.joinToString("  ·  ") { i ->
        val r = remaining(c, i)
        MODEL_NAMES[i] + " " + if (r < 0) "?" else r.toString()
    }

    /** Avatar bulat ungu dengan dua mata (dipakai di island & obrolan). */
    fun avatar(c: Context): Drawable {
        val b = avatarBmp ?: makeAvatar(96).also { avatarBmp = it }
        return BitmapDrawable(c.resources, b)
    }

    fun makeAvatar(s: Int): Bitmap {
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, s.toFloat(), s.toFloat(), Color.rgb(175, 82, 222), Color.rgb(255, 55, 140), Shader.TileMode.CLAMP)
        cv.drawCircle(s / 2f, s / 2f, s / 2f, p)
        p.shader = null
        p.color = Color.WHITE
        val ew = s * 0.13f
        val eh = s * 0.30f
        val r = RectF()
        for (side in listOf(-1, 1)) {
            val cx = s / 2f + side * s * 0.16f
            r.set(cx - ew / 2f, s * 0.5f - eh / 2f, cx + ew / 2f, s * 0.5f + eh / 2f)
            cv.drawRoundRect(r, ew / 2f, ew / 2f, p)
        }
        return b
    }

    // ------------------------------------------------------------------ jaringan

    private fun run(c: Context, msgs: List<Msg>, maxTokens: Int, done: (String?, String?) -> Unit) {
        val app = c.applicationContext
        val key = key(app)
        if (key.isEmpty()) {
            done(null, "API key Groq belum diisi. Buka Dhev Island → Fitur → Teman AI.")
            return
        }
        exec.execute {
            val res = request(app, key, msgs, maxTokens)
            main.post { done(res.first, res.second) }
        }
    }

    private fun order(c: Context): List<String> {
        val first = Prefs.int(c, Prefs.AI_MODEL).coerceIn(0, MODELS.size - 1)
        return listOf(MODELS[first]) + MODELS.filterIndexed { i, _ -> i != first }
    }

    private fun request(c: Context, key: String, msgs: List<Msg>, maxTokens: Int): Pair<String?, String?> {
        var lastErr = "Semua model lagi kena batas harian Groq. Coba lagi nanti ya."
        var anyTried = false
        for (model in order(c)) {
            if (Prefs.long(c, "aiUntil_$model") > System.currentTimeMillis()) continue
            anyTried = true
            var extras = true
            for (attempt in 0 until 2) {
                val r = call(c, key, model, msgs, maxTokens, extras)
                when {
                    r.code == 200 && !r.text.isNullOrBlank() -> {
                        lastModel = model
                        return Pair(r.text, null)
                    }
                    r.code == 200 -> {
                        lastErr = "Jawaban kosong dari ${modelName(model)}"
                        break // coba model lain
                    }
                    r.code == 401 || r.code == 403 -> return Pair(null, "API key Groq ditolak. Cek lagi key-nya ya.")
                    r.code == 429 -> {
                        val wait = if (r.resetMs > 0) r.resetMs else 60_000L
                        Prefs.setLong(c, "aiUntil_$model", System.currentTimeMillis() + wait)
                        lastErr = "Batas ${modelName(model)} habis"
                        break
                    }
                    r.code == 400 && extras -> extras = false // ulangi tanpa parameter reasoning
                    r.code == 0 -> return Pair(null, "Nggak ada koneksi internet 😵")
                    else -> {
                        lastErr = "Groq error ${r.code}" + (r.err?.let { ": " + it.take(120) } ?: "")
                        break
                    }
                }
            }
        }
        if (!anyTried) {
            val soon = MODELS.minOf { Prefs.long(c, "aiUntil_$it") }
            val mins = ((soon - System.currentTimeMillis()) / 60_000L).coerceAtLeast(1)
            lastErr = "Jatah gratis semua model lagi habis. Reset sekitar $mins menit lagi."
        }
        return Pair(null, lastErr)
    }

    private class Res(val code: Int, val text: String?, val err: String?, val resetMs: Long)

    private fun call(c: Context, key: String, model: String, msgs: List<Msg>, maxTokens: Int, extras: Boolean): Res {
        var conn: HttpURLConnection? = null
        return try {
            val body = JSONObject()
            body.put("model", model)
            val arr = JSONArray()
            for (m in msgs) arr.put(JSONObject().put("role", m.role).put("content", m.text))
            body.put("messages", arr)
            body.put("temperature", 0.9)
            body.put("max_completion_tokens", maxTokens)
            if (extras) {
                if (model.startsWith("openai/gpt-oss")) {
                    body.put("reasoning_effort", "low")
                    body.put("include_reasoning", false)
                } else if (model.startsWith("qwen/")) {
                    body.put("reasoning_effort", "none")
                }
            }
            conn = (URL(URL_CHAT).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Authorization", "Bearer $key")
                setRequestProperty("Content-Type", "application/json")
            }
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            android.util.Log.i("DhevAI", "groq $model -> $code")
            conn.getHeaderField("x-ratelimit-remaining-requests")?.toIntOrNull()?.let {
                Prefs.setInt(c, "aiRem_$model", it)
                Prefs.setLong(c, "aiRemAt_$model", System.currentTimeMillis())
            }
            if (code == 200) {
                val txt = conn.inputStream.bufferedReader().use { it.readText() }
                val content = JSONObject(txt).getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").optString("content", "")
                Res(200, clean(content), null, 0L)
            } else {
                val err = try {
                    conn.errorStream?.bufferedReader()?.use { it.readText() }?.let {
                        JSONObject(it).optJSONObject("error")?.optString("message") ?: it
                    }
                } catch (_: Exception) {
                    null
                }
                val reset = parseDuration(conn.getHeaderField("retry-after")?.let { it + "s" })
                    .takeIf { it > 0 } ?: parseDuration(conn.getHeaderField("x-ratelimit-reset-requests"))
                Res(code, null, err, reset)
            }
        } catch (e: java.io.IOException) {
            Res(0, null, e.message, 0L)
        } catch (e: Exception) {
            Res(-1, null, e.message, 0L)
        } finally {
            conn?.disconnect()
        }
    }

    /** Buang blok <think> & markdown sederhana supaya rapi di island. */
    private fun clean(s: String): String {
        var t = s.replace(Regex("(?s)<think>.*?</think>"), "")
        t = t.replace("**", "").replace(Regex("(?m)^#+\\s*"), "").replace(Regex("(?m)^[-*]\\s+"), "• ")
        return t.trim().trim('"', '\u201C', '\u201D').trim()
    }

    /** "1h2m3.5s" / "45.2s" / "120ms" -> milidetik. */
    private fun parseDuration(s: String?): Long {
        if (s.isNullOrBlank()) return 0L
        var total = 0.0
        val m = Regex("([0-9.]+)(ms|h|m|s)").findAll(s)
        for (g in m) {
            val v = g.groupValues[1].toDoubleOrNull() ?: continue
            total += when (g.groupValues[2]) {
                "h" -> v * 3_600_000
                "m" -> v * 60_000
                "s" -> v * 1000
                else -> v
            }
        }
        return total.toLong()
    }
}
