package io.github.theosmanyildirim.tuzion.wallpaper

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import io.github.theosmanyildirim.tuzion.graphics.PhotoScene

internal data class Selection(
    val uri: Uri?,
    val video: Boolean,
    val start: Float,
    val end: Float,
    val y: Float,
    val fps: Int,
    val effects: PhotoScene = PhotoScene(),
    val regionToken: RegionToken? = null
)

internal class WallpaperSelection(private val context: Context, preview: Boolean) {
    val preferences: SharedPreferences =
        context.getSharedPreferences("tuzion_selection_v1", Context.MODE_PRIVATE)
    private val prefix = if (preview) "draft_" else "active_"

    fun relevant(key: String?): Boolean = key == null || key.startsWith(prefix)

    fun read(): Selection {
        val values = preferences.all
        fun get(field: String): Any? = values[prefix + field]
        fun float(field: String): Float = anchor((get(field) as? Float) ?: .5f)
        val kind = get("kind") as? String
        val candidate = (get("uri") as? String)?.let(Uri::parse)
        val uri = candidate?.takeIf {
            kind in setOf("photo", "video") && it.scheme == "content" &&
                !it.authority.isNullOrBlank() && runCatching {
                    context.contentResolver.persistedUriPermissions.any { grant ->
                        grant.isReadPermission && grant.uri == it
                    }
                }.getOrDefault(false)
        }
        return Selection(uri, kind == "video", float("start_x"), float("end_x"),
            float("anchor_y"), sanitizeFps(get("fps")),
            if (kind == "photo") readEffects(::get) else PhotoScene(),
            readRegionToken(kind == "photo", get("region_snapshot")))
    }
}
