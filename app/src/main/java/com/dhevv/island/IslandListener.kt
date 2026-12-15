package com.dhevv.island

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Mendengarkan notifikasi + sesi media (Spotify, YouTube Music, dll) dan meneruskannya ke island.
 * Butuh izin "Akses notifikasi" dari pengguna.
 */
class IslandListener : NotificationListenerService() {

    private val main = Handler(Looper.getMainLooper())
    private val lastSeen = HashMap<String, String>()

    private var msm: MediaSessionManager? = null
    private var controllers: List<MediaController> = emptyList()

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
        val cn = ComponentName(this, IslandListener::class.java)
        try {
            val m = getSystemService(MediaSessionManager::class.java)
            msm = m
            m.addOnActiveSessionsChangedListener(sessionsListener, cn, main)
            bindControllers(m.getActiveSessions(cn))
        } catch (_: SecurityException) {
        }
    }

    override fun onListenerDisconnected() {
        try {
            msm?.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (_: Exception) {
        }
        bindControllers(emptyList())
        super.onListenerDisconnected()
    }

    // ------------------------------------------------------------------ notifikasi

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        if (n.category == Notification.CATEGORY_TRANSPORT) return
        if (n.category == Notification.CATEGORY_PROGRESS) return

        val extras = n.extras
        var title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return
        if (title.isEmpty()) title = appLabel(sbn.packageName)

        // buang notifikasi yang sama persis (aplikasi sering re-post)
        val sig = "$title|$text"
        if (lastSeen[sbn.key] == sig) return
        if (lastSeen.size > 100) lastSeen.clear()
        lastSeen[sbn.key] = sig

        val content = IslandContent(
            kind = Kind.NOTIFICATION,
            icon = appIcon(sbn.packageName),
            title = title,
            text = text,
            key = sbn.key,
            onOpen = { n.contentIntent?.let { sendPending(it) } },
        )
        main.post { Island.overlay?.onNotification(content) }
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
        val c = controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: controllers.firstOrNull()
        if (c == null) {
            Island.overlay?.onMedia(null)
            return
        }
        val st = c.playbackState?.state ?: PlaybackState.STATE_NONE
        val md = c.metadata
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: ""
        if (title == null || st == PlaybackState.STATE_NONE || st == PlaybackState.STATE_STOPPED) {
            Island.overlay?.onMedia(null)
            return
        }
        val playing = st == PlaybackState.STATE_PLAYING
        val art = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val icon: Drawable? = if (art != null) BitmapDrawable(resources, art) else appIcon(c.packageName)

        val content = IslandContent(
            kind = Kind.MEDIA,
            icon = icon,
            title = title,
            text = artist,
            key = "$title|$artist",
            playing = playing,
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
            onPrev = { c.transportControls.skipToPrevious() },
            onToggle = { if (playing) c.transportControls.pause() else c.transportControls.play() },
            onNext = { c.transportControls.skipToNext() },
        )
        Island.overlay?.onMedia(content)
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

    private fun appIcon(pkg: String): Drawable? = try {
        packageManager.getApplicationIcon(pkg)
    } catch (_: Exception) {
        null
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) {
        pkg
    }
}
