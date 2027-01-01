# -*- mode: python ; coding: utf-8 -*-
import os
import sys
from pathlib import Path
from PyInstaller.utils.hooks import collect_data_files, collect_submodules

SPEC_DIR = Path(SPECPATH)
SRC_DIR = SPEC_DIR / 'src'
MAIN_SCRIPT = SRC_DIR / 'main.py'

datas = []
datas += collect_data_files('pypixelcolor')

# Bundle offline assets (Unifont + Twemoji PNG cache)
assets_dir = SPEC_DIR / 'assets'
if assets_dir.exists():
    for file_path in assets_dir.rglob('*'):
        if file_path.is_file():
            rel_parent = file_path.relative_to(assets_dir).parent
            dst = os.path.join('assets', str(rel_parent)) if str(rel_parent) != '.' else 'assets'
            datas.append((str(file_path), dst))

hiddenimports = [
    'uvicorn.logging',
    'uvicorn.loops',
    'uvicorn.loops.auto',
    'uvicorn.protocols',
    'uvicorn.protocols.http',
    'uvicorn.protocols.http.auto',
    'uvicorn.protocols.http.h11_impl',
    'uvicorn.protocols.websockets',
    'uvicorn.protocols.websockets.auto',
    'uvicorn.protocols.websockets.websockets_impl',
    'uvicorn.lifespan',
    'uvicorn.lifespan.on',
    'bleak',
    'pypixelcolor',
    'PIL',
    'PIL.Image',
    'PIL.ImageDraw',
    'PIL.ImageFont',
    'PIL.ImageSequence',
    'multipart',
]

hiddenimports += collect_submodules('pypixelcolor')
hiddenimports += collect_submodules('bleak')

if sys.platform == 'win32':
    try:
        hiddenimports += collect_submodules('winrt')
    except Exception:
        pass
    try:
        hiddenimports += collect_submodules('bleak_winrt')
    except Exception:
        pass

hiddenimports = sorted(set(hiddenimports))

a = Analysis(
    [str(MAIN_SCRIPT)],
    pathex=[str(SRC_DIR)],
    binaries=[],
    datas=datas,
    hiddenimports=hiddenimports,
    hookspath=[],
    hooksconfig={},
    runtime_hooks=[],
    excludes=['tkinter', 'matplotlib', 'numpy', 'scipy', 'pandas'],
    noarchive=False,
)
pyz = PYZ(a.pure)

exe = EXE(
    pyz,
    a.scripts,
    a.binaries,
    a.datas,
    [],
    name='backend',
    debug=False,
    bootloader_ignore_signals=False,
    strip=False,
    upx=False,
    upx_exclude=[],
    runtime_tmpdir=None,
    # Keep console=True for uvicorn stdout/stderr safety; Tauri spawns with CREATE_NO_WINDOW on Windows.
    console=True,
    disable_windowed_traceback=False,
    argv_emulation=False,
    target_arch=None,
    codesign_identity=None,
    entitlements_file=None,
)
