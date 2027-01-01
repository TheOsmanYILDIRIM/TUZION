package io.github.theosmanyildirim.tuzion.graphics

import org.junit.Assert.*
import org.junit.Test

class RegionalMotionKindsTest {
    @Test fun stableCodesAndDefaults() {
        assertEquals(listOf(0,1,2,3), RegionalMotionKind.entries.map { it.code })
        for (kind in RegionalMotionKind.entries) assertEquals(kind, RegionalMotionKind.fromCode(kind.code))
        assertNull(RegionalMotionKind.fromCode(-1))
        assertNull(RegionalMotionKind.fromCode(4))
        assertEquals(RegionalMotionKind.WIND, RegionalMotion().kind)
        assertEquals(.5f, RegionalMotion().pivotX, 0f)
        assertEquals(.5f, RegionalMotion().pivotY, 0f)
        assertEquals(4f, RegionalMotion().frequency, 0f)
        assertEquals(.65f, RegionalMotion().horizontalRatio, 0f)
    }

    @Test fun everyKindHasExactIdentityAndActualMaskGate() {
        for (kind in RegionalMotionKind.entries) {
            val motion = RegionalMotion(amplitude=.02f,kind=kind)
            assertTrue(motion.enabled)
            assertFalse(motion.copy(amplitude=0f).enabled)
            assertFalse(RegionalScene(motion).motionActive(false))
            assertTrue(RegionalScene(motion).motionActive(true))
            assertEquals(kind != RegionalMotionKind.WIND,
                motion.copy(directionX=0f,directionY=0f).enabled)
            assertEquals(4_000_000_000L,motion.periodNanos)
        }
    }

    @Test fun boundedFiniteShapeParameters() {
        for (kind in RegionalMotionKind.entries) {
            RegionalMotion(amplitude=.02f,kind=kind,pivotX=0f,pivotY=1f,frequency=12f,horizontalRatio=0f)
            assertThrows(IllegalArgumentException::class.java) { RegionalMotion(kind=kind, amplitude=.021f) }
            assertThrows(IllegalArgumentException::class.java) { RegionalMotion(kind=kind, pivotX=Float.NaN) }
            assertThrows(IllegalArgumentException::class.java) { RegionalMotion(kind=kind, pivotY=1.01f) }
            assertThrows(IllegalArgumentException::class.java) { RegionalMotion(kind=kind, frequency=.99f) }
            assertThrows(IllegalArgumentException::class.java) { RegionalMotion(kind=kind, frequency=Float.POSITIVE_INFINITY) }
            assertThrows(IllegalArgumentException::class.java) { RegionalMotion(kind=kind, horizontalRatio=1.01f) }
        }
    }

    @Test fun mixedStackKeepsOrderAndEightSlots() {
        val layers = List(8) { i ->
            if (i%2==0) RegionalLayerScene("motion-$i",motion=RegionalMotion(amplitude=.02f,
                kind=RegionalMotionKind.entries[i/2]))
            else RegionalLayerScene("emitter-$i",emitter=RegionalEmitter(count=16))
        }
        validateRegionalLayers(layers)
        assertEquals(RegionalMotionKind.entries, layers.mapNotNull { it.motion?.kind })
        assertTrue(layers.all { it.enabled })
        assertThrows(IllegalArgumentException::class.java) { validateRegionalLayers(layers + layers[0]) }
    }
}
