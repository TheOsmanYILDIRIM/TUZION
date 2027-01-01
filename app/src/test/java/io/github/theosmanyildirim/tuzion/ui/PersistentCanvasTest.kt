package io.github.theosmanyildirim.tuzion.ui

import io.github.theosmanyildirim.tuzion.graphics.PhotoCrop
import io.github.theosmanyildirim.tuzion.regional.*
import org.junit.Assert.*
import org.junit.Test

class PersistentCanvasTest {
    @Test fun focalPointSurvivesToolPanelAndOrientationConstraints() {
        val focus = CanvasFocus(3f,.47f,.6f)
        val a = canvasProjection(800,1200,720,1280,800f/1200,PhotoCrop(),focus)
        val b = canvasProjection(800,1200,720,800,800f/1200,PhotoCrop(),focus)
        val c = canvasProjection(800,1200,1280,720,800f/1200,PhotoCrop(),focus)
        assertEquals(.47f,a.sourceAt(360f,640f)!!.x,.001f)
        assertEquals(.6f,a.sourceAt(360f,640f)!!.y,.001f)
        assertEquals(.47f,b.sourceAt(360f,400f)!!.x,.001f)
        assertEquals(.6f,b.sourceAt(360f,400f)!!.y,.001f)
        assertEquals(.47f,c.sourceAt(640f,360f)!!.x,.02f)
        assertEquals(.6f,c.sourceAt(640f,360f)!!.y,.001f)
        assertEquals(a,canvasProjection(800,1200,720,1280,800f/1200,PhotoCrop(),focus))
    }
    @Test fun pinchKeepsSourcePointAndPaintingMapsToSameUv() {
        val f = CanvasFocus(2f,.5f,.5f)
        val a = canvasProjection(800,1200,721,1281,800f/1200,PhotoCrop(),f)
        val uv = a.sourceAt(300f,590f)!!
        val next = moveCanvasFocus(f,a,300f,590f,340f,630f,1.4f)
        val b = canvasProjection(800,1200,721,1281,800f/1200,PhotoCrop(),next)
        val mapped = b.point(uv)
        assertEquals(340f,mapped.x,.01f)
        assertEquals(630f,mapped.y,.01f)
        assertEquals(uv.x,b.sourceAt(mapped.x,mapped.y)!!.x,.0001f)
        assertEquals(uv.y,b.sourceAt(mapped.x,mapped.y)!!.y,.0001f)
    }
    @Test fun actualCropAndLetterboxUseExactRendererProjection() {
        val v = canvasProjection(1600,900,720,1280,.45f,PhotoCrop(.7f,.7f,.5f,.7f),CanvasFocus())
        assertNull(v.sourceAt(0f,0f))
        val center = v.sourceAt(360f,640f)!!
        assertEquals(v.crop.x + v.crop.width/2,center.x,.0001f)
        assertEquals(v.crop.y + v.crop.height/2,center.y,.0001f)
        val p = v.point(center)
        assertEquals(360f,p.x,.001f)
        assertEquals(640f,p.y,.001f)
    }
    @Test fun zoomedHandleHitMatchesClampedDisplayedDot() {
        val left = EditorRect(-400f,-100f,500f,700f)
        val right = EditorRect(400f,0f,500f,700f)
        assertEquals(FrameHandle.START,nearestVisibleHandle(9f,9f,left,right,720f,640f,9f,34f))
        assertEquals(FrameHandle.END,nearestVisibleHandle(711f,631f,left,right,720f,640f,9f,34f))
    }
    @Test fun provisionalRastersNeverAccumulateOpacityOrMutateOriginal() {
        val initial = RegionMask.empty(40,40)
        val style = RegionBrush(radius=.1f,strength=.4f)
        val point = UV(.5f,.5f)
        val first = paintMask(initial,listOf(point),style)
        val final = paintMask(initial,listOf(point,point),style)
        assertArrayEquals(first.copyWeights(),final.copyWeights())
        assertTrue(initial.isEmpty)
        assertTrue(!final.isEmpty)
        val incorrectlyAccumulated = paintMask(first,listOf(point),style)
        assertTrue(incorrectlyAccumulated.weight(20,20) > final.weight(20,20))
    }
}
