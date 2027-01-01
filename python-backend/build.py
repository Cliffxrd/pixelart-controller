#!/usr/bin/env python3
"""PyInstaller build script for PixelArt Controller backend."""
import platform
import shutil
import subprocess
import sys
from pathlib import Path

PLATFORM = platform.system().lower()
BASE_DIR = Path(__file__).parent
DIST_DIR = BASE_DIR / "dist"
TAURI_RESOURCES_DIR = BASE_DIR.parent / "src-tauri" / "resources"

DIST_DIR.mkdir(exist_ok=True)
TAURI_RESOURCES_DIR.mkdir(parents=True, exist_ok=True)

EXECUTABLE_NAME = "backend.exe" if PLATFORM == "windows" else "backend"

print(f"Building backend for {PLATFORM} -> {EXECUTABLE_NAME}")

pyinstaller_cmd = [
    sys.executable,
    "-m",
    "PyInstaller",
    "--clean",
    "--noconfirm",
    "backend.spec",
]

result = subprocess.run(pyinstaller_cmd, cwd=BASE_DIR)
if result.returncode != 0:
    print("PyInstaller build failed!")
    sys.exit(1)

source_exe = DIST_DIR / EXECUTABLE_NAME
target_exe = TAURI_RESOURCES_DIR / EXECUTABLE_NAME

if source_exe.exists():
    shutil.copy2(source_exe, target_exe)
    if PLATFORM != "windows":
        target_exe.chmod(0o755)
    print(f"\n[OK] Backend copied to: {target_exe}")
    print(f"  Size: {target_exe.stat().st_size / 1024 / 1024:.2f} MB")
else:
    print(f"\n[ERROR] Executable not found at {source_exe}")
    sys.exit(1)

print("\nBackend build completed!")
