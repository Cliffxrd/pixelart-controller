"""Unit and API tests for PixelArt Controller Python backend."""

from __future__ import annotations

import binascii
import struct
import sys
from io import BytesIO
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock

import pytest
from fastapi.testclient import TestClient
from PIL import Image

# Add python-backend/src to import path
BACKEND_SRC = Path(__file__).resolve().parent.parent / "src"
if str(BACKEND_SRC) not in sys.path:
    sys.path.insert(0, str(BACKEND_SRC))

from ble_manager import (  # noqa: E402
    BLEManager,
    IPIXEL_SERVICE_UUID,
    LEGACY_SERVICE_UUID,
    _sort_devices,
    is_ipixel_device,
)
from led_controller import (  # noqa: E402
    LEDController,
    build_get_hw_info_command,
    build_rhythm_mode_2_plan,
    build_rhythm_mode_plan,
    parse_hw_info,
    parse_size_from_name,
)
from offline_assets import OfflineMatrixRenderer, get_unifont_path, init_offline_emoji_cache  # noqa: E402
import main as backend_main  # noqa: E402

from pypixelcolor.commands.send_image import _build_send_plan  # noqa: E402
from pypixelcolor.commands.set_brightness import set_brightness  # noqa: E402
from pypixelcolor.commands.set_orientation import set_orientation  # noqa: E402
from pypixelcolor.commands.set_power import set_power  # noqa: E402
from pypixelcolor.lib.device_info import parse_device_info  # noqa: E402
from pypixelcolor.lib.internal_commands import build_get_device_info_command  # noqa: E402
from pypixelcolor.lib.transport.ack_manager import AckManager  # noqa: E402


# ---------------------------------------------------------------------------
# BLE scanner & name parsing
# ---------------------------------------------------------------------------

def test_is_ipixel_device_matches_target_panel():
    assert is_ipixel_device("LED_64*16_4012_R") is True
    assert is_ipixel_device("led_ble_abc123") is True
    assert is_ipixel_device("LED-BLE-01") is True
    assert is_ipixel_device("LED Matrix") is True
    assert is_ipixel_device("iPixel Color 64x16") is True
    assert is_ipixel_device("Unknown", [IPIXEL_SERVICE_UUID]) is True
    assert is_ipixel_device("Unknown", [LEGACY_SERVICE_UUID]) is True
    assert is_ipixel_device("ThermoBeacon") is False
    assert is_ipixel_device("SPS") is False
    assert is_ipixel_device("Smart Thermometer") is False
    assert is_ipixel_device("AirPods Pro", ["0000180a-0000-1000-8000-00805f9b34fb"]) is False
    assert is_ipixel_device(None, []) is False


def test_sort_devices_prioritizes_led_00fa_and_rssi():
    devs = [
        {"name": "Other", "address": "AA:00", "rssi": -40, "is_ipixel": False, "service_uuids": []},
        {"name": "iPixel Legacy", "address": "BB:00", "rssi": -50, "is_ipixel": True, "service_uuids": [LEGACY_SERVICE_UUID.lower()]},
        {"name": "LED_64*16_4012_R", "address": "CC:00", "rssi": -65, "is_ipixel": True, "service_uuids": [IPIXEL_SERVICE_UUID.lower()]},
        {"name": "LED_32*32_0001", "address": "DD:00", "rssi": -55, "is_ipixel": True, "service_uuids": [IPIXEL_SERVICE_UUID.lower()]},
    ]
    sorted_devs = _sort_devices(devs)
    assert [d["name"] for d in sorted_devs] == [
        "LED_32*32_0001",
        "LED_64*16_4012_R",
        "iPixel Legacy",
        "Other",
    ]


def test_ble_manager_build_device_entry_uses_local_name_fallback():
    device = SimpleNamespace(name=None, address="11:22:33:44:55:66")
    adv = SimpleNamespace(
        local_name="LED_64*16_4012_R",
        service_uuids=[IPIXEL_SERVICE_UUID.upper()],
        rssi=-58,
    )
    entry = BLEManager.build_device_entry(device, adv)
    assert entry["name"] == "LED_64*16_4012_R"
    assert entry["is_ipixel"] is True
    assert IPIXEL_SERVICE_UUID.lower() in entry["service_uuids"]


def test_parse_size_from_name():
    assert parse_size_from_name("LED_64*16_4012_R") == (64, 16)
    assert parse_size_from_name("LED_32x32_1234") == (32, 32)
    assert parse_size_from_name("iPixel_Color") is None
    assert parse_size_from_name(None) is None


# ---------------------------------------------------------------------------
# Protocol byte verification (MCU 14.19 / BT 1.94)
# ---------------------------------------------------------------------------

def test_control_command_bytes():
    assert bytes(set_power(True).windows[0].data) == bytes.fromhex("05 00 07 01 01")
    assert bytes(set_power(False).windows[0].data) == bytes.fromhex("05 00 07 01 00")
    assert bytes(set_brightness(20).windows[0].data) == bytes.fromhex("05 00 04 80 14")
    assert bytes(set_brightness(100).windows[0].data) == bytes.fromhex("05 00 04 80 64")
    for orient in range(4):
        assert bytes(set_orientation(orient).windows[0].data) == bytes([5, 0, 6, 0x80, orient])


def test_rhythm_commands_are_fire_and_forget():
    plan1 = build_rhythm_mode_plan(style=1, levels=[5, 10] + [0] * 9)
    assert plan1.windows[0].requires_ack is False
    assert plan1.windows[0].data[:7] == bytes([16, 0, 1, 2, 1, 5, 10])

    plan2 = build_rhythm_mode_2_plan(style=1, time=3)
    assert plan2.windows[0].requires_ack is False
    assert plan2.windows[0].data == bytes([6, 0, 0, 2, 3, 1])


def test_device_info_and_hw_info_parsing():
    dev_cmd = build_get_device_info_command()
    assert dev_cmd[:4] == bytes([8, 0, 1, 0x80])
    assert len(dev_cmd) == 8

    # Byte 4 = 131 (0x83) -> Type 3 -> 64x16
    resp = bytes([11, 0, 1, 0x80, 131, 0, 0, 0, 0, 0, 255])
    info = parse_device_info(resp)
    assert (info.width, info.height) == (64, 16)
    assert info.device_type == 131
    assert info.led_type == 3
    assert info.password_flag == 255

    hw_cmd = build_get_hw_info_command()
    assert hw_cmd == bytes([4, 0, 5, 0x80])
    mcu, bt = parse_hw_info(bytes([8, 0, 5, 0x80, 14, 19, 1, 94]))
    assert mcu == "14.19"
    assert bt == "1.94"


def test_png_and_gif_12k_framing_and_crc32():
    renderer = OfflineMatrixRenderer()
    png = renderer.render_pixels_to_png([{"x": 0, "y": 0, "color": "FF0000"}], 64, 16)
    assert len(png) < 12 * 1024

    plan = _build_send_plan(png, is_gif=False, save_slot=0)
    assert len(plan.windows) == 1
    frame = plan.windows[0].data
    total_len, cmd, sub, opt, payload_len, crc, flag, slot = struct.unpack_from("<HBBBI IBB".replace(" ", ""), frame, 0)
    assert total_len == len(frame) == 15 + len(png)
    assert (cmd, sub, opt) == (0x02, 0x00, 0x00)
    assert payload_len == len(png)
    assert crc == (binascii.crc32(png) & 0xFFFFFFFF)
    assert (flag, slot) == (0x00, 0x00)
    assert frame[15:] == png

    # Multi-window GIF (> 12 KB)
    big_gif = b"GIF89a" + bytes(15000)
    gif_plan = _build_send_plan(big_gif, is_gif=True, save_slot=3)
    assert len(gif_plan.windows) == 2
    assert gif_plan.windows[0].data[2:5] == bytes([0x03, 0x00, 0x00])
    assert gif_plan.windows[1].data[2:5] == bytes([0x03, 0x00, 0x02])
    assert gif_plan.windows[0].data[13:15] == bytes([0x02, 0x03])


def test_ack_manager_events():
    ack = AckManager()
    handler = ack.make_notify_handler()
    handler(None, bytes.fromhex("05 00 02 00 01"))
    assert ack.window_event.is_set()
    assert not ack.all_event.is_set()

    ack.reset()
    handler(None, bytes.fromhex("05 00 02 00 03"))
    assert ack.window_event.is_set()
    assert ack.all_event.is_set()


# ---------------------------------------------------------------------------
# Offline renderer & assets
# ---------------------------------------------------------------------------

def test_offline_assets_and_renderer():
    init_offline_emoji_cache(offline_only=True)
    assert get_unifont_path() is not None and get_unifont_path().is_file()

    renderer = OfflineMatrixRenderer()
    png_bytes = renderer.render_pixels_to_png(
        [{"x": 1, "y": 2, "color": "00FFAA"}, {"x": 63, "y": 15, "color": "#FF0055"}],
        width=64,
        height=16,
        bg_color="000000",
    )
    img = Image.open(BytesIO(png_bytes))
    assert img.size == (64, 16)
    assert img.mode == "RGB"
    assert img.getpixel((1, 2)) == (0, 255, 170)
    assert img.getpixel((63, 15)) == (255, 0, 85)
    assert img.getpixel((0, 0)) == (0, 0, 0)
    assert len(png_bytes) < 1024

    text_png = renderer.render_text_to_png("HI \u2764", width=64, height=16, color="00E5FF", bg_color="000000")
    t_img = Image.open(BytesIO(text_png))
    assert t_img.size == (64, 16)
    assert t_img.getbbox() is not None  # non-blank pixels rendered

    gif_bytes = renderer.render_scrolling_text_to_gif(
        "HELLO LED",
        width=64,
        height=16,
        color="FF00FF",
        bg_color="000000",
        direction="left",
        speed=80,
    )
    assert gif_bytes[:6] in (b"GIF89a", b"GIF87a")
    g_img = Image.open(BytesIO(gif_bytes))
    assert g_img.size == (64, 16)
    assert getattr(g_img, "n_frames", 1) > 1


# ---------------------------------------------------------------------------
# FastAPI endpoint smoke tests (mocked BLE transport)
# ---------------------------------------------------------------------------

def test_fastapi_endpoints():
    orig_controller = backend_main.app_state.led_controller
    orig_ble = backend_main.app_state.ble_manager

    mock_ctrl = MagicMock(spec=LEDController)
    mock_ctrl.connected = True
    mock_ctrl.device_address = "AA:BB:CC:DD:EE:FF"
    mock_ctrl.device_name = "LED_64*16_4012_R"
    mock_ctrl.get_status.return_value = {
        "connected": True,
        "device_address": "AA:BB:CC:DD:EE:FF",
        "device_name": "LED_64*16_4012_R",
    }
    mock_ctrl.get_device_info.return_value = {
        "width": 64,
        "height": 16,
        "device_type": 131,
        "led_type": 3,
        "mcu_version": "14.19",
        "wifi_version": "1.94",
        "has_wifi": False,
        "password_flag": 255,
        "device_name": "LED_64*16_4012_R",
    }
    mock_ctrl.connect = AsyncMock(return_value=mock_ctrl.get_device_info.return_value)
    mock_ctrl.disconnect = AsyncMock()
    mock_ctrl.send_rendered_text = AsyncMock(return_value={"format": "png", "bytes": 412, "width": 64, "height": 16})
    mock_ctrl.send_text = AsyncMock()
    mock_ctrl.send_image = AsyncMock()
    mock_ctrl.send_pixels_as_png = AsyncMock(return_value={"bytes": 320, "width": 64, "height": 16})
    mock_ctrl.send_pixels_diy = AsyncMock()
    mock_ctrl.set_brightness = AsyncMock()
    mock_ctrl.set_orientation = AsyncMock()
    mock_ctrl.set_power = AsyncMock()
    mock_ctrl.set_clock_mode = AsyncMock()
    mock_ctrl.set_rhythm_mode = AsyncMock()
    mock_ctrl.set_rhythm_mode_2 = AsyncMock()
    mock_ctrl.clear_rom = AsyncMock()
    mock_ctrl.show_slot = AsyncMock()
    mock_ctrl.delete_slot = AsyncMock()
    mock_ctrl.sync_time = AsyncMock()

    mock_ble = MagicMock(spec=BLEManager)
    mock_ble.scan_for_ipixel_devices = AsyncMock(return_value=[{
        "name": "LED_64*16_4012_R",
        "address": "AA:BB:CC:DD:EE:FF",
        "rssi": -52,
        "is_ipixel": True,
        "service_uuids": [IPIXEL_SERVICE_UUID.lower()],
    }])
    mock_ble.scan_all_devices = AsyncMock(return_value=[])

    backend_main.app_state.led_controller = mock_ctrl
    backend_main.app_state.ble_manager = mock_ble

    try:
        with TestClient(backend_main.app) as client:
            r = client.get("/")
            assert r.status_code == 200
            assert r.json()["version"] == "0.3.0"

            r = client.get("/devices/scan")
            assert r.status_code == 200
            assert r.json()[0]["name"] == "LED_64*16_4012_R"

            r = client.post("/devices/connect", json={"address": "AA:BB:CC:DD:EE:FF", "name": "LED_64*16_4012_R"})
            assert r.status_code == 200
            assert r.json()["device_info"]["mcu_version"] == "14.19"

            r = client.get("/panel/device-info")
            assert r.status_code == 200
            assert (r.json()["width"], r.json()["height"]) == (64, 16)

            r = client.post("/panel/text", json={"text": "HELLO", "render_mode": "offscreen"})
            assert r.status_code == 200
            assert r.json()["format"] == "png"

            r = client.post("/panel/text", json={"text": "HELLO", "render_mode": "hardware"})
            assert r.status_code == 200
            mock_ctrl.send_text.assert_awaited_once()

            r = client.post("/panel/pixels", json={
                "mode": "png",
                "width": 64,
                "height": 16,
                "pixels": [{"x": 0, "y": 0, "color": "FF00FF"}],
            })
            assert r.status_code == 200
            assert r.json()["mode"] == "png"

            png_buf = BytesIO()
            Image.new("RGB", (64, 16), (255, 0, 0)).save(png_buf, format="PNG")
            r = client.post(
                "/panel/image",
                files={"file": ("test.png", png_buf.getvalue(), "image/png")},
                data={"resize_method": "fit", "save_slot": "2"},
            )
            assert r.status_code == 200
            assert r.json()["resize_method"] == "fit"
            assert r.json()["save_slot"] == 2

            assert client.post("/panel/brightness", json={"brightness": 50}).status_code == 200
            assert client.post("/panel/orientation", json={"orientation": 2}).status_code == 200
            assert client.post("/panel/power", json={"on": True}).status_code == 200
            assert client.post("/panel/mode/clock", json={"style": 1, "format_24": True, "show_date": True}).status_code == 200
            assert client.post("/panel/mode/rhythm", json={"style": 0, "levels": [5] * 11}).status_code == 200
            assert client.post("/panel/mode/rhythm2", json={"style": 1, "time": 2}).status_code == 200
            assert client.post("/panel/slot/show", json={"slot": 1}).status_code == 200
            assert client.post("/panel/slot/delete", json={"slot": 1}).status_code == 200
            assert client.post("/panel/time/sync").status_code == 200
            assert client.post("/panel/clear").status_code == 200
    finally:
        backend_main.app_state.led_controller = orig_controller
        backend_main.app_state.ble_manager = orig_ble
