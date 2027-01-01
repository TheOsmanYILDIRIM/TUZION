package io.github.theosmanyildirim.tuzion.ui

import io.github.theosmanyildirim.tuzion.graphics.PhotoCrop
import io.github.theosmanyildirim.tuzion.graphics.coverCrop
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class EditorRect(val x: Float, val y: Float, val w: Float, val h: Float)
internal enum class FrameHandle { START, END }

/** Fit in viewport pixels, then scale about the center and clamp translation. */
internal fun fitViewport(iw: Float, ih: Float, vw: Float, vh: Float,
    zoom: Float = 1f, panX: Float = 0f, panY: Float = 0f): EditorRect {
    require(iw > 0 && ih > 0 && vw > 0 && vh > 0)
    val scale = minOf(vw / iw, vh / ih) * zoom.coerceIn(1f, 4f)
    val w = iw * scale
    val h = ih * scale
    val dx = ((w - vw) / 2f).coerceAtLeast(0f)
    val dy = ((h - vh) / 2f).coerceAtLeast(0f)
    return EditorRect((vw - w) / 2f + panX.coerceIn(-dx, dx),
        (vh - h) / 2f + panY.coerceIn(-dy, dy), w, h)
}

internal fun frameOutline(iw: Int, ih: Int, aspect: Float, image: EditorRect, anchor: Float, y: Float): EditorRect {
    // Same cover ratio as the renderer, independent of zoom and editor orientation.
    val a = LocalItem.anchor(anchor)
    val c = coverCrop(iw, ih, (aspect * 10000).toInt().coerceAtLeast(1), 10000,
        PhotoCrop(a, a, LocalItem.anchor(y), a))
    return EditorRect(image.x + c.x * image.w, image.y + c.y * image.h, c.width * image.w, c.height * image.h)
}

internal fun dragAnchor(handle: FrameHandle, start: Float, end: Float, deltaPixels: Float, travel: Float): Float {
    if (travel <= .001f || !deltaPixels.isFinite()) return if (handle == FrameHandle.START) start else end
    return if (handle == FrameHandle.START) (start + deltaPixels / travel).coerceIn(0f, end)
        else (end + deltaPixels / travel).coerceIn(start, 1f)
}

internal fun nearestHandle(x: Float, y: Float, left: EditorRect, right: EditorRect, radius: Float): FrameHandle? {
    // Handles at opposite corners stay distinguishable even at equal anchors.
    fun distance(ax: Float, ay: Float) = abs(x - ax) + abs(y - ay)
    val a = distance(left.x, left.y)
    val b = distance(right.x + right.w, right.y + right.h)
    return when {
        a <= radius && a <= b -> FrameHandle.START
        b <= radius -> FrameHandle.END
        else -> null
    }
}


/** Saved in source UV, never in pixels or a tool-specific child. */
internal data class CanvasFocus(val scale: Float = 1f, val u: Float = .5f, val v: Float = .5f)

/** The exact rounded GLES surface extent and its source crop, shared by every overlay. */
internal data class CanvasProjection(
    val viewportWidth: Int, val viewportHeight: Int,
    val baseWidth: Int, val baseHeight: Int,
    val crop: io.github.theosmanyildirim.tuzion.graphics.CropRect,
    val display: EditorRect, val image: EditorRect,
) {
    fun sourceAt(x: Float, y: Float): io.github.theosmanyildirim.tuzion.regional.UV? {
        if (x !in 0f..viewportWidth.toFloat() || y !in 0f..viewportHeight.toFloat() ||
            x !in display.x..(display.x + display.w) || y !in display.y..(display.y + display.h)) return null
        return io.github.theosmanyildirim.tuzion.regional.UV(
            ((x - image.x) / image.w).coerceIn(0f, 1f), ((y - image.y) / image.h).coerceIn(0f, 1f))
    }
    fun point(uv: io.github.theosmanyildirim.tuzion.regional.UV) =
        io.github.theosmanyildirim.tuzion.regional.ViewPoint(image.x + uv.x * image.w, image.y + uv.y * image.h)
}

internal fun canvasProjection(iw: Int, ih: Int, vw: Int, vh: Int, aspect: Float,
    crop: PhotoCrop, focus: CanvasFocus): CanvasProjection {
    require(iw > 0 && ih > 0 && vw > 0 && vh > 0 && aspect.isFinite() && aspect > 0)
    val bw = minOf(vw.toFloat(), vh * aspect).roundToInt().coerceIn(1, vw)
    val bh = (bw / aspect).roundToInt().coerceIn(1, vh)
    val c = coverCrop(iw, ih, bw, bh, crop)
    val z = focus.scale.coerceIn(1f, 8f)
    val w = bw * z
    val h = bh * z
    fun origin(extent: Float, window: Int, at: Float): Float =
        if (extent <= window) (window - extent) / 2f
        else (window / 2f - at * extent).coerceIn(window - extent, 0f)
    val x = origin(w, vw, (focus.u - c.x) / c.width)
    val y = origin(h, vh, (focus.v - c.y) / c.height)
    val display = EditorRect(x, y, w, h)
    val image = EditorRect(x - c.x * w / c.width, y - c.y * h / c.height, w / c.width, h / c.height)
    return CanvasProjection(vw, vh, bw, bh, c, display, image)
}

/** Keep the source point under the moving centroid; clamp only the effective focal point.
 * Resizing/recomposing alone never writes back the clamped point or resets saved focus.
 */
internal fun moveCanvasFocus(focus: CanvasFocus, projection: CanvasProjection,
    oldX: Float, oldY: Float, newX: Float, newY: Float, factor: Float): CanvasFocus {
    if (!factor.isFinite() || factor <= 0f || listOf(oldX, oldY, newX, newY).any { !it.isFinite() }) return focus
    val z = (focus.scale * factor).coerceIn(1f, 8f)
    val c = projection.crop
    val image = projection.image
    val u = ((oldX - image.x) / image.w).coerceIn(c.x, c.x + c.width)
    val v = ((oldY - image.y) / image.h).coerceIn(c.y, c.y + c.height)
    fun axis(source: Float, position: Float, window: Int, extent: Float, lo: Float, span: Float): Float {
        if (extent <= window) return (lo + span * .5f).coerceIn(0f, 1f)
        val half = span * window / (2f * extent)
        return (source + (window / 2f - position) * span / extent)
            .coerceIn(lo + half, lo + span - half).coerceIn(0f, 1f)
    }
    return CanvasFocus(z, axis(u, newX, projection.viewportWidth, projection.baseWidth * z, c.x, c.width),
        axis(v, newY, projection.viewportHeight, projection.baseHeight * z, c.y, c.height))
}

/** Hit the same clamped dots that the canvas actually draws, even when zoomed in. */
internal fun nearestVisibleHandle(x: Float, y: Float, left: EditorRect, right: EditorRect,
    w: Float, h: Float, inset: Float, radius: Float): FrameHandle? {
    fun clampX(v: Float) = v.coerceIn(inset,maxOf(inset,w-inset))
    fun clampY(v: Float) = v.coerceIn(inset,maxOf(inset,h-inset))
    val a = abs(x-clampX(left.x))+abs(y-clampY(left.y))
    val b = abs(x-clampX(right.x+right.w))+abs(y-clampY(right.y+right.h))
    return when {
        a <= radius && a <= b -> FrameHandle.START
        b <= radius -> FrameHandle.END
        else -> null
    }
}
