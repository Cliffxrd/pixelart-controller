# PixelArt Controller (Windows + Local-Only Android)

Control iPixel Color BLE RGB LED matrix panels — including OEM **64×16** flexible panels such as **`LED_64*16_4012_R`** (`TR2304m183-13`, **MCU 14.19 / BT 1.94**, GATT service `0x00FA`) — **100% offline** with bundled fonts, emojis, and pixel-art presets.

## Releases

Download pre-built binaries from the [GitHub Releases](https://github.com/Cliffxrd/pixelart-controller/releases) page:
- **Windows**: `.msi` installer, `-setup.exe` installer, or portable `.zip` (`pixelart-controller.exe` + `resources/backend.exe`).
- **Android (Local-Only, Android 12+ / API 31+)**: `PixelArtController-v0.3.0-android-release.apk` (signed, sideloadable, **zero `INTERNET`**, **zero `LOCATION`/`GPS`** permissions).

## What's Included

### 1. Windows / Desktop App (Tauri v2 + React + Python FastAPI / `pypixelcolor 0.5.0`)
- Discovers `000000fa-0000-1000-8000-00805f9b34fb` and `LED_*` panels (including `LED_64*16_4012_R`), plus legacy `0xFFF0` panels, full BLE scan, and manual MAC connect.
- Reads and displays matrix size (`64×16`), **MCU firmware (`14.19`)**, and **BT firmware (`1.94`)**.
- Local offscreen rendering (bundled GNU Unifont + 64 Twemoji PNGs) producing crisp `0x02 0x00` PNGs and autonomous looping `0x03 0x00` scrolling GIFs.
- Native hardware text (`0x00 0x01`), image/GIF upload (`crop` / `fit`, live or save slots `1–10`), responsive 64×16 pixel editor (click-drag, draw/erase/fill, undo, 8 built-in offline presets, localStorage saves, fast PNG vs DIY upload).
- Debounced brightness (`0–100%`, `0` powers off cleanly), orientation (`0°/90°/180°/270°`), power ON/OFF, time sync, slot recall/delete, ROM clear, Clock mode (`0–8`), and Rhythm v1/v2 modes (fire-and-forget).

### 2. Local-Only Android App (`android-app/`, Kotlin + Jetpack Compose + Material 3)
- **Strict privacy**: Requests only `BLUETOOTH_SCAN` (`usesPermissionFlags="neverForLocation"`) and `BLUETOOTH_CONNECT`.
- **Direct BLE GATT engine**: Service discovery -> `requestMtu(512)` -> mandatory `0x2902` CCCD enablement on `0xFA03` -> `0x8001` & `0x8005` handshake -> serialized Mutex queue chunking writes to `0xFA02` and awaiting `0xFA03` ACKs.
- **Offline renderer & pure-Kotlin GIF89a codec**: No cloud, no font engine reliance, no external image libraries.
- Live BLE hex debug log inside the Connect tab.

## Building From Source

### 1. Bundle Offline Assets (Once-off)
```bash
python3 scripts/bundle_offline_cache.py
```

### 2. Python Backend & Desktop Frontend
```bash
python3 -m venv python-backend/venv
python-backend/venv/bin/pip install -r python-backend/requirements.txt
python-backend/venv/bin/pytest python-backend/tests -v
python-backend/venv/bin/python python-backend/build.py

npm ci
npm run build
```

### 3. Android App
```bash
cd android-app
./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease
```

## License
MIT (see [LICENSE](LICENSE)). GNU Unifont is bundled under its own license fetched by `scripts/bundle_offline_cache.py`.
