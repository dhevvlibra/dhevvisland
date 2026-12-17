package com.dhevv.island

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle

/** Layar transparan sesaat untuk minta izin mikrofon (obrolan suara dengan teman AI). */
class MicPermActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            done(true)
            return
        }
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        done(grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED)
    }

    private fun done(ok: Boolean) {
        val cb = onResult
        onResult = null
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
        cb?.invoke(ok)
    }

    companion object {
        var onResult: ((Boolean) -> Unit)? = null
    }
}
