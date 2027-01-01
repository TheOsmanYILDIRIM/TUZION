package io.github.theosmanyildirim.tuzion.ui

import io.github.theosmanyildirim.tuzion.graphics.PhotoCrop
import io.github.theosmanyildirim.tuzion.graphics.PhotoScene

/** Additive, version-1 fields shared with the wallpaper adapter. Old records are identity. */
internal data class PhotoEffects(
    val exposure: Float = 0f,
    val saturation: Float = 1f,
    val vignette: Float = 0f,
    val windAmplitude: Float = 0f,
    val windPeriod: Float = 4f,
    val dustCount: Int = 0,
    val dustOpacity: Float = .25f,
    val dustRadius: Float = 3f,
    val dustSeed: Int = 0,
) {
    fun normalized() = copy(
        exposure = finite(exposure, -2f, 2f, 0f),
        saturation = finite(saturation, 0f, 2f, 1f),
        vignette = finite(vignette, 0f, 1f, 0f),
        windAmplitude = finite(windAmplitude, 0f, .02f, 0f),
        windPeriod = finite(windPeriod, 1f, 16f, 4f),
        dustCount = dustCount.coerceIn(0, 256),
        dustOpacity = finite(dustOpacity, 0f, 1f, .25f),
        dustRadius = finite(dustRadius, 1f, 12f, 3f),
    )

    fun scene(crop: PhotoCrop): PhotoScene = normalized().let {
        PhotoScene(crop = crop, exposure = it.exposure, saturation = it.saturation,
            vignette = it.vignette, windAmplitude = it.windAmplitude, windPeriodSeconds = it.windPeriod,
            dustCount = it.dustCount, dustOpacity = it.dustOpacity, dustRadius = it.dustRadius,
            dustSeed = it.dustSeed)
    }

    /** Same field names in library JSON and prefixed selection snapshots. Float/Int types retained. */
    fun values(prefix: String = ""): Map<String, Number> = normalized().let {
        mapOf(
            prefix + "fx_exposure" to it.exposure,
            prefix + "fx_saturation" to it.saturation,
            prefix + "fx_vignette" to it.vignette,
            prefix + "fx_wind_amplitude" to it.windAmplitude,
            prefix + "fx_wind_period" to it.windPeriod,
            prefix + "fx_dust_count" to it.dustCount,
            prefix + "fx_dust_opacity" to it.dustOpacity,
            prefix + "fx_dust_radius" to it.dustRadius,
            prefix + "fx_dust_seed" to it.dustSeed,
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
            fun integer(name: String, min: Int, max: Int, default: Int): Int {
                val n = number(name) ?: return default
                if (n % 1.0 != 0.0) return default
                return n.coerceIn(min.toDouble(), max.toDouble()).toInt()
            }
            return PhotoEffects(
                f("fx_exposure", -2f, 2f, 0f),
                f("fx_saturation", 0f, 2f, 1f),
                f("fx_vignette", 0f, 1f, 0f),
                f("fx_wind_amplitude", 0f, .02f, 0f),
                f("fx_wind_period", 1f, 16f, 4f),
                integer("fx_dust_count", 0, 256, 0),
                f("fx_dust_opacity", 0f, 1f, .25f),
                f("fx_dust_radius", 1f, 12f, 3f),
                integer("fx_dust_seed", Int.MIN_VALUE, Int.MAX_VALUE, 0),
            )
        }
    }
}
