package io.github.theosmanyildirim.tuzion.regional

import io.github.theosmanyildirim.tuzion.graphics.RegionalMotionKind
import io.github.theosmanyildirim.tuzion.graphics.RegionalParticleKind
import java.util.Collections
import java.util.UUID
import kotlin.math.*

const val MAX_REGIONS = 8
const val MAX_MASK_SIDE = 1024
const val MAX_REGION_FALLOFF = .15f
internal fun newId(): String = UUID.randomUUID().toString()
internal fun validId(id: String): Boolean = id.length == 36 && runCatching {
    UUID.fromString(id).toString() == id
}.getOrDefault(false)
private fun finite(v: Float, lo: Float, hi: Float) { require(v.isFinite() && v in lo..hi) }

enum class RegionType { MOTION, EMITTER }

data class RegionParams(
    val directionX: Float = 1f, val directionY: Float = 0f,
    val amplitude: Float = .008f, val periodSeconds: Float = 4f,
    val count: Int = 64, val opacity: Float = .35f, val radius: Float = 3f,
    val speed: Float = .04f, val lifetimeSeconds: Float = 2f,
    val colorArgb: Int = 0xffffe7c7.toInt(), val seed: Int = 0,
    val edgeSoftness: Float = 0f, val spread: Float = 0f,
    val motionKind: RegionalMotionKind = RegionalMotionKind.WIND,
    val pivotAuto: Boolean = true, val pivotX: Float = .5f, val pivotY: Float = .5f,
    val motionFrequency: Float = 4f, val breathHorizontal: Float = .65f,
    val particleKind: RegionalParticleKind = RegionalParticleKind.DUST,
    val particleSpread: Float = .7f, val particleTurbulence: Float = .08f,
    val particleGravity: Float = 0f, val particleStretch: Float = 1f,
) {
    init {
        finite(directionX, -1f, 1f); finite(directionY, -1f, 1f)
        require(hypot(directionX, directionY) <= 1.000001f)
        finite(amplitude, 0f, .02f); finite(periodSeconds, 1f, 16f)
        require(count in 0..256); finite(opacity, 0f, 1f); finite(radius, 1f, 12f)
        finite(speed, 0f, .2f); finite(lifetimeSeconds, .25f, 16f)
        finite(edgeSoftness, 0f, MAX_REGION_FALLOFF); finite(spread, 0f, MAX_REGION_FALLOFF)
        finite(pivotX, 0f, 1f); finite(pivotY, 0f, 1f)
        finite(motionFrequency, 1f, 12f); finite(breathHorizontal, 0f, 1f)
        finite(particleSpread, 0f, 2f); finite(particleTurbulence, 0f, 1f)
        finite(particleGravity, -.2f, .2f); finite(particleStretch, 1f, 12f)
    }
    internal val needsV3: Boolean get() =
        motionKind != RegionalMotionKind.WIND || !pivotAuto || pivotX != .5f || pivotY != .5f ||
        motionFrequency != 4f || breathHorizontal != .65f || particleKind != RegionalParticleKind.DUST ||
        particleSpread != .7f || particleTurbulence != .08f || particleGravity != 0f || particleStretch != 1f
}

/** Immutable 8-bit weights. Revision is an opaque UUID, not a mutable filename. */
class RegionMask private constructor(
    val width: Int, val height: Int, val revision: String, private val weights: ByteArray,
) {
    init {
        require(width in 1..MAX_MASK_SIDE && height in 1..MAX_MASK_SIDE)
        require(validId(revision) && weights.size == width * height)
    }
    fun copyWeights(): ByteArray = weights.copyOf()
    fun weight(x: Int, y: Int): Int {
        require(x in 0 until width && y in 0 until height)
        return weights[y * width + x].toInt() and 255
    }
    val isEmpty: Boolean = weights.all { it == 0.toByte() }
    /** Weighted raw pixel centers, not the derived softness/spread mask. Immutable and cached. */
    val centroid: UV by lazy {
        if (isEmpty) UV(.5f, .5f) else {
            var sum = 0L; var x = 0.0; var y = 0.0
            for (idx in weights.indices) {
                val w = weights[idx].toInt() and 255
                sum += w
                x += (idx % width + .5) * w
                y += (idx / width + .5) * w
            }
            UV((x / sum / width).toFloat().coerceIn(0f,1f), (y / sum / height).toFloat().coerceIn(0f,1f))
        }
    }
    fun sample(u: Float, v: Float): Float {
        finite(u, 0f, 1f); finite(v, 0f, 1f)
        val x = (u * width - .5f).coerceIn(0f, width - 1f)
        val y = (v * height - .5f).coerceIn(0f, height - 1f)
        val x0 = floor(x).toInt(); val x1 = min(x0 + 1, width - 1)
        val y0 = floor(y).toInt(); val y1 = min(y0 + 1, height - 1)
        val a = weight(x0, y0) * (1f - (x-x0)) + weight(x1, y0) * (x-x0)
        val b = weight(x0, y1) * (1f - (x-x0)) + weight(x1, y1) * (x-x0)
        return (a * (1f - (y-y0)) + b * (y-y0)) / 255f
    }
    override fun equals(other: Any?): Boolean = other is RegionMask &&
        revision == other.revision && width == other.width && height == other.height &&
        weights.contentEquals(other.weights)
    override fun hashCode(): Int = revision.hashCode()
    companion object {
        fun fromWeights(width: Int, height: Int, weights: ByteArray, revision: String = newId()): RegionMask =
            RegionMask(width, height, revision, weights.copyOf())
        fun empty(sourceWidth: Int, sourceHeight: Int): RegionMask {
            val (w,h) = maskDimensions(sourceWidth, sourceHeight)
            return RegionMask(w, h, newId(), ByteArray(w*h))
        }
    }
}

fun maskDimensions(width: Int, height: Int): Pair<Int, Int> {
    require(width > 0 && height > 0)
    val scale = min(1.0, MAX_MASK_SIDE.toDouble() / max(width, height))
    return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
}

data class RegionLayer(
    val id: String = newId(), val name: String, val type: RegionType,
    val enabled: Boolean = true, val mask: RegionMask, val params: RegionParams = RegionParams(),
) {
    init {
        require(validId(id))
        require(name.isNotBlank() && name.length <= 64 && name.none { it.isISOControl() })
    }
}

/** Source ID is a stable item ID (or its URI); no raw ID is used as a file path. */
class RegionProject(
    val sourceId: String, val sourceWidth: Int, val sourceHeight: Int,
    layers: List<RegionLayer> = emptyList(), val version: Int = 1,
) {
    val layers: List<RegionLayer> = Collections.unmodifiableList(ArrayList(layers))
    init {
        require(version == 1 && sourceId.isNotBlank() && sourceId.length <= 4096)
        val (w,h) = maskDimensions(sourceWidth, sourceHeight)
        require(this.layers.size <= MAX_REGIONS && this.layers.map { it.id }.distinct().size == this.layers.size)
        require(this.layers.all { it.mask.width == w && it.mask.height == h })
    }
    fun replace(layer: RegionLayer): RegionProject {
        require(layers.any { it.id == layer.id })
        return withLayers(layers.map { if (it.id == layer.id) layer else it })
    }
    fun add(name: String, type: RegionType): RegionProject =
        withLayers(layers + RegionLayer(name = name, type = type, mask = RegionMask.empty(sourceWidth, sourceHeight)))
    fun remove(id: String): RegionProject = withLayers(layers.filterNot { it.id == id })
    /** Reorder within a tool's type without moving any other type's record. */
    fun moveWithinType(id: String, delta: Int): RegionProject {
        require(delta == -1 || delta == 1)
        val index = layers.indexOfFirst { it.id == id }
        require(index >= 0)
        val matches = layers.indices.filter { layers[it].type == layers[index].type }
        val target = matches.getOrNull(matches.indexOf(index) + delta) ?: return this
        val next = layers.toMutableList()
        next[index] = layers[target]
        next[target] = layers[index]
        return withLayers(next)
    }
    fun withLayers(value: List<RegionLayer>): RegionProject =
        RegionProject(sourceId, sourceWidth, sourceHeight, value, version)
}

/** Adapter must expose disabled/overflow layers instead of silently truncating enabled ones. */
data class RegionalRenderSelection(
    val motion: RegionLayer?, val emitter: RegionLayer?, val overflowIds: List<String>,
)
fun RegionProject.renderSelection(): RegionalRenderSelection {
    val active = layers.filter { it.enabled && !it.mask.isEmpty }
    val effective = active.filter { it.rendererScene().enabled }
    val motion = effective.firstOrNull { it.type == RegionType.MOTION }
    val emitter = effective.firstOrNull { it.type == RegionType.EMITTER }
    return RegionalRenderSelection(motion, emitter, effective.filter {
        it.id != motion?.id && it.id != emitter?.id
    }.map { it.id })
}
