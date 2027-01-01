package io.github.theosmanyildirim.tuzion.graphics

private fun finiteRange(v: Float, lo: Float, hi: Float) {
    require(v.isFinite() && v in lo..hi)
}

/** Explicit stable codes: persist code, never enum ordinal. New entries must not reuse codes. */
enum class RegionalMotionKind(val code: Int) {
    WIND(0), BREATH(1), SWAY(2), RIPPLE(3);
    companion object {
        fun fromCode(code: Int): RegionalMotionKind? = entries.firstOrNull { it.code == code }
    }
}
enum class RegionalParticleKind(val code: Int) {
    DUST(0), POLLEN(1), FIREFLY(2), RAIN(3), SNOW(4);
    companion object {
        fun fromCode(code: Int): RegionalParticleKind? = entries.firstOrNull { it.code == code }
    }
}

data class RegionalMotion(
    val directionX: Float = 1f,
    val directionY: Float = 0f,
    val amplitude: Float = 0f,
    val periodSeconds: Float = 4f,
    val kind: RegionalMotionKind = RegionalMotionKind.WIND,
    val pivotX: Float = .5f,
    val pivotY: Float = .5f,
    val frequency: Float = 4f,
    val horizontalRatio: Float = .65f,
) {
    init {
        finiteRange(directionX, -1f, 1f)
        finiteRange(directionY, -1f, 1f)
        finiteRange(amplitude, 0f, .02f)
        finiteRange(periodSeconds, 1f, 16f)
        finiteRange(pivotX, 0f, 1f)
        finiteRange(pivotY, 0f, 1f)
        finiteRange(frequency, 1f, 12f)
        finiteRange(horizontalRatio, 0f, 1f)
    }
    val enabled: Boolean get() = amplitude > 0f &&
        (kind != RegionalMotionKind.WIND || directionX != 0f || directionY != 0f)
    val periodNanos: Long get() = (periodSeconds.toDouble() * 1_000_000_000L).toLong()
}

data class RegionalEmitter(
    val directionX: Float = 0f,
    val directionY: Float = -1f,
    val speed: Float = .04f,
    val lifetimeSeconds: Float = 4f,
    val count: Int = 0,
    val opacity: Float = .25f,
    val radius: Float = 3f,
    val colorArgb: Int = 0xffe6c69c.toInt(),
    val seed: Int = 0,
    val kind: RegionalParticleKind = RegionalParticleKind.DUST,
    val spread: Float = .7f,
    val turbulence: Float = .08f,
    val gravity: Float = 0f,
    val stretch: Float = 1f,
) {
    init {
        finiteRange(directionX, -1f, 1f)
        finiteRange(directionY, -1f, 1f)
        finiteRange(speed, 0f, .2f)
        finiteRange(lifetimeSeconds, .25f, 16f)
        require(count in 0..256)
        finiteRange(opacity, 0f, 1f)
        finiteRange(radius, 1f, 12f)
        finiteRange(spread, 0f, 2f)
        finiteRange(turbulence, 0f, 1f)
        finiteRange(gravity, -.2f, .2f)
        finiteRange(stretch, 1f, 12f)
    }
    val enabled: Boolean get() = count > 0 && opacity > 0f && (colorArgb ushr 24) > 0
    val periodNanos: Long get() = (lifetimeSeconds.toDouble() * 1_000_000_000L).toLong()
}

data class RegionalScene(val motion: RegionalMotion? = null, val emitter: RegionalEmitter? = null) {
    /** Actual gates, not merely configured values. Missing/blank masks are identity. */
    fun motionActive(nonemptyMask: Boolean): Boolean = nonemptyMask && motion?.enabled == true
    fun emitterActive(nonemptyMask: Boolean): Boolean = nonemptyMask && emitter?.enabled == true
    fun animationActive(motionMaskNonempty: Boolean, emitterMaskNonempty: Boolean): Boolean =
        motionActive(motionMaskNonempty) || emitterActive(emitterMaskNonempty)
    fun effectsIdentity(motionMaskNonempty: Boolean, emitterMaskNonempty: Boolean): Boolean =
        !animationActive(motionMaskNonempty, emitterMaskNonempty)
}

/** Bounded cumulative red-channel weights. Pixel centers are source UV, never viewport UV.
 * No random rejection loops or dependence on crop. Construct once per emitter mask revision.
 * At 1024² pixels maximum sum = 267386880, safe in signed Int.
 */
internal class EmitterWeights(val width: Int, val height: Int, pixels: IntArray) {
    init {
        require(width in 1..1024 && height in 1..1024 && pixels.size == width * height)
    }
    private val cumulative = IntArray(pixels.size)
    val total: Int
    init {
        var sum = 0
        for (i in pixels.indices) {
            sum += (pixels[i] ushr 16) and 255
            cumulative[i] = sum
        }
        total = sum
    }
    /** Strict upper bound skips zero-weight pixels, including leading/trailing zero runs. */
    fun pixelAt(ticket: Int): Int {
        require(ticket in 0 until total)
        var lo = 0
        var hi = cumulative.size - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (cumulative[mid] > ticket) hi = mid else lo = mid + 1
        }
        return lo
    }

    fun origin(seed: Int, index: Int): Pair<Float, Float>? {
        if (total == 0) return null
        val ticket = ((dustHash(seed, index, 0).toLong() and 0xffffffffL) * total ushr 32).toInt()
        val pixel = pixelAt(ticket)
        return (pixel % width + .5f) / width to (pixel / width + .5f) / height
    }
}

internal fun sourceToViewport(x: Float, y: Float, crop: CropRect): Pair<Float, Float> =
    (x - crop.x) / crop.width to (y - crop.y) / crop.height

/** Build the one-time GPU motion mask: red original weight, green conservative
 * normalized distance to an unpainted pixel or image edge (0..0.064 UV).
 * Two-pass Chebyshev metric is a lower bound on Euclidean distance after scaling
 * by the largest side. A 1.5-texel margin allows for bilinear sampling.
 * Prevents abrupt high-amplitude folds next to hard pins. No per-frame CPU work.
 */
internal fun packedMotionMask(width: Int, height: Int, pixels: IntArray): IntArray {
    require(width in 1..1024 && height in 1..1024 && pixels.size == width * height)
    val distance = IntArray(pixels.size)
    for (y in 0 until height) for (x in 0 until width) {
        val i = y * width + x
        distance[i] = if (((pixels[i] ushr 16) and 255) == 0) 0
            else minOf(x + 1, width - x, y + 1, height - y)
    }
    for (y in 0 until height) for (x in 0 until width) {
        val i = y * width + x
        var d = distance[i]
        if (x > 0) d = minOf(d, distance[i - 1] + 1)
        if (y > 0) {
            d = minOf(d, distance[i - width] + 1)
            if (x > 0) d = minOf(d, distance[i - width - 1] + 1)
            if (x + 1 < width) d = minOf(d, distance[i - width + 1] + 1)
        }
        distance[i] = d
    }
    for (y in height - 1 downTo 0) for (x in width - 1 downTo 0) {
        val i = y * width + x
        var d = distance[i]
        if (x + 1 < width) d = minOf(d, distance[i + 1] + 1)
        if (y + 1 < height) {
            d = minOf(d, distance[i + width] + 1)
            if (x > 0) d = minOf(d, distance[i + width - 1] + 1)
            if (x + 1 < width) d = minOf(d, distance[i + width + 1] + 1)
        }
        distance[i] = d
    }
    val maxSide = maxOf(width, height)
    return IntArray(pixels.size) { i ->
        val red = (pixels[i] ushr 16) and 255
        val green = (((distance[i] - 1.5f).coerceAtLeast(0f) / maxSide / .064f) * 255f)
            .toInt().coerceIn(0, 255)
        0xff000000.toInt() or (red shl 16) or (green shl 8)
    }
}

/** Ordered renderer stack: one effect per stable ID. The persisted model supports eight. */
const val MAX_REGIONAL_LAYERS = 8

data class RegionalLayerScene(
    val id: String,
    val motion: RegionalMotion? = null,
    val emitter: RegionalEmitter? = null,
) {
    init {
        require(id.length in 1..64 && id.all { it in 'a'..'z' || it in 'A'..'Z' ||
            it in '0'..'9' || it == '_' || it == '-' }) { "Invalid regional layer ID" }
        require((motion == null) != (emitter == null)) { "Exactly one regional effect required" }
    }
    val enabled: Boolean get() = motion?.enabled ?: (emitter?.enabled == true)
}
internal fun validateRegionalLayers(layers: List<RegionalLayerScene>) {
    require(layers.size <= MAX_REGIONAL_LAYERS) { "Too many regional layers" }
    require(layers.map { it.id }.distinct().size == layers.size) { "Duplicate regional layer ID" }
}
