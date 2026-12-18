package com.dhevv.island

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Event sistem yang tidak datang lewat notifikasi:
 *  - charger dicolok, baterai lemah (20% & 10%)
 *  - mode dering / getar / senyap
 *  - headset, earbuds Bluetooth, speaker terhubung / terputus
 */
class SystemWatcher(private val ctx: Context, private val o: IslandOverlay) {

    // ---- privasi: kamera & mikrofon sedang dipakai aplikasi
    private val camBusy = HashSet<String>()
    private var micBusy = false
    private var lastRinger = 0L
    private var lastFocus = 0L
    private var lastFilter = -1
    private val btSeen = HashMap<String, Long>()
    private val camCb = object : android.hardware.camera2.CameraManager.AvailabilityCallback() {
        override fun onCameraUnavailable(cameraId: String) {
            camBusy.add(cameraId)
            pushPrivacy()
        }

        override fun onCameraAvailable(cameraId: String) {
            camBusy.remove(cameraId)
            pushPrivacy()
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val am = ctx.getSystemService(AudioManager::class.java)
    private var started = 0L
    private var lastLevel = -1
    private val recent = HashMap<String, Long>()

    // ---- rekaman (mikrofon dipakai aplikasi apa pun)
    private var rawRec = false
    private var recShown = false
    private var lastRecChange = 0L
    private val recConfirm = Runnable {
        if (rawRec && !recShown) {
            recShown = true
            o.onRecording(System.currentTimeMillis() - 600L, true)
        }
    }
    private val ringerTask = Runnable { showRinger() }
    private val recCb = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
            onRecordings(configs ?: emptyList(), false)
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_POWER_CONNECTED -> onPower()
                Intent.ACTION_BATTERY_CHANGED -> onBattery(i, isInitialStickyBroadcast)
                AudioManager.RINGER_MODE_CHANGED_ACTION -> if (!isInitialStickyBroadcast) onRinger()
                android.app.NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> onFocus()
            }
        }
    }

    private val deviceCb = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            addedDevices?.let { onDevices(it, true) }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            removedDevices?.let { onDevices(it, false) }
        }
    }

    fun start() {
        started = SystemClock.elapsedRealtime()
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(android.app.NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED)
        } else {
            ctx.registerReceiver(receiver, f)
        }
        lastFilter = try {
            ctx.getSystemService(android.app.NotificationManager::class.java).currentInterruptionFilter
        } catch (_: Exception) {
            -1
        }
        try {
            ctx.getSystemService(android.hardware.camera2.CameraManager::class.java).registerAvailabilityCallback(camCb, main)
        } catch (_: Exception) {
        }
        // baterai earphone Bluetooth: siaran dari aplikasi Bluetooth sistem (butuh izin perangkat sekitar)
        try {
            val bf = IntentFilter(ACTION_BT_BATTERY)
            if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(btReceiver, bf, Context.RECEIVER_EXPORTED) else ctx.registerReceiver(btReceiver, bf)
        } catch (_: Exception) {
        }
        try {
            am.registerAudioDeviceCallback(deviceCb, main)
        } catch (_: Exception) {
        }
        try {
            am.registerAudioRecordingCallback(recCb, main)
            onRecordings(am.activeRecordingConfigurations, true)
        } catch (_: Exception) {
        }
    }

    fun stop() {
        try {
            ctx.unregisterReceiver(receiver)
        } catch (_: Exception) {
        }
        try {
            am.unregisterAudioDeviceCallback(deviceCb)
        } catch (_: Exception) {
        }
        try {
            am.unregisterAudioRecordingCallback(recCb)
        } catch (_: Exception) {
        }
        try {
            ctx.getSystemService(android.hardware.camera2.CameraManager::class.java).unregisterAvailabilityCallback(camCb)
        } catch (_: Exception) {
        }
        try {
            ctx.unregisterReceiver(btReceiver)
        } catch (_: Exception) {
        }
        main.removeCallbacks(recConfirm)
        main.removeCallbacks(ringerTask)
        main.removeCallbacks(privOff)
    }

    // ------------------------------------------------------------------ baterai

    private fun batteryPct(i: Intent?): Int {
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        return if (level >= 0 && scale > 0) level * 100 / scale else -1
    }

    private fun onPower() {
        if (!Prefs.feature(ctx, Prefs.F_BATTERY)) return
        val bi = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val pct = batteryPct(bi).coerceAtLeast(0)
        o.onCharging(
            IslandContent(
                kind = Kind.CHARGING,
                icon = null,
                title = "Mengisi daya",
                text = "$pct%",
                key = "charging",
                accent = C_GREEN,
                progress = pct / 100f,
            )
        )
    }

    private fun onBattery(i: Intent, initial: Boolean) {
        val pct = batteryPct(i)
        if (pct < 0) return
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val prev = lastLevel
        lastLevel = pct
        if (initial || plugged || prev < 0 || !Prefs.feature(ctx, Prefs.F_BATTERY)) return
        if ((prev > 20 && pct <= 20) || (prev > 10 && pct <= 10)) {
            o.onSystem(
                IslandContent(
                    kind = Kind.BATTERY,
                    icon = null,
                    title = "Baterai lemah",
                    text = "$pct%",
                    key = "battery-$pct",
                    glyph = "🪫",
                    accent = C_RED,
                    progress = pct / 100f,
                ),
                4000L,
            )
        }
    }

    // ------------------------------------------------------------------ dering

    // ------------------------------------------------------------------ rekaman

    /** Sumber suara yang berarti "pengguna sedang merekam" (bukan asisten suara / panggilan). */
    private fun userRecording(c: AudioRecordingConfiguration): Boolean {
        if (Build.VERSION.SDK_INT >= 29 && c.isClientSilenced) return false
        return when (c.clientAudioSource) {
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.DEFAULT,
            MediaRecorder.AudioSource.CAMCORDER,
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_PERFORMANCE -> true
            else -> false
        }
    }

    private fun onRecordings(list: List<AudioRecordingConfiguration>, initial: Boolean) {
        val anyMic = list.any { Build.VERSION.SDK_INT < 29 || !it.isClientSilenced }
        if (anyMic != micBusy) {
            micBusy = anyMic
            pushPrivacy()
        }
        val active = list.any { userRecording(it) }
        if (active == rawRec) return
        rawRec = active
        lastRecChange = SystemClock.elapsedRealtime()
        main.removeCallbacks(ringerTask) // aplikasi perekam sering mengubah mode dering sendiri
        if (active) {
            if (!Prefs.feature(ctx, Prefs.F_RECORD)) return
            Island.log("Mikrofon mulai dipakai → Sedang merekam")
            if (initial) {
                recShown = true
                o.onRecording(System.currentTimeMillis(), false)
            } else {
                main.postDelayed(recConfirm, 600L) // abaikan cek mikrofon sekilas
            }
        } else {
            main.removeCallbacks(recConfirm)
            if (recShown) {
                recShown = false
                Island.log("Mikrofon berhenti → rekaman selesai")
                o.onRecordingStopped()
            }
        }
    }

    // ------------------------------------------------------------------ dering

    /** Ditunda sebentar: kalau ternyata dipicu aplikasi perekam, pop-up dering tidak ditampilkan. */
    private fun onRinger() {
        lastRinger = SystemClock.elapsedRealtime()
        if (!Prefs.feature(ctx, Prefs.F_RINGER)) return
        main.removeCallbacks(ringerTask)
        if (SystemClock.elapsedRealtime() - lastRecChange < 4000L) return
        main.postDelayed(ringerTask, 700L)
    }

    private fun showRinger() {
        if (SystemClock.elapsedRealtime() - lastRecChange < 4000L || rawRec) return
        // Jangan Ganggu baru berubah: popup fokus sudah menyebut mode deringnya
        if (SystemClock.elapsedRealtime() - lastFocus < 2500L) return
        val (variant, title, glyph, color) = when (am.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> Quad("2", "Senyap", "🔕", C_RED)
            AudioManager.RINGER_MODE_VIBRATE -> Quad("1", "Getar", "📳", C_ORANGE)
            else -> Quad("0", "Dering", "🔔", C_GRAY)
        }
        Island.log("Mode dering → $title")
        o.onSystem(
            IslandContent(
                kind = Kind.RINGER,
                icon = null,
                title = title,
                text = "",
                key = "ringer-$title-" + SystemClock.uptimeMillis(),
                glyph = glyph,
                accent = color,
                variant = variant.toInt(),
            ),
            2200L,
        )
    }

    // ------------------------------------------------------------------ perangkat audio

    private fun isHeadset(d: AudioDeviceInfo): Boolean {
        if (!d.isSink) return false
        return when (d.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET -> true
            else -> Build.VERSION.SDK_INT >= 31 &&
                (d.type == AudioDeviceInfo.TYPE_BLE_HEADSET || d.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
        }
    }

    private fun onDevices(devices: Array<out AudioDeviceInfo>, added: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (now - started < 1500L) return // callback awal berisi perangkat yang sudah ada
        if (!Prefs.feature(ctx, Prefs.F_DEVICE)) return
        for (d in devices) {
            if (!isHeadset(d)) continue
            val name = d.productName?.toString()?.trim().takeUnless { it.isNullOrEmpty() } ?: "Headset"
            val sig = "$added|$name"
            val last = recent[sig]
            if (last != null && now - last < 4000L) continue // A2DP + SCO sering datang dobel
            recent[sig] = now
            o.onSystem(
                IslandContent(
                    kind = Kind.DEVICE,
                    icon = null,
                    title = name,
                    text = if (added) "Terhubung" else "Terputus",
                    key = "device-$sig",
                    glyph = "🎧",
                    accent = if (added) C_BLUE else C_GRAY,
                )
            )
            if (added && Build.VERSION.SDK_INT >= 28 && d.address.isNotEmpty()) {
                val addr = d.address
                btSeen[addr] = now
                main.postDelayed({ queryBtBattery(addr, name) }, 2200L)
            }
            break
        }
    }

    // ------------------------------------------------------------------ privasi

    private var privShown = false
    private val privOff = Runnable {
        privShown = false
        o.onPrivacy(camBusy.isNotEmpty(), micBusy)
    }

    /** Titik menyala seketika, padam setelah jeda singkat (kamera sering ganti lensa / dibuka ulang). */
    private fun pushPrivacy() {
        if (!Prefs.feature(ctx, Prefs.F_PRIVACY)) {
            main.removeCallbacks(privOff)
            privShown = false
            o.onPrivacy(false, false)
            return
        }
        val cam = camBusy.isNotEmpty()
        if (cam || micBusy) {
            main.removeCallbacks(privOff)
            privShown = true
            o.onPrivacy(cam, micBusy)
        } else if (privShown) {
            main.removeCallbacks(privOff)
            main.postDelayed(privOff, 900L)
        }
    }

    // ------------------------------------------------------------------ mode fokus (Jangan Ganggu)

    private fun onFocus() {
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        val f = nm.currentInterruptionFilter
        android.util.Log.i("DhevUI", "focus filter=$f prev=$lastFilter")
        val wasOn = lastFilter > android.app.NotificationManager.INTERRUPTION_FILTER_ALL
        val on = f > android.app.NotificationManager.INTERRUPTION_FILTER_ALL
        lastFilter = f
        if (on == wasOn || !Prefs.feature(ctx, Prefs.F_FOCUS)) return
        // Jangan Ganggu dan mode dering sering berubah bersamaan: tampilkan satu popup saja (fokus)
        lastFocus = SystemClock.elapsedRealtime()
        main.removeCallbacks(ringerTask)
        Island.log("Jangan Ganggu → " + if (on) "nyala" else "mati")
        main.postDelayed({ showFocus(on) }, 350L)
    }

    private fun showFocus(on: Boolean) {
        val ring = when (am.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> " · senyap"
            AudioManager.RINGER_MODE_VIBRATE -> " · getar"
            else -> ""
        }
        o.onSystem(
            IslandContent(
                kind = Kind.DEVICE,
                icon = null,
                title = "Jangan Ganggu",
                text = (if (on) "Nyala" else "Mati") + ring,
                key = "focus-$on-" + SystemClock.uptimeMillis(),
                glyph = "🌙",
                accent = if (on) C_PURPLE else C_GRAY,
            ),
            2600L,
        )
    }

    // ------------------------------------------------------------------ baterai earphone

    private fun btAllowed(): Boolean = Prefs.feature(ctx, Prefs.F_EARBATT) &&
        (Build.VERSION.SDK_INT < 31 || ctx.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED)

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (!btAllowed()) return
            val level = i.getIntExtra(EXTRA_BT_LEVEL, -1)
            if (level < 0) return
            @Suppress("DEPRECATION")
            val dev = i.getParcelableExtra<android.bluetooth.BluetoothDevice>(android.bluetooth.BluetoothDevice.EXTRA_DEVICE) ?: return
            val addr = dev.address ?: return
            val seen = btSeen[addr] ?: return
            // tampilkan sekali tak lama setelah tersambung (info baterai biasanya datang beberapa detik kemudian)
            if (SystemClock.elapsedRealtime() - seen > 60_000L) return
            btSeen.remove(addr)
            val name = try { dev.name } catch (_: SecurityException) { null } ?: "Earphone"
            showBtBattery(name, level)
        }
    }

    private fun queryBtBattery(addr: String, name: String) {
        if (!btAllowed() || !btSeen.containsKey(addr)) return
        try {
            val bm = ctx.getSystemService(android.bluetooth.BluetoothManager::class.java)
            val dev = bm.adapter?.getRemoteDevice(addr) ?: return
            val lvl = android.bluetooth.BluetoothDevice::class.java.getMethod("getBatteryLevel").invoke(dev) as? Int ?: -1
            if (lvl in 0..100) {
                btSeen.remove(addr)
                showBtBattery(name, lvl)
            }
        } catch (_: Throwable) {
        }
    }

    private fun showBtBattery(name: String, level: Int) {
        Island.log("Baterai $name: $level%")
        o.onSystem(
            IslandContent(
                kind = Kind.DEVICE,
                icon = null,
                title = name,
                text = "Baterai $level%",
                key = "earbatt-$name-$level",
                glyph = "🎧",
                accent = if (level <= 20) C_RED else C_GREEN,
                progress = level / 100f,
            ),
            3200L,
        )
    }

    companion object {
        private const val ACTION_BT_BATTERY = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
        private const val EXTRA_BT_LEVEL = "android.bluetooth.device.extra.BATTERY_LEVEL"
    }

    private data class Quad(val a: String, val b: String, val c: String, val d: Int)
}
