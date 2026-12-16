package com.dhevv.island

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Membaca notifikasi dari SEMUA aplikasi + sesi media, lalu mengubahnya jadi isi island:
 *  - chat (WhatsApp, Telegram, IG, dll): foto pengirim, pesan terakhir, tombol aksi & balas langsung
 *  - panggilan masuk (tombol jawab/tolak dari aplikasinya) & panggilan berjalan (durasi)
 *  - timer / stopwatch / perekam (notifikasi dengan chronometer)
 *  - unduhan / upload / instalasi (notifikasi dengan progress bar)
 *  - musik & video (Spotify, YouTube, YT Music, dll) dengan progress & seek
 */
class IslandListener : NotificationListenerService() {

    private val main = Handler(Looper.getMainLooper())
    private val lastSeen = HashMap<String, String>()
    private val callStarts = HashMap<String, Long>()

    private companion object {
        val CALL_WORDS = listOf("panggilan", "memanggil", "berdering", "telepon", "calling", "ringing", "voice call", "video call", "incoming call", "ongoing call")
        val INCOMING_WORDS = listOf("masuk", "memanggil", "berdering", "incoming", "ringing", "calling")
        val ONGOING_WORDS = listOf("berlangsung", "sedang dalam", "ongoing", "in call", "tersambung", "connected")
        val MISSED_WORDS = listOf("tak terjawab", "tidak terjawab", "missed")
        val NAV_PKGS = listOf("com.google.android.apps.maps", "com.waze", "com.here.app", "com.sygic", "ru.yandex.yandexnavi", "com.mapbox", "com.petalmaps")
        val LIVE_PKGS = listOf(
            "com.gojek.", "com.gojek.app", "com.grabtaxi.passenger", "com.grab.", "com.shopee.id", "com.shopee.foody",
            "com.maxim", "sinet.startup.indriver", "com.tokopedia", "com.lazada", "com.traveloka", "com.mcdonalds",
            "com.anteraja", "com.jet.", "com.jnt", "com.sicepat",
        )
        val LIVE_WORDS = listOf(
            "driver", "pengemudi", "pesanan", "diantar", "dijemput", "menuju", "dalam perjalanan",
            "sedang disiapkan", "kurir", "paket", "on the way", "arriving",
        )
    }

    private var msm: MediaSessionManager? = null
    private var controllers: List<MediaController> = emptyList()
    /** Pemutar yang ditemukan lewat notifikasi musiknya (cadangan kalau daftar sesi sistem kosong / telat). */
    private val tokenControllers = HashMap<String, MediaController>()
    private var lastMediaLog = ""

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        bindControllers(list ?: emptyList())
    }

    private val mediaCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = publishMedia()
        override fun onMetadataChanged(metadata: MediaMetadata?) = publishMedia()
        override fun onSessionDestroyed() = publishMedia()
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onListenerConnected() {
        super.onListenerConnected()
        Island.listener = this
        Island.log("Akses notifikasi tersambung")
        val cn = ComponentName(this, IslandListener::class.java)
        try {
            val m = getSystemService(MediaSessionManager::class.java)
            msm = m
            m.addOnActiveSessionsChangedListener(sessionsListener, cn, main)
            bindControllers(m.getActiveSessions(cn))
        } catch (_: SecurityException) {
        }
        // tampilkan live activity yang sudah berjalan (timer, unduhan) saat island baru nyala
        try {
            activeNotifications?.forEach { handle(it, initial = true) }
        } catch (_: Exception) {
        }
    }

    /** Dipanggil saat island baru menyala: kirim ulang musik & live activity yang sudah berjalan. */
    fun refreshAll() {
        try {
            val m = msm ?: getSystemService(MediaSessionManager::class.java)
            bindControllers(m.getActiveSessions(ComponentName(this, IslandListener::class.java)))
        } catch (_: Exception) {
            publishMedia()
        }
        try {
            activeNotifications?.forEach { handle(it, initial = true) }
        } catch (_: Exception) {
        }
    }

    override fun onListenerDisconnected() {
        if (Island.listener === this) Island.listener = null
        for (mc in tokenControllers.values) {
            try {
                mc.unregisterCallback(mediaCallback)
            } catch (_: Exception) {
            }
        }
        tokenControllers.clear()
        try {
            msm?.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (_: Exception) {
        }
        bindControllers(emptyList())
        super.onListenerDisconnected()
    }

    // ------------------------------------------------------------------ notifikasi

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            handle(sbn, initial = false)
        } catch (_: Exception) {
            // satu notifikasi aneh tidak boleh bikin island berhenti
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        try {
            tokenControllers.remove(sbn.key)?.let {
                try {
                    it.unregisterCallback(mediaCallback)
                } catch (_: Exception) {
                }
                publishMedia()
            }
        } catch (_: Exception) {
        }
        lastSeen.remove(sbn.key)
        callStarts.remove(sbn.key)
        main.post { Island.overlay?.removeLive(sbn.key) }
    }

    private fun handle(sbn: StatusBarNotification, initial: Boolean) {
        val pkg = sbn.packageName
        if (pkg == packageName) return
        if (Prefs.excluded(this).contains(pkg)) return
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val ex = n.extras ?: return
        // musik/video ditangani lewat MediaSession (lebih lengkap). Token sesi dari notifikasinya dipakai
        // juga, supaya pemutar tetap terdeteksi walau daftar sesi dari sistem kosong atau terlambat.
        if (n.category == Notification.CATEGORY_TRANSPORT || ex.containsKey(Notification.EXTRA_MEDIA_SESSION)) {
            @Suppress("DEPRECATION")
            val token = try {
                ex.getParcelable<MediaSession.Token>(Notification.EXTRA_MEDIA_SESSION)
            } catch (_: Exception) {
                null
            }
            if (token != null && tokenControllers[sbn.key]?.sessionToken != token) {
                try {
                    tokenControllers.remove(sbn.key)?.unregisterCallback(mediaCallback)
                    val mc = MediaController(this, token)
                    mc.registerCallback(mediaCallback, main)
                    tokenControllers[sbn.key] = mc
                } catch (_: Exception) {
                }
            }
            publishMedia()
            return
        }

        val app = appInfo(ex, pkg)
        val appIcon = loadAppIcon(app, pkg)
        val appName = loadAppLabel(app, pkg)
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        val ongoing = n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE) != 0
        val chrono = ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) && n.`when` > 0L
        val open: (() -> Unit)? = n.contentIntent?.let { pi -> { sendPending(pi) } }

        // 1. panggilan (WhatsApp, Telegram, telepon biasa, dll.)
        val callType = ex.getInt("android.callType", 0) // CallStyle: 1 masuk, 2 berlangsung, 3 penyaringan
        val lower = "$title $text".lowercase()
        val missed = n.category == "missed_call" || MISSED_WORDS.any { lower.contains(it) }
        // alarm berbunyi: tampilkan dengan tombolnya (Tunda / Matikan)
        if (n.category == Notification.CATEGORY_ALARM && ongoing) {
            if (!initial) {
                note(sbn.key, "$appName · alarm berbunyi")
                post {
                    it.onIncomingCall(
                        IslandContent(
                            kind = Kind.NOTIFICATION, icon = appIcon, title = title.ifEmpty { "Alarm" },
                            text = text, key = sbn.key, actions = actions(n, appName), onOpen = open,
                        )
                    )
                }
            }
            return
        }
        val callish = n.category == Notification.CATEGORY_CALL || callType != 0 ||
            (ongoing && n.category != Notification.CATEGORY_ALARM &&
                (n.fullScreenIntent != null || CALL_WORDS.any { lower.contains(it) }))
        if (callish && !missed) {
            if (!Prefs.feature(this, Prefs.F_CALL)) return
            val who = title.ifEmpty { appName }
            val avatar = largeIcon(n)
            val incoming = callType == 1 || callType == 3 || (
                callType == 0 && (n.fullScreenIntent != null || INCOMING_WORDS.any { lower.contains(it) }) &&
                    ONGOING_WORDS.none { lower.contains(it) }
                )
            if (incoming) {
                note(sbn.key, "$appName · panggilan masuk → island terbuka")
                post {
                    it.onIncomingCall(
                        IslandContent(
                            kind = Kind.CALL, icon = avatar ?: appIcon, badge = if (avatar != null) appIcon else null,
                            title = who, text = text.ifEmpty { "Panggilan masuk · $appName" }, key = sbn.key,
                            accent = C_GREEN, actions = actions(n, who), onOpen = open,
                        )
                    )
                }
            } else {
                // durasi: pakai chronometer aplikasinya, atau hitung sendiri sejak pertama terlihat
                val start = if (chrono) n.`when` else callStarts.getOrPut(sbn.key) { System.currentTimeMillis() }
                note(sbn.key, "$appName · panggilan berlangsung → live di island")
                post {
                    it.dismissTemp(sbn.key)
                    it.onLive(
                        IslandContent(
                            kind = Kind.CALL, icon = avatar ?: appIcon, badge = if (avatar != null) appIcon else null,
                            title = who, text = text.ifEmpty { "Panggilan berlangsung" }, key = sbn.key + "#ongoing",
                            id = sbn.key, accent = C_GREEN, chronoBase = start, actions = actions(n, who),
                            expandOnStart = false, onOpen = open,
                        )
                    )
                }
            }
            return
        }

        // 2. navigasi (Google Maps, Waze, dll.)
        val isNav = ongoing && (n.category == "navigation" || NAV_PKGS.any { pkg.startsWith(it) })
        if (isNav) {
            if (!Prefs.feature(this, Prefs.F_NAV)) return
            note(sbn.key, "$appName · navigasi → live di island")
            val arrow = largeIcon(n)
            post {
                it.onLive(
                    IslandContent(
                        kind = Kind.NAV, icon = arrow ?: appIcon, title = title.ifEmpty { appName }, text = text,
                        key = sbn.key, accent = C_BLUE, expandOnStart = !initial, onOpen = open,
                    )
                )
            }
            return
        }

        // 2b. timer / stopwatch / perekam
        if (ongoing && chrono) {
            if (!Prefs.feature(this, Prefs.F_TIMER)) return
            note(sbn.key, "$appName · timer/stopwatch → live di island")
            val countDown = ex.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)
            post {
                it.onLive(
                    IslandContent(
                        kind = Kind.TIMER, icon = appIcon, title = title.ifEmpty { appName },
                        text = text, key = sbn.key, accent = C_ORANGE, chronoBase = n.`when`,
                        countDown = countDown, actions = actions(n, appName),
                        expandOnStart = !initial, onOpen = open,
                    )
                )
            }
            return
        }

        val max = ex.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
        val prog = ex.getInt(Notification.EXTRA_PROGRESS, 0)
        val indeterminate = ex.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)

        // 2c. status ojol / pesanan / paket (Gojek, Grab, ShopeeFood, Maxim, dll.)
        val isLive = ongoing && (LIVE_PKGS.any { pkg.startsWith(it) } || LIVE_WORDS.any { lower.contains(it) })
        if (isLive) {
            if (!Prefs.feature(this, Prefs.F_LIVE)) return
            note(sbn.key, "$appName · status pesanan → live di island")
            val avatar = largeIcon(n)
            post {
                it.onLive(
                    IslandContent(
                        kind = Kind.LIVE, icon = avatar ?: appIcon, badge = if (avatar != null) appIcon else null,
                        title = title.ifEmpty { appName }, text = text, key = sbn.key, accent = C_GREEN,
                        progress = if (max > 0 && !indeterminate) prog.toFloat() / max else -1f,
                        actions = actions(n, appName), expandOnStart = !initial, onOpen = open,
                    )
                )
            }
            return
        }

        // 3. unduhan / upload / instalasi
        if (max > 0 && !indeterminate) {
            if (!Prefs.feature(this, Prefs.F_PROGRESS)) return
            note(sbn.key, "$appName · progres → live di island")
            if (prog >= max) {
                post { it.removeLive(sbn.key) }
                return
            }
            val pct = prog * 100 / max
            post {
                it.onLive(
                    IslandContent(
                        kind = Kind.PROGRESS, icon = appIcon, title = title.ifEmpty { appName },
                        text = if (text.isEmpty()) "$pct%" else "$pct%  ·  $text", key = sbn.key,
                        accent = C_BLUE, progress = prog.toFloat() / max, actions = actions(n, appName),
                        expandOnStart = !initial, onOpen = open,
                    )
                )
            }
            return
        }

        // ongoing lain (mis. timer yang di-pause) -> lepas live activity kalau ada
        if (ongoing) {
            note(sbn.key, "$appName · notifikasi tetap (ongoing) → diabaikan")
            post { it.removeLive(sbn.key) }
            return
        }
        if (initial) return

        // 4. notifikasi biasa
        if (!Prefs.bool(this, Prefs.SHOW_SILENT)) {
            val r = Ranking()
            if (currentRanking?.getRanking(sbn.key, r) == true &&
                r.importance < NotificationManager.IMPORTANCE_DEFAULT
            ) {
                note(sbn.key, "$appName · notifikasi senyap → dilewati")
                return
            }
        }

        val msg = lastMessage(ex)
        val isGroup = ex.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
        val convTitle = ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
        var showTitle = title
        var showText = text
        if (msg != null) {
            val (sender, body) = msg
            if (isGroup) {
                showTitle = convTitle ?: title
                showText = if (sender != null) "$sender: $body" else body
            } else {
                showTitle = sender ?: title
                showText = body
            }
        }
        if (showTitle.isEmpty()) showTitle = appName
        if (showTitle.isEmpty() && showText.isEmpty()) return
        if (Prefs.bool(this, Prefs.HIDE_CONTENT)) showText = "Pesan baru dari $appName"

        // buang notifikasi yang sama persis (aplikasi sering re-post)
        val sig = "$showTitle|$showText"
        if (lastSeen[sbn.key] == sig) return
        if (lastSeen.size > 200) lastSeen.clear()
        lastSeen[sbn.key] = sig

        val avatar = largeIcon(n)
        Island.log("$appName · notifikasi → island terbuka")
        post {
            it.onNotification(
                IslandContent(
                    kind = Kind.NOTIFICATION,
                    icon = avatar ?: appIcon,
                    badge = if (avatar != null) appIcon else null,
                    title = showTitle,
                    text = showText,
                    key = sbn.key,
                    actions = actions(n, showTitle),
                    onOpen = open,
                )
            )
        }
    }

    private val lastNote = HashMap<String, String>()

    /** Catat ke Diagnostik, sekali per keputusan per notifikasi (update progres tidak memenuhi log). */
    private fun note(key: String, msg: String) {
        if (lastNote[key] == msg) return
        if (lastNote.size > 200) lastNote.clear()
        lastNote[key] = msg
        Island.log(msg)
    }

    private fun post(block: (IslandOverlay) -> Unit) {
        main.post { Island.overlay?.let(block) }
    }

    /** Tombol aksi bawaan notifikasi (maks 3). Aksi dengan kolom teks = balas langsung. */
    private fun actions(n: Notification, to: String): List<IslandAction> {
        val list = ArrayList<IslandAction>()
        val acts = n.actions ?: return list
        for (a in acts) {
            val pi = a.actionIntent ?: continue
            val label = a.title?.toString()?.trim().orEmpty()
            if (label.isEmpty()) continue
            val inputs = a.remoteInputs?.filter { it.allowFreeFormInput }?.toTypedArray() ?: emptyArray()
            list.add(IslandAction(label) {
                if (inputs.isNotEmpty()) openReply(to, pi, inputs) else sendPending(pi)
            })
            if (list.size == 3) break
        }
        return list
    }

    private fun openReply(to: String, pi: PendingIntent, inputs: Array<RemoteInput>) {
        Island.pendingReply = PendingReply(to, pi, inputs)
        try {
            startActivity(
                Intent(this, ReplyActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun lastMessage(ex: Bundle): Pair<String?, String>? {
        val arr = ex.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return null
        val b = arr.lastOrNull() as? Bundle ?: return null
        val body = b.getCharSequence("text")?.toString()?.trim()
        if (body.isNullOrEmpty()) return null
        var sender = b.getCharSequence("sender")?.toString()
        if (sender == null && Build.VERSION.SDK_INT >= 28) {
            sender = b.getParcelable<Person>("sender_person")?.name?.toString()
        }
        return sender to body
    }

    private fun largeIcon(n: Notification): Drawable? = try {
        n.getLargeIcon()?.loadDrawable(this)
    } catch (_: Exception) {
        null
    }

    // ------------------------------------------------------------------ media

    private fun bindControllers(list: List<MediaController>) {
        for (c in controllers) {
            try {
                c.unregisterCallback(mediaCallback)
            } catch (_: Exception) {
            }
        }
        controllers = list
        for (c in list) c.registerCallback(mediaCallback, main)
        publishMedia()
    }

    private fun publishMedia() {
        if (!Prefs.feature(this, Prefs.F_MEDIA)) {
            Island.overlay?.onMedia(null)
            return
        }
        // gabungkan sesi dari sistem + sesi dari notifikasi musik (tanpa duplikat)
        val all = ArrayList<MediaController>(controllers)
        for (mc in tokenControllers.values) {
            if (all.none { it.sessionToken == mc.sessionToken }) all.add(mc)
        }
        val excluded = Prefs.excluded(this)
        val usable = all.filter { it.packageName !in excluded }
        val c = usable.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: usable.firstOrNull { it.playbackState?.state == PlaybackState.STATE_BUFFERING }
            ?: usable.firstOrNull()
        if (c == null) {
            mediaLog(if (all.isEmpty()) "tidak ada pemutar aktif" else "pemutar ada tapi aplikasinya dimatikan di daftar aplikasi")
            Island.overlay?.onMedia(null)
            return
        }
        val ps = c.playbackState
        val st = ps?.state ?: PlaybackState.STATE_NONE
        val md = c.metadata
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: ""
        val app = loadAppLabel(null, c.packageName)
        if (title == null || st == PlaybackState.STATE_NONE || st == PlaybackState.STATE_STOPPED ||
            st == PlaybackState.STATE_ERROR
        ) {
            mediaLog("$app · ${stateName(st)}" + if (title == null) " · tanpa judul" else "")
            Island.overlay?.onMedia(null)
            return
        }
        val playing = st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING
        mediaLog("$app · ${stateName(st)} · $title" + if (Island.overlay == null) " · island belum aktif" else "")
        val art = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        rememberMedia(c.packageName, title, artist, art)
        val icon: Drawable? = if (art != null) BitmapDrawable(resources, art) else loadAppIcon(null, c.packageName)
        val dur = md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: -1L
        val tc = c.transportControls

        val content = IslandContent(
            kind = Kind.MEDIA,
            icon = icon,
            title = title,
            text = artist,
            key = "$title|$artist",
            id = IslandOverlay.MEDIA_ID,
            playing = playing,
            mediaPos = ps?.position ?: -1L,
            mediaDur = if (dur > 0L) dur else -1L,
            mediaSpeed = ps?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
            mediaPosAt = ps?.lastPositionUpdateTime ?: 0L,
            expandOnStart = playing,
            onOpen = {
                val pi = c.sessionActivity
                if (pi != null) {
                    sendPending(pi)
                } else {
                    packageManager.getLaunchIntentForPackage(c.packageName)?.let {
                        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        try {
                            startActivity(it)
                        } catch (_: Exception) {
                        }
                    }
                }
            },
            onPrev = { tc.skipToPrevious() },
            onToggle = { if (playing) tc.pause() else tc.play() },
            onNext = { tc.skipToNext() },
            onSeek = { tc.seekTo(it) },
            onLike = {
                val words = listOf("like", "love", "heart", "favorite", "favourite", "thumb", "suka", "save")
                val ca = c.playbackState?.customActions?.firstOrNull { act ->
                    val s = (act.action + " " + act.name).lowercase()
                    words.any { s.contains(it) }
                }
                if (ca != null) {
                    tc.sendCustomAction(ca, null)
                    true
                } else {
                    false
                }
            },
        )
        Island.overlay?.onMedia(content)
    }

    private fun stateName(st: Int): String = when (st) {
        PlaybackState.STATE_PLAYING -> "diputar"
        PlaybackState.STATE_PAUSED -> "dijeda"
        PlaybackState.STATE_BUFFERING -> "memuat"
        PlaybackState.STATE_STOPPED -> "berhenti"
        PlaybackState.STATE_NONE -> "tanpa status"
        PlaybackState.STATE_ERROR -> "error"
        else -> "status $st"
    }

    /** Catat status musik ke Diagnostik (hanya saat berubah). */
    private fun mediaLog(s: String) {
        Island.mediaStatus = s
        if (s == lastMediaLog) return
        lastMediaLog = s
        Island.log("Musik: $s")
    }

    /** Simpan lagu terakhir (gambar dikecilkan) untuk tombol "lanjutkan" di panel. */
    private fun rememberMedia(pkg: String, title: String, artist: String, art: Bitmap?) {
        val last = Island.lastMedia
        if (last != null && last.pkg == pkg && last.title == title && last.artist == artist) return
        val small = try {
            if (art == null) null
            else if (art.width <= 160) art
            else Bitmap.createScaledBitmap(art, 160, (160f * art.height / art.width).toInt().coerceAtLeast(1), true)
        } catch (_: Exception) {
            null
        }
        Island.lastMedia = LastMedia(pkg, title, artist, small)
    }

    // ------------------------------------------------------------------ util

    private fun sendPending(pi: PendingIntent) {
        try {
            val opts = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= 34) {
                opts.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            }
            pi.send(this, 0, null, null, null, null, opts.toBundle())
        } catch (_: Exception) {
        }
    }

    /** Info aplikasi pengirim, dibawa di dalam notifikasinya (tidak perlu izin lihat semua aplikasi). */
    @Suppress("DEPRECATION")
    private fun appInfo(ex: Bundle, pkg: String): ApplicationInfo? {
        val fromExtras = try {
            ex.getParcelable<ApplicationInfo>("android.appInfo")
        } catch (_: Exception) {
            null
        }
        if (fromExtras != null) return fromExtras
        return try {
            packageManager.getApplicationInfo(pkg, 0)
        } catch (_: Exception) {
            null
        }
    }

    private fun loadAppIcon(ai: ApplicationInfo?, pkg: String): Drawable? = try {
        if (ai != null) packageManager.getApplicationIcon(ai) else packageManager.getApplicationIcon(pkg)
    } catch (_: Exception) {
        null
    }

    private fun loadAppLabel(ai: ApplicationInfo?, pkg: String): String = try {
        val info = ai ?: packageManager.getApplicationInfo(pkg, 0)
        packageManager.getApplicationLabel(info).toString()
    } catch (_: Exception) {
        pkg
    }
}
