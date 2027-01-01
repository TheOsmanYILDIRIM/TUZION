package io.github.theosmanyildirim.tuzion.graphics

import io.github.theosmanyildirim.tuzion.regional.RegionRenderInput

/** Pure preview policy; injected monotonic time, no Android objects or hidden polling. */
internal data class PreviewGate(
    val attached: Boolean,
    val visible: Boolean,
    val started: Boolean,
    val interactive: Boolean,
    val surfaceReady: Boolean,
    val disposed: Boolean = false,
) {
    val open: Boolean get() = attached && visible && started && interactive && surfaceReady && !disposed
}

internal fun previewScene(scene: PhotoScene): PhotoScene {
    val crop = scene.crop
    val left = minOf(crop.horizontalStart, crop.horizontalEnd)
    val right = maxOf(crop.horizontalStart, crop.horizontalEnd)
    return scene.copy(crop = crop.copy(horizontalStart = left, horizontalEnd = right, fixedHorizontalAnchor = left))
}

internal fun previewFps(fps: Int): Int = when (fps) { 15, 30, 60 -> fps; else -> 30 }
internal fun previewFramePeriodMs(fps: Int): Long = (1000L + previewFps(fps) - 1) / previewFps(fps)
internal fun previewMotion(scene: PhotoScene, regionalAnimationActive: Boolean = false): Boolean =
    regionalAnimationActive

internal fun previewAccepts(serial: Long, latestSerial: Long, visible: Boolean, disposed: Boolean): Boolean =
    serial == latestSerial && visible && !disposed

/** Never compare RegionMask byte arrays during a Compose update or frame. Revisions are immutable. */
internal fun previewSameInput(
    oldPhoto: Any, oldScene: PhotoScene, oldFps: Int, oldRegional: RegionRenderInput,
    photo: Any, scene: PhotoScene, fps: Int, regional: RegionRenderInput,
): Boolean = oldPhoto === photo && oldScene == scene && oldFps == fps &&
    oldRegional.maskKey == regional.maskKey && oldRegional.scene == regional.scene &&
    oldRegional.overflowIds == regional.overflowIds &&
    oldRegional.layerMaskKey == regional.layerMaskKey && oldRegional.layerScenes == regional.layerScenes

/** Worker-only cache of successful GPU operations; invalidated by every source upload/detach. */
internal class PreviewRegionalCache {
    private var key: RegionRenderInput.MaskKey? = null
    private var scene: RegionalScene? = null

    fun needsMasks(next: RegionRenderInput.MaskKey): Boolean = key != next
    fun needsScene(next: RegionalScene): Boolean = scene != next
    fun markMasks(next: RegionRenderInput.MaskKey) { key = next }
    fun markScene(next: RegionalScene) { scene = next }
    private var layerKey: RegionRenderInput.LayerMaskKey? = null
    private var layerScene: List<RegionalLayerScene>? = null
    fun needsLayerMasks(next: RegionRenderInput.LayerMaskKey): Boolean = layerKey != next
    fun needsLayerScene(next: List<RegionalLayerScene>): Boolean = layerScene != next
    fun retainedLayers(next: RegionRenderInput.LayerMaskKey): Set<String> {
        val previous = layerKey ?: return emptySet()
        if (previous.sourceId != next.sourceId) return emptySet()
        return next.revisions.filter { (id, revision) -> previous.revisions[id] == revision }.keys
    }
    fun markLayerMasks(next: RegionRenderInput.LayerMaskKey) { layerKey = next }
    fun markLayerScene(next: List<RegionalLayerScene>) {
        layerScene = next
        // submitRegionalLayers deletes removed/type-changed GPU masks immediately,
        // even if a subsequent epoch change cancels bitmap upload. Never retain
        // a mask that was deleted by an interrupted scene transition.
        val types = next.associate { it.id to (it.motion != null) }
        layerKey = layerKey?.let { previous ->
            previous.copy(revisions = previous.revisions.filter { (id, revision) ->
                types[id] == revision.motion
            })
        }
    }
    fun invalidate() { key = null; scene = null; layerKey = null; layerScene = null }
}

/** At most three resize retries after the initial false draw; never catch up with bursts. */
internal fun previewNextDelay(
    gateOpen: Boolean,
    motion: Boolean,
    presented: Boolean,
    missed: Int,
    fps: Int,
    elapsedMs: Long,
): Long? {
    if (!gateOpen) return null
    if (!presented) return if (missed < 3) 34L else null
    if (!motion) return null
    return (previewFramePeriodMs(fps) - elapsedMs.coerceAtLeast(0)).coerceAtLeast(0)
}

/** Called at every gate/play transition (not only on a draw), under host lock. */
internal fun previewClockRunning(visible: Boolean, disposed: Boolean, surfaceReady: Boolean, playing: Boolean): Boolean =
    visible && !disposed && surfaceReady && playing

/** Nanoseconds elapsed only in open, playing intervals. No timer, no phase reset on edits.
 * Equal timestamps are valid for paused redraws; renderer accepts nondecreasing time.
 */
internal class PreviewAnimationClock {
    private var accumulated = 0L
    private var since = 0L
    private var running = false

    fun setRunning(now: Long, value: Boolean) {
        if (running == value) return
        if (running) accumulated += (now - since).coerceAtLeast(0L)
        since = now
        running = value
    }

    fun time(now: Long): Long = accumulated + if (running) (now - since).coerceAtLeast(0L) else 0L
}

internal fun previewSameSource(oldPhoto: Any, oldId: String?, photo: Any, id: String?): Boolean =
    oldPhoto === photo && oldId == id

/** Cap dirty edits too, without postponing an already queued callback on each input. */
internal fun previewDirtyDelay(now: Long, lastStart: Long, fps: Int): Long =
    if (lastStart < 0L) 0L else (previewFramePeriodMs(fps) - (now - lastStart).coerceAtLeast(0L)).coerceAtLeast(0L)

/** One pending callback; retain earliest deadline under rapid edits. Caller holds host lock.
 * No request/bitmap allocations in the frame loop. take() precedes reading the latest mailbox.
 */
internal class PreviewFrameQueue {
    private var due = Long.MAX_VALUE
    fun offer(next: Long): Boolean {
        if (next >= due) return false
        due = next
        return true
    }
    fun take() { due = Long.MAX_VALUE }
}

/** Rebuild only the EGL producer after a hidden interval, including coalesced hide/show. */
internal fun previewProducerNeedsReset(attachedEpoch: Long?, requestedEpoch: Long,
    visible: Boolean, disposed: Boolean): Boolean =
    !visible || disposed || (attachedEpoch != null && attachedEpoch != requestedEpoch)
