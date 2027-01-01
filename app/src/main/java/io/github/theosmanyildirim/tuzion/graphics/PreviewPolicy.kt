package io.github.theosmanyildirim.tuzion.graphics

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
internal fun previewMotion(scene: PhotoScene): Boolean = scene.windAmplitude > 0f || scene.dustActive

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
