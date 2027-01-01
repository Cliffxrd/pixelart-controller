package com.pixelart.controller.protocol

sealed interface NotifyEvent {
    data class WindowAck(val code: Int, val raw: ByteArray) : NotifyEvent
    data class FinalAck(val code: Int, val raw: ByteArray) : NotifyEvent
    data class DeviceInfoResponse(val info: DeviceInfo, val raw: ByteArray) : NotifyEvent
    data class HwInfoResponse(val mcuVersion: String, val btVersion: String, val raw: ByteArray) : NotifyEvent
    data class Unknown(val raw: ByteArray) : NotifyEvent
}

object AckParser {
    fun parse(data: ByteArray, advertisedName: String? = null): NotifyEvent {
        if (data.isEmpty()) return NotifyEvent.Unknown(data)

        // 0x8005 firmware version reply: 08 00 05 80 <mcuMaj> <mcuMin> <btMaj> <btMin>
        if (data.size >= 8 &&
            (data[2].toInt() and 0xFF) == 0x05 &&
            (data[3].toInt() and 0xFF) == 0x80
        ) {
            return try {
                val (mcu, bt) = DeviceInfo.parseHwInfo(data)
                NotifyEvent.HwInfoResponse(mcu, bt, data)
            } catch (_: Exception) {
                NotifyEvent.Unknown(data)
            }
        }

        // 0x8001 device info reply
        if (data.size >= 5 &&
            (data[2].toInt() and 0xFF) == 0x01 &&
            (data[3].toInt() and 0xFF) == 0x80
        ) {
            return try {
                NotifyEvent.DeviceInfoResponse(DeviceInfo.parseDeviceInfo(data, advertisedName), data)
            } catch (_: Exception) {
                NotifyEvent.Unknown(data)
            }
        }

        // Standard ACK frame: 05 00 .. .. [00|01|03]
        if (data.size >= 5 && (data[0].toInt() and 0xFF) == 0x05) {
            return when (val code = data[4].toInt() and 0xFF) {
                0, 1 -> NotifyEvent.WindowAck(code, data)
                3 -> NotifyEvent.FinalAck(code, data)
                else -> NotifyEvent.Unknown(data)
            }
        }

        return NotifyEvent.Unknown(data)
    }
}
