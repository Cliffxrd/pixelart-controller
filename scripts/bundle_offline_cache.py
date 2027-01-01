#!/usr/bin/env python3
"""Once-off build-time script to download and bundle offline assets.

Populates:
  - python-backend/assets/fonts/unifont.otf (+ UNIFONT_LICENSE.txt)
  - python-backend/assets/emojis/<codepoint>.png
  - android-app/app/src/main/assets/fonts/unifont.otf (+ UNIFONT_LICENSE.txt)
  - android-app/app/src/main/assets/emojis/<codepoint>.png
  - src/assets/presets_64x16.json
  - android-app/app/src/main/assets/presets/presets_64x16.json

Uses only the Python standard library so it can run in any CI environment.
"""

from __future__ import annotations

import json
import shutil
import sys
import urllib.error
import urllib.request
from pathlib import Path
from typing import Dict, List, Tuple

ROOT = Path(__file__).resolve().parent.parent

UNIFONT_URL = (
    "https://raw.githubusercontent.com/SuperIlu/iPixel-CLI/main/src/pypixelcolor/fonts/unifont.otf"
)
UNIFONT_LICENSE_URL = (
    "https://raw.githubusercontent.com/SuperIlu/iPixel-CLI/main/src/pypixelcolor/fonts/UNIFONT_LICENSE.txt"
)
TWEMOJI_BASE = "https://cdn.jsdelivr.net/gh/twitter/twemoji@latest/assets/72x72"

# Curated set of 64 common emojis matching pypixelcolor's get_emoji_codepoint() rules
# (variation selector U+FE0F stripped, ZWJ U+200D kept).
EMOJI_CODEPOINTS: List[str] = [
    # Faces & expressions (16)
    "1f600", "1f601", "1f602", "1f604", "1f609", "1f60a", "1f60d", "1f60e",
    "1f618", "1f621", "1f622", "1f62d", "1f631", "1f634", "1f914", "1f973",
    # Hearts & hands (12)
    "2764", "1f9e1", "1f49b", "1f49a", "1f499", "1f49c", "1f44d", "1f44e",
    "1f44b", "1f44f", "1f525", "2728",
    # Status, UI & symbols (16)
    "2705", "274c", "26a0", "26a1", "2b50", "1f31f", "1f4a1", "1f514",
    "1f3af", "1f3c6", "1f680", "1f3ae", "1f3b5", "1f3b6", "1f3a7", "1f4bb",
    # Weather & nature (12)
    "2600", "2601", "2614", "2744", "1f319", "1f308", "2615", "1f355",
    "1f389", "1f381", "1f384", "1f383",
    # Arrows & misc (8)
    "2b05", "27a1", "2b06", "2b07", "23f0", "1f4e6", "1f6e0", "1f47e",
]

FONT_TARGETS = [
    ROOT / "python-backend" / "assets" / "fonts",
    ROOT / "android-app" / "app" / "src" / "main" / "assets" / "fonts",
]

EMOJI_TARGETS = [
    ROOT / "python-backend" / "assets" / "emojis",
    ROOT / "android-app" / "app" / "src" / "main" / "assets" / "emojis",
]

PRESET_TARGETS = [
    ROOT / "src" / "assets" / "presets_64x16.json",
    ROOT / "android-app" / "app" / "src" / "main" / "assets" / "presets" / "presets_64x16.json",
]


def _download_file(url: str, dest: Path, timeout: int = 20) -> bool:
    """Download URL to dest if missing or empty."""
    if dest.exists() and dest.stat().st_size > 0:
        return True
    dest.parent.mkdir(parents=True, exist_ok=True)
    req = urllib.request.Request(url, headers={"User-Agent": "PixelArtControllerBundler/0.3"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            data = resp.read()
        if not data:
            return False
        dest.write_bytes(data)
        return True
    except (urllib.error.URLError, TimeoutError, OSError) as exc:
        print(f"  [WARN] Failed to download {url}: {exc}")
        return False


def _find_installed_pypixelcolor_font() -> Tuple[Path | None, Path | None]:
    try:
        import pypixelcolor  # type: ignore

        font_dir = Path(pypixelcolor.__file__).resolve().parent / "fonts"
        font = font_dir / "unifont.otf"
        lic = font_dir / "UNIFONT_LICENSE.txt"
        return (font if font.exists() else None, lic if lic.exists() else None)
    except Exception:
        return (None, None)


def bundle_fonts() -> None:
    print("Bundling GNU Unifont...")
    primary_font = FONT_TARGETS[0] / "unifont.otf"
    primary_lic = FONT_TARGETS[0] / "UNIFONT_LICENSE.txt"
    primary_font.parent.mkdir(parents=True, exist_ok=True)

    inst_font, inst_lic = _find_installed_pypixelcolor_font()
    if inst_font and not primary_font.exists():
        shutil.copy2(inst_font, primary_font)
    elif not _download_file(UNIFONT_URL, primary_font, timeout=45):
        raise RuntimeError("Could not obtain unifont.otf from pypixelcolor or GitHub.")

    if inst_lic and not primary_lic.exists():
        shutil.copy2(inst_lic, primary_lic)
    else:
        _download_file(UNIFONT_LICENSE_URL, primary_lic, timeout=20)

    for target in FONT_TARGETS[1:]:
        target.mkdir(parents=True, exist_ok=True)
        shutil.copy2(primary_font, target / "unifont.otf")
        if primary_lic.exists():
            shutil.copy2(primary_lic, target / "UNIFONT_LICENSE.txt")

    size_kb = primary_font.stat().st_size / 1024
    print(f"  unifont.otf ready ({size_kb:.1f} KB) -> {len(FONT_TARGETS)} target(s)")


def bundle_emojis() -> int:
    print(f"Bundling {len(EMOJI_CODEPOINTS)} Twemoji PNGs...")
    primary_dir = EMOJI_TARGETS[0]
    primary_dir.mkdir(parents=True, exist_ok=True)
    ok_count = 0
    for cp in EMOJI_CODEPOINTS:
        dest = primary_dir / f"{cp}.png"
        if _download_file(f"{TWEMOJI_BASE}/{cp}.png", dest, timeout=15):
            ok_count += 1

    for target in EMOJI_TARGETS[1:]:
        target.mkdir(parents=True, exist_ok=True)
        for png in primary_dir.glob("*.png"):
            shutil.copy2(png, target / png.name)

    total_kb = sum(p.stat().st_size for p in primary_dir.glob("*.png")) / 1024
    print(f"  {ok_count}/{len(EMOJI_CODEPOINTS)} emojis ready ({total_kb:.1f} KB) -> {len(EMOJI_TARGETS)} target(s)")
    return ok_count


# ---------------------------------------------------------------------------
# Built-in 64x16 pixel art preset generator
# ---------------------------------------------------------------------------

def _rect(pixels: Dict[str, str], x0: int, y0: int, w: int, h: int, color: str) -> None:
    for y in range(y0, y0 + h):
        for x in range(x0, x0 + w):
            if 0 <= x < 64 and 0 <= y < 16:
                pixels[f"{x},{y}"] = color


def _stamp(pixels: Dict[str, str], ox: int, oy: int, rows: List[str], palette: Dict[str, str]) -> None:
    for r, row in enumerate(rows):
        for c, ch in enumerate(row):
            if ch in palette:
                x, y = ox + c, oy + r
                if 0 <= x < 64 and 0 <= y < 16:
                    pixels[f"{x},{y}"] = palette[ch]


def _make_presets() -> List[dict]:
    presets: List[dict] = []

    # 1. Smile + Wave
    p: Dict[str, str] = {}
    smile = [
        "..YYYYYY..",
        ".YYYYYYYY.",
        "YYBYYYYBYY",
        "YYYYYYYYYY",
        "YYBYYYYBYY",
        "YYYBBBBYYY",
        ".YYYYYYYY.",
        "..YYYYYY..",
    ]
    _stamp(p, 4, 4, smile, {"Y": "FFD60A", "B": "101010"})
    wave_colors = ["00F5D4", "00BBF9", "9B5DE5", "F15BB5", "FEE440"]
    for x in range(18, 62):
        col = wave_colors[(x - 18) // 9 % len(wave_colors)]
        y_mid = int(round(7.5 + 4.0 * __import__("math").sin((x - 18) * 0.35)))
        _rect(p, x, y_mid, 1, 2, col)
    presets.append({
        "id": "smile_wave",
        "name": "Smile & Wave",
        "description": "Friendly pixel smiley with neon wave",
        "width": 64,
        "height": 16,
        "pixels": p,
    })

    # 2. Heartbeat
    p = {}
    heart = [
        ".RR.RR.",
        "RRRRRRR",
        "RRRRRRR",
        ".RRRRR.",
        "..RRR..",
        "...R...",
    ]
    _stamp(p, 3, 5, heart, {"R": "FF2A5F"})
    pulse_y = [9, 9, 9, 9, 9, 9, 8, 6, 4, 7, 11, 13, 9, 6, 8, 9, 9, 9, 9, 9]
    for x in range(14, 62):
        idx = (x - 14) % len(pulse_y)
        y = pulse_y[idx]
        if 0 <= y < 16:
            p[f"{x},{y}"] = "00FF88"
            if x > 14:
                prev_y = pulse_y[(x - 15) % len(pulse_y)]
                step = 1 if y > prev_y else -1
                for yy in range(prev_y, y, step):
                    p[f"{x},{yy}"] = "00CC6A"
    presets.append({
        "id": "heartbeat",
        "name": "Heartbeat",
        "description": "Pulsing ECG line with crimson heart",
        "width": 64,
        "height": 16,
        "pixels": p,
    })

    # 3. Left / Right Chevrons
    p = {}
    for offset, col in [(2, "00E5FF"), (10, "00B8D4"), (18, "00838F")]:
        for y in range(2, 14):
            d = abs(y - 7.5)
            x = int(offset + (6 - d))
            _rect(p, x, y, 2, 1, col)
    for offset, col in [(58, "FF6D00"), (50, "FF9100"), (42, "FFD600")]:
        for y in range(2, 14):
            d = abs(y - 7.5)
            x = int(offset - (6 - d))
            _rect(p, x, y, 2, 1, col)
    _rect(p, 30, 6, 4, 4, "FFFFFF")
    presets.append({
        "id": "arrows_lr",
        "name": "Arrows L / R",
        "description": "Cyan and amber directional chevrons",
        "width": 64,
        "height": 16,
        "pixels": p,
    })

    # 4. Battery Full
    p = {}
    _rect(p, 8, 2, 44, 1, "E0E0E0")
    _rect(p, 8, 13, 44, 1, "E0E0E0")
    _rect(p, 8, 2, 1, 12, "E0E0E0")
    _rect(p, 51, 2, 1, 12, "E0E0E0")
    _rect(p, 52, 5, 3, 6, "E0E0E0")
    bar_colors = ["00E676", "00E676", "69F0AE", "69F0AE", "76FF03", "B2FF59"]
    for i, col in enumerate(bar_colors):
        _rect(p, 11 + i * 6, 4, 5, 8, col)
    presets.append({
        "id": "battery_full",
        "name": "Battery Full",
        "description": "Glowing full green charge bar",
        "width": 64,
        "height": 16,
        "pixels": p,
    })

    # 5. Equalizer
    p = {}
    heights = [5, 10, 14, 9, 13, 6, 11, 15, 8, 12, 6, 10, 14, 7, 11, 5]
    for i, h in enumerate(heights):
        x0 = 1 + i * 4
        for y in range(16 - h, 16):
            if y < 4:
                col = "FF1744"
            elif y < 8:
                col = "FFD600"
            else:
                col = "00E676"
            _rect(p, x0, y, 3, 1, col)
    presets.append({
        "id": "equalizer",
        "name": "Equalizer",
        "description": "16-band spectrum analyzer bars",
        "width": 64,
        "height": 16,
        "pixels": p,
    })

    # 6. Racing Checker
    p = {}
    for y in range(16):
        for x in range(64):
            if ((x // 4) + (y // 4)) % 2 == 0:
                p[f"{x},{y}"] = "FFFFFF"
            elif x < 4 or x >= 60:
                p[f"{x},{y}"] = "FF1744"
    presets.append({
        "id": "racing_checker",
        "name": "Racing Checker",
        "description": "Finish-line checkered flag with red trim",
        "width": 64,
        "height": 16,
        "pixels": p,
    })

    # 7. Sunset Bar
    p = {}
    sunset = [
        "120458", "1F086E", "2E0C7A", "4A1185",
        "6D148B", "9B1A80", "C42868", "E03F4E",
        "F25F3A", "F87F2D", "FC9D26", "FDB827",
        "FFD23F", "0D1B2A", "005F73", "0A9396",
    ]
    for y, col in enumerate(sunset):
        _rect(p, 0, y, 64, 1, col)
    for y in range(5, 13):
        for x in range(24, 40):
            dx = x - 31.5
            dy = y - 12.5
            if dx * dx + dy * dy <= 52:
                p[f"{x},{y}"] = "FFF3B0" if y < 9 else "FFD166"
    presets.append({
        "id": "sunset_bar",
        "name": "Synthwave Sunset",
        "description": "Retro horizon gradient with sun",
        "width": 64,
        "height": 16,
        "pixels": p,
    })

    # 8. Retro Invaders
    p = {}
    invader = [
        "..X.....X..",
        "...X...X...",
        "..XXXXXXX..",
        ".XX.XXX.XX.",
        "XXXXXXXXXXX",
        "X.XXXXXXX.X",
        "X.X.....X.X",
        "...XX.XX...",
    ]
    _stamp(p, 4, 4, invader, {"X": "39FF14"})
    _stamp(p, 26, 3, invader, {"X": "00E5FF"})
    _stamp(p, 48, 4, invader, {"X": "FF2E97"})
    for x, y in [(18, 2), (21, 12), (41, 11), (44, 2), (1, 13), (62, 1)]:
        p[f"{x},{y}"] = "FFFFFF"
    presets.append({
        "id": "retro_invaders",
        "name": "Retro Invaders",
        "description": "Classic arcade alien trio",
        "width": 64,
        "height": 16,
        "pixels": p,
    })

    return presets


def bundle_presets() -> None:
    print("Generating built-in 64x16 pixel art presets...")
    payload = json.dumps(_make_presets(), indent=2) + "\n"
    for target in PRESET_TARGETS:
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(payload, encoding="utf-8")
    print(f"  {len(_make_presets())} presets written -> {len(PRESET_TARGETS)} target(s)")


def report_sizes() -> None:
    for label, path in [
        ("python-backend/assets", ROOT / "python-backend" / "assets"),
        ("android-app/assets", ROOT / "android-app" / "app" / "src" / "main" / "assets"),
    ]:
        if path.exists():
            total = sum(p.stat().st_size for p in path.rglob("*") if p.is_file())
            print(f"Total size {label}: {total / 1024:.1f} KB ({total / (1024 * 1024):.2f} MB)")


def main() -> int:
    bundle_fonts()
    ok = bundle_emojis()
    bundle_presets()
    report_sizes()
    if ok == 0:
        print("[WARN] No emojis downloaded; offline emoji rendering will be unavailable.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
