package com.pixelart.controller.protocol

import java.util.UUID

/**
 * Verified BLE GATT UUIDs and protocol constants for iPixel Color panels,
 * including OEM 64x16 boards (TR2304m183-13, MCU 14.19 / BT 1.94).
 */
object IPixelConstants {
    val SERVICE_UUID: UUID = UUID.fromString("000000fa-0000-1000-8000-00805f9b34fb")
    val LEGACY_SERVICE_UUID: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
    val WRITE_CHAR_UUID: UUID = UUID.fromString("0000fa02-0000-1000-8000-00805f9b34fb")
    val NOTIFY_CHAR_UUID: UUID = UUID.fromString("0000fa03-0000-1000-8000-00805f9b34fb")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val WINDOW_SIZE_BYTES: Int = 12 * 1024 // 0x3000 bytes
    const val DEFAULT_MTU_REQUEST: Int = 512
    const val MAX_ATT_CHUNK_BYTES: Int = 244
    const val DEFAULT_ACK_TIMEOUT_MS: Long = 8_000L

    /** Device type byte (from 0x8001 reply byte 4) -> LED type ID */
    val DEVICE_TYPE_MAP: Map<Int, Int> = mapOf(
        128 to 0, 129 to 2, 130 to 4, 131 to 3, 132 to 1,
        133 to 5, 134 to 6, 135 to 7, 136 to 8, 137 to 9,
        138 to 10, 139 to 11, 140 to 12, 141 to 13, 142 to 14,
        143 to 15, 144 to 16, 145 to 17, 146 to 18, 147 to 19,
    )

    /** LED type ID -> (width, height) */
    val LED_SIZE_MAP: Map<Int, Pair<Int, Int>> = mapOf(
        0 to (64 to 64),
        1 to (96 to 16),
        2 to (32 to 32),
        3 to (64 to 16),
        4 to (32 to 16),
        5 to (64 to 20),
        6 to (128 to 32),
        7 to (144 to 16),
        8 to (192 to 16),
        9 to (48 to 24),
        10 to (64 to 32),
        11 to (96 to 32),
        12 to (128 to 32),
        13 to (96 to 32),
        14 to (160 to 32),
        15 to (192 to 32),
        16 to (256 to 32),
        17 to (320 to 32),
        18 to (384 to 32),
        19 to (448 to 32),
    )
}
