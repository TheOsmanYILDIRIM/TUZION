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
