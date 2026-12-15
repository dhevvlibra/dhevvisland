package com.dhevv.island

import android.graphics.Bitmap
import android.graphics.drawable.Drawable

enum class Kind { NOTIFICATION, MEDIA, CHARGING }

/** Isi yang ditampilkan island. [key] dipakai untuk membedakan "konten baru" vs "update konten yang sama". */
class IslandContent(
    val kind: Kind,
    val icon: Drawable?,
    val title: String,
    val text: String,
    val key: String = "",
    val playing: Boolean = false,
    val progress: Float = 0f,
    val onOpen: (() -> Unit)? = null,
    val onPrev: (() -> Unit)? = null,
    val onToggle: (() -> Unit)? = null,
    val onNext: (() -> Unit)? = null,
) {
    // Ikon dirender SEKALI jadi bitmap bulat, supaya tiap frame cukup drawBitmap (murah).
    internal var prepared = false
    internal var iconSmall: Bitmap? = null
    internal var iconBig: Bitmap? = null
}

/** Titik temu antara host overlay, listener notifikasi, dan layar pengaturan (satu proses, main thread). */
object Island {
    var overlay: IslandOverlay? = null
    var a11yActive = false
}
