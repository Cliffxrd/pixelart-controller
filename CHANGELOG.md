# Changelog

All notable changes to this project will be documented in this file.

## [0.3.0] - 2027-01-01

### Added
- **Local-only Android app (`android-app/`)** built with Kotlin + Jetpack Compose + Material 3:
  - Strictly offline privacy: ONLY `BLUETOOTH_SCAN` (`neverForLocation`) and `BLUETOOTH_CONNECT` — **no `INTERNET`**, **no GPS/Location**.
  - Pure Kotlin BLE GATT protocol engine (`0x00FA` / `0xFA02` / `0xFA03` / CCCD `0x2902`), MTU 512 negotiation, serialized chunked writer with `0xFA03` ACK flow control, and `0x8005` MCU/BT firmware version query.
  - Pure Kotlin GIF89a encoder & decoder + `OffscreenMatrixRenderer` with bundled GNU Unifont and 64 Twemoji PNGs.
  - 5-tab UI: Connect & Settings (with live BLE hex log), Text (offscreen PNG/GIF & native `00 01`), Image/GIF upload (crop/fit), 64×16 Pixel Art editor (touch-drag, draw/erase/fill/eyedropper, undo, presets, local saves), and Clock + Rhythm v1/v2.
- **Offline asset bundler (`scripts/bundle_offline_cache.py`)** fetching GNU Unifont, 64 Twemoji PNGs, and generating 8 built-in 64×16 pixel art presets for both Windows and Android.
- **Automated Windows + Android GitHub Release CI** publishing `.msi`, `-setup.exe`, portable `.zip`, and signed Android `.apk` (plus Windows `backend.exe` smoke test and APK permission verification).
- **Unit & API test suites**: `python-backend/tests/test_ble_and_protocol.py` (pytest) and Android JVM unit tests (`ProtocolTest`, `BleDeviceFilterTest`, `GifCodecTest`).

### Fixed
- **BLE Discovery (`LED_64*16_4012_R`)**: Fixed service UUID from `0xFFF0` to `0x00FA` (while retaining legacy `0xFFF0` fallback) and added `LED_*` name matching, full scan toggle, and manual BLE address connect.
- **pypixelcolor 0.5.0 upgrade**: Added `0x8005` firmware version detection (MCU `14.19` / BT `1.94`), `WxH` name dimension fallback, serialized `asyncio.Lock` command queue, fire-and-forget Rhythm v1/v2 writes (fixing ACK timeouts), fast single-frame `0x02 0x00` PNG pixel upload, image `crop`/`fit` resizing, slot recall/delete, ROM clear, and time sync.
- **Windows Packaging**: Added `CREATE_NO_WINDOW` when spawning `backend.exe`, log file redirection, early-exit crash detection, `RunEvent::Exit` cleanup, and PyInstaller `winrt`/`bleak`/`pypixelcolor` collection.

### Changed
- Replaced legacy desktop UI fonts (`CUSONG`/`SIMSUN`/`VCR_OSD_MONO`) with bundled offline `UNIFONT` and responsive 64×16 LED matrix previews.

## [0.2.1] - 2025-12-09
- Previous upstream desktop release configuration.
