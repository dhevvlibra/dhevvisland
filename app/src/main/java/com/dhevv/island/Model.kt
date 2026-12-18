package com.dhevv.island

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.app.RemoteInput
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Drawable

/**
 * NOTIFICATION : notifikasi biasa dari aplikasi apa pun
 * CALL         : panggilan masuk (sementara) / panggilan berjalan (live, dengan durasi)
 * MEDIA        : musik & video dari aplikasi apa pun (MediaSession)
 * TIMER        : timer, stopwatch, perekam layar/suara — notifikasi ongoing yang pakai chronometer
 * PROGRESS     : unduhan, upload, instalasi — notifikasi ongoing yang pakai progress bar
 * CHARGING / BATTERY / RINGER / DEVICE : event sistem
 */
enum class Kind { NOTIFICATION, CALL, MEDIA, TIMER, PROGRESS, CHARGING, BATTERY, RINGER, DEVICE, PANEL, NAV, LIVE, NET }

val C_GREEN = Color.argb(255, 48, 209, 88)
val C_ORANGE = Color.argb(255, 255, 159, 10)
val C_BLUE = Color.argb(255, 10, 132, 255)
val C_RED = Color.argb(255, 255, 69, 58)
val C_GRAY = Color.argb(255, 180, 180, 188)
val C_TEAL = Color.argb(255, 64, 200, 224)
val C_PURPLE = Color.argb(255, 94, 92, 230)

class IslandAction(val label: String, val perform: () -> Unit)

/**
 * Isi yang ditampilkan island.
 * [key] = identitas isi (beda key -> crossfade ke isi baru).
 * [id]  = identitas "live activity" yang stabil (mis. "media" untuk semua lagu).
 */
class IslandContent(
    val kind: Kind,
    val icon: Drawable?,
    val title: String,
    val text: String,
    val key: String = "",
    val id: String = key,
    val badge: Drawable? = null,
    val glyph: String? = null,
    val accent: Int = C_GREEN,
    val variant: Int = 0,
    val playing: Boolean = false,
    val progress: Float = 0f,
    val chronoBase: Long = 0L,
    val countDown: Boolean = false,
    val mediaPos: Long = -1L,
    val mediaDur: Long = -1L,
    val mediaSpeed: Float = 1f,
    val mediaPosAt: Long = 0L,
    val actions: List<IslandAction> = emptyList(),
    val expandOnStart: Boolean = true,
    val onOpen: (() -> Unit)? = null,
    val onPrev: (() -> Unit)? = null,
    val onToggle: (() -> Unit)? = null,
    val onNext: (() -> Unit)? = null,
    val onSeek: ((Long) -> Unit)? = null,
    val onLike: (() -> Boolean)? = null,
) {
    // Ikon dirender SEKALI jadi bitmap bulat, supaya tiap frame cukup drawBitmap (murah).
    internal var prepared = false
    internal var iconSmall: Bitmap? = null
    internal var iconBig: Bitmap? = null
    internal var badgeBmp: Bitmap? = null
    internal var since = 0L
    internal var artColor = 0 // warna dominan sampul lagu (0 = belum ada)
    internal var compactLabel: String? = null
}

/** Lagu terakhir yang diputar (untuk tombol "lanjutkan" di panel). */
class LastMedia(val pkg: String, val title: String, val artist: String, val art: Bitmap?) {
    val key: String get() = "$title|$artist"
}

class FavApp(val pkg: String, val label: String, val icon: Drawable?)

/** Isi panel yang muncul saat island diketuk ketika sedang tidak dipakai. */
class PanelState(
    val battery: Int,
    val charging: Boolean,
    val alarm: String?,
    val torch: Boolean,
    val hasTorch: Boolean,
    val vibrate: Boolean,
    val canGlobal: Boolean,
    val favs: List<FavApp>,
    val music: LastMedia?,
    val timerRunning: Boolean,
    val media: IslandContent? = null,   // musik yang sedang aktif (kalau ada)
    val liked: Boolean = false,
    val timerEnd: Long = 0L,
    val focusPhase: Int = 0,            // 0 tidak ada, 1 fokus, 2 istirahat
    val focusEnd: Long = 0L,
    val agenda: List<AgendaItem> = emptyList(),
    val agendaAllowed: Boolean = false,
    val countdown: CountdownItem? = null,
    val ringer: Int = 0,                // 0 dering, 1 getar, 2 senyap
)

class AgendaItem(val id: Long, val title: String, val begin: Long, val allDay: Boolean)

class CountdownItem(val name: String, val at: Long)

object PanelCode {
    const val CLOCK = 1
    const val TORCH = 2
    const val SHOT = 3
    const val LOCK = 4
    const val RINGER = 5
    const val RECENTS = 6
    const val FAV_SETUP = 7
    const val MUSIC_PLAY = 8
    const val MUSIC_OPEN = 9
    const val T1 = 10
    const val T5 = 11
    const val T10 = 12
    const val T_CANCEL = 13
    const val CALENDAR = 14
    const val M_PREV = 15
    const val M_TOGGLE = 16
    const val M_NEXT = 17
    const val M_LIKE = 18
    const val SETTINGS = 19
    const val FOCUS = 20
    const val FOCUS_STOP = 21
    const val AGENDA = 22
    const val COUNTDOWN = 23
    const val FAV0 = 100
}

/** Data balasan yang sedang ditulis di [ReplyActivity]. */
class PendingReply(val to: String, val pi: PendingIntent, val inputs: Array<RemoteInput>)

/** Titik temu antara host overlay, listener notifikasi, dan layar pengaturan (satu proses, main thread). */
object Island {
    var overlay: IslandOverlay? = null
    var a11yActive = false
    var pendingReply: PendingReply? = null
    var lastMedia: LastMedia? = null
    var listener: IslandListener? = null
    var mediaStatus = "Belum ada data"
    /** Mikrofon sedang dipakai untuk ngomong ke teman AI (jangan tampilkan bar rekaman). */
    var aiListening = false

    /** Riwayat deteksi terakhir (untuk layar Diagnostik). */
    val events = ArrayDeque<String>()

    /** Izin akses notifikasi sudah diberikan? (belum tentu tersambung) */
    fun listenerAllowed(c: Context): Boolean =
        (android.provider.Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners") ?: "")
            .contains(c.packageName)

    /**
     * Minta sistem menyambungkan ulang pembaca notifikasi. HyperOS kadang tidak menyambungkannya lagi
     * setelah aplikasi di-update. [hard] = matikan-nyalakan komponennya (lebih ampuh).
     */
    fun rebindListener(c: Context, hard: Boolean = false) {
        val cn = ComponentName(c, IslandListener::class.java)
        if (hard) {
            try {
                val pm = c.packageManager
                pm.setComponentEnabledSetting(cn, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
                pm.setComponentEnabledSetting(cn, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            } catch (_: Exception) {
            }
        }
        try {
            NotificationListenerService.requestRebind(cn)
        } catch (_: Exception) {
        }
    }

    fun log(msg: String) {
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        events.addFirst("$t  $msg")
        while (events.size > 40) events.removeLast()
    }
}
