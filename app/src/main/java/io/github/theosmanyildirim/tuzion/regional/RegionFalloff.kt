package io.github.theosmanyildirim.tuzion.regional

import kotlin.math.*

/**
 * Derived source-space weights, never saved into the raw mask. Call on a worker.
 * Exact Euclidean nearest-feature transform, two separable passes, O(width*height).
 * Positive spread explicitly allows expansion into erased zeros; at zero spread all
 * raw zeros remain exactly zero. Distances are measured from the half-pixel boundary.
 */
fun effectiveMaskWeights(mask: RegionMask, edgeSoftness: Float, spread: Float): ByteArray {
    require(edgeSoftness.isFinite() && edgeSoftness in 0f..MAX_REGION_FALLOFF)
    require(spread.isFinite() && spread in 0f..MAX_REGION_FALLOFF)
    val raw = mask.copyWeights()
    if (mask.isEmpty || (edgeSoftness == 0f && spread == 0f)) return raw
    val w = mask.width; val h = mask.height
    val shortSide = min(w,h)
    val soft = edgeSoftness * shortSide
    val reach = spread * shortSide
    val result = raw.copyOf()
    if (soft > 0f) {
        val zeros = nearestFeature(raw,w,h,false)
        for (i in raw.indices) {
            val a = raw[i].toInt() and 255
            val j = zeros[i]
            if (a == 0 || j < 0) continue
            val inside = distance(i,j,w)
            result[i] = (a * smooth((inside+reach)/soft)).roundToInt().toByte()
        }
    }
    if (reach > 0f) {
        val painted = nearestFeature(raw,w,h,true)
        for (i in raw.indices) {
            if (raw[i] != 0.toByte()) continue
            val j = painted[i]
            if (j < 0) continue
            val d = distance(i,j,w)
            if (d >= reach) continue
            val taper = smooth(1f-d/reach)
            val edge = if (soft > 0f) smooth((reach-d)/soft) else 1f
            result[i] = ((raw[j].toInt() and 255)*taper*edge).roundToInt().toByte()
        }
    }
    return result
}

private fun smooth(v: Float): Float {
    val t = v.coerceIn(0f,1f)
    return t*t*(3f-2f*t)
}
private fun distance(i: Int, j: Int, w: Int): Float {
    val dx = i%w-j%w; val dy = i/w-j/w
    return (sqrt((dx*dx+dy*dy).toFloat())-.5f).coerceAtLeast(0f)
}

/** Index of nearest feature (or -1). Row scan followed by lower envelope of column parabolas. */
internal fun nearestFeature(raw: ByteArray,w: Int,h: Int,painted: Boolean): IntArray {
    require(w in 1..MAX_MASK_SIDE && h in 1..MAX_MASK_SIDE && raw.size == w*h)
    val rows = IntArray(raw.size) { -1 }
    val result = IntArray(raw.size) { -1 }
    for (y in 0 until h) {
        val offset = y*w
        var prior = -1
        for (x in 0 until w) {
            if ((raw[offset+x] != 0.toByte()) == painted) prior=x
            rows[offset+x]=prior
        }
        var next = -1
        for (x in w-1 downTo 0) {
            if ((raw[offset+x] != 0.toByte()) == painted) next=x
            val left=rows[offset+x]
            if (next >= 0 && (left < 0 || next-x < x-left)) rows[offset+x]=next
        }
    }
    val sites=IntArray(h)
    val costs=IntArray(h)
    val bounds=DoubleArray(h+1)
    for (x in 0 until w) {
        var k=-1
        for (y in 0 until h) {
            val nx=rows[y*w+x]
            if (nx < 0) continue
            val dx=x-nx
            val cost=dx*dx
            var intersection=Double.NEGATIVE_INFINITY
            while (k >= 0) {
                val q=sites[k]
                intersection=(cost+y*y-costs[k]-q*q).toDouble()/(2.0*(y-q))
                if (intersection > bounds[k]) break
                k--
            }
            k++
            sites[k]=y; costs[k]=cost
            bounds[k]=if (k==0) Double.NEGATIVE_INFINITY else intersection
            bounds[k+1]=Double.POSITIVE_INFINITY
        }
        if (k < 0) continue
        var q=0
        for (y in 0 until h) {
            while (q < k && bounds[q+1] < y) q++
            val sy=sites[q]
            result[y*w+x]=sy*w+rows[sy*w+x]
        }
    }
    return result
}
