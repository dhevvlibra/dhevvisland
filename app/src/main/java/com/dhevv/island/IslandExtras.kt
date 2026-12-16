package com.dhevv.island

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.TrafficStats
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Baca agenda dari kalender (butuh izin READ_CALENDAR). */
object Agenda {
    fun allowed(c: Context): Boolean =
        c.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun enabled(c: Context): Boolean = Prefs.bool(c, Prefs.F_AGENDA, false) && allowed(c)

    /** Acara yang sedang/akan berlangsung dalam [windowMs] ke depan, urut waktu mulai. */
    fun next(c: Context, windowMs: Long, limit: Int): List<AgendaItem> {
        if (!allowed(c)) return emptyList()
        val now = System.currentTimeMillis()
        val out = ArrayList<AgendaItem>()
        val proj = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.END,
        )
        try {
            CalendarContract.Instances.query(c.contentResolver, proj, now, now + windowMs)?.use { cur ->
                while (cur.moveToNext()) {
                    val end = cur.getLong(4)
                    if (end < now) continue
                    out.add(
                        AgendaItem(
                            id = cur.getLong(0),
                            title = cur.getString(1)?.takeIf { it.isNotBlank() } ?: "(tanpa judul)",
                            begin = cur.getLong(2),
                            allDay = cur.getInt(3) == 1,
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return out.sortedBy { it.begin }.take(limit)
    }

    fun openCalendar(c: Context) {
        try {
            c.startActivity(
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
        }
    }
}

/**
 * Fitur berbasis waktu yang berjalan selama island aktif:
 *  - Fokus (Pomodoro): fokus -> istirahat -> selesai, notifikasi bisa ditahan saat fokus
 *  - Hitung mundur acara: live di island 1 jam terakhir, "dimulai!" saat waktunya
 *  - Agenda: pengingat 10 menit sebelum acara + hitung mundur live
 *  - Kecepatan internet: saat unduhan besar atau selalu
 */
class IslandExtras(private val ctx: Context, private val o: IslandOverlay) {

    private val h = Handler(Looper.getMainLooper())
    private val hhmm = SimpleDateFormat("HH:mm", Locale.US)
    private var tickN = 0
    private val ticker = object : Runnable {
        override fun run() {
            tick()
            h.postDelayed(this, 1000L)
        }
    }

    fun start() {
        h.removeCallbacksAndMessages(null)
        tickN = 0
        h.post(ticker)
    }

    fun stop() {
        h.removeCallbacksAndMessages(null)
    }

    private fun tick() {
        try {
            netTick()
            if (tickN % 5 == 0) countdownTick()
            if (tickN % 30 == 0) agendaTick()
        } catch (_: Exception) {
        }
        tickN++
    }

    // ------------------------------------------------------------------ fokus (Pomodoro)

    var focusPhase = 0
        private set
    var focusEnd = 0L
        private set
    private val focusDone = Runnable { nextFocusPhase() }

    val holding: Boolean get() = focusPhase == 1 && Prefs.feature(ctx, Prefs.POMO_HOLD)

    fun startFocus() = phase(1)

    fun stopFocus() {
        h.removeCallbacks(focusDone)
        focusPhase = 0
        focusEnd = 0L
        o.removeLive(POMO_ID)
        o.refreshPanelPublic()
        Island.log("Fokus dihentikan")
    }

    private fun phase(p: Int) {
        val min = if (p == 1) Prefs.int(ctx, Prefs.POMO_FOCUS).coerceIn(5, 90) else Prefs.int(ctx, Prefs.POMO_BREAK).coerceIn(1, 30)
        focusPhase = p
        focusEnd = System.currentTimeMillis() + min * 60_000L
        h.removeCallbacks(focusDone)
        h.postDelayed(focusDone, min * 60_000L)
        val hold = Prefs.feature(ctx, Prefs.POMO_HOLD)
        Island.log(if (p == 1) "Fokus $min menit dimulai" else "Istirahat $min menit")
        o.onLive(
            IslandContent(
                kind = Kind.TIMER, icon = null, glyph = if (p == 1) "🍅" else "☕",
                title = if (p == 1) "Fokus" else "Istirahat",
                text = if (p == 1) "$min menit · notifikasi " + (if (hold) "ditahan" else "tetap tampil") else "$min menit, lalu selesai",
                key = POMO_ID + p, id = POMO_ID, accent = if (p == 1) C_RED else C_GREEN,
                chronoBase = focusEnd, countDown = true,
                actions = listOf(IslandAction("Hentikan") { stopFocus() }),
            )
        )
        o.refreshPanelPublic()
    }

    private fun nextFocusPhase() {
        o.alert()
        if (focusPhase == 1) {
            val br = Prefs.int(ctx, Prefs.POMO_BREAK).coerceIn(1, 30)
            phase(2)
            o.onSystem(
                IslandContent(
                    kind = Kind.NOTIFICATION, icon = null, glyph = "☕", title = "Waktunya istirahat",
                    text = "Fokus selesai. Istirahat dulu $br menit.", key = "pomo-break-" + System.nanoTime(), accent = C_GREEN,
                ),
                6000L,
            )
        } else {
            focusPhase = 0
            focusEnd = 0L
            o.removeLive(POMO_ID)
            o.onSystem(
                IslandContent(
                    kind = Kind.NOTIFICATION, icon = null, glyph = "🍅", title = "Istirahat selesai",
                    text = "Siap fokus lagi?", key = "pomo-done-" + System.nanoTime(), accent = C_RED,
                    actions = listOf(IslandAction("Fokus lagi") { startFocus() }),
                ),
                10_000L,
            )
            o.refreshPanelPublic()
        }
    }

    // ------------------------------------------------------------------ hitung mundur acara

    private val announced = HashSet<Long>()

    private fun countdownTick() {
        val now = System.currentTimeMillis()
        val list = Prefs.countdowns(ctx)
        if (list.isEmpty()) return
        val keep = ArrayList<CountdownItem>()
        var changed = false
        for (cd in list) {
            val left = cd.at - now
            val id = "cd-" + cd.at
            if (left <= 0L) {
                o.removeLive(id)
                changed = true
                if (left > -60_000L && announced.add(cd.at)) {
                    o.alert()
                    o.onSystem(
                        IslandContent(
                            kind = Kind.NOTIFICATION, icon = null, glyph = "🎉", title = cd.name,
                            text = "Sudah dimulai!", key = id + "-done", accent = C_ORANGE,
                        ),
                        8000L,
                    )
                }
            } else {
                keep.add(cd)
                if (left <= 3_600_000L) {
                    o.onLive(
                        IslandContent(
                            kind = Kind.TIMER, icon = null, glyph = "⏳", title = cd.name, text = "Hitung mundur acara",
                            key = id, id = id, accent = C_ORANGE, chronoBase = cd.at, countDown = true,
                        )
                    )
                }
            }
        }
        if (changed) {
            Prefs.saveCountdowns(ctx, keep)
            o.refreshPanelPublic()
        }
    }

    // ------------------------------------------------------------------ agenda kalender

    private val reminded = HashSet<String>()

    /** Agenda 24 jam ke depan untuk panel (diperbarui di latar tiap 30 detik, panel tidak perlu menunggu). */
    @Volatile
    var agendaCache: List<AgendaItem> = emptyList()
        private set

    /** Kalender dibaca di thread latar supaya animasi island tidak pernah tersendat. */
    private fun agendaTick() {
        if (!Agenda.enabled(ctx)) return
        Thread {
            val day = Agenda.next(ctx, 24 * 3_600_000L, 3)
            val soon = Agenda.next(ctx, 2 * 3_600_000L, 6)
            h.post {
                agendaCache = day
                remind(soon)
            }
        }.start()
    }

    private fun remind(events: List<AgendaItem>) {
        val now = System.currentTimeMillis()
        for (e in events) {
            if (e.allDay) continue
            val id = "ag-" + e.id + "-" + e.begin
            val left = e.begin - now
            if (left <= 0L) {
                o.removeLive(id)
            } else if (left <= 600_000L) {
                if (reminded.add(id)) {
                    o.alert(strong = false)
                    o.onSystem(
                        IslandContent(
                            kind = Kind.NOTIFICATION, icon = null, glyph = "📅", title = e.title,
                            text = "Mulai " + hhmm.format(Date(e.begin)) + " · " + (left / 60_000L + 1) + " menit lagi",
                            key = id + "-r", accent = C_BLUE, onOpen = { Agenda.openCalendar(ctx) },
                        ),
                        8000L,
                    )
                }
                o.onLive(
                    IslandContent(
                        kind = Kind.TIMER, icon = null, glyph = "📅", title = e.title, text = "Agenda berikutnya",
                        key = id, id = id, accent = C_BLUE, chronoBase = e.begin, countDown = true,
                        expandOnStart = false, onOpen = { Agenda.openCalendar(ctx) },
                    )
                )
            }
        }
    }

    // ------------------------------------------------------------------ kecepatan internet

    private var lastRx = -1L
    private var lastTx = -1L
    private var high = 0
    private var low = 0
    private var netShown = false

    private fun speed(b: Long): String = when {
        b >= 1_000_000L -> String.format(Locale.US, "%.1f MB/s", b / 1_000_000f)
        b >= 1_000L -> "${b / 1000L} KB/s"
        else -> "$b B/s"
    }

    private fun netTick() {
        val mode = Prefs.int(ctx, Prefs.NET_MODE)
        if (mode == 0) {
            if (netShown) {
                netShown = false
                o.removeLive(NET_ID)
            }
            lastRx = -1L
            return
        }
        val rx = TrafficStats.getTotalRxBytes()
        val tx = TrafficStats.getTotalTxBytes()
        if (rx < 0L || tx < 0L) return
        if (lastRx < 0L) {
            lastRx = rx
            lastTx = tx
            return
        }
        val down = (rx - lastRx).coerceAtLeast(0L)
        val up = (tx - lastTx).coerceAtLeast(0L)
        lastRx = rx
        lastTx = tx
        val show = if (mode == 2) {
            true
        } else {
            if (down > 500_000L) {
                high++
                low = 0
            } else if (down < 100_000L) {
                low++
                high = 0
            }
            if (!netShown) high >= 3 else low < 5
        }
        if (show) {
            netShown = true
            o.onLive(
                IslandContent(
                    kind = Kind.NET, icon = null, glyph = "📶", title = "↓ " + speed(down),
                    text = "↑ " + speed(up) + "  ·  Kecepatan internet", key = NET_ID, id = NET_ID,
                    accent = C_TEAL, expandOnStart = false,
                )
            )
        } else if (netShown) {
            netShown = false
            o.removeLive(NET_ID)
        }
    }

    companion object {
        const val POMO_ID = "pomodoro"
        const val NET_ID = "netspeed"
    }
}
