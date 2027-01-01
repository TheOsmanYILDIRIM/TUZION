package io.github.theosmanyildirim.tuzion.wallpaper

import org.junit.Assert.*
import org.junit.Test

class WallpaperMathTest {
    @Test fun wideImageUsesBothEndpointsAndMidpoint() {
        val start = cover(2000, 1000, 500, 1000, 0f, 1f, .5f, 0f)
        val end = cover(2000, 1000, 500, 1000, 0f, 1f, .5f, 1f)
        val mid = cover(2000, 1000, 500, 1000, 0f, 1f, .5f, .5f)
        assertEquals(1f, start.scale, .0001f)
        assertEquals(0f, start.left, .0001f)
        assertEquals(-1500f, end.left, .0001f)
        assertEquals(-750f, mid.left, .0001f)
    }

    @Test fun missingOrInvalidLauncherOffsetsUseFixedStart() {
        for (fraction in listOf(null, scrollFraction(Float.NaN, .5f),
            scrollFraction(.5f, 0f), scrollFraction(-1f, .5f))) {
            assertNull(fraction)
            assertEquals(-375f, cover(2000, 1000, 500, 1000, .25f, .75f, .5f, fraction).left, .0001f)
        }
        assertEquals(.5f, scrollFraction(.5f, .25f)!!, .0001f)
    }

    @Test fun oldReversedAnchorsAreOrderedAndClamped() {
        assertEquals(-375f, cover(2000, 1000, 500, 1000, 2f, -1f, Float.NaN, .25f).left, .0001f)
        assertEquals(.5f, anchor(Float.POSITIVE_INFINITY), .0001f)
    }

    @Test fun tallImageAndOrientationChangeCoverWithoutGaps() {
        val crop = cover(500, 2000, 1000, 500, 0f, 1f, 1f, 1f)
        assertEquals(2f, crop.scale, .0001f)
        assertEquals(0f, crop.left, .0001f)
        assertEquals(-3500f, crop.top, .0001f)
        val rotated = cover(500, 2000, 500, 1000, .5f, .5f, .5f, null)
        assertEquals(-500f, rotated.top, .0001f)
    }

    @Test fun decodeBoundsAndNoUpscaling() {
        assertEquals(DecodeSize(100, 50), decodeSize(100, 50, 1080, 1920))
        val huge = decodeSize(30000, 20000, 1440, 3200)
        assertTrue(huge.width <= 4096 && huge.height <= 4096)
        assertTrue(huge.width.toLong() * huge.height <= 8_000_000L)
        assertEquals(1.5, huge.width.toDouble() / huge.height, .002)
        assertEquals(DecodeSize(2000, 1000), decodeSize(4000, 2000, 500, 1000))
    }

    @Test fun hiddenScreenOffSurfaceLossAndDestroyGate() {
        val gate = RenderGate()
        gate.visible = true
        gate.interactive = true
        assertFalse(gate.open)
        gate.surface(true)
        val first = gate.generation
        assertTrue(gate.accepts(first))
        gate.visible = false
        assertFalse(gate.accepts(first))
        gate.visible = true
        gate.interactive = false
        assertFalse(gate.open)
        gate.interactive = true
        gate.surface(false)
        assertFalse(gate.open)
        gate.surface(true)
        assertFalse(gate.accepts(first))
        assertTrue(gate.accepts(gate.generation))
        gate.destroy()
        gate.surface(true)
        gate.visible = true
        assertFalse(gate.open)
    }

    @Test fun previewAndActiveGatesDoNotShareState() {
        val preview = RenderGate()
        val active = RenderGate()
        preview.visible = true
        preview.interactive = true
        preview.surface(true)
        assertTrue(preview.open)
        assertFalse(active.open)
        active.destroy()
        assertTrue(preview.open)
    }

    @Test fun reversedStoredEndpointsUsePhysicalPageOrder() {
        val left = cover(2000, 1000, 500, 1000, 1f, 0f, .5f, 0f)
        val right = cover(2000, 1000, 500, 1000, 1f, 0f, .5f, 1f)
        val middle = cover(2000, 1000, 500, 1000, 1f, 0f, .5f, .5f)
        assertEquals(0f, left.left, .001f)
        assertEquals(-1500f, right.left, .001f)
        assertEquals(-750f, middle.left, .001f)
    }

    @Test fun equalEndpointsRemainFixedAndOldInvalidValuesAreBounded() {
        assertEquals(.5f to .5f, pageAnchors(Float.NaN, Float.POSITIVE_INFINITY))
        assertEquals(0f to 1f, pageAnchors(2f, -1f))
        val a = cover(2000, 1000, 500, 1000, .35f, .35f, .5f, 0f)
        val b = cover(2000, 1000, 500, 1000, .35f, .35f, .5f, 1f)
        assertEquals(a, b)
    }
}
