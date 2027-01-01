package io.github.theosmanyildirim.tuzion.graphics

import org.junit.Assert.*
import org.junit.Test

class RegionalSceneTest {
    private fun gray(value: Int): Int = 0xff000000.toInt() or (value * 0x010101)

    @Test fun oldColorDefaultsAndRegionalEmptyAreIdentity() {
        val old = PhotoScene()
        assertTrue(old.effectsIdentity)
        assertEquals(1f, old.contrast, 0f)
        assertEquals(0f, old.temperature, 0f)
        assertEquals(0f, old.shadows, 0f)
        assertEquals(0f, old.highlights, 0f)
        assertTrue(RegionalScene().effectsIdentity(true, true))
        assertTrue(old.copy(exposure = .5f).colorActive)
        listOf(old.copy(contrast = .5f), old.copy(temperature = .4f),
            old.copy(shadows = -.2f), old.copy(highlights = .7f)).forEach {
            assertTrue(it.colorActive)
            assertFalse(it.effectsIdentity)
        }
    }

    @Test fun invalidNumbersRejected() {
        fun rejects(block: () -> Unit) {
            try { block(); fail("Expected IllegalArgumentException") }
            catch (_: IllegalArgumentException) { }
        }
        rejects { PhotoScene(contrast = Float.NaN) }
        rejects { PhotoScene(temperature = 1.1f) }
        rejects { PhotoScene(shadows = Float.POSITIVE_INFINITY) }
        rejects { PhotoScene(highlights = -1.1f) }
        rejects { RegionalMotion(directionX = Float.NaN) }
        rejects { RegionalMotion(amplitude = .021f) }
        rejects { RegionalMotion(periodSeconds = .9f) }
        rejects { RegionalEmitter(count = 257) }
        rejects { RegionalEmitter(speed = .21f) }
        rejects { RegionalEmitter(lifetimeSeconds = .24f) }
        rejects { RegionalEmitter(radius = 0f) }
        rejects { RegionalEmitter(opacity = Float.NaN) }
        rejects { RegionalEmitter(directionY = -1.1f) }
        rejects { EmitterWeights(1025, 1, IntArray(1025)) }
    }

    @Test fun masksAndParametersBothRequiredForScheduling() {
        val motion = RegionalMotion(amplitude = .01f)
        val emitter = RegionalEmitter(count = 40)
        val scene = RegionalScene(motion, emitter)
        assertFalse(scene.animationActive(false, false))
        assertTrue(scene.motionActive(true))
        assertTrue(scene.emitterActive(true))
        assertTrue(scene.animationActive(true, true))
        assertTrue(scene.effectsIdentity(false, false))
        assertFalse(RegionalScene(motion.copy(directionX = 0f), emitter.copy(opacity = 0f))
            .animationActive(true, true))
        assertFalse(RegionalScene(emitter = emitter.copy(colorArgb = 0x00ffffff)).emitterActive(true))
        assertFalse(RegionalScene(motion.copy(amplitude = 0f), emitter.copy(count = 0))
            .animationActive(true, true))
    }

    @Test fun blankAndSingleEdgeMasks() {
        val blank = EmitterWeights(4, 3, IntArray(12) { gray(0) })
        assertEquals(0, blank.total)
        assertNull(blank.origin(0, 0))
        val corner = EmitterWeights(4, 3, IntArray(12) { gray(if (it == 11) 1 else 0) })
        for (i in 0..255) {
            val (x, y) = checkNotNull(corner.origin(Int.MIN_VALUE, i))
            assertEquals(.875f, x, 0f)
            assertEquals(2.5f / 3f, y, 0f)
        }
    }

    @Test fun cumulativeWeightsSkipZerosAndPreserveRatiosExactly() {
        val weights = EmitterWeights(5, 1, intArrayOf(0, 1, 0, 3, 0).map(::gray).toIntArray())
        assertEquals(4, weights.total)
        assertEquals(listOf(1, 3, 3, 3), (0 until weights.total).map(weights::pixelAt))
        val a = (0..255).map { weights.origin(123, it) }
        assertEquals(a, (0..255).map { weights.origin(123, it) })
        assertNotEquals(a, (0..255).map { weights.origin(124, it) })
        assertTrue(a.all { it!!.first == .3f || it.first == .7f })
        val heavy = a.count { it!!.first == .7f }
        assertTrue("Weighted spawn expected more samples in heavy region", heavy in 160..224)
    }

    @Test fun maxMaskSumFitsAndLastTicketSelectsLastPixel() {
        val mask = EmitterWeights(1024, 1024, IntArray(1024 * 1024) { gray(255) })
        assertEquals(267386880, mask.total)
        assertEquals(1024 * 1024 - 1, mask.pixelAt(mask.total - 1))
    }

    @Test fun cropChangesProjectionNotSourceOrigin() {
        val mask = EmitterWeights(4, 2, IntArray(8) { gray(if (it == 5) 255 else 0) })
        val origin = checkNotNull(mask.origin(7, 0))
        val left = coverCrop(1600, 800, 800, 800, PhotoCrop(0f, 1f, .5f, 0f, 0f))
        val right = coverCrop(1600, 800, 800, 800, PhotoCrop(0f, 1f, .5f, 0f, 1f))
        val portrait = coverCrop(1600, 800, 400, 800, PhotoCrop(0f, 1f, .5f, 0f, 0f))
        assertEquals(.75f, sourceToViewport(origin.first, origin.second, left).first, 0f)
        assertEquals(-.25f, sourceToViewport(origin.first, origin.second, right).first, 0f)
        assertEquals(1.5f, sourceToViewport(origin.first, origin.second, portrait).first, 0f)
        assertEquals(origin, mask.origin(7, 0))
        assertEquals(.75f, sourceToViewport(origin.first, origin.second, right).second, 0f)
    }

    @Test fun packedMaskPreservesRedAndSoftensHardPins() {
        val width = 128
        val pixels = IntArray(width * width) { i -> gray(if (i % width == 64) 0 else 200) }
        val packed = packedMotionMask(width, width, pixels)
        fun red(x: Int, y: Int) = (packed[y * width + x] ushr 16) and 255
        fun green(x: Int, y: Int) = (packed[y * width + x] ushr 8) and 255
        assertEquals(0, red(64, 60))
        assertEquals(0, green(64, 60))
        assertEquals(200, red(63, 60))
        assertEquals(0, green(63, 60))
        assertTrue(green(59, 60) > green(62, 60))
        assertEquals(green(59, 60), green(69, 60))
        assertEquals(0, green(0, 60))
        assertEquals(255, green(30, 60))
        assertTrue(packedMotionMask(3, 3, IntArray(9) { gray(0) }).all { it == gray(0) })
    }

    @Test fun stackAllowsEightIndependentLayersAndRejectsInvalidIdsAndTypes() {
        val layers = List(8) { i ->
            if (i % 2 == 0) RegionalLayerScene("layer-$i", motion=RegionalMotion(amplitude=.01f))
            else RegionalLayerScene("layer-$i",emitter=RegionalEmitter(count=256,seed=i))
        }
        validateRegionalLayers(layers)
        assertEquals(1024,layers.mapNotNull { it.emitter }.sumOf { it.count })
        assertThrows(IllegalArgumentException::class.java) { validateRegionalLayers(layers + layers[0]) }
        assertThrows(IllegalArgumentException::class.java) { validateRegionalLayers(listOf(layers[0],layers[0])) }
        assertThrows(IllegalArgumentException::class.java) { RegionalLayerScene("../bad",motion=RegionalMotion()) }
        assertThrows(IllegalArgumentException::class.java) { RegionalLayerScene("empty") }
        assertThrows(IllegalArgumentException::class.java) {
            RegionalLayerScene("both",RegionalMotion(),RegionalEmitter())
        }
    }

    @Test fun phaseWrapAndMinimumLifetime() {
        val emitter = RegionalEmitter(lifetimeSeconds = .25f)
        assertEquals(250_000_000L, emitter.periodNanos)
        assertEquals(.5f, loopPhase(125_000_000L, emitter.periodNanos), 0f)
        assertEquals(0f, loopPhase(250_000_000L, emitter.periodNanos), 0f)
        val motion = RegionalMotion(periodSeconds = 16f)
        assertEquals(16_000_000_000L, motion.periodNanos)
    }
}
