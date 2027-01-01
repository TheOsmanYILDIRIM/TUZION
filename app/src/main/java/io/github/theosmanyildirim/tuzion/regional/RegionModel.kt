package io.github.theosmanyildirim.tuzion.regional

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
) {
    init {
        finite(directionX, -1f, 1f); finite(directionY, -1f, 1f)
        require(hypot(directionX, directionY) <= 1.000001f)
        finite(amplitude, 0f, .02f); finite(periodSeconds, 1f, 16f)
        require(count in 0..256); finite(opacity, 0f, 1f); finite(radius, 1f, 12f)
        finite(speed, 0f, .2f); finite(lifetimeSeconds, .25f, 16f)
        finite(edgeSoftness, 0f, MAX_REGION_FALLOFF); finite(spread, 0f, MAX_REGION_FALLOFF)
    }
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
        withLayers(layers + RegionLayer(name = name, type = type, mask = RegionMask.empty(sourceWidth, sourceHeight),
            params = RegionParams(edgeSoftness = .02f)))
    fun remove(id: String): RegionProject = withLayers(layers.filterNot { it.id == id })
    fun withLayers(value: List<RegionLayer>): RegionProject =
        RegionProject(sourceId, sourceWidth, sourceHeight, value, version)
}

/** Adapter must expose disabled/overflow layers instead of silently truncating enabled ones. */
data class RegionalRenderSelection(
    val motion: RegionLayer?, val emitter: RegionLayer?, val overflowIds: List<String>,
)
fun RegionProject.renderSelection(): RegionalRenderSelection {
    val active = layers.filter { it.enabled && !it.mask.isEmpty }
    val motion = active.firstOrNull { it.type == RegionType.MOTION && it.params.amplitude > 0 }
    val emitter = active.firstOrNull { it.type == RegionType.EMITTER && it.params.count > 0 && it.params.opacity > 0 }
    return RegionalRenderSelection(motion, emitter, active.filter {
        it.id != motion?.id && it.id != emitter?.id &&
            (if (it.type == RegionType.MOTION) it.params.amplitude > 0 else it.params.count > 0 && it.params.opacity > 0)
    }.map { it.id })
}
