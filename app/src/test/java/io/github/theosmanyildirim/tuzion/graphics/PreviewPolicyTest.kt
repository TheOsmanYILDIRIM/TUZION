package io.github.theosmanyildirim.tuzion.graphics

import org.junit.Assert.*
import org.junit.Test
import io.github.theosmanyildirim.tuzion.regional.RegionRenderInput
import io.github.theosmanyildirim.tuzion.regional.RegionMask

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

    @Test fun regionalOnlyMotionUsesActualUploadedGate() {
        val grade = PhotoScene(contrast = 1.3f, temperature = .5f, shadows = .2f, highlights = -.2f)
        assertFalse(previewMotion(grade, false))
        assertTrue(previewMotion(grade, true))
        assertNull(previewNextDelay(true, previewMotion(grade, false), true, 0, 60, 0))
        assertEquals(17L, previewNextDelay(true, previewMotion(grade, true), true, 0, 60, 0))
        assertNull(previewNextDelay(false, previewMotion(grade, true), true, 0, 60, 0))
    }

    @Test fun maskCacheRevisionSourceNullAndReupload() {
        val cache = PreviewRegionalCache()
        val m = RegionMask.empty(20, 10)
        val region = RegionRenderInput("source-a", RegionalScene(motion = RegionalMotion(amplitude = .01f)), m)
        assertTrue(cache.needsMasks(region.maskKey))
        assertTrue(cache.needsScene(region.scene))
        cache.markScene(region.scene)
        cache.markMasks(region.maskKey)
        assertFalse(cache.needsScene(region.scene))
        assertFalse(cache.needsMasks(region.maskKey))
        val changed = region.copy(scene = RegionalScene(motion = RegionalMotion(amplitude = .02f)))
        assertTrue(cache.needsScene(changed.scene))
        assertFalse(cache.needsMasks(changed.maskKey))
        val next = region.copy(motionMask = RegionMask.empty(20, 10))
        assertTrue(cache.needsMasks(next.maskKey))
        assertTrue(cache.needsMasks(region.copy(sourceId = "source-b").maskKey))
        assertTrue(cache.needsMasks(RegionRenderInput("source-a").maskKey))
        assertTrue(cache.needsMasks(region.copy(emitterMask = RegionMask.empty(20, 10)).maskKey))
        // Photo replacement and EGL producer recreation invoke invalidate().
        repeat(2) {
            cache.invalidate()
            assertTrue(cache.needsScene(region.scene))
            assertTrue(cache.needsMasks(region.maskKey))
            cache.markScene(region.scene)
            cache.markMasks(region.maskKey)
        }
        val empty = RegionRenderInput("source-a")
        cache.markScene(empty.scene)
        cache.markMasks(empty.maskKey)
        assertFalse(cache.needsMasks(empty.maskKey))
        assertFalse(cache.needsScene(empty.scene))
    }

    @Test fun mailboxKeysAndStaleVisibilityDisposal() {
        val photo = Any()
        val scene = PhotoScene()
        val mask = RegionMask.empty(32, 16)
        val region = RegionRenderInput("source", motionMask = mask)
        val duplicate = region.copy(motionMask = RegionMask.fromWeights(mask.width, mask.height,
            mask.copyWeights(), mask.revision))
        assertTrue(previewSameInput(photo, scene, 30, region, photo, scene, 30, duplicate))
        assertFalse(previewSameInput(photo, scene, 30, region, Any(), scene, 30, region))
        assertFalse(previewSameInput(photo, scene, 30, region, photo, scene, 30, region.copy(sourceId = "other")))
        assertFalse(previewSameInput(photo, scene, 30, region, photo, scene, 15, region))
        assertFalse(previewSameInput(photo, scene, 30, region, photo, scene.copy(contrast = 1.1f), 30, region))
        assertFalse(previewSameInput(photo, scene, 30, region, photo, scene, 30, region.copy(overflowIds = listOf("extra"))))
        assertTrue(previewAccepts(7, 7, true, false))
        assertFalse(previewAccepts(7, 8, true, false))
        assertFalse(previewAccepts(7, 7, false, false))
        assertFalse(previewAccepts(7, 7, true, true))
    }

    @Test fun clockPauseEditResumeAndHiddenNoCatchup() {
        val clock = PreviewAnimationClock()
        fun gate(now: Long, visible: Boolean = true, playing: Boolean = true, surface: Boolean = true,
                 disposed: Boolean = false) =
            clock.setRunning(now, previewClockRunning(visible, disposed, surface, playing))
        gate(100, visible = false)
        assertEquals(0L, clock.time(1000))
        gate(1000)
        assertEquals(200L, clock.time(1200))
        gate(1250, playing = false)
        assertEquals(250L, clock.time(1300))
        // Paused color, crop and mask edits all draw at exactly the same phase.
        repeat(100) { i ->
            gate(1400L + i, playing = false)
            assertEquals(250L, clock.time(1400L + i))
        }
        gate(5000)
        assertEquals(250L, clock.time(5000))
        assertEquals(350L, clock.time(5100))
        gate(5200, visible = false)
        assertEquals(450L, clock.time(9000))
        gate(9000, surface = false)
        assertEquals(450L, clock.time(10000))
        gate(10000)
        assertEquals(450L, clock.time(10000))
        assertEquals(550L, clock.time(10100))
        gate(10100, disposed = true)
        assertEquals(550L, clock.time(50000))
    }

    @Test fun rapidEditsRetainEarliestCallbackAndPaceDirtyFrames() {
        val queue = PreviewFrameQueue()
        assertEquals(0L, previewDirtyDelay(100, -1, 30))
        assertEquals(24L, previewDirtyDelay(110, 100, 30))
        assertEquals(57L, previewDirtyDelay(110, 100, 15))
        assertEquals(7L, previewDirtyDelay(110, 100, 60))
        assertTrue(queue.offer(134))
        repeat(200) { assertFalse(queue.offer(134L + it)) }
        assertTrue(queue.offer(120)) // urgent surface/gate event advances deadline
        assertFalse(queue.offer(120))
        queue.take()
        assertTrue(queue.offer(134)) // final edit always has a slot
        queue.take()
        assertTrue(queue.offer(200))
        assertNull(previewNextDelay(true, false, true, 0, 60, 0))
    }

    @Test fun sourceIdentityAndEditEpochRemainSeparate() {
        val photo = Any()
        assertTrue(previewSameSource(photo, "a", photo, "a"))
        assertFalse(previewSameSource(photo, "a", photo, "b"))
        assertFalse(previewSameSource(photo, "a", Any(), "a"))
        // Same-source slider serial can advance while the epoch stays stable.
        assertTrue(previewAccepts(8, 8, true, false))
        // Source/generation/visibility/play transition invalidates old in-flight work.
        assertFalse(previewAccepts(8, 9, true, false))
        assertFalse(previewAccepts(8, 8, false, false))
        assertFalse(previewAccepts(8, 8, true, true))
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
    @Test fun fullStackInputAndPartialMaskCacheTrackEveryLayer() {
        val mask = RegionMask.fromWeights(2, 2, byteArrayOf(-1, -1, 0, 0))
        val layers = (0..7).map { i ->
            io.github.theosmanyildirim.tuzion.regional.RegionRenderLayer(
                RegionalLayerScene("layer-$i", motion = RegionalMotion(amplitude = .01f)), mask)
        }
        val input = RegionRenderInput("source", layers = layers)
        val cache = PreviewRegionalCache()
        assertTrue(cache.needsLayerMasks(input.layerMaskKey))
        assertTrue(cache.retainedLayers(input.layerMaskKey).isEmpty())
        cache.markLayerMasks(input.layerMaskKey)
        cache.markLayerScene(input.layerScenes)
        assertFalse(cache.needsLayerScene(input.layerScenes))
        val reorder = input.copy(layers = layers.reversed())
        assertTrue(cache.needsLayerScene(reorder.layerScenes))
        assertFalse(cache.needsLayerMasks(reorder.layerMaskKey))
        val next = input.copy(layers = layers.dropLast(1) + layers.last().copy(
            mask = RegionMask.fromWeights(2, 2, byteArrayOf(0, -1, -1, 0))))
        assertTrue(cache.needsLayerMasks(next.layerMaskKey))
        assertEquals(7, cache.retainedLayers(next.layerMaskKey).size)
        val photo = Any()
        assertFalse(previewSameInput(photo, PhotoScene(), 30, input, photo, PhotoScene(), 30, next))
        assertFalse(previewSameInput(photo, PhotoScene(), 30, input, photo, PhotoScene(), 30, reorder))
        assertTrue(cache.retainedLayers(next.copy(sourceId = "other").layerMaskKey).isEmpty())
        cache.invalidate()
        assertTrue(cache.retainedLayers(next.layerMaskKey).isEmpty())
    }

    @Test fun producerRecoverySurvivesCoalescedHideAndShow() {
        assertFalse(previewProducerNeedsReset(7, 7, true, false))
        assertTrue(previewProducerNeedsReset(7, 8, true, false))
        assertTrue(previewProducerNeedsReset(7, 7, false, false))
        assertTrue(previewProducerNeedsReset(7, 7, true, true))
        assertFalse(previewProducerNeedsReset(null, 8, true, false))
        assertFalse(previewProducerNeedsReset(8, 8, true, false))
    }

    @Test fun interruptedSceneRemovalCannotRetainDeletedGpuMask() {
        val mask = RegionMask.fromWeights(2, 2, byteArrayOf(-1, -1, 0, 0))
        val layer = io.github.theosmanyildirim.tuzion.regional.RegionRenderLayer(
            RegionalLayerScene("a", motion = RegionalMotion(amplitude = .01f)), mask)
        val other = layer.copy(scene = RegionalLayerScene("b", motion = RegionalMotion(amplitude = .01f)))
        val input = RegionRenderInput("source", layers = listOf(layer, other))
        val cache = PreviewRegionalCache()
        cache.markLayerScene(input.layerScenes)
        cache.markLayerMasks(input.layerMaskKey)
        cache.markLayerScene(listOf(other.scene)) // scene committed, upload interrupted
        cache.markLayerScene(input.layerScenes) // same ID/revision comes back
        assertTrue(cache.needsLayerMasks(input.layerMaskKey))
        assertEquals(setOf("b"), cache.retainedLayers(input.layerMaskKey))
        cache.markLayerMasks(input.layerMaskKey)
        val soft = input.copy(layers = listOf(layer.copy(edgeSoftness = .02f), other))
        assertTrue(cache.needsLayerMasks(soft.layerMaskKey))
        assertEquals(setOf("b"), cache.retainedLayers(soft.layerMaskKey))
        cache.markLayerScene(listOf(RegionalLayerScene("a",
            emitter = RegionalEmitter(count = 20)), other.scene))
        cache.markLayerScene(input.layerScenes)
        assertTrue(cache.needsLayerMasks(input.layerMaskKey))
        assertEquals(setOf("b"), cache.retainedLayers(input.layerMaskKey))
    }

    @Test fun fullWorkspaceGpuPlacementClipsWithoutOversizedViewport() {
        val fit = PreviewPlacement(400, 640, .25f, .10f, .5f, .8f)
        assertEquals(PreviewScissor(200, 80, 400, 640), fit.scissor(800,800))
        val zoom = PreviewPlacement(400,640,-1.5f,-2f,4f,5f)
        assertEquals(PreviewScissor(0,0,800,800), zoom.scissor(800,800))
        val partial = PreviewPlacement(400,640,.25f,-.25f,.5f,1f)
        assertEquals(PreviewScissor(200,200,400,600), partial.scissor(800,800))
    }

    @Test fun zoomVisibleQuadRetainsOriginalSourceCoordinates() {
        val fit = PreviewPlacement(400,640,.25f,.10f,.5f,.8f)
        val zoom = PreviewPlacement(400,640,-1.5f,-2f,4f,5f)
        val q = zoom.visibleQuad()
        assertEquals(CropRect(0f,0f,1f,1f), q)
        assertEquals(.375f, (q.x-zoom.left)/zoom.width, .00001f)
        assertEquals(.4f, (q.y-zoom.top)/zoom.height, .00001f)
        assertEquals(.625f, (q.x+q.width-zoom.left)/zoom.width, .00001f)
        assertEquals(.6f, (q.y+q.height-zoom.top)/zoom.height, .00001f)
        val f = fit.visibleQuad()
        assertEquals(.25f, f.x, .00001f)
        assertEquals(.10f, f.y, .00001f)
        assertEquals(.5f, f.width, .00001f)
        assertEquals(.8f, f.height, .00001f)
        val clock = PreviewAnimationClock()
        clock.setRunning(100L,true)
        repeat(30) { clock.setRunning(200L+it,true) }
        assertEquals(900L,clock.time(1000L))
    }

}
