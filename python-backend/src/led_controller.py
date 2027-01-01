"""LED Controller - Serialized wrapper around pypixelcolor 0.5.0 AsyncClient.

Includes explicit support for 64x16 OEM panels (e.g. LED_64*16_4012_R,
MCU 14.19 / BT 1.94), firmware version reporting, fast PNG pixel uploads,
and offline offscreen text/GIF rendering.
"""

from __future__ import annotations

import asyncio
import logging
import os
import re
import tempfile
from typing import Iterable, List, Optional, Tuple

from pypixelcolor import AsyncClient
from pypixelcolor.lib.transport.send_plan import send_plan, single_window_plan

from offline_assets import OfflineMatrixRenderer

logger = logging.getLogger(__name__)

_SIZE_IN_NAME_RE = re.compile(r"(\d{2,3})\s*[*xX]\s*(\d{2,3})")


def build_get_hw_info_command() -> bytes:
    """Build the 0x8005 firmware-version query command (MCU + BLE/WiFi version)."""
    return bytes([4, 0, 5, 0x80])


def parse_hw_info(response: bytes) -> Tuple[str, str]:
    """Parse an 8-byte 0x8005 firmware version reply into (mcu_version, bt_or_wifi_version)."""
    if len(response) < 8:
        raise ValueError(f"Version reply too short: got {len(response)} bytes, need 8")
    if response[2] != 5 or response[3] != 0x80:
        raise ValueError(f"Not a 0x8005 version reply: {response.hex(' ')}")
    return f"{response[4]}.{response[5]:02d}", f"{response[6]}.{response[7]:02d}"


def build_rhythm_mode_plan(style: int = 0, levels: Optional[List[int]] = None):
    """Fire-and-forget rhythm v1 plan (panel does not ACK 0x02 0x01 writes)."""
    if not (0 <= int(style) <= 4):
        raise ValueError(f"rhythm mode style must be between 0 and 4, got {style}")
    lv = list(levels if levels is not None else [0] * 11)
    if len(lv) != 11:
        raise ValueError("levels must contain exactly 11 integers (0-15)")
    for idx, val in enumerate(lv, start=1):
        if not (0 <= int(val) <= 15):
            raise ValueError(f"level {idx} must be between 0 and 15, got {val}")
    payload = bytes([16, 0, 1, 2, int(style)]) + bytes(int(v) for v in lv)
    return single_window_plan("set_rhythm_mode", payload, requires_ack=False)


def build_rhythm_mode_2_plan(style: int = 0, time: int = 0):
    """Fire-and-forget rhythm v2 plan (panel does not ACK 0x02 0x00 writes)."""
    if not (0 <= int(style) <= 1):
        raise ValueError(f"rhythm mode style must be between 0 and 1, got {style}")
    if not (0 <= int(time) <= 7):
        raise ValueError(f"time must be between 0 and 7, got {time}")
    payload = bytes([6, 0, 0, 2, int(time), int(style)])
    return single_window_plan("set_rhythm_mode_2", payload, requires_ack=False)


ANIMATION_DIRECTION_MAP = {
    1: "left",
    2: "right",
    3: "up",
    4: "down",
}


def parse_size_from_name(device_name: Optional[str]) -> Optional[Tuple[int, int]]:
    """Extract (width, height) from names like 'LED_64*16_4012_R'."""
    if not device_name:
        return None
    match = _SIZE_IN_NAME_RE.search(device_name)
    if not match:
        return None
    width, height = int(match.group(1)), int(match.group(2))
    if 8 <= width <= 512 and 8 <= height <= 128:
        return (width, height)
    return None


class LEDController:
    """Controls iPixel Color LED panels with serialized GATT access."""

    def __init__(self, renderer: Optional[OfflineMatrixRenderer] = None) -> None:
        self.device: Optional[AsyncClient] = None
        self.connected: bool = False
        self.device_address: Optional[str] = None
        self.device_name: Optional[str] = None
        self._lock = asyncio.Lock()
        self._powered_off_by_brightness = False
        self.renderer = renderer or OfflineMatrixRenderer()
        logger.info("LED Controller initialized")

    def _apply_size_fallback(self, device_name: Optional[str]) -> None:
        """If device_type is unrecognized (default 64x64) but name encodes WxH, override."""
        if not self.device or not device_name:
            return
        parsed = parse_size_from_name(device_name)
        if not parsed:
            return
        try:
            info = self.device.get_device_info()
            # pypixelcolor defaults unknown device_type bytes to (64, 64)
            if (info.width, info.height) == (64, 64) and parsed != (64, 64):
                logger.warning(
                    "Device type %s reported default 64x64; applying size %dx%d from name '%s'",
                    info.device_type,
                    parsed[0],
                    parsed[1],
                    device_name,
                )
                info.width, info.height = parsed
        except Exception as exc:
            logger.debug("Size fallback check skipped: %s", exc)

    async def _fetch_hw_info_locked(self) -> None:
        """Best-effort 0x8005 query for MCU and BLE/WiFi firmware versions."""
        if not self.device:
            return
        session = getattr(self.device, "_session", None)
        client = getattr(session, "_client", None)
        ack_mgr = getattr(session, "_ack_mgr", None)
        info = getattr(session, "_device_info", None)
        if not (client and ack_mgr and info):
            return

        async def _handle_hw(_client, response: bytes) -> Tuple[str, str]:
            return parse_hw_info(response)

        try:
            plan = single_window_plan(
                "get_hw_info",
                build_get_hw_info_command(),
                requires_ack=False,
                response_handler=_handle_hw,
            )
            result = await send_plan(client, plan, ack_mgr, ack_timeout=3.0)
            if result.data:
                info.mcu_version, info.wifi_version = result.data
        except Exception as exc:
            logger.warning("Failed to query 0x8005 firmware versions: %s", exc)

    async def connect(self, address: str, device_name: Optional[str] = None) -> dict:
        """Connect to an iPixel Color device and return its device info dict."""
        async with self._lock:
            if self.connected and self.device:
                try:
                    await self.device.disconnect()
                except Exception:
                    pass
                self.device = None
                self.connected = False

            logger.info("Attempting to connect to device: %s (%s)", address, device_name or "?")
            try:
                self.device = AsyncClient(address)
                await self.device.connect()
                self.connected = True
                self.device_address = address
                self.device_name = device_name
                self._powered_off_by_brightness = False
                self._apply_size_fallback(device_name)
                await self._fetch_hw_info_locked()
                info = self._device_info_dict()
                logger.info(
                    "Connected to %s (%dx%d, MCU %s, BT/WiFi %s)",
                    address,
                    info["width"],
                    info["height"],
                    info["mcu_version"],
                    info["wifi_version"],
                )
                return info
            except Exception as exc:
                logger.error("Failed to connect to %s: %s", address, exc)
                self.connected = False
                self.device = None
                self.device_address = None
                self.device_name = None
                raise

    async def disconnect(self) -> None:
        """Disconnect from the current device."""
        async with self._lock:
            if not self.device:
                self.connected = False
                self.device_address = None
                self.device_name = None
                return

            logger.info("Disconnecting from %s", self.device_address)
            try:
                await self.device.disconnect()
            except Exception as exc:
                logger.error("Error during disconnect: %s", exc)
            finally:
                self.device = None
                self.connected = False
                self.device_address = None
                self.device_name = None
                self._powered_off_by_brightness = False

    def ensure_connected(self) -> None:
        if not self.connected or not self.device:
            raise RuntimeError("No device connected")

    def _device_info_dict(self) -> dict:
        self.ensure_connected()
        di = self.device.get_device_info()
        return {
            "width": di.width,
            "height": di.height,
            "device_type": di.device_type,
            "led_type": di.led_type,
            "mcu_version": getattr(di, "mcu_version", "unknown"),
            "wifi_version": getattr(di, "wifi_version", "unknown"),
            "has_wifi": getattr(di, "has_wifi", False),
            "password_flag": getattr(di, "password_flag", 255),
            "device_name": self.device_name,
        }

    def get_status(self) -> dict:
        return {
            "connected": self.connected,
            "device_address": self.device_address,
            "device_name": self.device_name,
        }

    def get_device_info(self) -> dict:
        return self._device_info_dict()

    async def send_text(
        self,
        text: str,
        color: str = "ffffff",
        font: str = "UNIFONT",
        animation: int = 0,
        speed: int = 80,
        rainbow_mode: int = 0,
        char_height: Optional[int] = None,
        bg_color: Optional[str] = None,
        save_slot: int = 0,
    ) -> None:
        """Send native hardware text command (0x00 0x01) via pypixelcolor 0.5.0."""
        async with self._lock:
            self.ensure_connected()
            info = self.device.get_device_info()
            effective_height = char_height
            if effective_height is None:
                effective_height = 16 if info.height <= 20 else info.height
            # Map legacy font names from 0.3.0 UI gracefully to UNIFONT
            effective_font = font if font and font.upper() == "UNIFONT" else "UNIFONT"
            cleaned_color = color.strip().lstrip("#")
            cleaned_bg = bg_color.strip().lstrip("#") if bg_color else None

            logger.info(
                "Sending hardware text: '%s' color=%s bg=%s font=%s h=%s anim=%s speed=%s slot=%s",
                text,
                cleaned_color,
                cleaned_bg,
                effective_font,
                effective_height,
                animation,
                speed,
                save_slot,
            )
            await self.device.send_text(
                text=text,
                color=cleaned_color,
                bg_color=cleaned_bg,
                font=effective_font,
                animation=int(animation),
                speed=int(speed),
                rainbow_mode=int(rainbow_mode),
                save_slot=int(save_slot),
                char_height=int(effective_height),
            )

    async def send_rendered_text(
        self,
        text: str,
        color: str = "ffffff",
        bg_color: Optional[str] = "000000",
        animation: int = 0,
        speed: int = 80,
        font_size: Optional[int] = None,
        save_slot: int = 0,
    ) -> dict:
        """Render text locally offscreen (crisp PNG for static, GIF for scrolling) and upload."""
        async with self._lock:
            self.ensure_connected()
            info = self.device.get_device_info()
            width, height = info.width, info.height
            bg = bg_color or "000000"

            if int(animation) in ANIMATION_DIRECTION_MAP:
                direction = ANIMATION_DIRECTION_MAP[int(animation)]
                payload = self.renderer.render_scrolling_text_to_gif(
                    text=text,
                    width=width,
                    height=height,
                    color=color,
                    bg_color=bg,
                    direction=direction,
                    speed=speed,
                    font_size=font_size or height,
                )
                suffix = ".gif"
                fmt = "gif"
            else:
                payload = self.renderer.render_text_to_png(
                    text=text,
                    width=width,
                    height=height,
                    color=color,
                    bg_color=bg,
                    font_size=font_size or height,
                )
                suffix = ".png"
                fmt = "png"

            await self._send_temp_image_locked(payload, suffix, resize_method="crop", save_slot=save_slot)
            return {"format": fmt, "bytes": len(payload), "width": width, "height": height}

    async def _send_temp_image_locked(
        self,
        data: bytes,
        suffix: str,
        resize_method: str = "crop",
        save_slot: int = 0,
    ) -> None:
        with tempfile.NamedTemporaryFile(delete=False, suffix=suffix) as tmp:
            tmp.write(data)
            tmp_path = tmp.name
        try:
            await self.device.send_image(
                tmp_path,
                resize_method=resize_method,
                save_slot=int(save_slot),
            )
        finally:
            if os.path.exists(tmp_path):
                os.unlink(tmp_path)

    async def send_image(
        self,
        image_path: str,
        resize_method: str = "crop",
        save_slot: int = 0,
    ) -> None:
        """Send an image or animated GIF file to the LED panel."""
        async with self._lock:
            self.ensure_connected()
            method = resize_method if resize_method in ("crop", "fit") else "crop"
            logger.info("Sending image: %s (resize=%s, slot=%s)", image_path, method, save_slot)
            await self.device.send_image(
                image_path,
                resize_method=method,
                save_slot=int(save_slot),
            )

    async def send_pixels_as_png(
        self,
        pixels: Iterable[dict],
        width: Optional[int] = None,
        height: Optional[int] = None,
        bg_color: str = "000000",
        save_slot: int = 0,
    ) -> dict:
        """Render pixel grid to an exact WxH PNG and upload in a single 0x02 0x00 frame."""
        async with self._lock:
            self.ensure_connected()
            info = self.device.get_device_info()
            w = int(width or info.width)
            h = int(height or info.height)
            png_bytes = self.renderer.render_pixels_to_png(pixels, width=w, height=h, bg_color=bg_color)
            await self._send_temp_image_locked(png_bytes, ".png", resize_method="crop", save_slot=save_slot)
            return {"bytes": len(png_bytes), "width": w, "height": h}

    async def send_pixels_diy(self, pixels: List[dict]) -> None:
        """Send individual pixels via DIY/fun mode (fire-and-forget 0x05 0x01)."""
        async with self._lock:
            self.ensure_connected()
            await self.device.set_fun_mode(enable=True)
            for pixel in pixels:
                color = str(pixel["color"]).strip().lstrip("#")
                await self.device.set_pixel(int(pixel["x"]), int(pixel["y"]), color)

    async def set_brightness(self, brightness: int) -> None:
        """Set brightness (0-100).

        On MCU 14.19 panels, brightness range is 1..100 (0x01..0x64). Passing 0
        powers the panel off cleanly; raising it back to 1..100 restores power.
        """
        async with self._lock:
            self.ensure_connected()
            level = int(brightness)
            if not 0 <= level <= 100:
                raise ValueError("Brightness must be between 0 and 100")

            if level == 0:
                logger.info("Brightness 0 requested -> powering panel OFF")
                await self.device.set_power(on=False)
                self._powered_off_by_brightness = True
                return

            if self._powered_off_by_brightness:
                await self.device.set_power(on=True)
                self._powered_off_by_brightness = False

            logger.info("Setting brightness to %d%%", level)
            await self.device.set_brightness(level)

    async def set_orientation(self, orientation: int) -> None:
        async with self._lock:
            self.ensure_connected()
            if orientation not in (0, 1, 2, 3):
                raise ValueError("Orientation must be 0, 1, 2, or 3")
            await self.device.set_orientation(int(orientation))

    async def set_pixel(self, x: int, y: int, color: str) -> None:
        async with self._lock:
            self.ensure_connected()
            await self.device.set_pixel(int(x), int(y), color.strip().lstrip("#"))

    async def set_power(self, on: bool = True) -> None:
        async with self._lock:
            self.ensure_connected()
            await self.device.set_power(on=bool(on))
            self._powered_off_by_brightness = False

    async def set_diy_mode(self) -> None:
        async with self._lock:
            self.ensure_connected()
            await self.device.set_fun_mode(enable=True)

    async def set_clock_mode(
        self,
        style: int = 1,
        format_24: bool = True,
        show_date: bool = True,
    ) -> None:
        async with self._lock:
            self.ensure_connected()
            await self.device.set_clock_mode(
                style=int(style),
                format_24=bool(format_24),
                show_date=bool(show_date),
            )

    async def set_rhythm_mode(self, style: int = 0, levels: Optional[List[int]] = None) -> None:
        async with self._lock:
            self.ensure_connected()
            plan = build_rhythm_mode_plan(style=style, levels=levels)
            session = getattr(self.device, "_session", None)
            if session and getattr(session, "_client", None) and getattr(session, "_ack_mgr", None):
                await send_plan(session._client, plan, session._ack_mgr)
            else:
                lv = list(levels or [0] * 11)
                await self.device.set_rhythm_mode(
                    style=int(style),
                    l1=int(lv[0]), l2=int(lv[1]), l3=int(lv[2]), l4=int(lv[3]),
                    l5=int(lv[4]), l6=int(lv[5]), l7=int(lv[6]), l8=int(lv[7]),
                    l9=int(lv[8]), l10=int(lv[9]), l11=int(lv[10]),
                )

    async def set_rhythm_mode_2(self, style: int = 0, time: int = 0) -> None:
        async with self._lock:
            self.ensure_connected()
            plan = build_rhythm_mode_2_plan(style=style, time=time)
            session = getattr(self.device, "_session", None)
            if session and getattr(session, "_client", None) and getattr(session, "_ack_mgr", None):
                await send_plan(session._client, plan, session._ack_mgr)
            else:
                await self.device.set_rhythm_mode_2(style=int(style), t=int(time))

    async def clear_rom(self) -> None:
        async with self._lock:
            self.ensure_connected()
            await self.device.clear()

    async def show_slot(self, slot: int) -> None:
        async with self._lock:
            self.ensure_connected()
            if not 0 <= int(slot) <= 255:
                raise ValueError("Slot must be between 0 and 255")
            await self.device.show_slot(int(slot))

    async def delete_slot(self, slot: int) -> None:
        async with self._lock:
            self.ensure_connected()
            if not 0 <= int(slot) <= 255:
                raise ValueError("Slot must be between 0 and 255")
            await self.device.delete(int(slot))

    async def sync_time(self) -> None:
        async with self._lock:
            self.ensure_connected()
            await self.device.set_time()
