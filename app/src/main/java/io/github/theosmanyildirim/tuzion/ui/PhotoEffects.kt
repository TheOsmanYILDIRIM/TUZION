package io.github.theosmanyildirim.tuzion.ui

import io.github.theosmanyildirim.tuzion.graphics.PhotoCrop
import io.github.theosmanyildirim.tuzion.graphics.PhotoScene

/** Additive, version-1 fields shared with the wallpaper adapter. Old records are identity. */
internal data class PhotoEffects(
    val exposure: Float = 0f,
    val saturation: Float = 1f,
    val vignette: Float = 0f,
    val contrast: Float = 1f,
    val temperature: Float = 0f,
    val shadows: Float = 0f,
    val highlights: Float = 0f,
) {
    fun normalized() = copy(
        exposure = finite(exposure, -2f, 2f, 0f),
        saturation = finite(saturation, 0f, 2f, 1f),
        vignette = finite(vignette, 0f, 1f, 0f),
        contrast = finite(contrast, 0f, 2f, 1f),
        temperature = finite(temperature, -1f, 1f, 0f),
        shadows = finite(shadows, -1f, 1f, 0f),
        highlights = finite(highlights, -1f, 1f, 0f),
    )

    fun resetColor() = copy(exposure = 0f, saturation = 1f, vignette = 0f,
        contrast = 1f, temperature = 0f, shadows = 0f, highlights = 0f)

    fun scene(crop: PhotoCrop): PhotoScene = normalized().let {
        PhotoScene(crop = crop, exposure = it.exposure, saturation = it.saturation,
            vignette = it.vignette, contrast = it.contrast, temperature = it.temperature,
            shadows = it.shadows, highlights = it.highlights)
    }

    /** Same field names in library JSON and prefixed selection snapshots. Seven color floats only. Obsolete global keys are ignored. */
    fun values(prefix: String = ""): Map<String, Float> = normalized().let {
        mapOf(
            prefix + "fx_exposure" to it.exposure,
            prefix + "fx_saturation" to it.saturation,
            prefix + "fx_vignette" to it.vignette,
            prefix + "fx_contrast" to it.contrast,
            prefix + "fx_temperature" to it.temperature,
            prefix + "fx_shadows" to it.shadows,
            prefix + "fx_highlights" to it.highlights,
        )
    }

    companion object {
        private fun finite(value: Float, min: Float, max: Float, default: Float): Float =
            if (value.isFinite()) value.coerceIn(min, max) else default

        /** Malformed types and nonfinite numbers become defaults; finite ranges clamp. */
        fun read(prefix: String = "", get: (String) -> Any?): PhotoEffects {
            fun number(name: String) = (get(prefix + name) as? Number)?.toDouble()?.takeIf { it.isFinite() }
            fun f(name: String, min: Float, max: Float, default: Float) =
                number(name)?.coerceIn(min.toDouble(), max.toDouble())?.toFloat() ?: default
            return PhotoEffects(
                f("fx_exposure", -2f, 2f, 0f),
                f("fx_saturation", 0f, 2f, 1f),
                f("fx_vignette", 0f, 1f, 0f),
                f("fx_contrast", 0f, 2f, 1f),
                f("fx_temperature", -1f, 1f, 0f),
                f("fx_shadows", -1f, 1f, 0f),
                f("fx_highlights", -1f, 1f, 0f),
            )
        }
    }
}
