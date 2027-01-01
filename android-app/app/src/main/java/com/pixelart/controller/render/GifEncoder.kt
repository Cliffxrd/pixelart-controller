package com.pixelart.controller.render

import java.io.ByteArrayOutputStream
import java.io.OutputStream

/**
 * Pure Kotlin GIF89a animated GIF encoder (JVM unit-testable, zero external deps).
 * Optimized for compact LED matrix frames such as 64x16.
 */
object GifEncoder {

    data class Frame(
        val argbPixels: IntArray,
        val delayMs: Int = 60,
    )

    fun encode(width: Int, height: Int, frames: List<Frame>, loopForever: Boolean = true): ByteArray {
        require(width in 1..65535 && height in 1..65535) { "Invalid GIF dimensions: ${width}x$height" }
        require(frames.isNotEmpty()) { "At least one frame is required" }

        val out = ByteArrayOutputStream()
        // Header
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))

        // Logical Screen Descriptor (no global color table; each frame writes its own compact LCT)
        writeShortLe(out, width)
        writeShortLe(out, height)
        out.write(0x70) // global color table flag = 0, color res = 7
        out.write(0x00) // bg color index
        out.write(0x00) // pixel aspect ratio

        // NETSCAPE2.0 loop extension
        if (loopForever && frames.size > 1) {
            out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
            out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
            out.write(byteArrayOf(0x03, 0x01, 0x00, 0x00, 0x00))
        }

        for (frame in frames) {
            require(frame.argbPixels.size == width * height) {
                "Frame pixel count ${frame.argbPixels.size} != ${width * height}"
            }
            val (palette, colorBits, indexed) = quantizeFrame(frame.argbPixels)
            val delayCs = (frame.delayMs / 10).coerceIn(2, 65535)

            // Graphic Control Extension (disposal = 2: restore to background)
            out.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x08))
            writeShortLe(out, delayCs)
            out.write(0x00) // transparent index (unused)
            out.write(0x00) // block terminator

            // Image Descriptor with Local Color Table
            val lctFlag = 0x80 or ((colorBits - 1).coerceIn(0, 7))
            out.write(0x2C)
            writeShortLe(out, 0) // left
            writeShortLe(out, 0) // top
            writeShortLe(out, width)
            writeShortLe(out, height)
            out.write(lctFlag)

            // Local Color Table
            val tableSize = 1 shl colorBits
            for (i in 0 until tableSize) {
                val rgb = if (i < palette.size) palette[i] else 0
                out.write((rgb ushr 16) and 0xFF)
                out.write((rgb ushr 8) and 0xFF)
                out.write(rgb and 0xFF)
            }

            // LZW image data
            val minCodeSize = colorBits.coerceAtLeast(2)
            out.write(minCodeSize)
            lzwEncode(indexed, minCodeSize, out)
            out.write(0x00) // block terminator
        }

        // Trailer
        out.write(0x3B)
        return out.toByteArray()
    }

    private data class QuantizedFrame(
        val palette: IntArray,
        val colorBits: Int,
        val indices: ByteArray,
    )

    private fun quantizeFrame(argbPixels: IntArray): QuantizedFrame {
        // Count opaque RGB colors (flatten alpha onto black)
        val counts = HashMap<Int, Int>(64)
        val opaque = IntArray(argbPixels.size)
        for (i in argbPixels.indices) {
            val px = argbPixels[i]
            val a = (px ushr 24) and 0xFF
            val rgb = if (a < 16) {
                0x000000
            } else if (a == 255) {
                px and 0xFFFFFF
            } else {
                val r = ((px ushr 16) and 0xFF) * a / 255
                val g = ((px ushr 8) and 0xFF) * a / 255
                val b = (px and 0xFF) * a / 255
                (r shl 16) or (g shl 8) or b
            }
            opaque[i] = rgb
            counts[rgb] = (counts[rgb] ?: 0) + 1
        }

        val paletteList: List<Int> = if (counts.size <= 256) {
            counts.keys.toList()
        } else {
            // Quantize to 6-level/5-bit top-256 most frequent buckets (clean for 64x16)
            val buckets = HashMap<Int, Int>(256)
            for (rgb in opaque) {
                val q = (rgb and 0xF8F8F8)
                buckets[q] = (buckets[q] ?: 0) + 1
            }
            buckets.entries.sortedByDescending { it.value }.take(256).map { it.key }
        }

        val palette = paletteList.toIntArray()
        var colorBits = 1
        while ((1 shl colorBits) < palette.size && colorBits < 8) colorBits++
        if (colorBits < 2) colorBits = 2 // LZW min code size >= 2 is safest across decoders

        val lookup = HashMap<Int, Int>(palette.size * 2)
        for (i in palette.indices) lookup[palette[i]] = i

        val indices = ByteArray(opaque.size)
        val nearestCache = HashMap<Int, Int>()
        for (i in opaque.indices) {
            val rgb = opaque[i]
            val exact = lookup[rgb]
            val idx = exact ?: nearestCache.getOrPut(rgb) { findNearestColor(rgb, palette) }
            indices[i] = idx.toByte()
        }

        return QuantizedFrame(palette, colorBits, indices)
    }

    private fun findNearestColor(rgb: Int, palette: IntArray): Int {
        val r = (rgb ushr 16) and 0xFF
        val g = (rgb ushr 8) and 0xFF
        val b = rgb and 0xFF
        var bestIdx = 0
        var bestDist = Int.MAX_VALUE
        for (i in palette.indices) {
            val p = palette[i]
            val dr = r - ((p ushr 16) and 0xFF)
            val dg = g - ((p ushr 8) and 0xFF)
            val db = b - (p and 0xFF)
            val d = dr * dr + dg * dg + db * db
            if (d < bestDist) {
                bestDist = d
                bestIdx = i
                if (d == 0) break
            }
        }
        return bestIdx
    }

    private fun lzwEncode(indices: ByteArray, minCodeSize: Int, out: OutputStream) {
        val clearCode = 1 shl minCodeSize
        val eoiCode = clearCode + 1
        val maxDictSize = 4096

        val subBlock = ByteArray(255)
        var subLen = 0
        var bitBuf = 0
        var bitCount = 0

        fun flushSubBlock() {
            if (subLen > 0) {
                out.write(subLen)
                out.write(subBlock, 0, subLen)
                subLen = 0
            }
        }

        fun emitCode(code: Int, codeSize: Int) {
            bitBuf = bitBuf or (code shl bitCount)
            bitCount += codeSize
            while (bitCount >= 8) {
                subBlock[subLen++] = (bitBuf and 0xFF).toByte()
                if (subLen == 255) flushSubBlock()
                bitBuf = bitBuf ushr 8
                bitCount -= 8
            }
        }

        var codeSize = minCodeSize + 1
        var nextCode = eoiCode + 1
        val dict = HashMap<Long, Int>(4096)

        emitCode(clearCode, codeSize)
        if (indices.isEmpty()) {
            emitCode(eoiCode, codeSize)
            if (bitCount > 0) {
                subBlock[subLen++] = (bitBuf and 0xFF).toByte()
            }
            flushSubBlock()
            return
        }

        var prefix = indices[0].toInt() and 0xFF
        for (i in 1 until indices.size) {
            val k = indices[i].toInt() and 0xFF
            val key = (prefix.toLong() shl 8) or k.toLong()
            val found = dict[key]
            if (found != null) {
                prefix = found
            } else {
                emitCode(prefix, codeSize)
                if (nextCode < maxDictSize) {
                    dict[key] = nextCode
                    if (nextCode == (1 shl codeSize) && codeSize < 12) {
                        codeSize++
                    }
                    nextCode++
                } else {
                    emitCode(clearCode, codeSize)
                    dict.clear()
                    codeSize = minCodeSize + 1
                    nextCode = eoiCode + 1
                }
                prefix = k
            }
        }

        emitCode(prefix, codeSize)
        emitCode(eoiCode, codeSize)
        if (bitCount > 0) {
            subBlock[subLen++] = (bitBuf and 0xFF).toByte()
        }
        flushSubBlock()
    }

    private fun writeShortLe(out: OutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }
}
