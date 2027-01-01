package io.github.theosmanyildirim.tuzion.regional

import kotlin.math.*

data class UV(val x: Float, val y: Float) {
    init { require(x.isFinite() && y.isFinite() && x in 0f..1f && y in 0f..1f) }
}
data class ViewPoint(val x: Float, val y: Float)
data class RegionViewport(
    val sourceWidth: Int, val sourceHeight: Int, val width: Float, val height: Float,
    val zoom: Float = 1f, val panX: Float = 0f, val panY: Float = 0f,
) {
    init {
        require(sourceWidth > 0 && sourceHeight > 0 && width.isFinite() && width > 0f && height.isFinite() && height > 0f)
        require(zoom.isFinite() && zoom in 1f..8f && panX.isFinite() && panY.isFinite())
    }
    val scale = min(width / sourceWidth, height / sourceHeight) * zoom
    val imageWidth = sourceWidth * scale
    val imageHeight = sourceHeight * scale
    val left = (width - imageWidth) / 2f + panX
    val top = (height - imageHeight) / 2f + panY
    fun toView(uv: UV): ViewPoint = ViewPoint(left + uv.x * imageWidth, top + uv.y * imageHeight)
    fun toSource(x: Float, y: Float): UV? {
        if (!x.isFinite() || !y.isFinite() || x < left || x > left + imageWidth ||
            y < top || y > top + imageHeight) return null
        return UV(((x-left)/imageWidth).coerceIn(0f,1f), ((y-top)/imageHeight).coerceIn(0f,1f))
    }
    /** Pinch keeps the source point under the moving centroid unless clamped to image edges. */
    fun pinch(oldX: Float, oldY: Float, newX: Float, newY: Float, factor: Float): RegionViewport {
        if (!factor.isFinite() || factor <= 0f || listOf(oldX,oldY,newX,newY).any { !it.isFinite() }) return this
        val z = (zoom * factor).coerceIn(1f,8f)
        val ratio = z / zoom
        val cx = newX - width/2f - (oldX-width/2f-panX)*ratio
        val cy = newY - height/2f - (oldY-height/2f-panY)*ratio
        val maxX = max(0f, (imageWidth*ratio-width)/2f)
        val maxY = max(0f, (imageHeight*ratio-height)/2f)
        return copy(zoom = z, panX = cx.coerceIn(-maxX,maxX), panY = cy.coerceIn(-maxY,maxY))
    }
}

data class RegionBrush(
    val radius: Float = .035f, val strength: Float = 1f, val hardness: Float = .5f,
    val erase: Boolean = false,
) {
    init {
        require(radius.isFinite() && radius in .005f.. .2f)
        require(strength.isFinite() && strength in .01f..1f)
        require(hardness.isFinite() && hardness in 0f..1f)
    }
}

const val MAX_STROKE_POINTS = 2048
/** Null separates paths when a pointer leaves the image, so re-entry does not bridge outside. */
fun paintMask(mask: RegionMask, points: List<UV?>, brush: RegionBrush): RegionMask {
    require(points.size <= MAX_STROKE_POINTS)
    val w = mask.width; val h = mask.height
    val radius = max(.75f, brush.radius * min(w,h))
    // Maximum coverage of one stroke, not accumulation per sampled event.
    val coverage = ByteArray(w*h)
    var pixelBudget = 48_000_000L
    fun stamp(x: Float, y: Float) {
        val x0 = floor(x-radius-.5f).toInt().coerceAtLeast(0)
        val x1 = ceil(x+radius+.5f).toInt().coerceAtMost(w-1)
        val y0 = floor(y-radius-.5f).toInt().coerceAtLeast(0)
        val y1 = ceil(y+radius+.5f).toInt().coerceAtMost(h-1)
        pixelBudget -= (x1-x0+1).toLong()*(y1-y0+1)
        require(pixelBudget >= 0) { "Stroke exceeds pixel budget" }
        for (iy in y0..y1) for (ix in x0..x1) {
            val dx = ix+.5f-x; val dy = iy+.5f-y
            val d2 = dx*dx+dy*dy
            if (d2 >= radius*radius) continue
            val d = sqrt(d2)
            val inner = radius * brush.hardness
            val f = if (d <= inner || inner == radius) 1f else {
                val q = ((radius-d)/(radius-inner)).coerceIn(0f,1f)
                q*q*(3f-2f*q)
            }
            val a = (f*brush.strength*255).roundToInt()
            val i = iy*w+ix
            if (a > (coverage[i].toInt() and 255)) coverage[i] = a.toByte()
        }
    }
    var prev: UV? = null
    // A malicious or extremely long gesture cannot cause unbounded CPU work.
    var stepsLeft = 8192
    for (point in points) {
        if (point == null) { prev = null; continue }
        val x = point.x*w; val y = point.y*h
        val before = prev
        if (before == null) {
            stamp(x,y); stepsLeft--
        } else {
            val dx = x-before.x*w; val dy = y-before.y*h
            val n = ceil(hypot(dx,dy)/max(.5f,radius*.35f)).toInt().coerceAtLeast(1)
            require(n <= stepsLeft) { "Stroke exceeds raster budget" }
            for (i in 1..n) stamp(before.x*w + dx*i/n, before.y*h + dy*i/n)
            stepsLeft -= n
        }
        require(stepsLeft >= 0) { "Stroke exceeds raster budget" }
        prev = point
    }
    val weights = mask.copyWeights()
    var changed = false
    for (i in weights.indices) {
        val a = (coverage[i].toInt() and 255)/255f
        val old = weights[i].toInt() and 255
        val next = (if (brush.erase) old*(1f-a) else old+(255-old)*a).roundToInt()
        if (old != next) { weights[i] = next.toByte(); changed = true }
    }
    return if (changed) RegionMask.fromWeights(w,h,weights) else mask
}

/** 20 undo entries, at most 21 retained masks across undo/redo; no metadata undo. */
class MaskHistory(initial: RegionMask) {
    private val undo = java.util.ArrayDeque<RegionMask>()
    private val redo = java.util.ArrayDeque<RegionMask>()
    var current = initial
        private set
    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()
    fun commit(mask: RegionMask): RegionMask {
        require(mask.width == current.width && mask.height == current.height)
        if (mask.revision == current.revision) return current
        undo.addLast(current)
        if (undo.size > 20) undo.removeFirst()
        redo.clear()
        current = mask
        return current
    }
    fun undo(): RegionMask {
        if (undo.isNotEmpty()) { redo.addLast(current); current = undo.removeLast() }
        return current
    }
    fun redo(): RegionMask {
        if (redo.isNotEmpty()) { undo.addLast(current); current = redo.removeLast() }
        return current
    }
}
