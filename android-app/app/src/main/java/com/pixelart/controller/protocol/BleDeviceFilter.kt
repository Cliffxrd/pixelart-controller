package com.pixelart.controller.protocol

data class ScannedLedDevice(
    val name: String,
    val address: String,
    val rssi: Int,
    val isIpixel: Boolean,
    val isTarget64x16: Boolean,
    val serviceUuids: List<String> = emptyList(),
)

object BleDeviceFilter {
    private val KNOWN_UUIDS = setOf(
        IPixelConstants.SERVICE_UUID.toString().lowercase(),
        IPixelConstants.LEGACY_SERVICE_UUID.toString().lowercase(),
    )
    private val TARGET_64X16_REGEX = Regex("""led[_-]?64[*xX]16""", RegexOption.IGNORE_CASE)

    fun isIpixelDevice(name: String?, serviceUuids: Collection<String> = emptyList()): Boolean {
        val lower = name?.trim()?.lowercase().orEmpty()
        if (lower == "sps" || lower.contains("thermobeacon") || lower.contains("thermometer")) {
            return false
        }
        if (lower.isNotEmpty() && (
                lower.contains("ipixel") ||
                    lower.contains("pixel") ||
                    lower.startsWith("led_") ||
                    lower.startsWith("led-") ||
                    lower.startsWith("led ")
                )
        ) {
            return true
        }
        return serviceUuids.any { it.trim().lowercase() in KNOWN_UUIDS }
    }

    fun isTarget64x16(name: String?): Boolean =
        !name.isNullOrBlank() && TARGET_64X16_REGEX.containsMatchIn(name)

    fun sortDevices(devices: List<ScannedLedDevice>): List<ScannedLedDevice> =
        devices.sortedWith(
            compareBy<ScannedLedDevice>(
                { if (it.isIpixel) 0 else 1 },
                { if (it.isTarget64x16) 0 else 1 },
                {
                    val has00fa = it.serviceUuids.any { u ->
                        u.equals(IPixelConstants.SERVICE_UUID.toString(), ignoreCase = true)
                    }
                    if (has00fa || it.name.lowercase().startsWith("led_")) 0 else 1
                },
                { -it.rssi },
                { it.name.lowercase() },
            )
        )
}
