package com.pixelart.controller.render

/**
 * Pure Kotlin GIF87a/89a animated decoder (JVM unit-testable, zero external deps).
 * Decodes frames onto full-canvas ARGB buffers honoring GCE delay, transparency,
 * disposal methods, and global/local color tables.
 */
object GifDecoder {

    data class DecodedGif(
        val width: Int,
        val height: Int,
        val frames: List<GifEncoder.Frame>,
    )

    fun decode(bytes: ByteArray): DecodedGif {
        val r = Reader(bytes)
        val header = r.readAscii(6)
        require(header == "GIF89a" || header == "GIF87a") { "Not a GIF file (header=$header)" }

        val width = r.readU16()
        val height = r.readU16()
        val packed = r.readU8()
        val bgIndex = r.readU8()
        r.readU8() // pixel aspect ratio

        val gctFlag = (packed and 0x80) != 0
        val gctSize = 1 shl ((packed and 0x07) + 1)
        val gct = if (gctFlag) r.readColorTable(gctSize) else IntArray(0)

        val canvas = IntArray(width * height) { 0xFF000000.toInt() }
        val frames = mutableListOf<GifEncoder.Frame>()

        var delayMs = 100
        var disposal = 0
        var transparentFlag = false
        var transparentIndex = 0
        var bgColor = if (bgIndex in gct.indices) gct[bgIndex] else 0xFF000000.toInt()

        while (r.hasMore()) {
            when (val block = r.readU8()) {
                0x3B -> break // Trailer
                0x21 -> {
                    // Extension
                    val label = r.readU8()
                    if (label == 0xF9) {
                        val size = r.readU8()
                        if (size == 4) {
                            val gcePacked = r.readU8()
                            disposal = (gcePacked ushr 2) and 0x07
                            transparentFlag = (gcePacked and 0x01) != 0
                            delayMs = (r.readU16() * 10).coerceAtLeast(20)
                            transparentIndex = r.readU8()
                            r.readU8() // terminator
                        } else {
                            r.skip(size)
                            r.skipSubBlocks()
                        }
                    } else {
                        r.skipSubBlocks()
                    }
                }
                0x2C -> {
                    // Image Descriptor
                    val left = r.readU16()
                    val top = r.readU16()
                    val fw = r.readU16()
                    val fh = r.readU16()
                    val imgPacked = r.readU8()
                    val lctFlag = (imgPacked and 0x80) != 0
                    val interlaced = (imgPacked and 0x40) != 0
                    val lctSize = 1 shl ((imgPacked and 0x07) + 1)
                    val table = if (lctFlag) r.readColorTable(lctSize) else gct

                    val minCodeSize = r.readU8()
                    val compressed = r.readSubBlocks()
                    val indices = lzwDecode(compressed, minCodeSize, fw * fh)

                    val prevSnapshot = if (disposal == 3) canvas.copyOf() else null

                    var srcIdx = 0
                    val rows: IntArray = if (interlaced) interlaceOrder(fh) else IntArray(fh) { it }
                    for (ry in rows) {
                        val dy = top + ry
                        if (dy !in 0 until height) {
                            srcIdx += fw
                            continue
                        }
                        for (rx in 0 until fw) {
                            val idx = indices[srcIdx++].toInt() and 0xFF
                            if (transparentFlag && idx == transparentIndex) continue
                            val dx = left + rx
                            if (dx in 0 until width && idx in table.indices) {
                                canvas[dy * width + dx] = table[idx]
                            }
                        }
                    }

                    frames.add(GifEncoder.Frame(canvas.copyOf(), delayMs))

                    when (disposal) {
                        2 -> {
                            for (ry in 0 until fh) {
                                val dy = top + ry
                                if (dy !in 0 until height) continue
                                for (rx in 0 until fw) {
                                    val dx = left + rx
                                    if (dx in 0 until width) canvas[dy * width + dx] = bgColor
                                }
                            }
                        }
                        3 -> if (prevSnapshot != null) {
                            prevSnapshot.copyInto(canvas)
                        }
                    }

                    // Reset GCE state for next image
                    delayMs = 100
                    disposal = 0
                    transparentFlag = false
                    transparentIndex = 0
                }
                else -> {
                    // Stop gracefully on unexpected padding
                    break
                }
            }
        }

        return DecodedGif(width, height, frames)
    }

    private fun interlaceOrder(height: Int): IntArray {
        val out = IntArray(height)
        var k = 0
        for (pass in listOf(0 to 8, 4 to 8, 2 to 4, 1 to 2)) {
            var y = pass.first
            while (y < height) {
                out[k++] = y
                y += pass.second
            }
        }
        return out
    }

    private fun lzwDecode(data: ByteArray, minCodeSize: Int, pixelCount: Int): ByteArray {
        val clearCode = 1 shl minCodeSize
        val eoiCode = clearCode + 1
        val out = ByteArray(pixelCount)
        var outPos = 0

        val prefix = IntArray(4096)
        val suffix = IntArray(4096)
        val stack = IntArray(4096)

        var codeSize = minCodeSize + 1
        var codeMask = (1 shl codeSize) - 1
        var available = eoiCode + 1
        var oldCode = -1
        var firstChar = 0

        var bytePos = 0
        var bitBuf = 0
        var bitCount = 0

        fun nextCode(): Int {
            while (bitCount < codeSize) {
                if (bytePos >= data.size) return eoiCode
                bitBuf = bitBuf or ((data[bytePos++].toInt() and 0xFF) shl bitCount)
                bitCount += 8
            }
            val code = bitBuf and codeMask
            bitBuf = bitBuf ushr codeSize
            bitCount -= codeSize
            return code
        }

        while (outPos < pixelCount) {
            val code = nextCode()
            if (code == eoiCode) break
            if (code == clearCode) {
                codeSize = minCodeSize + 1
                codeMask = (1 shl codeSize) - 1
                available = eoiCode + 1
                oldCode = -1
                continue
            }
            if (oldCode == -1) {
                if (code < 256) {
                    out[outPos++] = code.toByte()
                    firstChar = code
                }
                oldCode = code
                continue
            }

            var inCode = code
            var sp = 0
            if (code >= available) {
                stack[sp++] = firstChar
                inCode = oldCode
            }
            var cur = inCode
            while (cur >= clearCode && sp < stack.size) {
                stack[sp++] = suffix[cur]
                cur = prefix[cur]
            }
            firstChar = cur and 0xFF
            if (sp < stack.size) stack[sp++] = firstChar

            while (sp > 0 && outPos < pixelCount) {
                out[outPos++] = stack[--sp].toByte()
            }

            if (available < 4096) {
                prefix[available] = oldCode
                suffix[available] = firstChar
                available++
                if (available == (1 shl codeSize) && codeSize < 12) {
                    codeSize++
                    codeMask = (1 shl codeSize) - 1
                }
            }
            oldCode = code
        }

        return out
    }

    private class Reader(private val data: ByteArray) {
        private var pos = 0
        fun hasMore(): Boolean = pos < data.size
        fun readU8(): Int = if (pos < data.size) data[pos++].toInt() and 0xFF else 0x3B
        fun readU16(): Int {
            val lo = readU8()
            val hi = readU8()
            return lo or (hi shl 8)
        }
        fun readAscii(len: Int): String {
            val s = String(data, pos, len.coerceAtMost(data.size - pos), Charsets.US_ASCII)
            pos = (pos + len).coerceAtMost(data.size)
            return s
        }
        fun readColorTable(count: Int): IntArray {
            val table = IntArray(count)
            for (i in 0 until count) {
                val r = readU8()
                val g = readU8()
                val b = readU8()
                table[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            return table
        }
        fun skip(n: Int) {
            pos = (pos + n).coerceAtMost(data.size)
        }
        fun skipSubBlocks() {
            while (hasMore()) {
                val size = readU8()
                if (size == 0) break
                skip(size)
            }
        }
        fun readSubBlocks(): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            while (hasMore()) {
                val size = readU8()
                if (size == 0) break
                val avail = size.coerceAtMost(data.size - pos)
                out.write(data, pos, avail)
                pos += avail
            }
            return out.toByteArray()
        }
    }
}
