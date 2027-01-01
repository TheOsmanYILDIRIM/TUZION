package io.github.theosmanyildirim.tuzion.regional

import android.graphics.Bitmap
import android.graphics.ColorSpace

/** Call on a worker. Caller owns the result and keeps it live through synchronous GLES upload. */
fun RegionMask.toOpaqueBitmap(): Bitmap = weightsBitmap(width,height,copyWeights())

private fun weightsBitmap(width: Int, height: Int, bytes: ByteArray): Bitmap {
    val pixels = IntArray(bytes.size) { i ->
        val v = bytes[i].toInt() and 255
        (0xff000000.toInt()) or (v shl 16) or (v shl 8) or v
    }
    val bitmap = Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888,false,
        ColorSpace.get(ColorSpace.Named.SRGB))
    bitmap.setPixels(pixels,0,width,0,0,width,height)
    bitmap.setHasAlpha(false)
    return bitmap
}

/** Shared worker-side conversion for editor and wallpaper, including effective layer falloff. */
fun RegionRenderLayer.toOpaqueBitmap(): Bitmap = weightsBitmap(mask.width,mask.height,
    effectiveMaskWeights(mask,edgeSoftness,spread))
