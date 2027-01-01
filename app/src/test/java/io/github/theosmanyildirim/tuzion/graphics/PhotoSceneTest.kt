package io.github.theosmanyildirim.tuzion.graphics

import org.junit.Assert.*
import org.junit.Test

class PhotoSceneTest {
    @Test fun identityAndRegistry() {
        val s = PhotoScene()
        assertTrue(s.effectsIdentity)
        assertFalse(s.colorActive)
        assertFalse(s.copy(exposure = 0.1f).effectsIdentity)
        assertFalse(s.copy(saturation = 0.9f).effectsIdentity)
        assertFalse(s.copy(vignette = 0.1f).effectsIdentity)
        for (effect in BuiltinEffect.entries) {
            assertSame(effect, BuiltinEffect.fromId(effect.id))
            assertTrue(effect.parameters.all { it.default in it.min..it.max })
        }
        assertNull(BuiltinEffect.fromId("arbitrary.glsl"))
        assertNull(BuiltinEffect.fromId("masked_wind.v1"))
        assertNull(BuiltinEffect.fromId("dust.v1"))
        assertEquals(setOf(BuiltinEffect.COLOR, BuiltinEffect.VIGNETTE), BuiltinEffect.entries.toSet())
        assertFalse(s.copy(contrast = 1.2f).effectsIdentity)
        assertFalse(s.copy(temperature = .2f).effectsIdentity)
        assertFalse(s.copy(shadows = .2f).effectsIdentity)
        assertFalse(s.copy(highlights = .2f).effectsIdentity)
    }

    @Test fun coverCropWideStartMiddleEndAndReverse() {
        val start = PhotoCrop(0f, 1f, launcherOffset = 0f)
        val a = coverCrop(2000, 1000, 1000, 1000, start)
        assertEquals(CropRect(0f, 0f, 0.5f, 1f), a)
        assertEquals(0.25f, coverCrop(2000, 1000, 1000, 1000, start.copy(launcherOffset = 0.5f)).x, 0f)
        assertEquals(0.5f, coverCrop(2000, 1000, 1000, 1000, start.copy(launcherOffset = 1f)).x, 0f)
        assertEquals(0.5f, coverCrop(2000, 1000, 1000, 1000,
            start.copy(horizontalStart = 1f, horizontalEnd = 0f)).x, 0f)
        assertEquals(0.125f, coverCrop(2000, 1000, 1000, 1000,
            start.copy(launcherOffset = null, fixedHorizontalAnchor = 0.25f)).x, 0f)
    }

    @Test fun coverCropVerticalAndIdentity() {
        assertEquals(CropRect(0f, 0.5f, 1f, 0.5f),
            coverCrop(1000, 2000, 1000, 1000, PhotoCrop(verticalAnchor = 1f)))
        assertEquals(CropRect(0f, 0f, 1f, 1f), coverCrop(1000, 2000, 500, 1000, PhotoCrop()))
        for (size in listOf(1, 100, 4096, Int.MAX_VALUE)) {
            val rect = coverCrop(size, 1, 1, size, PhotoCrop())
            assertTrue(rect.width > 0f && rect.height > 0f)
            assertTrue(rect.x >= 0f && rect.x + rect.width <= 1f)
        }
    }

    @Test fun validatesNonFiniteAndRanges() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { PhotoScene(exposure = bad) }
            assertThrows(IllegalArgumentException::class.java) { PhotoScene(saturation = bad) }
            assertThrows(IllegalArgumentException::class.java) { PhotoScene(vignette = bad) }
            assertThrows(IllegalArgumentException::class.java) { PhotoScene(contrast = bad) }
            assertThrows(IllegalArgumentException::class.java) { PhotoScene(temperature = bad) }
            assertThrows(IllegalArgumentException::class.java) { PhotoScene(shadows = bad) }
            assertThrows(IllegalArgumentException::class.java) { PhotoScene(highlights = bad) }
            assertThrows(IllegalArgumentException::class.java) { PhotoCrop(horizontalStart = bad) }
            assertNull(PhotoCrop.usableLauncherOffset(bad))
        }
        assertThrows(IllegalArgumentException::class.java) { PhotoScene(exposure = -2.1f) }
        assertThrows(IllegalArgumentException::class.java) { PhotoCrop(launcherOffset = -1f) }
        assertNull(PhotoCrop.usableLauncherOffset(-1f))
        assertEquals(0.5f, PhotoCrop.usableLauncherOffset(0.5f))
        assertThrows(IllegalArgumentException::class.java) { coverCrop(0, 1, 1, 1, PhotoCrop()) }
    }

    @Test fun boundedLoopAndSeed() {
        val period = 4_000_000_000L
        assertEquals(0f, loopPhase(0, period), 0f)
        assertEquals(0.25f, loopPhase(period / 4, period), 0f)
        assertEquals(0.5f, loopPhase(period / 2, period), 0f)
        assertTrue(loopPhase(period - 1, period) < 1f)
        assertEquals(0f, loopPhase(period, period), 0f)
        assertEquals(loopPhase(Long.MAX_VALUE % period, period), loopPhase(Long.MAX_VALUE, period), 0f)
        assertThrows(IllegalArgumentException::class.java) { loopPhase(-1, period) }
        assertEquals(0, dustHash(0, 0, 0))
        assertEquals(0x688990c0, dustHash(1, 0, 0))
        assertNotEquals(dustHash(42, 0, 0), dustHash(42, 1, 0))
        for (i in 0..255) for (c in 0..3) {
            val a = dustUnit(-123, i, c)
            assertTrue(a >= 0f && a < 1f)
            assertEquals(a, dustUnit(-123, i, c), 0f)
        }
    }
}
