package io.github.theosmanyildirim.tuzion.wallpaper

import io.github.theosmanyildirim.tuzion.graphics.PhotoScene
import io.github.theosmanyildirim.tuzion.regional.RegionRenderInput
import io.github.theosmanyildirim.tuzion.regional.RegionSnapshotRef
import io.github.theosmanyildirim.tuzion.regional.RegionStore
import io.github.theosmanyildirim.tuzion.regional.toRenderInput
import kotlin.math.abs

/** Absent and corrupt are intentionally distinct. Never substitute draft or unrelated snapshots. */
internal sealed interface RegionToken {
    data class Stored(val value: String) : RegionToken
    data object Invalid : RegionToken
}
internal fun readRegionToken(photo: Boolean, value: Any?): RegionToken? = when {
    !photo || value == null -> null
    value is String && value.length == 101 -> RegionToken.Stored(value)
    else -> RegionToken.Invalid
}

internal data class RegionLoadKey(val sourceId: String, val token: RegionToken)
internal data class LoadedRegion(val width: Int, val height: Int, val input: RegionRenderInput) {
    fun matchesPhoto(width: Int, height: Int): Boolean =
        matchingAspect(this.width, this.height, width, height)
}

/** Decoded preview and wallpaper may have different scale, not different orientation/aspect.
 * Permit one pixel of rounding in either axis, using the smaller image as the reference.
 */
internal fun matchingAspect(w: Int, h: Int, otherW: Int, otherH: Int): Boolean {
    if (minOf(w, h, otherW, otherH) <= 0) return false
    val (a, b, c, d) = if (maxOf(w,h) <= maxOf(otherW,otherH))
        intArrayOf(w,h,otherW,otherH) else intArrayOf(otherW,otherH,w,h)
    return abs(a.toDouble() * d / c - b) <= 1.0 ||
        abs(b.toDouble() * c / d - a) <= 1.0
}

/** Worker only. The store verifies token digest, source hash, mask revisions and file contents. */
internal fun loadRegion(store: RegionStore, key: RegionLoadKey): LoadedRegion {
    val token = key.token as? RegionToken.Stored ?: error("Invalid regional snapshot token")
    val project = store.loadSnapshot(key.sourceId, RegionSnapshotRef.parse(token.value))
    require(project.sourceId == key.sourceId) { "Regional source mismatch" }
    val input = project.toRenderInput()
    return LoadedRegion(project.sourceWidth, project.sourceHeight, input)
}

/** Separate photo and mask revisions. A source/legacy mask upload invalidates all regional masks,
 * even if the source-specific mask key itself has not changed.
 */
internal class RegionalUploadState {
    private var key: RegionRenderInput.LayerMaskKey? = null
    private var revision = 0L
    fun needsUpload(next: RegionRenderInput.LayerMaskKey, photoUploaded: Boolean): Boolean =
        photoUploaded || key != next
    fun retained(next: RegionRenderInput.LayerMaskKey, photoUploaded: Boolean): Set<String> {
        val previous = key
        if (photoUploaded || previous == null || previous.sourceId != next.sourceId) return emptySet()
        return next.revisions.filter { (id, revision) -> previous.revisions[id] == revision }.keys
    }
    fun nextRevision(): Long = ++revision
    fun uploaded(next: RegionRenderInput.LayerMaskKey) { key = next }
}

internal fun requiresGpu(scene: PhotoScene, regional: RegionRenderInput, regionValid: Boolean): Boolean =
    regionValid && (!scene.effectsIdentity || regional.animationActive)

internal fun acceptRegionResult(gate: RenderGate, epoch: Long, token: Long, currentToken: Long,
                                pending: RegionLoadKey?, result: RegionLoadKey): Boolean =
    gate.accepts(epoch) && token == currentToken && pending == result
