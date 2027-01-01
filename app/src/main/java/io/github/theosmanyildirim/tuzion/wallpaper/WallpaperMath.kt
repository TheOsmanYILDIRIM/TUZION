package io.github.theosmanyildirim.tuzion.wallpaper

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

internal fun anchor(value: Float, fallback: Float = .5f): Float =
    if (value.isFinite()) value.coerceIn(0f, 1f) else fallback

internal fun scrollFraction(offset: Float, step: Float): Float? =
    offset.takeIf { it.isFinite() && it in 0f..1f && step.isFinite() && step > 0f && step <= 1f }

/** Physical left and right home-screen pages, independent of the order of old stored endpoints. */
internal fun pageAnchors(first: Float, second: Float): Pair<Float, Float> {
    val a = anchor(first)
    val b = anchor(second)
    return min(a, b) to max(a, b)
}

internal data class Cover(val scale: Float, val left: Float, val top: Float)

/** Destination transform in surface pixels. Missing launcher scroll uses configured start. */
internal fun cover(
    imageWidth: Int, imageHeight: Int, width: Int, height: Int,
    start: Float, end: Float, y: Float, fraction: Float?
): Cover {
    require(imageWidth > 0 && imageHeight > 0 && width > 0 && height > 0)
    val scale = max(width.toFloat() / imageWidth, height.toFloat() / imageHeight)
    val (left, right) = pageAnchors(start, end)
    val x = left + (right - left) * (fraction?.let { anchor(it, 0f) } ?: 0f)
    return Cover(scale, -(imageWidth * scale - width).coerceAtLeast(0f) * x,
        -(imageHeight * scale - height).coerceAtLeast(0f) * anchor(y))
}

internal data class DecodeSize(val width: Int, val height: Int)

/** Preserve aspect and avoid upscaling; cap one decode at 8 MP and 4096px per side. */
internal fun decodeSize(iw: Int, ih: Int, w: Int, h: Int): DecodeSize {
    require(iw > 0 && ih > 0 && w > 0 && h > 0)
    val scale = minOf(1.0, max(w.toDouble() / iw, h.toDouble() / ih),
        4096.0 / max(iw, ih), sqrt(8_000_000.0 / (iw.toDouble() * ih)))
    return DecodeSize(max(1, floor(iw * scale).toInt()), max(1, floor(ih * scale).toInt()))
}

/** Used on the engine's main looper. Each surface epoch invalidates asynchronous work. */
internal class RenderGate {
    var generation: Long = 0
        private set
    var visible = false
    var interactive = false
    var surfaceReady = false
        private set
    var destroyed = false
        private set

    val open: Boolean get() = visible && interactive && surfaceReady && !destroyed

    fun surface(ready: Boolean) {
        generation++
        surfaceReady = ready && !destroyed
    }

    fun destroy() {
        generation++
        destroyed = true
        surfaceReady = false
        visible = false
    }

    fun accepts(epoch: Long): Boolean = open && generation == epoch
}
