package io.github.theosmanyildirim.tuzion.graphics

private fun finiteRange(v: Float, lo: Float, hi: Float) {
    require(v.isFinite() && v in lo..hi)
}

data class RegionalMotion(
    val directionX: Float = 1f,
    val directionY: Float = 0f,
    val amplitude: Float = 0f,
    val periodSeconds: Float = 4f,
) {
    init {
        finiteRange(directionX, -1f, 1f)
        finiteRange(directionY, -1f, 1f)
        finiteRange(amplitude, 0f, .02f)
        finiteRange(periodSeconds, 1f, 16f)
    }
    val enabled: Boolean get() = amplitude > 0f && (directionX != 0f || directionY != 0f)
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
) {
    init {
        finiteRange(directionX, -1f, 1f)
        finiteRange(directionY, -1f, 1f)
        finiteRange(speed, 0f, .2f)
        finiteRange(lifetimeSeconds, .25f, 16f)
        require(count in 0..256)
        finiteRange(opacity, 0f, 1f)
        finiteRange(radius, 1f, 12f)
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
