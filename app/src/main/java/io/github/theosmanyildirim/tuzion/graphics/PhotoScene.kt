package io.github.theosmanyildirim.tuzion.graphics

import kotlin.math.min

private fun bounded(value: Float, low: Float, high: Float, name: String): Float {
    require(value.isFinite() && value in low..high) { "Invalid $name" }
    return value
}

/** Normalized launcher offset is optional; null uses the configured fixed anchor. */
data class PhotoCrop(
    val horizontalStart: Float = 0.5f,
    val horizontalEnd: Float = 0.5f,
    val verticalAnchor: Float = 0.5f,
    val fixedHorizontalAnchor: Float = 0.5f,
    val launcherOffset: Float? = null,
) {
    init {
        bounded(horizontalStart, 0f, 1f, "horizontalStart")
        bounded(horizontalEnd, 0f, 1f, "horizontalEnd")
        bounded(verticalAnchor, 0f, 1f, "verticalAnchor")
        bounded(fixedHorizontalAnchor, 0f, 1f, "fixedHorizontalAnchor")
        if (launcherOffset != null) bounded(launcherOffset, 0f, 1f, "launcherOffset")
    }

    val horizontalAnchor: Float
        get() = launcherOffset?.let { horizontalStart + (horizontalEnd - horizontalStart) * it }
            ?: fixedHorizontalAnchor

    companion object {
        /** Launcher sentinel/invalid values mean no offset; do not invent scrolling. */
        fun usableLauncherOffset(value: Float): Float? =
            value.takeIf { it.isFinite() && it in 0f..1f }
    }
}

data class CropRect(val x: Float, val y: Float, val width: Float, val height: Float)

/** Top-left source UV rectangle; cover preserves aspect and never exposes bars. */
fun coverCrop(imageWidth: Int, imageHeight: Int, viewWidth: Int, viewHeight: Int, crop: PhotoCrop): CropRect {
    require(imageWidth > 0 && imageHeight > 0 && viewWidth > 0 && viewHeight > 0)
    val imageAspect = imageWidth.toDouble() / imageHeight
    val viewAspect = viewWidth.toDouble() / viewHeight
    val width = min(1.0, viewAspect / imageAspect).toFloat()
    val height = min(1.0, imageAspect / viewAspect).toFloat()
    return CropRect((1f - width) * crop.horizontalAnchor, (1f - height) * crop.verticalAnchor, width, height)
}

/** Declarative descriptors for the fixed, host-owned kernels. No custom shader input. */
data class ScalarParameter(val id: String, val min: Float, val max: Float, val default: Float, val unit: String)
enum class EffectStage { SOURCE_WARP, PHOTO_COLOR, SCREEN_VIGNETTE, FOREGROUND_PARTICLES }
enum class BuiltinEffect(val id: String, val stage: EffectStage) {
    MASKED_WIND("masked_wind.v1", EffectStage.SOURCE_WARP),
    COLOR("color.v1", EffectStage.PHOTO_COLOR),
    VIGNETTE("vignette.v1", EffectStage.SCREEN_VIGNETTE),
    DUST("dust.v1", EffectStage.FOREGROUND_PARTICLES);

    val parameters: List<ScalarParameter>
        get() = when (this) {
            MASKED_WIND -> listOf(
                ScalarParameter("amplitude", 0f, 0.02f, 0f, "source_uv"),
                ScalarParameter("period", 1f, 16f, 4f, "seconds"),
            )
            COLOR -> listOf(
                ScalarParameter("exposure", -2f, 2f, 0f, "EV"),
                ScalarParameter("saturation", 0f, 2f, 1f, "ratio"),
                ScalarParameter("contrast", 0f, 2f, 1f, "ratio"),
                ScalarParameter("temperature", -1f, 1f, 0f, "ratio"),
                ScalarParameter("shadows", -1f, 1f, 0f, "ratio"),
                ScalarParameter("highlights", -1f, 1f, 0f, "ratio"),
            )
            VIGNETTE -> listOf(ScalarParameter("strength", 0f, 1f, 0f, "ratio"))
            DUST -> listOf(
                ScalarParameter("count", 0f, 256f, 0f, "integer"),
                ScalarParameter("opacity", 0f, 1f, 0.25f, "ratio"),
                ScalarParameter("radius", 1f, 12f, 3f, "px_at_1080_short_edge"),
                // Seed is an independent signed 32-bit integer bit pattern, not a float parameter.
            )
        }
    companion object {
        fun fromId(id: String): BuiltinEffect? = entries.firstOrNull { it.id == id }
    }
}

data class PhotoScene(
    val crop: PhotoCrop = PhotoCrop(),
    val exposure: Float = 0f,
    val saturation: Float = 1f,
    val vignette: Float = 0f,
    val windAmplitude: Float = 0f,
    val windPeriodSeconds: Float = 4f,
    val dustCount: Int = 0,
    val dustOpacity: Float = 0.25f,
    val dustRadius: Float = 3f,
    val dustSeed: Int = 0,
    val contrast: Float = 1f,
    val temperature: Float = 0f,
    val shadows: Float = 0f,
    val highlights: Float = 0f,
) {
    init {
        bounded(exposure, -2f, 2f, "exposure")
        bounded(saturation, 0f, 2f, "saturation")
        bounded(vignette, 0f, 1f, "vignette")
        bounded(windAmplitude, 0f, 0.02f, "windAmplitude")
        bounded(windPeriodSeconds, 1f, 16f, "windPeriodSeconds")
        require(dustCount in 0..256) { "Invalid dustCount" }
        bounded(dustOpacity, 0f, 1f, "dustOpacity")
        bounded(dustRadius, 1f, 12f, "dustRadius")
        bounded(contrast, 0f, 2f, "contrast")
        bounded(temperature, -1f, 1f, "temperature")
        bounded(shadows, -1f, 1f, "shadows")
        bounded(highlights, -1f, 1f, "highlights")
    }
    val colorActive: Boolean get() = exposure != 0f || saturation != 1f || contrast != 1f ||
        temperature != 0f || shadows != 0f || highlights != 0f
    val dustActive: Boolean get() = dustCount > 0 && dustOpacity > 0f
    val effectsIdentity: Boolean get() = !colorActive && vignette == 0f && windAmplitude == 0f && !dustActive
    val windPeriodNanos: Long get() = (windPeriodSeconds.toDouble() * 1_000_000_000L).toLong()
}

/** Phase computed in integer nanoseconds before conversion; no growing float clock. */
fun loopPhase(monotonicNanos: Long, periodNanos: Long): Float {
    require(monotonicNanos >= 0 && periodNanos > 0)
    return ((monotonicNanos % periodNanos).toDouble() / periodNanos).toFloat()
        .coerceAtMost(Float.fromBits(0x3f7fffff))
}

/** Exact 32-bit wraparound hash mirrored in dust.vert (not a crypto RNG). */
fun dustHash(seed: Int, instance: Int, channel: Int): Int {
    require(instance in 0..255 && channel in 0..3)
    var x = seed xor (instance * 0x9e3779b9.toInt()) xor (channel * 0x85ebca6b.toInt())
    x = (x xor (x ushr 16)) * 0x7feb352d
    x = (x xor (x ushr 15)) * 0x846ca68b.toInt()
    return x xor (x ushr 16)
}

fun dustUnit(seed: Int, instance: Int, channel: Int): Float =
    (dustHash(seed, instance, channel) ushr 8) * (1f / 16777216f)
