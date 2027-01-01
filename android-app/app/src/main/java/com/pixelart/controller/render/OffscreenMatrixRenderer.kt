package com.pixelart.controller.render

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import com.pixelart.controller.protocol.IPixelProtocol
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

enum class ResizeMode { CROP, FIT }

data class PreparedMedia(
    val bytes: ByteArray,
    val isGif: Boolean,
    val previewBitmap: Bitmap,
)

/**
 * Local-only offscreen LED matrix renderer using bundled GNU Unifont + Twemoji cache.
 * Disables anti-aliasing and filtering so 64x16 pixels remain razor sharp.
 */
class OffscreenMatrixRenderer(private val context: Context) {

    private val unifont: Typeface by lazy {
        try {
            Typeface.createFromAsset(context.assets, "fonts/unifont.otf")
        } catch (_: Exception) {
            Typeface.MONOSPACE
        }
    }

    private val emojiCache = HashMap<String, Bitmap?>()

    private fun emojiCodepoint(text: String): String {
        val parts = mutableListOf<String>()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (cp != 0xFE0F) parts.add(cp.toString(16))
        }
        return parts.joinToString("-")
    }

    private fun isEmojiCodePoint(cp: Int): Boolean =
        cp in 0x1F600..0x1F64F ||
            cp in 0x1F300..0x1F5FF ||
            cp in 0x1F680..0x1F6FF ||
            cp in 0x1F1E6..0x1F1FF ||
            cp in 0x2600..0x26FF ||
            cp in 0x2700..0x27BF ||
            cp in 0x1F900..0x1F9FF ||
            cp in 0x1FA00..0x1FAFF ||
            cp in setOf(0x231A, 0x231B, 0x2B05, 0x2B06, 0x2B07, 0x2B50, 0x27A1, 0x23F0)

    private fun loadEmoji(symbol: String, size: Int): Bitmap? {
        val cp = emojiCodepoint(symbol)
        val raw = emojiCache.getOrPut(cp) {
            try {
                context.assets.open("emojis/$cp.png").use { BitmapFactory.decodeStream(it) }
            } catch (_: Exception) {
                null
            }
        } ?: return null
        return Bitmap.createScaledBitmap(raw, size, size, true)
    }

    private fun crispPaint(color: Int, textSize: Float): Paint = Paint().apply {
        this.color = color
        this.textSize = textSize
        this.typeface = unifont
        this.isAntiAlias = false
        this.isFilterBitmap = false
        this.isDither = false
    }

    fun renderPixelGridToBitmap(
        pixels: Map<String, Int>,
        width: Int = 64,
        height: Int = 16,
        bgColor: Int = Color.BLACK,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(bgColor)
        for ((key, color) in pixels) {
            val parts = key.split(",")
            if (parts.size != 2) continue
            val x = parts[0].toIntOrNull() ?: continue
            val y = parts[1].toIntOrNull() ?: continue
            if (x in 0 until width && y in 0 until height) {
                bmp.setPixel(x, y, color or (0xFF shl 24))
            }
        }
        return bmp
    }

    fun bitmapToPng(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    fun renderPixelGridToPng(
        pixels: Map<String, Int>,
        width: Int = 64,
        height: Int = 16,
        bgColor: Int = Color.BLACK,
    ): ByteArray = bitmapToPng(renderPixelGridToBitmap(pixels, width, height, bgColor))

    fun renderTextStrip(
        text: String,
        height: Int,
        fgColor: Int,
        bgColor: Int,
        fontSize: Int = height,
    ): Bitmap {
        val paint = crispPaint(fgColor, fontSize.coerceIn(8, 64).toFloat())
        val emojiSize = fontSize.coerceIn(8, height)

        data class Token(val isEmoji: Boolean, val text: String, val width: Int)
        val tokens = mutableListOf<Token>()
        val buf = StringBuilder()

        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val charStr = String(Character.toChars(cp))
            i += Character.charCount(cp)
            if (cp == 0xFE0F) continue
            if (isEmojiCodePoint(cp) && loadEmoji(charStr, emojiSize) != null) {
                if (buf.isNotEmpty()) {
                    val s = buf.toString()
                    tokens.add(Token(false, s, paint.measureText(s).roundToInt().coerceAtLeast(1)))
                    buf.clear()
                }
                tokens.add(Token(true, charStr, emojiSize + 1))
            } else {
                buf.append(charStr)
            }
        }
        if (buf.isNotEmpty()) {
            val s = buf.toString()
            tokens.add(Token(false, s, paint.measureText(s).roundToInt().coerceAtLeast(1)))
        }

        val totalW = tokens.sumOf { it.width }.coerceAtLeast(1)
        val strip = Bitmap.createBitmap(totalW, height, Bitmap.Config.ARGB_8888)
        strip.eraseColor(bgColor)
        val canvas = Canvas(strip)

        val fm = paint.fontMetricsInt
        val baseline = ((height - (fm.descent - fm.ascent)) / 2f) - fm.ascent

        var cursorX = 0f
        for (tok in tokens) {
            if (tok.isEmoji) {
                val em = loadEmoji(tok.text, emojiSize)
                if (em != null) {
                    val ey = (height - emojiSize) / 2f
                    canvas.drawBitmap(em, cursorX, ey, null)
                }
            } else {
                canvas.drawText(tok.text, cursorX, baseline, paint)
            }
            cursorX += tok.width
        }

        return strip
    }

    fun renderTextToPng(
        text: String,
        width: Int = 64,
        height: Int = 16,
        fgColor: Int = Color.WHITE,
        bgColor: Int = Color.BLACK,
        fontSize: Int = height,
    ): PreparedMedia {
        val canvasBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        canvasBmp.eraseColor(bgColor)
        if (text.isNotEmpty()) {
            val strip = renderTextStrip(text, height, fgColor, bgColor, fontSize)
            val canvas = Canvas(canvasBmp)
            val x = if (strip.width <= width) ((width - strip.width) / 2f) else 0f
            canvas.drawBitmap(strip, x, 0f, null)
            strip.recycle()
        }
        return PreparedMedia(bytes = bitmapToPng(canvasBmp), isGif = false, previewBitmap = canvasBmp)
    }

    fun renderScrollingTextToGif(
        text: String,
        width: Int = 64,
        height: Int = 16,
        fgColor: Int = Color.WHITE,
        bgColor: Int = Color.BLACK,
        direction: Int = 1, // 1=Left, 2=Right, 3=Up, 4=Down
        speed: Int = 75,
        fontSize: Int = height,
        maxFrames: Int = 120,
    ): PreparedMedia {
        val strip = renderTextStrip(text.ifEmpty { " " }, height, fgColor, bgColor, fontSize)
        val delayMs = (200 - speed.coerceIn(0, 100) * 1.65f).roundToInt().coerceAtLeast(30)
        val frames = mutableListOf<GifEncoder.Frame>()
        val scratch = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(scratch)
        var preview: Bitmap? = null

        if (direction == 1 || direction == 2) {
            val span = width + strip.width
            val step = ((span + maxFrames - 1) / maxFrames).coerceAtLeast(1)
            for (off in 0 until span step step) {
                scratch.eraseColor(bgColor)
                val x = if (direction == 1) (width - off).toFloat() else (-strip.width + off).toFloat()
                canvas.drawBitmap(strip, x, 0f, null)
                val pixels = IntArray(width * height)
                scratch.getPixels(pixels, 0, width, 0, 0, width, height)
                frames.add(GifEncoder.Frame(pixels, delayMs))
                if (preview == null && off >= span / 3) {
                    preview = scratch.copy(Bitmap.Config.ARGB_8888, false)
                }
            }
        } else {
            val centered = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            centered.eraseColor(bgColor)
            val cx = if (strip.width <= width) ((width - strip.width) / 2f) else 0f
            Canvas(centered).drawBitmap(strip, cx, 0f, null)
            for (off in 0 until height * 2) {
                scratch.eraseColor(bgColor)
                val y = if (direction == 3) (height - off).toFloat() else (-height + off).toFloat()
                canvas.drawBitmap(centered, 0f, y, null)
                val pixels = IntArray(width * height)
                scratch.getPixels(pixels, 0, width, 0, 0, width, height)
                frames.add(GifEncoder.Frame(pixels, delayMs))
                if (preview == null && off == height) {
                    preview = scratch.copy(Bitmap.Config.ARGB_8888, false)
                }
            }
            centered.recycle()
        }

        val finalPreview = preview ?: scratch.copy(Bitmap.Config.ARGB_8888, false)
        strip.recycle()
        scratch.recycle()

        val gifBytes = GifEncoder.encode(width, height, frames, loopForever = true)
        return PreparedMedia(bytes = gifBytes, isGif = true, previewBitmap = finalPreview)
    }

    /** Encode text for the native panel 0x00 0x01 text protocol using monochrome Unifont bitmaps. */
    fun encodeHardwareTextPayload(
        text: String,
        fgHex: String,
        bgHex: String? = null,
        animation: Int = 0,
        speed: Int = 80,
        rainbowMode: Int = 0,
        charHeight: Int = 16,
    ): ByteArray {
        val fg = IPixelProtocol.parseHexRgb(fgHex)
        val bg = if (!bgHex.isNullOrBlank() && bgHex.removePrefix("#") != "000000") {
            IPixelProtocol.parseHexRgb(bgHex)
        } else null
        val fgBytes = byteArrayOf(fg.first.toByte(), fg.second.toByte(), fg.third.toByte())
        val is32 = charHeight >= 32
        val halfW = if (is32) 16 else 8
        val fullW = if (is32) 32 else 16
        val paint = crispPaint(Color.WHITE, charHeight.toFloat())
        val fm = paint.fontMetricsInt
        val baseline = ((charHeight - (fm.descent - fm.ascent)) / 2f) - fm.ascent

        val charBlocks = ByteArrayOutputStream()
        var itemCount = 0
        for (ch in text) {
            val s = ch.toString()
            val measured = paint.measureText(s)
            val isWide = measured > halfW * 1.25f
            val slotW = if (isWide) fullW else halfW
            val cell = Bitmap.createBitmap(slotW, charHeight, Bitmap.Config.ARGB_8888)
            cell.eraseColor(Color.BLACK)
            Canvas(cell).drawText(s, 0f, baseline, paint)

            val bytesPerRow = (slotW + 7) / 8
            val rawRows = ByteArray(charHeight * bytesPerRow)
            for (y in 0 until charHeight) {
                for (x in 0 until slotW) {
                    val lit = Color.red(cell.getPixel(x, y)) > 127
                    if (lit) {
                        val byteIdx = y * bytesPerRow + (x / 8)
                        rawRows[byteIdx] = (rawRows[byteIdx].toInt() or (1 shl (7 - (x % 8)))).toByte()
                    }
                }
            }
            cell.recycle()

            val reversed = IPixelProtocol.reverseBitsPerByte(rawRows)
            val opcode = ((if (is32) 1 else 0) shl 1) or (if (isWide) 1 else 0)
            charBlocks.write(opcode)
            charBlocks.write(fgBytes)
            charBlocks.write(reversed)
            itemCount++
        }

        val props = IPixelProtocol.buildTextProperties(animation, speed, rainbowMode, fg, bg)
        val out = ByteArrayOutputStream()
        out.write(itemCount and 0xFF)
        out.write(props)
        out.write(charBlocks.toByteArray())
        return out.toByteArray()
    }

    /** Load and resize any local image or animated GIF into WxH PNG (0x02 0x00) or GIF (0x03 0x00). */
    fun prepareLocalImageOrGif(
        uri: Uri,
        resolver: ContentResolver,
        targetWidth: Int = 64,
        targetHeight: Int = 16,
        resizeMode: ResizeMode = ResizeMode.CROP,
        crispScaling: Boolean = true,
    ): PreparedMedia {
        val rawBytes = resolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("Could not read selected file")

        val isGif = rawBytes.size >= 6 &&
            rawBytes[0] == 'G'.code.toByte() &&
            rawBytes[1] == 'I'.code.toByte() &&
            rawBytes[2] == 'F'.code.toByte()

        if (isGif) {
            val decoded = GifDecoder.decode(rawBytes)
            if (decoded.frames.size > 1) {
                val outFrames = mutableListOf<GifEncoder.Frame>()
                var preview: Bitmap? = null
                for (f in decoded.frames) {
                    val src = Bitmap.createBitmap(f.argbPixels, decoded.width, decoded.height, Bitmap.Config.ARGB_8888)
                    val resized = resizeBitmap(src, targetWidth, targetHeight, resizeMode, crispScaling)
                    src.recycle()
                    val px = IntArray(targetWidth * targetHeight)
                    resized.getPixels(px, 0, targetWidth, 0, 0, targetWidth, targetHeight)
                    outFrames.add(GifEncoder.Frame(px, f.delayMs))
                    if (preview == null) preview = resized else resized.recycle()
                }
                val gifBytes = GifEncoder.encode(targetWidth, targetHeight, outFrames, loopForever = true)
                return PreparedMedia(gifBytes, isGif = true, previewBitmap = preview!!)
            }
        }

        val src = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
            ?: error("Unsupported or corrupt image file")
        val resized = resizeBitmap(src, targetWidth, targetHeight, resizeMode, crispScaling)
        if (src !== resized) src.recycle()
        return PreparedMedia(bitmapToPng(resized), isGif = false, previewBitmap = resized)
    }

    private fun resizeBitmap(
        src: Bitmap,
        targetW: Int,
        targetH: Int,
        mode: ResizeMode,
        crisp: Boolean,
    ): Bitmap {
        val out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        out.eraseColor(Color.BLACK)
        val canvas = Canvas(out)
        val paint = Paint().apply {
            isFilterBitmap = !crisp
            isAntiAlias = !crisp
            isDither = false
        }

        val srcAspect = src.width.toFloat() / src.height.toFloat()
        val dstAspect = targetW.toFloat() / targetH.toFloat()

        if (mode == ResizeMode.FIT) {
            val drawW: Int
            val drawH: Int
            if (srcAspect > dstAspect) {
                drawW = targetW
                drawH = (targetW / srcAspect).roundToInt().coerceAtLeast(1)
            } else {
                drawH = targetH
                drawW = (targetH * srcAspect).roundToInt().coerceAtLeast(1)
            }
            val left = (targetW - drawW) / 2
            val top = (targetH - drawH) / 2
            canvas.drawBitmap(src, null, Rect(left, top, left + drawW, top + drawH), paint)
        } else {
            val cropW: Int
            val cropH: Int
            if (srcAspect > dstAspect) {
                cropH = src.height
                cropW = (src.height * dstAspect).roundToInt().coerceAtLeast(1)
            } else {
                cropW = src.width
                cropH = (src.width / dstAspect).roundToInt().coerceAtLeast(1)
            }
            val left = (src.width - cropW) / 2
            val top = (src.height - cropH) / 2
            canvas.drawBitmap(src, Rect(left, top, left + cropW, top + cropH), Rect(0, 0, targetW, targetH), paint)
        }
        return out
    }
}
