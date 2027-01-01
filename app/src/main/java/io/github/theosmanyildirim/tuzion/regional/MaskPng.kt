package io.github.theosmanyildirim.tuzion.regional

import java.io.*
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater

/** Canonical private PNG subset: 8-bit opaque grayscale, no ancillary data, filter 0, one IDAT. */
object MaskPng {
    const val MAX_BYTES = 2_100_000
    private val signature = byteArrayOf(137.toByte(),80,78,71,13,10,26,10)
    fun encode(mask: RegionMask): ByteArray {
        val result = ByteArrayOutputStream()
        val out = DataOutputStream(result)
        out.write(signature)
        val header = ByteArrayOutputStream()
        DataOutputStream(header).use {
            it.writeInt(mask.width); it.writeInt(mask.height)
            it.write(byteArrayOf(8,0,0,0,0))
        }
        chunk(out,"IHDR",header.toByteArray())
        val compressed = ByteArrayOutputStream()
        val data = mask.copyWeights()
        DeflaterOutputStream(compressed).use { zip ->
            for (row in 0 until mask.height) {
                zip.write(0); zip.write(data,row*mask.width,mask.width)
            }
        }
        chunk(out,"IDAT",compressed.toByteArray())
        chunk(out,"IEND",byteArrayOf())
        return result.toByteArray().also { require(it.size <= MAX_BYTES) }
    }

    private fun chunk(out: DataOutputStream, type: String, data: ByteArray) {
        val tag = type.toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply { update(tag); update(data) }
        out.writeInt(data.size); out.write(tag); out.write(data); out.writeInt(crc.value.toInt())
    }
    private fun readChunk(input: DataInputStream, expected: String, max: Int): ByteArray {
        val size = input.readInt()
        require(size in 0..max)
        val tag = ByteArray(4).also { input.readFully(it) }
        require(tag.contentEquals(expected.toByteArray(Charsets.US_ASCII)))
        val bytes = ByteArray(size).also { input.readFully(it) }
        val crc = CRC32().apply { update(tag); update(bytes) }
        require(input.readInt() == crc.value.toInt()) { "Invalid PNG CRC" }
        return bytes
    }
    fun decode(bytes: ByteArray, revision: String): RegionMask {
        require(bytes.size in 1..MAX_BYTES && validId(revision))
        val input = DataInputStream(ByteArrayInputStream(bytes))
        require(ByteArray(8).also { input.readFully(it) }.contentEquals(signature))
        val header = readChunk(input,"IHDR",13)
        require(header.size == 13)
        val h = DataInputStream(ByteArrayInputStream(header))
        val w = h.readInt(); val height = h.readInt()
        require(w in 1..MAX_MASK_SIDE && height in 1..MAX_MASK_SIDE)
        require(ByteArray(5).also { h.readFully(it) }.contentEquals(byteArrayOf(8,0,0,0,0)))
        val idat = readChunk(input,"IDAT",MAX_BYTES)
        require(readChunk(input,"IEND",0).isEmpty() && input.read() == -1)
        val raw = ByteArray((w+1)*height)
        val inflater = Inflater()
        try {
            inflater.setInput(idat)
            var offset = 0
            while (offset < raw.size) {
                val n = inflater.inflate(raw,offset,raw.size-offset)
                require(n > 0) { "Truncated PNG" }
                offset += n
            }
            require(inflater.inflate(ByteArray(1)) == 0 && inflater.finished() && inflater.remaining == 0)
        } finally { inflater.end() }
        val weights = ByteArray(w*height)
        for (row in 0 until height) {
            require(raw[row*(w+1)] == 0.toByte())
            raw.copyInto(weights,row*w,row*(w+1)+1,(row+1)*(w+1))
        }
        return RegionMask.fromWeights(w,height,weights,revision)
    }
}
