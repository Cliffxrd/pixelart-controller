package com.pixelart.controller.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

class ProtocolTest {

    @Test
    fun controlCommandsMatchVerifiedSpec() {
        assertEquals("05 00 07 01 01", IPixelProtocol.toHexString(IPixelProtocol.powerCommand(true)))
        assertEquals("05 00 07 01 00", IPixelProtocol.toHexString(IPixelProtocol.powerCommand(false)))
        assertEquals("05 00 04 80 14", IPixelProtocol.toHexString(IPixelProtocol.brightnessCommand(20)))
        assertEquals("05 00 04 80 64", IPixelProtocol.toHexString(IPixelProtocol.brightnessCommand(100)))
        assertEquals("05 00 04 80 01", IPixelProtocol.toHexString(IPixelProtocol.brightnessCommand(0)))
        assertEquals("05 00 06 80 00", IPixelProtocol.toHexString(IPixelProtocol.orientationCommand(0)))
        assertEquals("05 00 06 80 03", IPixelProtocol.toHexString(IPixelProtocol.orientationCommand(3)))
        assertEquals("04 00 03 80", IPixelProtocol.toHexString(IPixelProtocol.clearRomCommand()))
        assertEquals("07 00 08 80 01 00 02", IPixelProtocol.toHexString(IPixelProtocol.showSlotCommand(2)))
        assertEquals("07 00 02 01 01 00 02", IPixelProtocol.toHexString(IPixelProtocol.deleteSlotCommand(2)))
        assertEquals("05 00 04 01 01", IPixelProtocol.toHexString(IPixelProtocol.funModeCommand(true)))
        assertEquals("04 00 05 80", IPixelProtocol.toHexString(IPixelProtocol.getHwInfoCommand()))
        assertEquals("08 00 01 80 0C 1E 2D 00", IPixelProtocol.toHexString(IPixelProtocol.getDeviceInfoCommand(12, 30, 45)))
    }

    @Test
    fun clockAndRhythmAndPixelCommandsMatchSpec() {
        val clock = IPixelProtocol.clockModeCommand(style = 3, format24 = true, showDate = false, yearTwoDigit = 27, month = 1, day = 1, dayOfWeek = 5)
        assertEquals("0B 00 06 01 03 01 00 1B 01 01 05", IPixelProtocol.toHexString(clock))

        val rhythm1 = IPixelProtocol.rhythmModeCommand(2, List(11) { it })
        assertFalse(rhythm1.requiresAck)
        assertEquals(16, rhythm1.data.size)
        assertEquals("10 00 01 02 02 00 01 02 03 04 05 06 07 08 09 0A", IPixelProtocol.toHexString(rhythm1.data))

        val rhythm2 = IPixelProtocol.rhythmMode2Command(style = 1, time = 5)
        assertFalse(rhythm2.requiresAck)
        assertEquals("06 00 00 02 05 01", IPixelProtocol.toHexString(rhythm2.data))

        val px = IPixelProtocol.setPixelCommand(63, 15, 0xFF, 0x80, 0x00)
        assertFalse(px.requiresAck)
        assertEquals("0A 00 05 01 00 FF 80 00 3F 0F", IPixelProtocol.toHexString(px.data))
    }

    @Test
    fun deviceInfoAndHwInfoParseTarget64x16Panel() {
        val devReply = byteArrayOf(11, 0, 1, 0x80.toByte(), 131.toByte(), 0, 0, 0, 0, 0, 255.toByte())
        val info = DeviceInfo.parseDeviceInfo(devReply, "LED_64*16_4012_R")
        assertEquals(64, info.width)
        assertEquals(16, info.height)
        assertEquals(131, info.deviceType)
        assertEquals(3, info.ledType)
        assertEquals(255, info.passwordFlag)

        // Unknown type byte falls back to advertised name dimensions
        val unknownReply = byteArrayOf(11, 0, 1, 0x80.toByte(), 99, 0, 0, 0, 0, 0, 255.toByte())
        val fallback = DeviceInfo.parseDeviceInfo(unknownReply, "LED_64*16_4012_R")
        assertEquals(64, fallback.width)
        assertEquals(16, fallback.height)

        val hwReply = byteArrayOf(8, 0, 5, 0x80.toByte(), 14, 19, 1, 94)
        val (mcu, bt) = DeviceInfo.parseHwInfo(hwReply)
        assertEquals("14.19", mcu)
        assertEquals("1.94", bt)
    }

    @Test
    fun pngSingleWindowAndMultiWindowGifFraming() {
        val fakePng = ByteArray(512) { (it % 251).toByte() }
        val expectedCrc = CRC32().apply { update(fakePng) }.value.toInt()
        val windows = IPixelProtocol.buildPngUploadWindows(fakePng, saveSlot = 0)
        assertEquals(1, windows.size)
        assertTrue(windows[0].requiresAck)

        val buf = ByteBuffer.wrap(windows[0].data).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(15 + fakePng.size, buf.short.toInt() and 0xFFFF)
        assertEquals(0x02, buf.get().toInt() and 0xFF)
        assertEquals(0x00, buf.get().toInt() and 0xFF)
        assertEquals(0x00, buf.get().toInt() and 0xFF)
        assertEquals(fakePng.size, buf.int)
        assertEquals(expectedCrc, buf.int)
        assertEquals(0x00, buf.get().toInt() and 0xFF)
        assertEquals(0x00, buf.get().toInt() and 0xFF)
        val body = ByteArray(fakePng.size)
        buf.get(body)
        assertArrayEquals(fakePng, body)

        // >12KB multi-window GIF
        val bigGif = ByteArray(15_000) { (it % 199).toByte() }
        val gifWins = IPixelProtocol.buildGifUploadWindows(bigGif, saveSlot = 3)
        assertEquals(2, gifWins.size)
        assertEquals(0x03, gifWins[0].data[2].toInt() and 0xFF)
        assertEquals(0x00, gifWins[0].data[4].toInt() and 0xFF) // first window
        assertEquals(0x02, gifWins[1].data[4].toInt() and 0xFF) // continuation
        assertEquals(0x02, gifWins[0].data[13].toInt() and 0xFF) // gif tail flag
        assertEquals(0x03, gifWins[0].data[14].toInt() and 0xFF) // save slot
    }

    @Test
    fun textFramingMtuChunkingAndAckParser() {
        val textWins = IPixelProtocol.buildTextUploadWindows(ByteArray(40) { 1 }, saveSlot = 1)
        assertEquals(1, textWins.size)
        assertEquals(0x00, textWins[0].data[2].toInt() and 0xFF)
        assertEquals(0x01, textWins[0].data[3].toInt() and 0xFF)

        val chunks = IPixelProtocol.chunkForMtu(ByteArray(600), mtu = 512)
        assertEquals(listOf(244, 244, 112), chunks.map { it.size })

        assertTrue(AckParser.parse(byteArrayOf(5, 0, 2, 0, 1)) is NotifyEvent.WindowAck)
        assertTrue(AckParser.parse(byteArrayOf(5, 0, 2, 0, 3)) is NotifyEvent.FinalAck)
        val hwEvent = AckParser.parse(byteArrayOf(8, 0, 5, 0x80.toByte(), 14, 19, 1, 94))
        assertTrue(hwEvent is NotifyEvent.HwInfoResponse)
        assertEquals("14.19", (hwEvent as NotifyEvent.HwInfoResponse).mcuVersion)
    }
}
