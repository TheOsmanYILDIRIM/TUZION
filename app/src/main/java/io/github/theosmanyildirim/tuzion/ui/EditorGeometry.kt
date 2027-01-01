package io.github.theosmanyildirim.tuzion.ui

import io.github.theosmanyildirim.tuzion.graphics.PhotoCrop
import io.github.theosmanyildirim.tuzion.graphics.coverCrop
import kotlin.math.abs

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
