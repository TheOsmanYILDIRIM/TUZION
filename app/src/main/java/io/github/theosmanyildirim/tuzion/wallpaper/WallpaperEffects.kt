package io.github.theosmanyildirim.tuzion.wallpaper

import io.github.theosmanyildirim.tuzion.graphics.PhotoCrop
import io.github.theosmanyildirim.tuzion.graphics.PhotoScene

internal fun readEffects(get: (String) -> Any?): PhotoScene {
    fun scalar(name: String, min: Float, max: Float, default: Float): Float =
        (get("fx_" + name) as? Float)?.takeIf { it.isFinite() }?.coerceIn(min, max) ?: default
    return PhotoScene(
        exposure = scalar("exposure", -2f, 2f, 0f),
        saturation = scalar("saturation", 0f, 2f, 1f),
        vignette = scalar("vignette", 0f, 1f, 0f),
        contrast = scalar("contrast", 0f, 2f, 1f),
        temperature = scalar("temperature", -1f, 1f, 0f),
        shadows = scalar("shadows", -1f, 1f, 0f),
        highlights = scalar("highlights", -1f, 1f, 0f)
    )
}

internal fun sanitizeFps(value: Any?): Int = (value as? Int)?.takeIf { it in listOf(15, 30, 60) } ?: 30

internal fun sceneWithCrop(effects: PhotoScene, start: Float, end: Float, y: Float, offset: Float?): PhotoScene {
    val (left, right) = pageAnchors(start, end)
    return effects.copy(crop = PhotoCrop(left, right, anchor(y), left,
        offset?.let { PhotoCrop.usableLauncherOffset(it) }))
}

internal fun Selection.effectScene(offset: Float?): PhotoScene =
    sceneWithCrop(if (video) PhotoScene() else effects, start, end, y, offset)

/** PhotoScene contains only static grading; motion is exclusively regional. */
internal val PhotoScene.motionActive: Boolean get() = false

/** Ceil the interval in milliseconds; do not exceed requested motion FPS or catch up in bursts. */
internal fun frameIntervalMillis(fps: Int): Long = (1000L + sanitizeFps(fps) - 1) / sanitizeFps(fps)

/** Shared by the tick and scheduling paths: no queue buildup, no idle grading loop. */
internal fun shouldRenderEffect(open: Boolean, inFlight: Boolean, dirty: Boolean, scene: PhotoScene,
                                regionalAnimation: Boolean = false): Boolean =
    open && !inFlight && (dirty || regionalAnimation)
