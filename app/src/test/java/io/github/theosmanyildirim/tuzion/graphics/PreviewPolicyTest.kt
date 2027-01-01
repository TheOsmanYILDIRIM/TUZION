package io.github.theosmanyildirim.tuzion.graphics

import org.junit.Assert.*
import org.junit.Test

class PreviewPolicyTest {
    private val open = PreviewGate(true, true, true, true, true)
    @Test fun allLifecycleGatesRequired() {
        assertTrue(open.open)
        for (closed in listOf(open.copy(attached = false), open.copy(visible = false),
            open.copy(started = false), open.copy(interactive = false),
            open.copy(surfaceReady = false), open.copy(disposed = true))) {
            assertFalse(closed.open)
            assertNull(previewNextDelay(closed.open, true, true, 0, 60, 0))
            assertNull(previewNextDelay(closed.open, true, false, 0, 60, 0))
        }
    }

    @Test fun staticOnlyDirtyAndMotionBounded() {
        assertFalse(previewMotion(PhotoScene()))
        assertFalse(previewMotion(PhotoScene(exposure = 1f, vignette = .7f)))
        assertFalse(previewMotion(PhotoScene(dustCount = 10, dustOpacity = 0f)))
        assertTrue(previewMotion(PhotoScene(windAmplitude = .001f)))
        assertTrue(previewMotion(PhotoScene(dustCount = 1)))
        assertNull(previewNextDelay(open.open, false, true, 0, 30, 0))
        assertEquals(67L, previewFramePeriodMs(15))
        assertEquals(34L, previewFramePeriodMs(30))
        assertEquals(17L, previewFramePeriodMs(60))
        assertEquals(30, previewFps(999))
        assertEquals(29L, previewNextDelay(open.open, true, true, 0, 30, 5))
        assertEquals(0L, previewNextDelay(open.open, true, true, 0, 30, 100))
        for (retry in 0..2) assertEquals(34L, previewNextDelay(open.open, false, false, retry, 30, 0))
        assertNull(previewNextDelay(open.open, true, false, 3, 30, 0))
    }

    @Test fun oldReversedAnchorsAndFixedLeft() {
        val source = PhotoScene(crop = PhotoCrop(.8f, .2f, .7f, .9f))
        val normalized = previewScene(source)
        assertEquals(.2f, normalized.crop.horizontalStart, 0f)
        assertEquals(.8f, normalized.crop.horizontalEnd, 0f)
        assertEquals(.2f, normalized.crop.horizontalAnchor, 0f)
        assertEquals(.7f, normalized.crop.verticalAnchor, 0f)
        assertEquals(.8f, previewScene(source.copy(crop = source.crop.copy(launcherOffset = 1f))).crop.horizontalAnchor, 0.000001f)
        assertEquals(.8f, source.crop.horizontalStart, 0f)
        assertEquals(.4f, previewScene(PhotoScene(crop = PhotoCrop(.4f, .4f))).crop.horizontalAnchor, 0f)
    }
}
