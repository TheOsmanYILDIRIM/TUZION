package io.github.theosmanyildirim.tuzion.graphics

import io.github.theosmanyildirim.tuzion.regional.RegionRenderInput

/** Pure preview policy; no clock, queue, Android object or hidden polling. */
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
    scene.windAmplitude > 0f || scene.dustActive || regionalAnimationActive

internal fun previewAccepts(serial: Long, latestSerial: Long, visible: Boolean, disposed: Boolean): Boolean =
    serial == latestSerial && visible && !disposed

/** Never compare RegionMask byte arrays during a Compose update or frame. Revisions are immutable. */
internal fun previewSameInput(
    oldPhoto: Any, oldScene: PhotoScene, oldFps: Int, oldRegional: RegionRenderInput,
    photo: Any, scene: PhotoScene, fps: Int, regional: RegionRenderInput,
): Boolean = oldPhoto === photo && oldScene == scene && oldFps == fps &&
    oldRegional.maskKey == regional.maskKey && oldRegional.scene == regional.scene &&
    oldRegional.overflowIds == regional.overflowIds

/** Worker-only cache of successful GPU operations; invalidated by every source upload/detach. */
internal class PreviewRegionalCache {
    private var key: RegionRenderInput.MaskKey? = null
    private var scene: RegionalScene? = null

    fun needsMasks(next: RegionRenderInput.MaskKey): Boolean = key != next
    fun needsScene(next: RegionalScene): Boolean = scene != next
    fun markMasks(next: RegionRenderInput.MaskKey) { key = next }
    fun markScene(next: RegionalScene) { scene = next }
    fun invalidate() { key = null; scene = null }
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
