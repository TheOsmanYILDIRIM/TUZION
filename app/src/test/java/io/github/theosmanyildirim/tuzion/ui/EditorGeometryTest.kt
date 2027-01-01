package io.github.theosmanyildirim.tuzion.ui

import io.github.theosmanyildirim.tuzion.graphics.PhotoCrop
import io.github.theosmanyildirim.tuzion.graphics.coverCrop
import org.junit.Assert.*
import org.junit.Test

class EditorGeometryTest {
    @Test fun portraitAndLandscapeFitKeepAllSourcePixels() {
        val portrait = fitViewport(800f, 1200f, 720f, 1280f)
        assertEquals(0f, portrait.x, .001f)
        assertEquals(100f, portrait.y, .001f)
        assertEquals(720f, portrait.w, .001f)
        assertEquals(1080f, portrait.h, .001f)
        val landscape = fitViewport(800f, 1200f, 1280f, 720f)
        assertEquals(400f, landscape.x, .001f)
        assertEquals(480f, landscape.w, .001f)
        val wide = fitViewport(1200f, 800f, 720f, 1280f)
        assertEquals(400f, wide.y, .001f)
        assertEquals(480f, wide.h, .001f)
    }
    @Test fun zoomPanClampedAndDoesNotAffectSourceCrop() {
        val v = fitViewport(800f, 1200f, 720f, 1280f, 2f, 9999f, -9999f)
        assertEquals(0f, v.x, .001f)
        assertEquals(-880f, v.y, .001f)
        val outline = frameOutline(800, 1200, .45f, v, .5f, .4f)
        val c = coverCrop(800, 1200, 4500, 10000, PhotoCrop(.5f, .5f, .4f, .5f))
        assertEquals(c.x, (outline.x - v.x) / v.w, .0001f)
        assertEquals(c.y, (outline.y - v.y) / v.h, .0001f)
        assertEquals(c.width, outline.w / v.w, .0001f)
    }
    @Test fun handlesCannotCrossAndEqualEndpointsRemainDistinct() {
        assertEquals(.7f, dragAnchor(FrameHandle.START, .2f, .7f, 1000f, 100f), 0f)
        assertEquals(.2f, dragAnchor(FrameHandle.END, .2f, .7f, -1000f, 100f), 0f)
        assertEquals(.5f, dragAnchor(FrameHandle.START, .5f, .5f, 50f, 0f), 0f)
        val rect = EditorRect(10f, 10f, 200f, 400f)
        assertEquals(FrameHandle.START, nearestHandle(10f, 10f, rect, rect, 34f))
        assertEquals(FrameHandle.END, nearestHandle(210f, 410f, rect, rect, 34f))
        assertNull(nearestHandle(100f, 100f, rect, rect, 34f))
    }
    @Test fun identitySnapIsExact() {
        assertEquals(1f, snapIdentity(1.005f, 1f, 0f..2f), 0f)
        assertEquals(0f, snapIdentity(.01f, 0f, -2f..2f), 0f)
        assertEquals(.7f, snapIdentity(.7f, 1f, 0f..2f), 0f)
    }
}
