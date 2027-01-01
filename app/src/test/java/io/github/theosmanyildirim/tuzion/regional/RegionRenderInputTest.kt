package io.github.theosmanyildirim.tuzion.regional

import org.junit.Assert.*
import org.junit.Test

class RegionRenderInputTest {
    @Test fun mapsBothKindsAndReportsOverflow() {
        val mask = RegionMask.fromWeights(2, 2, byteArrayOf(0, 0, -1, 0))
        val wind = RegionLayer(name = "Wind", type = RegionType.MOTION, mask = mask)
        val dust = RegionLayer(name = "Dust", type = RegionType.EMITTER, mask = mask)
        val extra = wind.copy(id = newId(), name = "Extra")
        val input = RegionProject("item", 2, 2, listOf(wind, dust, extra)).toRenderInput()
        assertTrue(input.animationActive)
        assertEquals(mask.revision, input.maskKey.motion)
        assertEquals(mask.revision, input.maskKey.emitter)
        assertEquals(listOf(extra.id), input.overflowIds)
        assertEquals(wind.params.amplitude, input.scene.motion!!.amplitude, 0f)
        assertEquals(dust.params.count, input.scene.emitter!!.count)
    }

    @Test fun fullStackRetainsAllIdsParametersAndIndependentMasks() {
        val layers = List(8) { i ->
            val mask = RegionMask.fromWeights(32,32,ByteArray(1024) { if (it % 32 in i..i+10) -1 else 0 })
            RegionLayer(name = "Layer $i", type = if (i % 2 == 0) RegionType.MOTION else RegionType.EMITTER,
                mask = mask, params = RegionParams(amplitude=.001f*(i+1), count=16+i, seed=i))
        }
        val project = RegionProject("item",32,32,layers)
        val full = project.toRenderInput()
        assertEquals(8, full.renderLayers.size)
        assertEquals(layers.map { it.id }, full.layerScenes.map { it.id })
        assertEquals(4, full.layerScenes.count { it.motion != null })
        assertEquals(4, full.layerScenes.count { it.emitter != null })
        assertEquals(layers.map { it.mask.revision }, full.renderLayers.map { it.mask.revision })
        assertEquals(7, full.layerScenes.last().emitter!!.seed)
        assertEquals(23, full.layerScenes.last().emitter!!.count)
        val reordered = project.withLayers(layers.reversed()).toRenderInput()
        assertEquals(full.layerMaskKey,reordered.layerMaskKey)
        assertEquals(full.layerScenes.reversed(),reordered.layerScenes)
        val disabled = project.replace(layers[0].copy(enabled=false)).toRenderInput()
        assertEquals(7,disabled.renderLayers.size)
        assertFalse(disabled.layerMaskKey.revisions.containsKey(layers[0].id))
        assertEquals(7,project.remove(layers[1].id).toRenderInput().renderLayers.size)
        val blank = project.replace(layers[2].copy(mask=RegionMask.empty(32,32))).toRenderInput()
        assertEquals(7,blank.renderLayers.size)
        val edited = project.replace(layers[3].copy(params=layers[3].params.copy(seed=99))).toRenderInput()
        assertEquals(full.layerMaskKey,edited.layerMaskKey)
        assertNotEquals(full.layerScenes,edited.layerScenes)
    }

    @Test fun falloffOnlyInvalidatesChangedLayerAcrossEightLayers() {
        val raw = RegionMask.fromWeights(32,32,ByteArray(1024) { if (it % 32 in 8..22) -1 else 0 })
        val layers = List(8) { i -> RegionLayer(name="Layer $i",type=if(i%2==0) RegionType.MOTION else RegionType.EMITTER,mask=raw) }
        val p=RegionProject("item",32,32,layers)
        val before=p.toRenderInput()
        for (index in listOf(0,1)) {
            val l=layers[index]
            val after=p.replace(l.copy(params=l.params.copy(edgeSoftness=.07f,spread=.04f))).toRenderInput()
            assertEquals(8,after.renderLayers.size)
            assertEquals(setOf(l.id), before.layerMaskKey.revisions.keys.filter {
                before.layerMaskKey.revisions[it] != after.layerMaskKey.revisions[it]
            }.toSet())
            assertEquals(raw.revision,after.renderLayers[index].mask.revision)
            assertEquals(.07f,after.renderLayers[index].edgeSoftness,0f)
            assertEquals(.04f,after.renderLayers[index].spread,0f)
            assertEquals(before.layerScenes,after.layerScenes)
        }
        assertEquals(before.layerMaskKey,p.withLayers(layers.reversed()).toRenderInput().layerMaskKey)
        assertEquals(before.layerMaskKey,p.replace(layers[0].copy(params=layers[0].params.copy(amplitude=.012f))).toRenderInput().layerMaskKey)
    }

    @Test fun emptyDisabledOrTransparentDoNotAnimate() {
        val mask = RegionMask.fromWeights(2, 2, byteArrayOf(0, 0, -1, 0))
        val zeroDirection = RegionLayer(name = "Zero", type = RegionType.MOTION, mask = mask,
            params = RegionParams(directionX = 0f, directionY = 0f))
        val clearEmitter = RegionLayer(name = "Clear", type = RegionType.EMITTER, mask = mask,
            params = RegionParams(colorArgb = 0))
        val disabled = zeroDirection.copy(id = newId(), enabled = false)
        val blank = RegionLayer(name = "Blank", type = RegionType.MOTION, mask = RegionMask.empty(2, 2))
        val input = RegionProject("item", 2, 2, listOf(zeroDirection, clearEmitter, disabled, blank)).toRenderInput()
        assertFalse(input.animationActive)
        assertNull(input.motionMask)
        assertNull(input.emitterMask)
        assertTrue(input.overflowIds.isEmpty())
    }
}
