package com.pixelart.controller.protocol

data class DeviceInfo(
    val deviceType: Int,
    val ledType: Int,
    val width: Int,
    val height: Int,
    val mcuVersion: String = "unknown",
    val btVersion: String = "unknown",
    val hasWifi: Boolean = false,
    val passwordFlag: Int = 255,
    val deviceName: String? = null,
) {
    companion object {
        private val SIZE_REGEX = Regex("""(\d{2,3})\s*[*xX]\s*(\d{2,3})""")

        /** Infer matrix dimensions from advertised name like 'LED_64*16_4012_R'. */
        fun inferSizeFromName(name: String?): Pair<Int, Int>? {
            if (name.isNullOrBlank()) return null
            val match = SIZE_REGEX.find(name) ?: return null
            val w = match.groupValues[1].toIntOrNull() ?: return null
            val h = match.groupValues[2].toIntOrNull() ?: return null
            return if (w in 8..512 && h in 8..128) w to h else null
        }

        /** Parse 0x8001 device info reply (byte 4 = device type, byte 10 = password flag). */
        fun parseDeviceInfo(response: ByteArray, advertisedName: String? = null): DeviceInfo {
            require(response.size >= 5) {
                "Device info reply too short: got ${response.size} bytes, need >= 5"
            }
            val typeByte = response[4].toInt() and 0xFF
            val ledType = IPixelConstants.DEVICE_TYPE_MAP[typeByte] ?: 0
            var (width, height) = IPixelConstants.LED_SIZE_MAP[ledType] ?: (64 to 64)

            val inferred = inferSizeFromName(advertisedName)
            if (width == 64 && height == 64 && inferred != null && inferred != (64 to 64)) {
                width = inferred.first
                height = inferred.second
            }

            val passwordFlag = if (response.size >= 11) response[10].toInt() and 0xFF else 255
            return DeviceInfo(
                deviceType = typeByte,
                ledType = ledType,
                width = width,
                height = height,
                hasWifi = false,
                passwordFlag = passwordFlag,
                deviceName = advertisedName,
            )
        }

        /**
         * Parse 0x8005 firmware-version reply:
         * `08 00 05 80 <mcuMaj> <mcuMin> <btMaj> <btMin>`
         */
        fun parseHwInfo(response: ByteArray): Pair<String, String> {
            require(response.size >= 8) {
                "Version reply too short: got ${response.size} bytes, need 8"
            }
            require((response[2].toInt() and 0xFF) == 0x05 && (response[3].toInt() and 0xFF) == 0x80) {
                "Unexpected opcode for version reply"
            }
            val mcuMajor = response[4].toInt() and 0xFF
            val mcuMinor = response[5].toInt() and 0xFF
            val btMajor = response[6].toInt() and 0xFF
            val btMinor = response[7].toInt() and 0xFF
            return "%d.%02d".format(mcuMajor, mcuMinor) to "%d.%02d".format(btMajor, btMinor)
        }

        fun defaultFor64x16(name: String? = "LED_64*16_4012_R"): DeviceInfo = DeviceInfo(
            deviceType = 131,
            ledType = 3,
            width = 64,
            height = 16,
            deviceName = name,
        )
    }
}
