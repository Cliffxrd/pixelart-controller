"""FastAPI server for controlling iPixel Color LED panels.

Wraps pypixelcolor 0.5.0 + offline Unifont/Twemoji renderer via a local REST
and WebSocket API consumed by the Tauri desktop app.
"""

from __future__ import annotations

import logging
import os
import tempfile
from contextlib import asynccontextmanager
from pathlib import Path
from typing import List, Optional

from fastapi import FastAPI, File, Form, HTTPException, UploadFile, WebSocket, WebSocketDisconnect
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel, Field

from ble_manager import BLEManager
from led_controller import LEDController
from offline_assets import init_offline_emoji_cache

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s [%(name)s] %(message)s")
logger = logging.getLogger(__name__)


# ---------------------------------------------------------------------------
# Pydantic request / response models
# ---------------------------------------------------------------------------

class Device(BaseModel):
    """BLE Device information."""
    name: str
    address: str
    rssi: Optional[int] = None
    is_ipixel: bool = False
    service_uuids: List[str] = Field(default_factory=list)


class ConnectRequest(BaseModel):
    """Request to connect to a BLE device."""
    address: str
    name: Optional[str] = None


class TextRequest(BaseModel):
    """Request to send text to the panel."""
    text: str
    color: str = "ffffff"
    bg_color: Optional[str] = None
    font: str = "UNIFONT"
    animation: int = 0
    speed: int = 80
    rainbow_mode: int = 0
    char_height: Optional[int] = None
    save_slot: int = 0
    render_mode: str = "offscreen"  # "offscreen" (PNG/GIF) | "hardware" (0x00 0x01)


class BrightnessRequest(BaseModel):
    brightness: int  # 0-100 (0 powers off cleanly on MCU 14.19)


class OrientationRequest(BaseModel):
    orientation: int  # 0-3 (0°, 90°, 180°, 270°)


class StatusResponse(BaseModel):
    connected: bool
    device_address: Optional[str] = None
    device_name: Optional[str] = None


class ClockSettings(BaseModel):
    style: int = 1  # 0-8
    format_24: bool = True
    show_date: bool = True


class RhythmSettings(BaseModel):
    style: int = 0  # 0-4
    levels: List[int] = Field(default_factory=lambda: [0] * 11)


class RhythmSettings2(BaseModel):
    style: int = 0  # 0-1
    time: int = 0  # 0-7


class PowerRequest(BaseModel):
    on: bool = True


class PixelItem(BaseModel):
    x: int
    y: int
    color: str


class PixelData(BaseModel):
    pixels: List[PixelItem]
    mode: str = "png"  # "png" (single 0x02 0x00 frame) | "diy" (0x05 0x01 stream)
    width: Optional[int] = None
    height: Optional[int] = None
    bg_color: str = "000000"
    save_slot: int = 0


class SlotRequest(BaseModel):
    slot: int


# ---------------------------------------------------------------------------
# App state & lifespan
# ---------------------------------------------------------------------------

class AppState:
    def __init__(self) -> None:
        self.ble_manager = BLEManager()
        self.led_controller = LEDController()
        self.websocket_connections: List[WebSocket] = []


app_state = AppState()


@asynccontextmanager
async def lifespan(app: FastAPI):
    logger.info("Starting PixelArt Controller Backend v0.3.0")
    seeded = init_offline_emoji_cache()
    logger.info("Offline asset initialization complete (emojis seeded=%d)", seeded)
    yield
    logger.info("Shutting down PixelArt Controller Backend")
    if app_state.led_controller.connected:
        try:
            await app_state.led_controller.disconnect()
        except Exception as exc:
            logger.error("Error disconnecting during shutdown: %s", exc)


app = FastAPI(
    title="PixelArt Controller API",
    description="Local BLE API for iPixel Color LED matrix panels (incl. LED_64*16_4012_R / MCU 14.19)",
    version="0.3.0",
    lifespan=lifespan,
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)


async def broadcast_status() -> None:
    if not app_state.websocket_connections:
        return
    status = app_state.led_controller.get_status()
    payload = {
        "type": "status",
        "connected": status["connected"],
        "device_address": status["device_address"],
        "device_name": status["device_name"],
    }
    disconnected: List[WebSocket] = []
    for ws in list(app_state.websocket_connections):
        try:
            await ws.send_json(payload)
        except Exception:
            disconnected.append(ws)
    for ws in disconnected:
        if ws in app_state.websocket_connections:
            app_state.websocket_connections.remove(ws)


# ---------------------------------------------------------------------------
# Health & device discovery endpoints
# ---------------------------------------------------------------------------

@app.get("/")
async def root():
    return {
        "status": "ok",
        "message": "PixelArt Controller Backend is running",
        "version": "0.3.0",
        "offline_mode": os.environ.get("PIXELART_OFFLINE_ONLY", "1") != "0",
    }


@app.get("/devices/scan", response_model=List[Device])
async def scan_devices():
    try:
        devices = await app_state.ble_manager.scan_for_ipixel_devices(timeout=10.0)
        return [Device(**dev) for dev in devices]
    except Exception as exc:
        logger.error("Scan failed: %s", exc)
        raise HTTPException(status_code=500, detail=f"Scan failed: {exc}")


@app.get("/devices/scan/all", response_model=List[Device])
async def scan_all_devices():
    try:
        devices = await app_state.ble_manager.scan_all_devices(timeout=10.0)
        return [Device(**dev) for dev in devices]
    except Exception as exc:
        logger.error("Full scan failed: %s", exc)
        raise HTTPException(status_code=500, detail=f"Scan failed: {exc}")


@app.post("/devices/connect")
async def connect_device(request: ConnectRequest):
    try:
        info = await app_state.led_controller.connect(request.address, device_name=request.name)
        await broadcast_status()
        return {"status": "connected", "address": request.address, "device_info": info}
    except Exception as exc:
        logger.error("Connection failed: %s", exc)
        raise HTTPException(status_code=500, detail=f"Connection failed: {exc}")


@app.post("/devices/disconnect")
async def disconnect_device():
    if not app_state.led_controller.connected:
        return {"status": "disconnected", "message": "Already disconnected"}
    try:
        await app_state.led_controller.disconnect()
        await broadcast_status()
        return {"status": "disconnected"}
    except Exception as exc:
        logger.error("Disconnection failed: %s", exc)
        app_state.led_controller.connected = False
        app_state.led_controller.device = None
        app_state.led_controller.device_address = None
        app_state.led_controller.device_name = None
        await broadcast_status()
        return {"status": "disconnected", "forced": True}


@app.get("/devices/status", response_model=StatusResponse)
async def get_status():
    return StatusResponse(**app_state.led_controller.get_status())


@app.get("/panel/device-info")
async def get_device_info():
    if not app_state.led_controller.connected:
        raise HTTPException(status_code=400, detail="No device connected")
    try:
        return app_state.led_controller.get_device_info()
    except Exception as exc:
        logger.error("Failed to get device info: %s", exc)
        raise HTTPException(status_code=500, detail=f"Failed to get device info: {exc}")


# ---------------------------------------------------------------------------
# Display & content endpoints
# ---------------------------------------------------------------------------

@app.post("/panel/text")
async def send_text(request: TextRequest):
    if not app_state.led_controller.connected:
        raise HTTPException(status_code=400, detail="No device connected")
    if not request.text:
        raise HTTPException(status_code=400, detail="Text must not be empty")
    try:
        mode = (request.render_mode or "offscreen").lower()
        if mode == "offscreen":
            meta = await app_state.led_controller.send_rendered_text(
                text=request.text,
                color=request.color,
                bg_color=request.bg_color or "000000",
                animation=request.animation,
                speed=request.speed,
                font_size=request.char_height,
                save_slot=request.save_slot,
            )
            return {
                "status": "success",
                "render_mode": "offscreen",
                "text": request.text,
                **meta,
            }

        await app_state.led_controller.send_text(
            text=request.text,
            color=request.color,
            bg_color=request.bg_color,
            font=request.font,
            animation=request.animation,
            speed=request.speed,
            rainbow_mode=request.rainbow_mode,
            char_height=request.char_height,
            save_slot=request.save_slot,
        )
        return {
            "status": "success",
            "render_mode": "hardware",
            "text": request.text,
            "color": request.color,
            "bg_color": request.bg_color,
            "font": request.font,
            "animation": request.animation,
            "speed": request.speed,
            "rainbow_mode": request.rainbow_mode,
            "char_height": request.char_height,
            "save_slot": request.save_slot,
        }
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    except Exception as exc:
        logger.error("Failed to send text: %s", exc)
        raise HTTPException(status_code=500, detail=f"Failed to send text: {exc}")


@app.post("/panel/image")
async def send_image(
    file: UploadFile = File(...),
    resize_method: str = Form("crop"),
    save_slot: int = Form(0),
):
    if not app_state.led_controller.connected:
        raise HTTPException(status_code=400, detail="No device connected")
    if resize_method not in ("crop", "fit"):
        raise HTTPException(status_code=400, detail="resize_method must be 'crop' or 'fit'")

    content = await file.read()
    suffix = Path(file.filename).suffix if file.filename else ".png"
    with tempfile.NamedTemporaryFile(delete=False, suffix=suffix) as tmp_file:
        tmp_file.write(content)
        tmp_path = tmp_file.name

    try:
        await app_state.led_controller.send_image(
            tmp_path,
            resize_method=resize_method,
            save_slot=save_slot,
        )
        return {
            "status": "success",
            "filename": file.filename,
            "size": len(content),
            "resize_method": resize_method,
            "save_slot": save_slot,
        }
    except Exception as exc:
        logger.error("Failed to send image: %s", exc)
        raise HTTPException(status_code=500, detail=f"Failed to send image: {exc}")
    finally:
        if os.path.exists(tmp_path):
            os.unlink(tmp_path)


@app.post("/panel/pixels")
async def send_pixels(data: PixelData):
    if not app_state.led_controller.connected:
        raise HTTPException(status_code=400, detail="No device connected")
    pixel_dicts = [p.model_dump() for p in data.pixels]
    try:
        if data.mode.lower() == "diy":
            await app_state.led_controller.send_pixels_diy(pixel_dicts)
            return {"status": "success", "mode": "diy", "pixels_sent": len(pixel_dicts)}

        meta = await app_state.led_controller.send_pixels_as_png(
            pixel_dicts,
            width=data.width,
            height=data.height,
            bg_color=data.bg_color,
            save_slot=data.save_slot,
        )
        return {"status": "success", "mode": "png", "pixels_sent": len(pixel_dicts), **meta}
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    except Exception as exc:
        logger.error("Failed to send pixels: %s", exc)
        raise HTTPException(status_code=500, detail=f"Failed to send pixels: {exc}")


@app.post("/panel/pixel")
async def send_single_pixel(pixel: PixelItem):
    if not app_state.led_controller.connected:
        raise HTTPException(status_code=400, detail="No device connected")
    try:
        await app_state.led_controller.set_pixel(pixel.x, pixel.y, pixel.color)
        return {"status": "success", "pixel": pixel.model_dump()}
    except Exception as exc:
        logger.error("Failed to set pixel: %s", exc)
        raise HTTPException(status_code=500, detail=f"Failed to set pixel: {exc}")


# ---------------------------------------------------------------------------
# Mode & hardware control endpoints
# ---------------------------------------------------------------------------

@app.post("/panel/mode/diy")
async def set_diy_mode():
    if not app_state.led_controller.connected:
        raise HTTPException(status_code=400, detail="No device connected")
    try:
        await app_state.led_controller.set_diy_mode()
        return {"status": "success", "mode": "diy"}
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Failed to set DIY mode: {exc}")


@app.post("/panel/mode/clock")
async def set_clock_mode(settings: ClockSettings):
    if not app_state.led_controller.connected:
        raise HTTPException(status_code=400, detail="No device connected")
    try:
        await app_state.led_controller.set_clock_mode(
            style=settings.style,
            format_24=settings.format_24,
            show_date=settings.show_date,
        )
        return {"status": "success", "mode": "clock", "settings": settings.model_dump()}
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Failed to set clock mode: {exc}")


@app.post("/panel/mode/rhythm")
async def set_rhythm_mode(settings: RhythmSettings):
    if not app_state.led_controller.connected:
        raise HTTPException(status_code=400, detail="No device connected")
    try:
        await app_state.led_controller.set_rhythm_mode(
            style=settings.style,
            levels=settings.levels,
        )
        return {"status": "success", "mode": "rhythm", "settings": settings.model_dump()}
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Failed to set rhythm mode: {exc}")


@app.post("/panel/mode/rhythm2")
async def set_rhythm_mode_2(settings: RhythmSettings2):
    if not app_state.led_controller.connected:
        raise HTTPException(status_code=400, detail="No device connected")
    try:
        await app_state.led_controller.set_rhythm_mode_2(
            style=settings.style,
            time=settings.time,
        )
        return {"status": "success", "mode": "rhythm2", "settings": settings.model_dump()}
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Failed to set rhythm mode v2: {exc}")


@app.post("/panel/brightness")
async def set_brightness(request: BrightnessRequest):
    if not app_state.led_controller.connected:
        raise HTTPException(status_code=400, detail="No device connected")
    if not 0 <= request.brightness <= 100:
        raise HTTPException(status_code=400, detail="Brightness must be between 0 and 100")
    try:
        await app_state.led_controller.set_brightness(request.brightness)
        return {"status": "success", "brightness": request.brightness}
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Failed to set brightness: {exc}")


@app.post("/panel/orientation")
async def set_orientation(request: OrientationRequest):
    if not app_state.led_controller.connected:
        raise HTTPException(status_code=400, detail="No device connected")
    if request.orientation not in (0, 1, 2, 3):
        raise HTTPException(status_code=400, detail="Orientation must be 0, 1, 2, or 3")
    try:
        await app_state.led_controller.set_orientation(request.orientation)
        return {"status": "success", "orientation": request.orientation}
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Failed to set orientation: {exc}")


@app.post("/panel/power")
async def set_power(request: PowerRequest):
    if not app_state.led_controller.connected:
        raise HTTPException(status_code=400, detail="No device connected")
    try:
        await app_state.led_controller.set_power(on=request.on)
        return {"status": "success", "power": "on" if request.on else "off"}
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Failed to set power: {exc}")


@app.post("/panel/clear")
async def clear_rom():
    if not app_state.led_controller.connected:
        raise HTTPException(status_code=400, detail="No device connected")
    try:
        await app_state.led_controller.clear_rom()
        return {"status": "success"}
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Failed to clear ROM: {exc}")


@app.post("/panel/slot/show")
async def show_slot(request: SlotRequest):
    if not app_state.led_controller.connected:
        raise HTTPException(status_code=400, detail="No device connected")
    try:
        await app_state.led_controller.show_slot(request.slot)
        return {"status": "success", "slot": request.slot}
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Failed to show slot: {exc}")


@app.post("/panel/slot/delete")
async def delete_slot(request: SlotRequest):
    if not app_state.led_controller.connected:
        raise HTTPException(status_code=400, detail="No device connected")
    try:
        await app_state.led_controller.delete_slot(request.slot)
        return {"status": "success", "slot": request.slot}
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Failed to delete slot: {exc}")


@app.post("/panel/time/sync")
async def sync_time():
    if not app_state.led_controller.connected:
        raise HTTPException(status_code=400, detail="No device connected")
    try:
        await app_state.led_controller.sync_time()
        return {"status": "success"}
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Failed to sync time: {exc}")


# ---------------------------------------------------------------------------
# WebSocket status stream
# ---------------------------------------------------------------------------

@app.websocket("/ws")
async def websocket_endpoint(websocket: WebSocket):
    await websocket.accept()
    app_state.websocket_connections.append(websocket)
    status = app_state.led_controller.get_status()
    await websocket.send_json({
        "type": "status",
        "connected": status["connected"],
        "device_address": status["device_address"],
        "device_name": status["device_name"],
    })
    try:
        while True:
            await websocket.receive_text()
    except WebSocketDisconnect:
        if websocket in app_state.websocket_connections:
            app_state.websocket_connections.remove(websocket)


if __name__ == "__main__":
    import uvicorn

    uvicorn.run(
        app,
        host="127.0.0.1",
        port=8000,
        log_level="info",
    )
