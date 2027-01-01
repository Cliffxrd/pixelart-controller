package com.pixelart.controller.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import java.util.zip.CRC32

/** A framed BLE command window ready for ATT chunk transmission. */
data class ProtocolWindow(
    val data: ByteArray,
    val requiresAck: Boolean = true,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ProtocolWindow) return false
        return requiresAck == other.requiresAck && data.contentEquals(other.data)
    }

    override fun hashCode(): Int = 31 * data.contentHashCode() + requiresAck.hashCode()
}

/**
 * Pure Kotlin packet builder for the iPixel Color BLE GATT protocol (MCU 14.19 / BT 1.94).
 */
object IPixelProtocol {

    fun crc32Le(bytes: ByteArray): Int = CRC32().apply { update(bytes) }.value.toInt()

    fun getDeviceInfoCommand(hour: Int, minute: Int, second: Int): ByteArray = byteArrayOf(
        0x08, 0x00, 0x01, 0x80.toByte(),
        hour.coerceIn(0, 23).toByte(),
        minute.coerceIn(0, 59).toByte(),
        second.coerceIn(0, 59).toByte(),
        0x00,
    )

    fun getDeviceInfoCommandNow(): ByteArray {
        val cal = Calendar.getInstance()
        return getDeviceInfoCommand(
            cal.get(Calendar.HOUR_OF_DAY),
            cal.get(Calendar.MINUTE),
            cal.get(Calendar.SECOND),
        )
    }

    fun getHwInfoCommand(): ByteArray = byteArrayOf(0x04, 0x00, 0x05, 0x80.toByte())

    fun powerCommand(on: Boolean): ByteArray = byteArrayOf(
        0x05, 0x00, 0x07, 0x01, if (on) 0x01 else 0x00,
    )

    fun brightnessCommand(level: Int): ByteArray {
        val clamped = level.coerceIn(1, 100)
        return byteArrayOf(0x05, 0x00, 0x04, 0x80.toByte(), clamped.toByte())
    }

    fun orientationCommand(orientation: Int): ByteArray {
        require(orientation in 0..3) { "Orientation must be 0..3" }
        return byteArrayOf(0x05, 0x00, 0x06, 0x80.toByte(), orientation.toByte())
    }

    fun clockModeCommand(
        style: Int = 1,
        format24: Boolean = true,
        showDate: Boolean = true,
        yearTwoDigit: Int? = null,
        month: Int? = null,
        day: Int? = null,
        dayOfWeek: Int? = null,
    ): ByteArray {
        require(style in 0..8) { "Clock style must be 0..8" }
        val cal = Calendar.getInstance()
        val yy = (yearTwoDigit ?: (cal.get(Calendar.YEAR) % 100)).coerceIn(0, 99)
        val mm = (month ?: (cal.get(Calendar.MONTH) + 1)).coerceIn(1, 12)
        val dd = (day ?: cal.get(Calendar.DAY_OF_MONTH)).coerceIn(1, 31)
        // Monday=1 .. Sunday=7 (matching pypixelcolor)
        val dow = (dayOfWeek ?: (((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1)).coerceIn(1, 7)

        return byteArrayOf(
            0x0B, 0x00, 0x06, 0x01,
            style.toByte(),
            if (format24) 0x01 else 0x00,
            if (showDate) 0x01 else 0x00,
            yy.toByte(),
            mm.toByte(),
            dd.toByte(),
            dow.toByte(),
        )
    }

    /** Fire-and-forget rhythm mode v1 (panel never ACKs 0x02 0x01 writes). */
    fun rhythmModeCommand(style: Int, levels: List<Int>): ProtocolWindow {
        require(style in 0..4) { "Rhythm style must be 0..4" }
        require(levels.size == 11) { "Rhythm levels must have 11 bands" }
        val buf = ByteArray(16)
        buf[0] = 16
        buf[1] = 0
        buf[2] = 1
        buf[3] = 2
        buf[4] = style.toByte()
        for (i in 0 until 11) {
            buf[5 + i] = levels[i].coerceIn(0, 15).toByte()
        }
        return ProtocolWindow(buf, requiresAck = false)
    }

    /** Fire-and-forget rhythm mode v2. */
    fun rhythmMode2Command(style: Int, time: Int): ProtocolWindow {
        require(style in 0..1) { "Rhythm v2 style must be 0..1" }
        require(time in 0..7) { "Rhythm v2 time must be 0..7" }
        val buf = byteArrayOf(6, 0, 0, 2, time.toByte(), style.toByte())
        return ProtocolWindow(buf, requiresAck = false)
    }

    fun funModeCommand(enable: Boolean): ByteArray = byteArrayOf(
        0x05, 0x00, 0x04, 0x01, if (enable) 0x01 else 0x00,
    )

    fun setPixelCommand(x: Int, y: Int, r: Int, g: Int, b: Int): ProtocolWindow {
        val buf = byteArrayOf(
            0x0A, 0x00, 0x05, 0x01, 0x00,
            r.coerceIn(0, 255).toByte(),
            g.coerceIn(0, 255).toByte(),
            b.coerceIn(0, 255).toByte(),
            x.coerceIn(0, 255).toByte(),
            y.coerceIn(0, 255).toByte(),
        )
        return ProtocolWindow(buf, requiresAck = false)
    }

    fun clearRomCommand(): ByteArray = byteArrayOf(0x04, 0x00, 0x03, 0x80.toByte())

    fun showSlotCommand(slot: Int): ByteArray = byteArrayOf(
        0x07, 0x00, 0x08, 0x80.toByte(), 0x01, 0x00, slot.coerceIn(0, 255).toByte(),
    )

    fun deleteSlotCommand(slot: Int): ByteArray = byteArrayOf(
        0x07, 0x00, 0x02, 0x01, 0x01, 0x00, slot.coerceIn(0, 255).toByte(),
    )

    /**
     * Build 12 KB framed PNG upload windows (`0x02 0x00`).
     * Single-window frame layout:
     *   [len_u16_le] 02 00 [00|02] [total_size_u32_le] [crc32_u32_le] 00 [save_slot] [chunk]
     */
    fun buildPngUploadWindows(pngBytes: ByteArray, saveSlot: Int = 0): List<ProtocolWindow> =
        buildFramedWindows(
            payload = pngBytes,
            cmd = 0x02,
            subCmd = 0x00,
            tailFlag = 0x00,
            saveSlot = saveSlot,
        )

    /** Build 12 KB framed animated GIF upload windows (`0x03 0x00`). */
    fun buildGifUploadWindows(gifBytes: ByteArray, saveSlot: Int = 0): List<ProtocolWindow> =
        buildFramedWindows(
            payload = gifBytes,
            cmd = 0x03,
            subCmd = 0x00,
            tailFlag = 0x02,
            saveSlot = saveSlot,
        )

    /** Build 12 KB framed native hardware text upload windows (`0x00 0x01`). */
    fun buildTextUploadWindows(dataPayload: ByteArray, saveSlot: Int = 0): List<ProtocolWindow> =
        buildFramedWindows(
            payload = dataPayload,
            cmd = 0x00,
            subCmd = 0x01,
            tailFlag = 0x00,
            saveSlot = saveSlot,
        )

    fun buildTextProperties(
        animation: Int,
        speed: Int,
        rainbowMode: Int,
        fgRgb: Triple<Int, Int, Int>,
        bgRgb: Triple<Int, Int, Int>? = null,
    ): ByteArray {
        val out = ByteArray(13)
        out[0] = 0x00
        out[1] = 0x01
        out[2] = 0x01
        out[3] = (animation and 0xFF).toByte()
        out[4] = speed.coerceIn(0, 100).toByte()
        out[5] = rainbowMode.coerceIn(0, 9).toByte()
        out[6] = fgRgb.first.coerceIn(0, 255).toByte()
        out[7] = fgRgb.second.coerceIn(0, 255).toByte()
        out[8] = fgRgb.third.coerceIn(0, 255).toByte()
        if (bgRgb != null) {
            out[9] = 0x01
            out[10] = bgRgb.first.coerceIn(0, 255).toByte()
            out[11] = bgRgb.second.coerceIn(0, 255).toByte()
            out[12] = bgRgb.third.coerceIn(0, 255).toByte()
        }
        return out
    }

    /** Reverse bit order inside each byte (required by native 0x00 0x01 glyph blocks). */
    fun reverseBitsPerByte(data: ByteArray): ByteArray {
        val out = ByteArray(data.size)
        for (i in data.indices) {
            val b = data[i].toInt() and 0xFF
            var rev = 0
            for (bit in 0 until 8) {
                if ((b shr bit) and 1 == 1) {
                    rev = rev or (1 shl (7 - bit))
                }
            }
            out[i] = rev.toByte()
        }
        return out
    }

    private fun buildFramedWindows(
        payload: ByteArray,
        cmd: Int,
        subCmd: Int,
        tailFlag: Int,
        saveSlot: Int,
    ): List<ProtocolWindow> {
        val crc = crc32Le(payload)
        val totalSize = payload.size
        val windowSize = IPixelConstants.WINDOW_SIZE_BYTES
        val windows = mutableListOf<ProtocolWindow>()

        var pos = 0
        var windowIndex = 0
        while (pos < totalSize) {
            val end = minOf(pos + windowSize, totalSize)
            val chunkLen = end - pos
            val option = if (windowIndex == 0) 0x00 else 0x02
            val totalFrameLen = 15 + chunkLen

            val frame = ByteBuffer.allocate(totalFrameLen)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putShort(totalFrameLen.toShort())
                .put(cmd.toByte())
                .put(subCmd.toByte())
                .put(option.toByte())
                .putInt(totalSize)
                .putInt(crc)
                .put(tailFlag.toByte())
                .put(saveSlot.coerceIn(0, 255).toByte())
                .put(payload, pos, chunkLen)
                .array()

            windows.add(ProtocolWindow(frame, requiresAck = true))
            pos = end
            windowIndex++
        }
        return windows
    }

    /** Split a window byte array into BLE ATT write chunks (`mtu - 3`, capped at 244 bytes). */
    fun chunkForMtu(data: ByteArray, mtu: Int): List<ByteArray> {
        val chunkSize = (mtu - 3).coerceIn(20, IPixelConstants.MAX_ATT_CHUNK_BYTES)
        val chunks = mutableListOf<ByteArray>()
        var pos = 0
        while (pos < data.size) {
            val end = minOf(pos + chunkSize, data.size)
            chunks.add(data.copyOfRange(pos, end))
            pos = end
        }
        return chunks
    }

    fun parseHexRgb(hex: String, default: Triple<Int, Int, Int> = Triple(255, 255, 255)): Triple<Int, Int, Int> {
        val cleaned = hex.trim().removePrefix("#")
        if (cleaned.length != 6) return default
        return try {
            val r = cleaned.substring(0, 2).toInt(16)
            val g = cleaned.substring(2, 4).toInt(16)
            val b = cleaned.substring(4, 6).toInt(16)
            Triple(r, g, b)
        } catch (_: NumberFormatException) {
            default
        }
    }

    fun toHexString(data: ByteArray): String =
        data.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
}
