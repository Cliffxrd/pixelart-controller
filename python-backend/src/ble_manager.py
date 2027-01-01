"""BLE Manager for scanning and discovering iPixel Color LED panels.

Uses bleak for cross-platform BLE discovery and recognizes both newer
0x00FA-family devices (such as LED_64*16_4012_R) and legacy 0xFFF0 devices.
"""

from __future__ import annotations

import logging
from typing import Iterable, List, Optional, Sequence
from bleak import BleakScanner

logger = logging.getLogger(__name__)

# Primary iPixel Color BLE GATT service UUID (MCU 14.19 / BT 1.94 and similar)
IPIXEL_SERVICE_UUID = "000000fa-0000-1000-8000-00805f9b34fb"
# Legacy service UUID advertised by older panels
LEGACY_SERVICE_UUID = "0000fff0-0000-1000-8000-00805f9b34fb"

KNOWN_SERVICE_UUIDS = {
    IPIXEL_SERVICE_UUID.lower(),
    LEGACY_SERVICE_UUID.lower(),
}

EXCLUDED_NAME_SUBSTRINGS = (
    "thermobeacon",
    "thermometer",
)


def is_ipixel_device(
    device_name: Optional[str],
    service_uuids: Optional[Iterable[str]] = None,
) -> bool:
    """Return True if a BLE advertisement likely belongs to an iPixel Color panel."""
    name_lower = (device_name or "").strip().lower()

    if name_lower == "sps" or any(excl in name_lower for excl in EXCLUDED_NAME_SUBSTRINGS):
        return False

    if name_lower:
        if (
            "ipixel" in name_lower
            or "pixel" in name_lower
            or name_lower.startswith("led_")
            or name_lower.startswith("led-")
            or name_lower.startswith("led ")
        ):
            return True

    if service_uuids:
        for uuid in service_uuids:
            if str(uuid).strip().lower() in KNOWN_SERVICE_UUIDS:
                return True

    return False


def _normalize_uuids(raw_uuids: Optional[Sequence[str]]) -> List[str]:
    if not raw_uuids:
        return []
    return [str(u).lower() for u in raw_uuids]


def _sort_devices(devices: List[dict]) -> List[dict]:
    """Sort matched iPixel/LED devices first, then by RSSI descending."""

    def sort_key(dev: dict):
        name_lower = (dev.get("name") or "").lower()
        is_led_prefix = name_lower.startswith("led_") or name_lower.startswith("led-")
        has_00fa = IPIXEL_SERVICE_UUID.lower() in (dev.get("service_uuids") or [])
        rssi = dev.get("rssi")
        rssi_score = rssi if isinstance(rssi, (int, float)) else -999
        return (
            0 if dev.get("is_ipixel") else 1,
            0 if (is_led_prefix or has_00fa) else 1,
            -rssi_score,
            name_lower,
        )

    return sorted(devices, key=sort_key)


class BLEManager:
    """Manages BLE device discovery for iPixel Color panels."""

    def __init__(self) -> None:
        self.scanner: Optional[BleakScanner] = None
        logger.info("BLE Manager initialized")

    @staticmethod
    def build_device_entry(device, adv_data) -> dict:
        """Convert a bleak (BLEDevice, AdvertisementData) pair into an API dict."""
        raw_name = getattr(device, "name", None) or getattr(adv_data, "local_name", None)
        device_name = raw_name or "Unknown"
        service_uuids = _normalize_uuids(getattr(adv_data, "service_uuids", None))
        rssi = getattr(adv_data, "rssi", None)
        matched = is_ipixel_device(raw_name, service_uuids)
        return {
            "name": device_name,
            "address": device.address,
            "rssi": rssi,
            "is_ipixel": matched,
            "service_uuids": service_uuids,
        }

    async def scan_for_ipixel_devices(self, timeout: float = 10.0) -> List[dict]:
        """Scan for compatible iPixel Color LED panels."""
        logger.info("Starting BLE scan for iPixel devices (%ss)...", timeout)
        discovered = await BleakScanner.discover(timeout=timeout, return_adv=True)

        results: List[dict] = []
        for _addr, (device, adv_data) in discovered.items():
            entry = self.build_device_entry(device, adv_data)
            if entry["is_ipixel"]:
                results.append(entry)
                logger.info(
                    "Found iPixel device: %s (%s) RSSI=%s UUIDs=%s",
                    entry["name"],
                    entry["address"],
                    entry["rssi"],
                    entry["service_uuids"],
                )

        sorted_results = _sort_devices(results)
        logger.info("Scan complete. Found %d iPixel device(s)", len(sorted_results))
        return sorted_results

    async def scan_all_devices(self, timeout: float = 10.0) -> List[dict]:
        """Scan for ALL BLE devices (unfiltered) with iPixel matches sorted first."""
        logger.info("Starting BLE scan for all devices (%ss)...", timeout)
        discovered = await BleakScanner.discover(timeout=timeout, return_adv=True)

        results = [
            self.build_device_entry(device, adv_data)
            for _addr, (device, adv_data) in discovered.items()
        ]
        sorted_results = _sort_devices(results)
        logger.info("Scan complete. Found %d total device(s)", len(sorted_results))
        return sorted_results

    def is_ipixel_device(
        self,
        device_name: Optional[str],
        service_uuids: Optional[Iterable[str]] = None,
    ) -> bool:
        """Instance wrapper around module-level is_ipixel_device()."""
        return is_ipixel_device(device_name, service_uuids)
