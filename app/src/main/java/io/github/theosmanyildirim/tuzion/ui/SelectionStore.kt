package io.github.theosmanyildirim.tuzion.ui

import android.content.Context
import io.github.theosmanyildirim.tuzion.regional.RegionProject
import io.github.theosmanyildirim.tuzion.regional.RegionStore
import io.github.theosmanyildirim.tuzion.regional.RegionSnapshotRef
import io.github.theosmanyildirim.tuzion.wallpaper.pageAnchors
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class LocalItem(
    val uri: String, val name: String, val kind: String,
    val start: Float = .5f, val end: Float = .5f, val y: Float = .5f, val fps: Int = 30,
    val effects: PhotoEffects = PhotoEffects(),
    val regionSnapshot: String? = null
) {
    fun normalized(): LocalItem {
        val (left, right) = pageAnchors(start, end)
        return copy(start = left, end = right, y = anchor(y),
            fps = fps.takeIf { it in listOf(15, 30, 60) } ?: 30,
            effects = if (kind == "photo") effects.normalized() else PhotoEffects(),
            regionSnapshot = if (kind == "photo") regionSnapshot else null)
    }
    companion object {
        fun anchor(v: Float) = if (v.isFinite()) v.coerceIn(0f, 1f) else .5f
    }
}
internal enum class ImportFailure { INVALID, PERMISSION, UNREADABLE, CAPACITY }
internal sealed interface ImportResult {
    data class Success(val item: LocalItem) : ImportResult
    data class Error(val failure: ImportFailure) : ImportResult
}
internal class SelectionStore(context: Context) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val selection = app.getSharedPreferences("tuzion_selection_v1", Context.MODE_PRIVATE)
    private val library = app.getSharedPreferences("tuzion_library_v1", Context.MODE_PRIVATE)
    private val decodeLock = Mutex()
    private val thumbnails = object : android.util.LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    fun invalidateThumbnail(uri: String) { thumbnails.remove(uri) }
    suspend fun thumbnail(item: LocalItem): Bitmap? {
        thumbnails.get(item.uri)?.let { return it }
        return preview(item, 320)?.also { thumbnails.put(item.uri, it) }
    }
    private val regions = RegionStore(app.filesDir)
    private val limit = 100

    fun list(): List<LocalItem> = try {
        val array = JSONArray(library.getString("items", "[]"))
        (0 until minOf(array.length(), limit)).mapNotNull { i ->
            val v = array.optJSONObject(i) ?: return@mapNotNull null
            val uri = v.optString("uri")
            val kind = v.optString("kind")
            if (Uri.parse(uri).scheme != "content" || kind !in listOf("photo", "video")) null
            else LocalItem(uri, v.optString("name"), kind, v.optDouble("start", .5).toFloat(),
                v.optDouble("end", .5).toFloat(), v.optDouble("y", .5).toFloat(),
                v.optInt("fps", 30), PhotoEffects.read { key -> v.opt(key) },
                readRegionToken(v.opt("region_snapshot").takeUnless { it == JSONObject.NULL })).normalized()
        }.distinctBy { it.uri }.map { item ->
            // A persisted draft is the latest selected photo snapshot; legacy preferences
            // without effect keys leave the library record intact.
            val prefs = selection.all
            if (item.kind == "photo" && prefs["draft_uri"] == item.uri && prefs["draft_kind"] == "photo") {
                item.copy(effects = if (PhotoEffects().values("draft_").keys.any { it in prefs })
                    PhotoEffects.read("draft_") { prefs[it] } else item.effects,
                    // Library record is written first; do not replace its newer
                    // immutable token with an older draft pointer after interruption.
                    regionSnapshot = item.regionSnapshot ?: readRegionToken(prefs["draft_region_snapshot"]))
            } else item
        }
    } catch (_: Exception) { emptyList() }

    fun draftUri(): String? = selection.getString("draft_uri", null)
    fun activeUri(): String? = selection.getString("active_uri", null)
    fun activeMatches(item: LocalItem): Boolean {
        val n = item.normalized()
        val prefs = selection.all
        return try {
            activeUri() == n.uri && selection.getString("active_kind", null) == n.kind &&
                selection.getFloat("active_start_x", .5f) == n.start &&
                selection.getFloat("active_end_x", .5f) == n.end &&
                selection.getFloat("active_anchor_y", .5f) == n.y &&
                selection.getInt("active_fps", 30) == n.fps &&
                (n.kind != "photo" || (PhotoEffects.read("active_") { prefs[it] } == n.effects &&
                    readRegionToken(prefs["active_region_snapshot"]) == n.regionSnapshot))
        } catch (_: ClassCastException) { false }
    }
    fun theme(): String = library.getString("theme", "system") ?: "system"
    fun setTheme(value: String) { library.edit().putString("theme", value).apply() }

    private fun writeList(items: List<LocalItem>) {
        val array = JSONArray()
        items.take(limit).forEach { raw ->
            val item = raw.normalized()
            val record = JSONObject().put("uri", item.uri).put("name", item.name).put("kind", item.kind)
                .put("start", item.start.toDouble()).put("end", item.end.toDouble())
                .put("y", item.y.toDouble()).put("fps", item.fps)
            item.effects.values().forEach { (key, value) -> record.put(key, value) }
            item.regionSnapshot?.let { record.put("region_snapshot", it) }
            array.put(record)
        }
        library.edit().putString("items", array.toString()).apply()
    }
    private fun editor(prefix: String, raw: LocalItem): android.content.SharedPreferences.Editor {
        val item = raw.normalized()
        return selection.edit().putString(prefix + "uri", item.uri)
            .putString(prefix + "kind", item.kind).putFloat(prefix + "start_x", item.start)
            .putFloat(prefix + "end_x", item.end).putFloat(prefix + "anchor_y", item.y)
            .putInt(prefix + "fps", item.fps).apply {
                if (item.regionSnapshot == null) remove(prefix + "region_snapshot")
                else putString(prefix + "region_snapshot", item.regionSnapshot)
                item.effects.values(prefix).forEach { (key, value) -> putFloat(key, value) }
            }
    }
    fun saveDraft(item: LocalItem, items: List<LocalItem>) {
        writeList(items)
        editor("draft_", item).apply()
    }
    /** Only the library/selection token is canonical; no second active pointer. */
    suspend fun loadRegion(item: LocalItem, width: Int, height: Int): RegionProject =
        withContext(Dispatchers.IO) {
            require(item.kind == "photo")
            val project = item.regionSnapshot?.let {
                regions.loadSnapshot(item.uri, RegionSnapshotRef.parse(it))
            } ?: RegionProject(item.uri, width, height)
            require(regionMatches(project, item.uri, width, height)) { "Regional source mismatch" }
            project
        }

    suspend fun prepareRegion(project: RegionProject): String = withContext(Dispatchers.IO) {
        // Immutable files first; no auxiliary draft or active pointer can race the UI.
        regions.prepareActive(project).token
    }

    private fun validRegionForApply(item: LocalItem): Boolean =
        validateRegionForApply(regions, item)

    private fun persisted(uri: Uri): Boolean =
        resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }

    suspend fun importItem(uri: Uri, flags: Int, existing: List<LocalItem>): ImportResult =
        withContext(Dispatchers.IO) {
            if (uri.scheme != "content") return@withContext ImportResult.Error(ImportFailure.INVALID)
            if (existing.size >= limit && existing.none { it.uri == uri.toString() })
                return@withContext ImportResult.Error(ImportFailure.CAPACITY)
            try {
                val type = resolver.getType(uri).orEmpty()
                val kind = when {
                    type.startsWith("image/") -> "photo"
                    type.startsWith("video/") -> "video"
                    else -> return@withContext ImportResult.Error(ImportFailure.INVALID)
                }
                if (!persisted(uri)) {
                    if (flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0)
                        return@withContext ImportResult.Error(ImportFailure.PERMISSION)
                    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                if (!persisted(uri)) return@withContext ImportResult.Error(ImportFailure.PERMISSION)
                resolver.openFileDescriptor(uri, "r")?.use { }
                    ?: return@withContext ImportResult.Error(ImportFailure.UNREADABLE)
                val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                    .orEmpty().take(160)
                val previous = existing.firstOrNull { it.uri == uri.toString() }
                ImportResult.Success(previous?.copy(name = name, kind = kind)
                    ?: LocalItem(uri.toString(), name, kind))
            } catch (e: CancellationException) { throw e }
            catch (_: SecurityException) { ImportResult.Error(ImportFailure.PERMISSION) }
            catch (_: Exception) { ImportResult.Error(ImportFailure.UNREADABLE) }
        }

    /** Called after explicit direct apply or confirmed Android installation, never on cancellation. */
    suspend fun canRead(item: LocalItem): Boolean = withContext(Dispatchers.IO) {
        try {
            val uri = Uri.parse(item.uri)
            persisted(uri) && resolver.openFileDescriptor(uri, "r")?.use { true } == true &&
                validRegionForApply(item)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { false }
    }

    suspend fun saveActive(item: LocalItem): Boolean = withContext(Dispatchers.IO) {
        try {
            val uri = Uri.parse(item.uri)
            if (!persisted(uri) || !validRegionForApply(item)) return@withContext false
            resolver.openFileDescriptor(uri, "r")?.use { }
                ?: return@withContext false
            // Same editor transaction commits URI, crop, color, FPS and immutable regional token.
            editor("active_", item).commit()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { false }
    }

    /** One decoder at a time; only selected item decoded, never full-size photos or video playback. */
    suspend fun preview(item: LocalItem, maxEdge: Int = 1200): Bitmap? = withContext(Dispatchers.IO) {
        decodeLock.withLock {
            try {
                val uri = Uri.parse(item.uri)
                if (!persisted(uri)) return@withLock null
                if (item.kind == "photo") {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                        val w = info.size.width.coerceAtLeast(1)
                        val h = info.size.height.coerceAtLeast(1)
                        val scale = minOf(1f, maxEdge.coerceIn(1, 1200).toFloat() / maxOf(w, h))
                        decoder.setTargetSize((w * scale).roundToInt().coerceAtLeast(1),
                            (h * scale).roundToInt().coerceAtLeast(1))
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                } else {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(app, uri)
                        val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()?.coerceAtLeast(1) ?: 768
                        val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()?.coerceAtLeast(1) ?: 768
                        val scale = minOf(1f, maxEdge.coerceIn(1, 768).toFloat() / maxOf(w, h))
                        retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            (w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
                    } finally { retriever.release() }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        }
    }
}
