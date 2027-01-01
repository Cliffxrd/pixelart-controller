"""Offline asset management and local offscreen LED matrix renderer.

Handles:
  - Resolving bundled Unifont & Twemoji assets both from source and PyInstaller (_MEIPASS)
  - Seeding pypixelcolor's emoji cache from bundled PNGs so zero network access is required
  - Rendering crisp (non-antialiased) PNG frames and scrolling animated GIF89a payloads
    suitable for iPixel Color MCU 14.19 / BT 1.94 (0x02 0x00 PNG and 0x03 0x00 GIF)
"""

from __future__ import annotations

import logging
import os
import shutil
import sys
from io import BytesIO
from pathlib import Path
from typing import Dict, Iterable, List, Optional, Tuple

from PIL import Image, ImageDraw, ImageFont

logger = logging.getLogger(__name__)

_CACHE_INITIALIZED = False


def get_assets_dir() -> Path:
    """Return the bundled assets directory (supports PyInstaller one-file extraction)."""
    if getattr(sys, "frozen", False) and hasattr(sys, "_MEIPASS"):
        candidate = Path(getattr(sys, "_MEIPASS")) / "assets"
        if candidate.exists():
            return candidate
    return Path(__file__).resolve().parent.parent / "assets"


def get_unifont_path() -> Optional[Path]:
    """Locate bundled GNU Unifont, falling back to pypixelcolor's package font."""
    bundled = get_assets_dir() / "fonts" / "unifont.otf"
    if bundled.is_file():
        return bundled
    try:
        import pypixelcolor  # type: ignore

        pkg_font = Path(pypixelcolor.__file__).resolve().parent / "fonts" / "unifont.otf"
        if pkg_font.is_file():
            return pkg_font
    except Exception:
        pass
    return None


def get_bundled_emoji_dir() -> Path:
    return get_assets_dir() / "emojis"


def get_emoji_codepoint(char: str) -> str:
    """Convert an emoji character to Twemoji hex codepoint filename stem."""
    codepoints = [f"{ord(c):x}" for c in char if ord(c) != 0xFE0F]
    return "-".join(codepoints)


def is_emoji_char(char: str) -> bool:
    """Return True if char falls in common emoji Unicode blocks."""
    if not char:
        return False
    code = ord(char[0])
    return (
        0x1F600 <= code <= 0x1F64F
        or 0x1F300 <= code <= 0x1F5FF
        or 0x1F680 <= code <= 0x1F6FF
        or 0x1F1E6 <= code <= 0x1F1FF
        or 0x2600 <= code <= 0x26FF
        or 0x2700 <= code <= 0x27BF
        or 0x1F900 <= code <= 0x1F9FF
        or 0x1FA00 <= code <= 0x1FAFF
        or code in (0x231A, 0x231B, 0x2B05, 0x2B06, 0x2B07, 0x2B50, 0x27A1, 0x23F0)
    )


def init_offline_emoji_cache(offline_only: Optional[bool] = None) -> int:
    """Seed pypixelcolor's Twemoji cache and patch download_emoji for offline use.

    Returns the number of bundled emoji files copied into the cache.
    """
    global _CACHE_INITIALIZED
    if offline_only is None:
        offline_only = os.environ.get("PIXELART_OFFLINE_ONLY", "1") != "0"

    copied = 0
    bundled_dir = get_bundled_emoji_dir()

    try:
        from pypixelcolor.lib import emoji_manager  # type: ignore

        cache_dir = Path(emoji_manager.CACHE_DIR)
        cache_dir.mkdir(parents=True, exist_ok=True)

        if bundled_dir.is_dir():
            for png in bundled_dir.glob("*.png"):
                target = cache_dir / png.name
                if not target.exists() or target.stat().st_size == 0:
                    shutil.copy2(png, target)
                    copied += 1

        if not _CACHE_INITIALIZED:
            orig_download = emoji_manager.download_emoji

            def _offline_download_emoji(char: str) -> Optional[Image.Image]:
                cp = emoji_manager.get_emoji_codepoint(char)
                # 1. Check user cache directory
                cached = cache_dir / f"{cp}.png"
                if cached.is_file():
                    try:
                        return Image.open(cached).convert("RGBA")
                    except Exception:
                        cached.unlink(missing_ok=True)
                # 2. Check bundled assets directory directly
                bundled_file = bundled_dir / f"{cp}.png"
                if bundled_file.is_file():
                    try:
                        img = Image.open(bundled_file).convert("RGBA")
                        shutil.copy2(bundled_file, cached)
                        return img
                    except Exception:
                        pass
                # 3. Never block on network when offline_only is enabled
                if offline_only:
                    logger.debug("Offline mode: emoji %s (%s) not in local cache", char, cp)
                    return None
                return orig_download(char)

            emoji_manager.download_emoji = _offline_download_emoji
            _CACHE_INITIALIZED = True
            logger.info(
                "Offline emoji cache ready (seeded=%d, offline_only=%s)",
                copied,
                offline_only,
            )
    except Exception as exc:
        logger.warning("Could not initialize pypixelcolor offline emoji patch: %s", exc)

    return copied


def parse_hex_rgb(color: str, default: Tuple[int, int, int] = (0, 0, 0)) -> Tuple[int, int, int]:
    """Parse a 6-digit hex color string (with or without leading '#') into an (R, G, B) tuple."""
    if not color:
        return default
    cleaned = color.strip().lstrip("#")
    if len(cleaned) == 3:
        cleaned = "".join(ch * 2 for ch in cleaned)
    if len(cleaned) != 6:
        raise ValueError(f"Invalid hex color: {color!r}")
    return (int(cleaned[0:2], 16), int(cleaned[2:4], 16), int(cleaned[4:6], 16))


class OfflineMatrixRenderer:
    """Crisp pixel-art offscreen renderer producing PNG and animated GIF payloads."""

    def __init__(self, font_path: Optional[Path] = None, emoji_dir: Optional[Path] = None) -> None:
        self.font_path = font_path or get_unifont_path()
        self.emoji_dir = emoji_dir or get_bundled_emoji_dir()

    def _load_font(self, size: int) -> ImageFont.FreeTypeFont | ImageFont.ImageFont:
        if self.font_path and self.font_path.is_file():
            try:
                return ImageFont.truetype(str(self.font_path), size=size)
            except Exception as exc:
                logger.warning("Failed to load font %s: %s", self.font_path, exc)
        return ImageFont.load_default()

    def _load_emoji(self, char: str, size: int) -> Optional[Image.Image]:
        cp = get_emoji_codepoint(char)
        candidates = [self.emoji_dir / f"{cp}.png"]
        try:
            from pypixelcolor.lib import emoji_manager  # type: ignore

            candidates.append(Path(emoji_manager.CACHE_DIR) / f"{cp}.png")
        except Exception:
            pass
        for path in candidates:
            if path.is_file():
                try:
                    img = Image.open(path).convert("RGBA")
                    return img.resize((size, size), Image.Resampling.LANCZOS)
                except Exception:
                    continue
        return None

    def _render_text_strip(
        self,
        text: str,
        height: int,
        color: Tuple[int, int, int],
        bg_color: Tuple[int, int, int],
        font_size: Optional[int] = None,
        pixel_threshold: int = 128,
    ) -> Image.Image:
        """Render a crisp single-line RGB strip for text + cached Twemoji."""
        fsize = int(font_size or height)
        fsize = max(8, min(128, fsize))
        font = self._load_font(fsize)

        # Measure each token (text run or emoji)
        tokens: List[Tuple[str, str, int]] = []  # (kind, value, width)
        probe = Image.new("L", (1, 1), 0)
        probe_draw = ImageDraw.Draw(probe)
        emoji_size = max(8, min(height, fsize))

        buf = ""
        for ch in text:
            if is_emoji_char(ch):
                if buf:
                    bbox = probe_draw.textbbox((0, 0), buf, font=font)
                    tokens.append(("text", buf, max(1, bbox[2] - bbox[0])))
                    buf = ""
                em_img = self._load_emoji(ch, emoji_size)
                if em_img is not None:
                    tokens.append(("emoji", ch, emoji_size + 1))
                else:
                    bbox = probe_draw.textbbox((0, 0), ch, font=font)
                    tokens.append(("text", ch, max(1, bbox[2] - bbox[0])))
            else:
                buf += ch
        if buf:
            bbox = probe_draw.textbbox((0, 0), buf, font=font)
            tokens.append(("text", buf, max(1, bbox[2] - bbox[0])))

        total_w = max(1, sum(w for _, _, w in tokens))
        strip = Image.new("RGB", (total_w, height), bg_color)

        # Compute vertical offset to center text cleanly on 16px matrices
        if text:
            full_bbox = probe_draw.textbbox((0, 0), "Ag", font=font)
            glyph_h = max(1, full_bbox[3] - full_bbox[1])
            text_y = (height - glyph_h) // 2 - full_bbox[1]
        else:
            text_y = 0

        cursor_x = 0
        for kind, val, tok_w in tokens:
            if kind == "emoji":
                em_img = self._load_emoji(val, emoji_size)
                if em_img is not None:
                    ey = (height - emoji_size) // 2
                    strip.paste(em_img, (cursor_x, ey), em_img)
            else:
                # Render grayscale mask with hard threshold for sharp LED edges
                mask = Image.new("L", (tok_w + 4, height), 0)
                md = ImageDraw.Draw(mask)
                md.fontmode = "1"
                bbox = probe_draw.textbbox((0, 0), val, font=font)
                md.text((-bbox[0], text_y), val, fill=255, font=font)
                binary = mask.point(lambda px: 255 if px >= pixel_threshold else 0)
                fg_layer = Image.new("RGB", binary.size, color)
                strip.paste(fg_layer, (cursor_x, 0), binary)
            cursor_x += tok_w

        return strip

    def render_pixels_to_png(
        self,
        pixels: Iterable[dict],
        width: int = 64,
        height: int = 16,
        bg_color: str = "000000",
    ) -> bytes:
        """Render a list of {x, y, color} dicts to an exact width x height RGB PNG."""
        bg = parse_hex_rgb(bg_color, (0, 0, 0))
        img = Image.new("RGB", (width, height), bg)
        px = img.load()
        for item in pixels:
            x = int(item["x"])
            y = int(item["y"])
            if 0 <= x < width and 0 <= y < height:
                px[x, y] = parse_hex_rgb(str(item["color"]), (255, 255, 255))
        buf = BytesIO()
        img.save(buf, format="PNG", optimize=True)
        return buf.getvalue()

    def render_text_to_png(
        self,
        text: str,
        width: int = 64,
        height: int = 16,
        color: str = "FFFFFF",
        bg_color: str = "000000",
        font_size: Optional[int] = None,
    ) -> bytes:
        """Render static text centered onto a crisp width x height RGB PNG."""
        fg = parse_hex_rgb(color, (255, 255, 255))
        bg = parse_hex_rgb(bg_color, (0, 0, 0))
        canvas = Image.new("RGB", (width, height), bg)
        if text:
            strip = self._render_text_strip(text, height, fg, bg, font_size=font_size)
            if strip.width <= width:
                paste_x = (width - strip.width) // 2
                canvas.paste(strip, (paste_x, 0))
            else:
                canvas.paste(strip.crop((0, 0, width, height)), (0, 0))
        buf = BytesIO()
        canvas.save(buf, format="PNG", optimize=True)
        return buf.getvalue()

    def render_scrolling_text_to_gif(
        self,
        text: str,
        width: int = 64,
        height: int = 16,
        color: str = "FFFFFF",
        bg_color: str = "000000",
        direction: str = "left",
        speed: int = 80,
        font_size: Optional[int] = None,
        max_frames: int = 160,
    ) -> bytes:
        """Render scrolling text into a looping animated GIF89a (width x height)."""
        fg = parse_hex_rgb(color, (255, 255, 255))
        bg = parse_hex_rgb(bg_color, (0, 0, 0))
        strip = self._render_text_strip(text or " ", height, fg, bg, font_size=font_size)

        # Speed 0..100 -> frame duration 200ms..30ms
        clamped_speed = max(0, min(100, int(speed)))
        duration_ms = max(30, int(200 - clamped_speed * 1.65))

        frames: List[Image.Image] = []
        if direction in ("left", "right"):
            span = width + strip.width
            step = max(1, (span + max_frames - 1) // max_frames)
            offsets = list(range(0, span, step))
            if direction == "left":
                for off in offsets:
                    canvas = Image.new("RGB", (width, height), bg)
                    canvas.paste(strip, (width - off, 0))
                    frames.append(canvas.convert("P", palette=Image.Palette.ADAPTIVE, colors=64))
            else:
                for off in offsets:
                    canvas = Image.new("RGB", (width, height), bg)
                    canvas.paste(strip, (-strip.width + off, 0))
                    frames.append(canvas.convert("P", palette=Image.Palette.ADAPTIVE, colors=64))
        else:
            # Up / down vertical scroll centered horizontally
            centered_strip = Image.new("RGB", (width, height), bg)
            px = (width - strip.width) // 2 if strip.width <= width else 0
            cropped = strip if strip.width <= width else strip.crop((0, 0, width, height))
            centered_strip.paste(cropped, (px, 0))
            span = height * 2
            step = 1
            for off in range(0, span, step):
                canvas = Image.new("RGB", (width, height), bg)
                y_pos = (height - off) if direction == "up" else (-height + off)
                canvas.paste(centered_strip, (0, y_pos))
                frames.append(canvas.convert("P", palette=Image.Palette.ADAPTIVE, colors=64))

        if not frames:
            frames = [Image.new("RGB", (width, height), bg).convert("P", palette=Image.Palette.ADAPTIVE, colors=2)]

        buf = BytesIO()
        frames[0].save(
            buf,
            format="GIF",
            save_all=True,
            append_images=frames[1:],
            duration=duration_ms,
            loop=0,
            disposal=2,
            optimize=False,
        )
        return buf.getvalue()
