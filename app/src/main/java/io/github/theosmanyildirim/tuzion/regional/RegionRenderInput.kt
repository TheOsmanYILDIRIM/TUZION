package io.github.theosmanyildirim.tuzion.regional

import io.github.theosmanyildirim.tuzion.graphics.RegionalMotion
import io.github.theosmanyildirim.tuzion.graphics.RegionalEmitter
import io.github.theosmanyildirim.tuzion.graphics.RegionalScene
import io.github.theosmanyildirim.tuzion.graphics.RegionalLayerScene
import java.util.Collections

data class RegionRenderLayer(val scene: RegionalLayerScene, val mask: RegionMask,
    val edgeSoftness: Float = 0f, val spread: Float = 0f) {
    init { require(edgeSoftness.isFinite() && edgeSoftness in 0f..MAX_REGION_FALLOFF &&
        spread.isFinite() && spread in 0f..MAX_REGION_FALLOFF) }
    val id: String get() = scene.id
}

/** The old pair/overflow fields describe ONLY the compatibility preview path.
 * The full stack is ordered, source anchored and independently revisioned.
 * Build on edit/snapshot change; never convert masks in a frame loop.
 */
data class RegionRenderInput(
    val sourceId: String? = null,
    val scene: RegionalScene = RegionalScene(),
    val motionMask: RegionMask? = null,
    val emitterMask: RegionMask? = null,
    val overflowIds: List<String> = emptyList(),
    val layers: List<RegionRenderLayer> = emptyList(),
) {
    data class MaskKey(val sourceId: String?, val motion: String?, val emitter: String?)
    data class LayerRevision(val revision: String, val motion: Boolean,
        val edgeSoftness: Float = 0f, val spread: Float = 0f)
    data class LayerMaskKey(val sourceId: String?, val revisions: Map<String, LayerRevision>)
    val maskKey = MaskKey(sourceId, motionMask?.revision, emitterMask?.revision)
    // Snapshot/copy the ordered list even if a caller supplied a mutable list.
    // Old constructor callers are lifted into a compatible stack.
    val renderLayers: List<RegionRenderLayer> = Collections.unmodifiableList(
        if (layers.isNotEmpty()) ArrayList(layers) else ArrayList<RegionRenderLayer>().apply {
            val motion = scene.motion
            val emitter = scene.emitter
            if (motion != null && motionMask != null)
                add(RegionRenderLayer(RegionalLayerScene("legacy-motion", motion = motion), motionMask))
            if (emitter != null && emitterMask != null)
                add(RegionRenderLayer(RegionalLayerScene("legacy-emitter", emitter = emitter), emitterMask))
        })
    init {
        require(renderLayers.size <= MAX_REGIONS && renderLayers.map { it.id }.distinct().size == renderLayers.size)
    }
    val layerScenes: List<RegionalLayerScene> = Collections.unmodifiableList(renderLayers.map { it.scene })
    // Order/parameter edits do not invalidate unchanged masks; scene list still changes.
    val layerMaskKey = LayerMaskKey(sourceId, Collections.unmodifiableMap(renderLayers.associate {
        it.id to LayerRevision(it.mask.revision, it.scene.motion != null, it.edgeSoftness, it.spread)
    }))
    val animationActive: Boolean = renderLayers.any { it.scene.enabled && !it.mask.isEmpty }
}

fun RegionProject.toRenderInput(): RegionRenderInput {
    fun motion(p: RegionParams) = RegionalMotion(p.directionX, p.directionY, p.amplitude, p.periodSeconds)
    fun emitter(p: RegionParams) = RegionalEmitter(p.directionX, p.directionY, p.speed,
        p.lifetimeSeconds, p.count, p.opacity, p.radius, p.colorArgb, p.seed)
    val active = layers.mapNotNull { layer ->
        if (!layer.enabled || layer.mask.isEmpty) null else {
            val scene = when (layer.type) {
                RegionType.MOTION -> RegionalLayerScene(layer.id, motion = motion(layer.params))
                RegionType.EMITTER -> RegionalLayerScene(layer.id, emitter = emitter(layer.params))
            }
            if (scene.enabled) RegionRenderLayer(scene, layer.mask, layer.params.edgeSoftness, layer.params.spread) else null
        }
    }
    val m = active.firstOrNull { it.scene.motion != null }
    val e = active.firstOrNull { it.scene.emitter != null }
    return RegionRenderInput(sourceId, RegionalScene(m?.scene?.motion, e?.scene?.emitter),
        m?.mask, e?.mask, active.filter { it.id != m?.id && it.id != e?.id }.map { it.id },
        Collections.unmodifiableList(active))
}
