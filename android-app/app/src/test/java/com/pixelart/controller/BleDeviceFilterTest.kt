package com.pixelart.controller.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BleDeviceFilterTest {

    @Test
    fun matchesTargetPanelAndExcludesNonLedDevices() {
        assertTrue(BleDeviceFilter.isIpixelDevice("LED_64*16_4012_R"))
        assertTrue(BleDeviceFilter.isTarget64x16("LED_64*16_4012_R"))
        assertTrue(BleDeviceFilter.isIpixelDevice("LED_BLE_1234"))
        assertTrue(BleDeviceFilter.isIpixelDevice("iPixel Color"))
        assertTrue(BleDeviceFilter.isIpixelDevice("Unknown", listOf(IPixelConstants.SERVICE_UUID.toString())))
        assertFalse(BleDeviceFilter.isIpixelDevice("ThermoBeacon"))
        assertFalse(BleDeviceFilter.isIpixelDevice("SPS"))
        assertFalse(BleDeviceFilter.isIpixelDevice("Headphones", listOf("0000180a-0000-1000-8000-00805f9b34fb")))
    }

    @Test
    fun sortsTarget64x16DeviceFirst() {
        val list = listOf(
            ScannedLedDevice("Other", "00:01", -30, isIpixel = false, isTarget64x16 = false),
            ScannedLedDevice("iPixel_32", "00:02", -45, isIpixel = true, isTarget64x16 = false),
            ScannedLedDevice("LED_64*16_4012_R", "00:03", -70, isIpixel = true, isTarget64x16 = true, listOf(IPixelConstants.SERVICE_UUID.toString())),
        )
        val sorted = BleDeviceFilter.sortDevices(list)
        assertEquals("LED_64*16_4012_R", sorted.first().name)
        assertEquals("Other", sorted.last().name)
    }
}
