package com.pixelart.controller.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GifCodecTest {

    @Test
    fun multiFrame64x16GifRoundTripsThroughGifDecoderAndImageIO() {
        val w = 64
        val h = 16
        val red = 0xFFFF0000.toInt()
        val cyan = 0xFF00F5D4.toInt()
        val black = 0xFF000000.toInt()

        val frame1 = IntArray(w * h) { black }
        frame1[0] = red
        frame1[63] = cyan

        val frame2 = IntArray(w * h) { black }
        frame2[1 * w + 1] = cyan
        frame2[15 * w + 63] = red

        val encoded = GifEncoder.encode(
            width = w,
            height = h,
            frames = listOf(
                GifEncoder.Frame(frame1, delayMs = 60),
                GifEncoder.Frame(frame2, delayMs = 80),
            ),
            loopForever = true,
        )

        // Structural GIF89a assertions
        assertEquals("GIF89a", String(encoded, 0, 6, Charsets.US_ASCII))
        val lsd = ByteBuffer.wrap(encoded, 6, 4).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(w, lsd.short.toInt() and 0xFFFF)
        assertEquals(h, lsd.short.toInt() and 0xFFFF)
        assertTrue(String(encoded, Charsets.ISO_8859_1).contains("NETSCAPE2.0"))
        assertEquals(0x3B, encoded.last().toInt() and 0xFF)

        // Verify with pure-Kotlin GifDecoder
        val decoded = GifDecoder.decode(encoded)
        assertEquals(w, decoded.width)
        assertEquals(h, decoded.height)
        assertEquals(2, decoded.frames.size)
        assertEquals(red, decoded.frames[0].argbPixels[0])
        assertEquals(cyan, decoded.frames[0].argbPixels[63])
        assertEquals(cyan, decoded.frames[1].argbPixels[1 * w + 1])
        assertEquals(red, decoded.frames[1].argbPixels[15 * w + 63])

        // Verify interoperability with OpenJDK ImageIO GIF reader via reflection
        // (javax.imageio is absent from Android compile-time stub jar but present on JVM runtime).
        val imageIoClass = Class.forName("javax.imageio.ImageIO")
        val readMethod = imageIoClass.getMethod("read", InputStream::class.java)
        val bufferedImg = readMethod.invoke(null, ByteArrayInputStream(encoded))
        val getWidth = bufferedImg.javaClass.getMethod("getWidth")
        val getHeight = bufferedImg.javaClass.getMethod("getHeight")
        val getRgb = bufferedImg.javaClass.getMethod("getRGB", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        assertEquals(w, getWidth.invoke(bufferedImg))
        assertEquals(h, getHeight.invoke(bufferedImg))
        assertEquals(red, getRgb.invoke(bufferedImg, 0, 0))
        assertEquals(cyan, getRgb.invoke(bufferedImg, 63, 0))
    }
}
