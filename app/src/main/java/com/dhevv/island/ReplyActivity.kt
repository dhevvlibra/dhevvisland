package com.dhevv.island

import android.app.Activity
import android.app.RemoteInput
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** Kotak balas cepat: dibuka dari tombol "Balas" di island, untuk aplikasi chat apa pun. */
class ReplyActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val r = Island.pendingReply
        if (r == null) {
            finish()
            return
        }
        val pad = (20 * resources.displayMetrics.density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad / 2)
            minimumWidth = (360 * resources.displayMetrics.density).toInt()
        }
        root.addView(TextView(this).apply {
            text = "Balas ke ${r.to}"
            textSize = 17f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
        })
        val edit = EditText(this).apply {
            hint = "Tulis pesan…"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.argb(255, 140, 140, 150))
            minLines = 2
            maxLines = 6
            imeOptions = EditorInfo.IME_ACTION_SEND
            inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE or
                EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        root.addView(edit)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        row.addView(Button(this).apply {
            text = "Batal"
            isAllCaps = false
            setOnClickListener { close() }
        })
        row.addView(Button(this).apply {
            text = "Kirim"
            isAllCaps = false
            setOnClickListener { send(r, edit.text.toString()) }
        })
        root.addView(row)
        setContentView(root)
        setFinishOnTouchOutside(true)
        edit.requestFocus()
    }

    private fun send(r: PendingReply, raw: String) {
        val msg = raw.trim()
        if (msg.isEmpty()) return
        try {
            val intent = Intent()
            val results = Bundle()
            for (ri in r.inputs) results.putCharSequence(ri.resultKey, msg)
            RemoteInput.addResultsToIntent(r.inputs, intent, results)
            r.pi.send(this, 0, intent)
            Toast.makeText(this, "Terkirim", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, "Gagal mengirim balasan", Toast.LENGTH_SHORT).show()
        }
        close()
    }

    private fun close() {
        Island.pendingReply = null
        finish()
    }
}
