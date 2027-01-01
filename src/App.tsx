import { useState, useEffect, useRef, useMemo } from 'react';
import {
  Container, Row, Col, Card, CardHeader, CardBody, CardTitle,
  Button, Input, Label, Form, FormGroup, Nav, NavItem, NavLink,
  Table, Badge,
} from 'reactstrap';
import classNames from 'classnames';
import { Toaster, toast } from 'react-hot-toast';
import { api } from './services/api';
import presetsRaw from './assets/presets_64x16.json';
import type {
  Device,
  DeviceStatus,
  DeviceInfo,
  PixelPreset,
  ResizeMethod,
  TextRenderMode,
  PixelUploadMode,
} from './types/led-panel';

const PRESETS = presetsRaw as PixelPreset[];
const PALETTE = [
  '#FFFFFF', '#FF1744', '#FF6D00', '#FFD600', '#76FF03', '#00E676',
  '#00F5D4', '#00E5FF', '#2979FF', '#9B5DE5', '#FF2E97', '#FF80AB',
];
const LAST_DEVICE_KEY = 'pixelart_last_device';
const SAVED_DESIGNS_KEY = 'pixelDesigns';

type Tool = 'draw' | 'erase' | 'fill';
type SavedDesign = { name: string; width: number; height: number; grid: Record<string, string> };

function isTargetLedPanel(name?: string): boolean {
  if (!name) return false;
  return /led[_-]?64[*xX]16/i.test(name);
}

function LedMatrixPreview({
  width,
  height,
  pixels,
  text,
  textColor,
  bgColor,
}: {
  width: number;
  height: number;
  pixels?: Record<string, string>;
  text?: string;
  textColor?: string;
  bgColor?: string;
}) {
  const canvasRef = useRef<HTMLCanvasElement | null>(null);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;

    const scale = width <= 64 ? 8 : 5;
    const gap = 1;
    canvas.width = width * scale;
    canvas.height = height * scale;

    ctx.fillStyle = '#090b10';
    ctx.fillRect(0, 0, canvas.width, canvas.height);

    // Draw background or text onto an offscreen exact-resolution canvas
    const off = document.createElement('canvas');
    off.width = width;
    off.height = height;
    const octx = off.getContext('2d');
    if (!octx) return;
    octx.imageSmoothingEnabled = false;
    octx.fillStyle = bgColor ? `#${bgColor.replace('#', '')}` : '#000000';
    octx.fillRect(0, 0, width, height);

    if (pixels) {
      Object.entries(pixels).forEach(([key, col]) => {
        const [xs, ys] = key.split(',');
        const x = Number(xs);
        const y = Number(ys);
        if (x >= 0 && x < width && y >= 0 && y < height) {
          octx.fillStyle = col.startsWith('#') ? col : `#${col}`;
          octx.fillRect(x, y, 1, 1);
        }
      });
    } else if (text !== undefined) {
      octx.fillStyle = `#${(textColor || 'FFFFFF').replace('#', '')}`;
      octx.font = `bold ${Math.max(8, Math.min(height - 2, 13))}px monospace`;
      octx.textAlign = 'center';
      octx.textBaseline = 'middle';
      octx.fillText(text, width / 2, height / 2 + 1);
    }

    const imgData = octx.getImageData(0, 0, width, height).data;
    for (let y = 0; y < height; y++) {
      for (let x = 0; x < width; x++) {
        const i = (y * width + x) * 4;
        const r = imgData[i];
        const g = imgData[i + 1];
        const b = imgData[i + 2];
        const isLit = r > 12 || g > 12 || b > 12;
        ctx.fillStyle = isLit ? `rgb(${r},${g},${b})` : '#171c28';
        ctx.fillRect(x * scale + gap, y * scale + gap, scale - gap, scale - gap);
      }
    }
  }, [width, height, pixels, text, textColor, bgColor]);

  return (
    <div style={{ overflowX: 'auto', padding: '10px', background: '#090b10', borderRadius: 8, border: '1px solid #2b3553', textAlign: 'center' }}>
      <canvas ref={canvasRef} style={{ maxWidth: '100%', height: 'auto', imageRendering: 'pixelated' }} />
      <div className="text-muted mt-1" style={{ fontSize: 11 }}>
        Live {width}×{height} LED Matrix Preview (Offline)
      </div>
    </div>
  );
}

function App() {
  const [status, setStatus] = useState<DeviceStatus>({ connected: false });
  const [deviceInfo, setDeviceInfo] = useState<DeviceInfo | null>(null);
  const [activeTab, setActiveTab] = useState<'settings' | 'text' | 'image' | 'pixels' | 'modes'>('settings');

  // Discovery / connection
  const [devices, setDevices] = useState<Device[]>([]);
  const [scanning, setScanning] = useState(false);
  const [scanAll, setScanAll] = useState(false);
  const [manualAddress, setManualAddress] = useState('');
  const [lastDevice, setLastDevice] = useState<{ address: string; name?: string } | null>(null);

  // Text state
  const [text, setText] = useState('HELLO LED!');
  const [textColor, setTextColor] = useState('00F5D4');
  const [bgColor, setBgColor] = useState('000000');
  const [textRenderMode, setTextRenderMode] = useState<TextRenderMode>('offscreen');
  const [animation, setAnimation] = useState(1);
  const [speed, setSpeed] = useState(75);
  const [rainbowMode, setRainbowMode] = useState(0);
  const [charHeight, setCharHeight] = useState<number>(16);
  const [textSlot, setTextSlot] = useState<number>(0);

  // Image / GIF state
  const [selectedImageFile, setSelectedImageFile] = useState<File | null>(null);
  const [imagePreview, setImagePreview] = useState<string | null>(null);
  const [resizeMethod, setResizeMethod] = useState<ResizeMethod>('crop');
  const [imageSlot, setImageSlot] = useState<number>(0);

  // Pixel art state
  const [pixelColor, setPixelColor] = useState('#00F5D4');
  const [pixelTool, setPixelTool] = useState<Tool>('draw');
  const [pixelUploadMode, setPixelUploadMode] = useState<PixelUploadMode>('png');
  const [pixelSlot, setPixelSlot] = useState<number>(0);
  const [pixelGrid, setPixelGrid] = useState<Record<string, string>>({});
  const [undoStack, setUndoStack] = useState<Array<Record<string, string>>>([]);
  const [isPainting, setIsPainting] = useState(false);
  const [savedDesigns, setSavedDesigns] = useState<SavedDesign[]>([]);
  const [designName, setDesignName] = useState('');

  // Modes state
  const [clockStyle, setClockStyle] = useState(1);
  const [format24, setFormat24] = useState(true);
  const [showDate, setShowDate] = useState(true);
  const [rhythmStyle, setRhythmStyle] = useState(0);
  const [rhythmLevels, setRhythmLevels] = useState<number[]>([4, 8, 12, 10, 14, 9, 11, 7, 13, 6, 4]);
  const [rhythm2Style, setRhythm2Style] = useState(0);
  const [rhythm2Time, setRhythm2Time] = useState(3);

  // Hardware settings
  const [brightness, setBrightness] = useState(50);
  const [orientation, setOrientation] = useState(0);
  const [isPowered, setIsPowered] = useState(true);
  const [slotInput, setSlotInput] = useState(1);
  const brightnessTimerRef = useRef<number | null>(null);

  const matrixW = deviceInfo?.width || 64;
  const matrixH = deviceInfo?.height || 16;

  // Load persisted data & status on mount
  useEffect(() => {
    try {
      const saved = localStorage.getItem(SAVED_DESIGNS_KEY);
      if (saved) setSavedDesigns(JSON.parse(saved));
      const last = localStorage.getItem(LAST_DEVICE_KEY);
      if (last) {
        const parsed = JSON.parse(last);
        setLastDevice(parsed);
        setManualAddress(parsed.address || '');
      }
    } catch {
      // Ignore corrupt localStorage entries
    }

    const checkStatus = async () => {
      try {
        const current = await api.getStatus();
        setStatus(current);
        if (current.connected) {
          const info = await api.getDeviceInfo();
          setDeviceInfo(info);
          if (info.height <= 20) setCharHeight(16);
        }
      } catch (err) {
        console.error('Status check failed:', err);
      }
    };
    checkStatus();

    api.connectWebSocket((msg) => {
      setStatus({
        connected: msg.connected,
        device_address: msg.device_address,
        device_name: msg.device_name,
      });
      if (!msg.connected) {
        setDeviceInfo(null);
      }
    });

    const stopPaint = () => setIsPainting(false);
    window.addEventListener('mouseup', stopPaint);
    return () => {
      window.removeEventListener('mouseup', stopPaint);
      api.disconnectWebSocket();
    };
  }, []);

  // Handlers: connection
  const handleScan = async (showAll = scanAll) => {
    setScanning(true);
    try {
      const found = showAll ? await api.scanAllDevices() : await api.scanDevices();
      setDevices(found);
      toast.success(`Found ${found.length} device(s)`);
    } catch (err: any) {
      toast.error(err?.message || 'Scan failed');
    } finally {
      setScanning(false);
    }
  };

  const handleConnect = async (address: string, name?: string) => {
    if (!address.trim()) {
      toast.error('Enter a BLE address first');
      return;
    }
    const toastId = toast.loading(`Connecting to ${name || address}...`);
    try {
      const res = await api.connect(address.trim(), name);
      const info: DeviceInfo = res.device_info || (await api.getDeviceInfo());
      setStatus({ connected: true, device_address: address.trim(), device_name: name });
      setDeviceInfo(info);
      setCharHeight(info.height <= 20 ? 16 : info.height);
      const record = { address: address.trim(), name };
      setLastDevice(record);
      localStorage.setItem(LAST_DEVICE_KEY, JSON.stringify(record));
      toast.success(`Connected (${info.width}×${info.height}, MCU ${info.mcu_version || 'n/a'})`, { id: toastId });
    } catch (err: any) {
      toast.error(err?.message || 'Connection failed', { id: toastId });
    }
  };

  const handleDisconnect = async () => {
    try {
      await api.disconnect();
      setStatus({ connected: false });
      setDeviceInfo(null);
      toast.success('Disconnected');
    } catch (err: any) {
      toast.error(err?.message || 'Disconnect failed');
    }
  };

  // Handlers: text
  const handleSendText = async () => {
    if (!status.connected) {
      toast.error('Connect to a panel first');
      return;
    }
    if (!text.trim()) {
      toast.error('Enter text to display');
      return;
    }
    try {
      const res = await api.sendText({
        text,
        color: textColor.replace('#', ''),
        bg_color: bgColor.replace('#', ''),
        font: 'UNIFONT',
        animation,
        speed,
        rainbow_mode: rainbowMode,
        char_height: charHeight,
        save_slot: textSlot,
        render_mode: textRenderMode,
      });
      const detail = res.format ? ` (${String(res.format).toUpperCase()}, ${res.bytes} B)` : '';
      toast.success(`Text sent${detail}`);
    } catch (err: any) {
      toast.error(err?.message || 'Failed to send text');
    }
  };

  // Handlers: image / GIF
  const handleImageSelect = (event: React.ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    if (!file) return;
    setSelectedImageFile(file);
    setImagePreview(URL.createObjectURL(file));
  };

  const handleUploadImage = async () => {
    if (!status.connected) {
      toast.error('Connect to a panel first');
      return;
    }
    if (!selectedImageFile) {
      toast.error('Choose an image or GIF first');
      return;
    }
    const toastId = toast.loading(`Uploading ${selectedImageFile.name}...`);
    try {
      await api.sendImage(selectedImageFile, resizeMethod, imageSlot);
      toast.success(`Sent ${selectedImageFile.name} (${resizeMethod})`, { id: toastId });
    } catch (err: any) {
      toast.error(err?.message || 'Failed to send image', { id: toastId });
    }
  };

  // Handlers: pixel editor
  const pushUndo = (snapshot: Record<string, string>) => {
    setUndoStack((prev) => [...prev.slice(-19), { ...snapshot }]);
  };

  const applyPixelTool = (x: number, y: number, recordUndo: boolean) => {
    const key = `${x},${y}`;
    if (recordUndo) pushUndo(pixelGrid);

    setPixelGrid((prev) => {
      if (pixelTool === 'erase') {
        const next = { ...prev };
        delete next[key];
        return next;
      }
      if (pixelTool === 'fill') {
        const target = prev[key] || '';
        const fillCol = pixelColor.toUpperCase();
        if (target.toUpperCase() === fillCol) return prev;
        const next = { ...prev };
        const stack: Array<[number, number]> = [[x, y]];
        const seen = new Set<string>();
        while (stack.length > 0) {
          const [cx, cy] = stack.pop()!;
          const ck = `${cx},${cy}`;
          if (seen.has(ck) || cx < 0 || cx >= matrixW || cy < 0 || cy >= matrixH) continue;
          seen.add(ck);
          if ((next[ck] || '').toUpperCase() !== target.toUpperCase()) continue;
          next[ck] = fillCol;
          stack.push([cx + 1, cy], [cx - 1, cy], [cx, cy + 1], [cx, cy - 1]);
        }
        return next;
      }
      return { ...prev, [key]: pixelColor.toUpperCase() };
    });
  };

  const handleUndo = () => {
    setUndoStack((prev) => {
      if (prev.length === 0) return prev;
      const last = prev[prev.length - 1];
      setPixelGrid(last);
      return prev.slice(0, -1);
    });
  };

  const handleSendPixels = async () => {
    if (!status.connected) {
      toast.error('Connect to a panel first');
      return;
    }
    const pixels = Object.entries(pixelGrid).map(([coords, col]) => {
      const [x, y] = coords.split(',').map(Number);
      return { x, y, color: col.replace('#', '') };
    });
    const toastId = toast.loading(
      pixelUploadMode === 'png'
        ? `Sending ${matrixW}×${matrixH} PNG frame...`
        : `Streaming ${pixels.length} DIY pixel(s)...`
    );
    try {
      const res = await api.sendPixels(pixels, {
        mode: pixelUploadMode,
        width: matrixW,
        height: matrixH,
        bg_color: '000000',
        save_slot: pixelSlot,
      });
      const detail = res.bytes ? ` (${res.bytes} B PNG)` : ` (${pixels.length} px)`;
      toast.success(`Pixel art sent${detail}`, { id: toastId });
    } catch (err: any) {
      toast.error(err?.message || 'Failed to send pixels', { id: toastId });
    }
  };

  const handleSaveDesign = () => {
    if (!designName.trim()) {
      toast.error('Enter a design name');
      return;
    }
    if (Object.keys(pixelGrid).length === 0) {
      toast.error('Draw something first');
      return;
    }
    const next: SavedDesign[] = [
      ...savedDesigns.filter((d) => d.name !== designName.trim()),
      { name: designName.trim(), width: matrixW, height: matrixH, grid: { ...pixelGrid } },
    ];
    setSavedDesigns(next);
    localStorage.setItem(SAVED_DESIGNS_KEY, JSON.stringify(next));
    setDesignName('');
    toast.success('Design saved locally');
  };

  const handleLoadPreset = (preset: PixelPreset) => {
    pushUndo(pixelGrid);
    const normalized: Record<string, string> = {};
    Object.entries(preset.pixels).forEach(([k, v]) => {
      normalized[k] = v.startsWith('#') ? v : `#${v}`;
    });
    setPixelGrid(normalized);
    toast.success(`Loaded preset "${preset.name}"`);
  };

  const handleDeleteDesign = (name: string) => {
    const next = savedDesigns.filter((d) => d.name !== name);
    setSavedDesigns(next);
    localStorage.setItem(SAVED_DESIGNS_KEY, JSON.stringify(next));
    toast.success(`Deleted "${name}"`);
  };

  // Handlers: hardware settings (debounced brightness)
  const handleSetBrightness = (value: number) => {
    setBrightness(value);
    if (!status.connected) return;
    if (brightnessTimerRef.current) window.clearTimeout(brightnessTimerRef.current);
    brightnessTimerRef.current = window.setTimeout(async () => {
      try {
        await api.setBrightness({ brightness: value });
        setIsPowered(value > 0);
      } catch (err: any) {
        toast.error(err?.message || 'Brightness update failed');
      }
    }, 120);
  };

  const handleSetOrientation = async (value: number) => {
    setOrientation(value);
    if (!status.connected) return;
    try {
      await api.setOrientation({ orientation: value });
      toast.success(`Orientation set to ${value * 90}°`);
    } catch (err: any) {
      toast.error(err?.message || 'Orientation failed');
    }
  };

  const handleTogglePower = async () => {
    if (!status.connected) {
      toast.error('Connect to a panel first');
      return;
    }
    const next = !isPowered;
    try {
      await api.setPower({ on: next });
      setIsPowered(next);
      toast.success(next ? 'Power ON' : 'Power OFF');
    } catch (err: any) {
      toast.error(err?.message || 'Power toggle failed');
    }
  };

  const handleSetClock = async () => {
    if (!status.connected) return toast.error('Connect to a panel first');
    try {
      await api.setClockMode({ style: clockStyle, format_24: format24, show_date: showDate });
      toast.success('Clock mode activated');
    } catch (err: any) {
      toast.error(err?.message || 'Clock mode failed');
    }
  };

  const handleSetRhythm1 = async () => {
    if (!status.connected) return toast.error('Connect to a panel first');
    try {
      await api.setRhythmMode({ style: rhythmStyle, levels: rhythmLevels });
      toast.success('Rhythm v1 sent');
    } catch (err: any) {
      toast.error(err?.message || 'Rhythm v1 failed');
    }
  };

  const handleSetRhythm2 = async () => {
    if (!status.connected) return toast.error('Connect to a panel first');
    try {
      await api.setRhythmMode2({ style: rhythm2Style, time: rhythm2Time });
      toast.success('Rhythm v2 sent');
    } catch (err: any) {
      toast.error(err?.message || 'Rhythm v2 failed');
    }
  };

  const cellPx = useMemo(() => (matrixW >= 64 ? 11 : 16), [matrixW]);

  return (
    <div className="wrapper">
      <Toaster position="top-right" />
      <div className="main-panel" style={{ width: '100%' }}>
        <nav className="navbar navbar-expand-lg navbar-absolute navbar-transparent">
          <Container fluid>
            <div className="navbar-wrapper">
              <div className="navbar-brand">
                <h3 className="mb-0">PixelArt Controller <small className="text-muted" style={{ fontSize: 12 }}>v0.3.0 • Offline BLE</small></h3>
              </div>
            </div>
            <div className="ml-auto d-flex align-items-center" style={{ gap: 8 }}>
              {status.connected ? (
                <>
                  <Badge color="success" pill>
                    {status.device_name || status.device_address} ({matrixW}×{matrixH})
                  </Badge>
                  {deviceInfo?.mcu_version && deviceInfo.mcu_version !== 'unknown' && (
                    <Badge color="info" pill>MCU {deviceInfo.mcu_version} / BT {deviceInfo.wifi_version}</Badge>
                  )}
                </>
              ) : (
                <Badge color="secondary" pill>Disconnected</Badge>
              )}
            </div>
          </Container>
        </nav>

        <div className="content">
          <Container fluid>
            <Row>
              <Col md="12">
                <Card>
                  <CardBody>
                    <Nav tabs>
                      {([
                        ['settings', 'Connect & Settings'],
                        ['text', 'Text'],
                        ['image', 'Image / GIF'],
                        ['pixels', 'Pixel Art'],
                        ['modes', 'Clock & Rhythm'],
                      ] as const).map(([id, label]) => (
                        <NavItem key={id}>
                          <NavLink
                            className={classNames({ active: activeTab === id })}
                            onClick={() => setActiveTab(id)}
                            style={{ cursor: 'pointer' }}
                          >
                            {label}
                          </NavLink>
                        </NavItem>
                      ))}
                    </Nav>

                    <div className="tab-content mt-4">
                      {/* CONNECT & SETTINGS */}
                      {activeTab === 'settings' && (
                        <>
                          <Card>
                            <CardHeader>
                              <CardTitle tag="h4">BLE Device Connection (0x00FA / LED_64*16)</CardTitle>
                            </CardHeader>
                            <CardBody>
                              <Row className="align-items-center mb-3">
                                <Col md="8" className="d-flex flex-wrap align-items-center" style={{ gap: 10 }}>
                                  <Button color="primary" onClick={() => handleScan(scanAll)} disabled={scanning}>
                                    {scanning ? 'Scanning BLE...' : scanAll ? 'Scan All BLE' : 'Scan LED Panels'}
                                  </Button>
                                  <FormGroup check className="mb-0 ml-2">
                                    <Label check>
                                      <Input
                                        type="checkbox"
                                        checked={scanAll}
                                        onChange={(e) => setScanAll(e.target.checked)}
                                      />{' '}
                                      Show all BLE devices
                                    </Label>
                                  </FormGroup>
                                  {lastDevice && !status.connected && (
                                    <Button
                                      color="info"
                                      outline
                                      size="sm"
                                      onClick={() => handleConnect(lastDevice.address, lastDevice.name)}
                                    >
                                      Reconnect {lastDevice.name || lastDevice.address}
                                    </Button>
                                  )}
                                </Col>
                                <Col md="4" className="text-right">
                                  {status.connected && (
                                    <Button color="danger" onClick={handleDisconnect}>Disconnect</Button>
                                  )}
                                </Col>
                              </Row>

                              <Row className="mb-3">
                                <Col md="8">
                                  <Input
                                    type="text"
                                    placeholder="Manual BLE address (e.g. AA:BB:CC:DD:EE:FF)"
                                    value={manualAddress}
                                    onChange={(e) => setManualAddress(e.target.value)}
                                  />
                                </Col>
                                <Col md="4">
                                  <Button
                                    color="secondary"
                                    block
                                    onClick={() => handleConnect(manualAddress)}
                                    disabled={!manualAddress.trim()}
                                  >
                                    Connect by Address
                                  </Button>
                                </Col>
                              </Row>

                              {devices.length > 0 && (
                                <div className="table-responsive" style={{ overflow: 'visible' }}>
                                  <Table size="sm">
                                    <thead>
                                      <tr>
                                        <th>Name</th>
                                        <th>Address</th>
                                        <th>RSSI</th>
                                        <th>Match</th>
                                        <th className="text-right">Action</th>
                                      </tr>
                                    </thead>
                                    <tbody>
                                      {devices.map((device) => (
                                        <tr key={device.address}>
                                          <td>
                                            <strong>{device.name}</strong>{' '}
                                            {isTargetLedPanel(device.name) && (
                                              <Badge color="success" pill>64×16 Panel</Badge>
                                            )}
                                          </td>
                                          <td><code>{device.address}</code></td>
                                          <td>{device.rssi ?? '—'} dBm</td>
                                          <td>
                                            {device.is_ipixel ? (
                                              <Badge color="info">iPixel/LED</Badge>
                                            ) : (
                                              <span className="text-muted">BLE</span>
                                            )}
                                          </td>
                                          <td className="text-right">
                                            <Button
                                              size="sm"
                                              color={status.connected && status.device_address === device.address ? 'success' : 'primary'}
                                              onClick={() => handleConnect(device.address, device.name)}
                                              disabled={status.connected && status.device_address === device.address}
                                            >
                                              {status.connected && status.device_address === device.address ? 'Connected' : 'Connect'}
                                            </Button>
                                          </td>
                                        </tr>
                                      ))}
                                    </tbody>
                                  </Table>
                                </div>
                              )}
                            </CardBody>
                          </Card>

                          <Row>
                            <Col md="6">
                              <Card>
                                <CardHeader><CardTitle tag="h4">Panel Controls</CardTitle></CardHeader>
                                <CardBody>
                                  <FormGroup>
                                    <Label>Brightness: {brightness}% {brightness === 0 ? '(Powers OFF)' : ''}</Label>
                                    <Input
                                      type="range"
                                      min="0"
                                      max="100"
                                      value={brightness}
                                      onChange={(e) => handleSetBrightness(Number(e.target.value))}
                                    />
                                  </FormGroup>
                                  <FormGroup>
                                    <Label>Orientation</Label>
                                    <div className="d-flex" style={{ gap: 6 }}>
                                      {[0, 1, 2, 3].map((v) => (
                                        <Button
                                          key={v}
                                          size="sm"
                                          color={orientation === v ? 'primary' : 'secondary'}
                                          onClick={() => handleSetOrientation(v)}
                                          block
                                        >
                                          {v * 90}°
                                        </Button>
                                      ))}
                                    </div>
                                  </FormGroup>
                                  <Row>
                                    <Col md="6">
                                      <Button color={isPowered ? 'danger' : 'success'} block onClick={handleTogglePower}>
                                        {isPowered ? 'Power OFF' : 'Power ON'}
                                      </Button>
                                    </Col>
                                    <Col md="6">
                                      <Button
                                        color="info"
                                        block
                                        onClick={async () => {
                                          try {
                                            await api.syncTime();
                                            toast.success('Panel clock synced');
                                          } catch (err: any) {
                                            toast.error(err?.message || 'Time sync failed');
                                          }
                                        }}
                                        disabled={!status.connected}
                                      >
                                        Sync Time
                                      </Button>
                                    </Col>
                                  </Row>
                                </CardBody>
                              </Card>
                            </Col>

                            <Col md="6">
                              <Card>
                                <CardHeader><CardTitle tag="h4">Device Info & Memory Slots</CardTitle></CardHeader>
                                <CardBody>
                                  {deviceInfo ? (
                                    <Table bordered size="sm" className="mb-3">
                                      <tbody>
                                        <tr><td><strong>Matrix</strong></td><td>{deviceInfo.width} × {deviceInfo.height}</td></tr>
                                        <tr><td><strong>MCU Version</strong></td><td>{deviceInfo.mcu_version || 'unknown'}</td></tr>
                                        <tr><td><strong>BT / WiFi FW</strong></td><td>{deviceInfo.wifi_version || 'unknown'}</td></tr>
                                        <tr><td><strong>Device Type</strong></td><td>{deviceInfo.device_type} (LED Type {deviceInfo.led_type ?? '?'})</td></tr>
                                      </tbody>
                                    </Table>
                                  ) : (
                                    <p className="text-muted">Connect to inspect matrix resolution and MCU / BT firmware versions.</p>
                                  )}
                                  <Row className="align-items-end">
                                    <Col md="4">
                                      <FormGroup className="mb-0">
                                        <Label>Slot (1–10)</Label>
                                        <Input
                                          type="number"
                                          min="1"
                                          max="255"
                                          value={slotInput}
                                          onChange={(e) => setSlotInput(Math.max(1, Number(e.target.value)))}
                                        />
                                      </FormGroup>
                                    </Col>
                                    <Col md="4">
                                      <Button
                                        color="primary"
                                        size="sm"
                                        block
                                        disabled={!status.connected}
                                        onClick={async () => {
                                          try {
                                            await api.showSlot(slotInput);
                                            toast.success(`Showing slot ${slotInput}`);
                                          } catch (err: any) {
                                            toast.error(err?.message || 'Show slot failed');
                                          }
                                        }}
                                      >
                                        Show Slot
                                      </Button>
                                    </Col>
                                    <Col md="4">
                                      <Button
                                        color="warning"
                                        size="sm"
                                        block
                                        disabled={!status.connected}
                                        onClick={async () => {
                                          try {
                                            await api.deleteSlot(slotInput);
                                            toast.success(`Deleted slot ${slotInput}`);
                                          } catch (err: any) {
                                            toast.error(err?.message || 'Delete slot failed');
                                          }
                                        }}
                                      >
                                        Delete Slot
                                      </Button>
                                    </Col>
                                  </Row>
                                  <Button
                                    color="danger"
                                    outline
                                    size="sm"
                                    block
                                    className="mt-3"
                                    disabled={!status.connected}
                                    onClick={async () => {
                                      try {
                                        await api.clearRom();
                                        toast.success('Panel ROM cleared');
                                      } catch (err: any) {
                                        toast.error(err?.message || 'Clear ROM failed');
                                      }
                                    }}
                                  >
                                    Clear Panel ROM
                                  </Button>
                                </CardBody>
                              </Card>
                            </Col>
                          </Row>
                        </>
                      )}

                      {/* TEXT TAB */}
                      {activeTab === 'text' && (
                        <Card>
                          <CardHeader><CardTitle tag="h4">Send Text (Offline Unifont + Twemoji)</CardTitle></CardHeader>
                          <CardBody>
                            <div className="mb-3">
                              <LedMatrixPreview
                                width={matrixW}
                                height={matrixH}
                                text={text}
                                textColor={textColor}
                                bgColor={bgColor}
                              />
                            </div>
                            <Form>
                              <FormGroup>
                                <Label>Text Message</Label>
                                <Input
                                  type="text"
                                  value={text}
                                  onChange={(e) => setText(e.target.value)}
                                  placeholder="Type text or bundled emojis..."
                                />
                              </FormGroup>
                              <Row>
                                <Col md="4">
                                  <FormGroup>
                                    <Label>Render Engine</Label>
                                    <Input
                                      type="select"
                                      value={textRenderMode}
                                      onChange={(e) => setTextRenderMode(e.target.value as TextRenderMode)}
                                    >
                                      <option value="offscreen">Offscreen Crisp Render (PNG/GIF)</option>
                                      <option value="hardware">Native Panel Text (0x00 0x01)</option>
                                    </Input>
                                  </FormGroup>
                                </Col>
                                <Col md="4">
                                  <FormGroup>
                                    <Label>Text Color</Label>
                                    <div className="d-flex" style={{ gap: 6 }}>
                                      <Input
                                        type="color"
                                        style={{ width: 52, padding: 2 }}
                                        value={`#${textColor.replace('#', '')}`}
                                        onChange={(e) => setTextColor(e.target.value.replace('#', ''))}
                                      />
                                      <Input
                                        type="text"
                                        value={textColor}
                                        onChange={(e) => setTextColor(e.target.value.replace('#', ''))}
                                      />
                                    </div>
                                  </FormGroup>
                                </Col>
                                <Col md="4">
                                  <FormGroup>
                                    <Label>Background Color</Label>
                                    <div className="d-flex" style={{ gap: 6 }}>
                                      <Input
                                        type="color"
                                        style={{ width: 52, padding: 2 }}
                                        value={`#${bgColor.replace('#', '')}`}
                                        onChange={(e) => setBgColor(e.target.value.replace('#', ''))}
                                      />
                                      <Input
                                        type="text"
                                        value={bgColor}
                                        onChange={(e) => setBgColor(e.target.value.replace('#', ''))}
                                      />
                                    </div>
                                  </FormGroup>
                                </Col>
                              </Row>
                              <Row>
                                <Col md="3">
                                  <FormGroup>
                                    <Label>Animation</Label>
                                    <Input type="select" value={animation} onChange={(e) => setAnimation(Number(e.target.value))}>
                                      <option value={0}>Static</option>
                                      <option value={1}>Scroll Left</option>
                                      <option value={2}>Scroll Right</option>
                                      <option value={3}>Scroll Up</option>
                                      <option value={4}>Scroll Down</option>
                                    </Input>
                                  </FormGroup>
                                </Col>
                                <Col md="3">
                                  <FormGroup>
                                    <Label>Char Height</Label>
                                    <Input type="select" value={charHeight} onChange={(e) => setCharHeight(Number(e.target.value))}>
                                      <option value={12}>12 px</option>
                                      <option value={16}>16 px (Native 64×16)</option>
                                      <option value={20}>20 px</option>
                                      <option value={24}>24 px</option>
                                      <option value={32}>32 px</option>
                                    </Input>
                                  </FormGroup>
                                </Col>
                                <Col md="3">
                                  <FormGroup>
                                    <Label>Save Slot</Label>
                                    <Input type="select" value={textSlot} onChange={(e) => setTextSlot(Number(e.target.value))}>
                                      <option value={0}>Live (No save)</option>
                                      {[1, 2, 3, 4, 5, 6, 7, 8, 9, 10].map((s) => (
                                        <option key={s} value={s}>Slot {s}</option>
                                      ))}
                                    </Input>
                                  </FormGroup>
                                </Col>
                                <Col md="3">
                                  <FormGroup>
                                    <Label>Rainbow (HW only)</Label>
                                    <Input
                                      type="number"
                                      min="0"
                                      max="9"
                                      value={rainbowMode}
                                      disabled={textRenderMode !== 'hardware'}
                                      onChange={(e) => setRainbowMode(Math.max(0, Math.min(9, Number(e.target.value))))}
                                    />
                                  </FormGroup>
                                </Col>
                              </Row>
                              <FormGroup>
                                <Label>Speed: {speed}%</Label>
                                <Input type="range" min="0" max="100" value={speed} onChange={(e) => setSpeed(Number(e.target.value))} />
                              </FormGroup>
                              <Button color="primary" block onClick={handleSendText} disabled={!status.connected}>
                                Send Text to Panel
                              </Button>
                            </Form>
                          </CardBody>
                        </Card>
                      )}

                      {/* IMAGE / GIF TAB */}
                      {activeTab === 'image' && (
                        <Card>
                          <CardHeader><CardTitle tag="h4">Upload Image / Animated GIF</CardTitle></CardHeader>
                          <CardBody>
                            <Row>
                              <Col md="6">
                                <FormGroup>
                                  <Label>Select File (PNG, JPG, WebP, BMP, GIF)</Label>
                                  <Input type="file" accept="image/*,.gif" onChange={handleImageSelect} />
                                </FormGroup>
                              </Col>
                              <Col md="3">
                                <FormGroup>
                                  <Label>Resize Mode</Label>
                                  <Input type="select" value={resizeMethod} onChange={(e) => setResizeMethod(e.target.value as ResizeMethod)}>
                                    <option value="crop">Crop (Fill {matrixW}×{matrixH})</option>
                                    <option value="fit">Fit (Letterbox)</option>
                                  </Input>
                                </FormGroup>
                              </Col>
                              <Col md="3">
                                <FormGroup>
                                  <Label>Save Slot</Label>
                                  <Input type="select" value={imageSlot} onChange={(e) => setImageSlot(Number(e.target.value))}>
                                    <option value={0}>Live (No save)</option>
                                    {[1, 2, 3, 4, 5, 6, 7, 8, 9, 10].map((s) => (
                                      <option key={s} value={s}>Slot {s}</option>
                                    ))}
                                  </Input>
                                </FormGroup>
                              </Col>
                            </Row>
                            {imagePreview && (
                              <div className="text-center my-3 p-3" style={{ background: '#090b10', borderRadius: 8 }}>
                                <img
                                  src={imagePreview}
                                  alt="Selected preview"
                                  style={{ maxWidth: '100%', maxHeight: 240, imageRendering: 'pixelated' }}
                                />
                              </div>
                            )}
                            <Button
                              color="primary"
                              block
                              onClick={handleUploadImage}
                              disabled={!status.connected || !selectedImageFile}
                            >
                              Send to Panel ({resizeMethod.toUpperCase()})
                            </Button>
                          </CardBody>
                        </Card>
                      )}

                      {/* PIXEL ART TAB */}
                      {activeTab === 'pixels' && (
                        <Card>
                          <CardHeader>
                            <CardTitle tag="h4">Pixel Art Editor ({matrixW}×{matrixH})</CardTitle>
                          </CardHeader>
                          <CardBody>
                            <Row className="align-items-center mb-3">
                              <Col md="4" className="d-flex align-items-center flex-wrap" style={{ gap: 6 }}>
                                <Input
                                  type="color"
                                  style={{ width: 46, height: 34, padding: 2 }}
                                  value={pixelColor}
                                  onChange={(e) => setPixelColor(e.target.value)}
                                />
                                {PALETTE.map((col) => (
                                  <button
                                    key={col}
                                    type="button"
                                    onClick={() => {
                                      setPixelColor(col);
                                      setPixelTool('draw');
                                    }}
                                    style={{
                                      width: 22,
                                      height: 22,
                                      borderRadius: 4,
                                      backgroundColor: col,
                                      border: pixelColor.toUpperCase() === col ? '2px solid #fff' : '1px solid #333',
                                      cursor: 'pointer',
                                    }}
                                    title={col}
                                  />
                                ))}
                              </Col>
                              <Col md="4" className="d-flex" style={{ gap: 6 }}>
                                {(['draw', 'erase', 'fill'] as Tool[]).map((t) => (
                                  <Button
                                    key={t}
                                    size="sm"
                                    color={pixelTool === t ? 'primary' : 'secondary'}
                                    onClick={() => setPixelTool(t)}
                                    block
                                  >
                                    {t.toUpperCase()}
                                  </Button>
                                ))}
                                <Button size="sm" color="secondary" onClick={handleUndo} disabled={undoStack.length === 0}>
                                  Undo
                                </Button>
                              </Col>
                              <Col md="4" className="d-flex" style={{ gap: 6 }}>
                                <Input
                                  type="select"
                                  bsSize="sm"
                                  value={pixelUploadMode}
                                  onChange={(e) => setPixelUploadMode(e.target.value as PixelUploadMode)}
                                >
                                  <option value="png">Fast PNG (0x02 0x00)</option>
                                  <option value="diy">Live DIY Pixels</option>
                                </Input>
                                <Input
                                  type="select"
                                  bsSize="sm"
                                  value={pixelSlot}
                                  onChange={(e) => setPixelSlot(Number(e.target.value))}
                                >
                                  <option value={0}>Live</option>
                                  {[1, 2, 3, 4, 5, 6, 7, 8, 9, 10].map((s) => (
                                    <option key={s} value={s}>Slot {s}</option>
                                  ))}
                                </Input>
                              </Col>
                            </Row>

                            <div
                              style={{
                                overflowX: 'auto',
                                padding: 10,
                                background: '#090b10',
                                borderRadius: 8,
                                border: '1px solid #2b3553',
                                userSelect: 'none',
                              }}
                            >
                              <div
                                style={{
                                  display: 'grid',
                                  gridTemplateColumns: `repeat(${matrixW}, ${cellPx}px)`,
                                  gap: 1,
                                  width: 'fit-content',
                                  margin: '0 auto',
                                }}
                              >
                                {Array.from({ length: matrixW * matrixH }).map((_, idx) => {
                                  const x = idx % matrixW;
                                  const y = Math.floor(idx / matrixW);
                                  const key = `${x},${y}`;
                                  const color = pixelGrid[key] || '#141824';
                                  return (
                                    <div
                                      key={key}
                                      onMouseDown={(e) => {
                                        e.preventDefault();
                                        setIsPainting(true);
                                        applyPixelTool(x, y, true);
                                      }}
                                      onMouseEnter={() => {
                                        if (isPainting && pixelTool !== 'fill') {
                                          applyPixelTool(x, y, false);
                                        }
                                      }}
                                      style={{
                                        width: cellPx,
                                        height: cellPx,
                                        backgroundColor: color,
                                        cursor: 'crosshair',
                                      }}
                                      title={`(${x},${y})`}
                                    />
                                  );
                                })}
                              </div>
                            </div>

                            <Row className="mt-3">
                              <Col md="6">
                                <Button color="danger" block onClick={() => { pushUndo(pixelGrid); setPixelGrid({}); }}>
                                  Clear Canvas
                                </Button>
                              </Col>
                              <Col md="6">
                                <Button color="primary" block onClick={handleSendPixels} disabled={!status.connected}>
                                  Send Pixels ({pixelUploadMode === 'png' ? 'Fast PNG' : 'DIY'})
                                </Button>
                              </Col>
                            </Row>

                            <hr className="my-4" />
                            <h5>Built-in 64×16 Offline Presets</h5>
                            <div className="d-flex flex-wrap mb-3" style={{ gap: 8 }}>
                              {PRESETS.map((preset) => (
                                <Button
                                  key={preset.id}
                                  size="sm"
                                  color="info"
                                  outline
                                  onClick={() => handleLoadPreset(preset)}
                                  title={preset.description}
                                >
                                  {preset.name}
                                </Button>
                              ))}
                            </div>

                            <Row className="mt-3">
                              <Col md="8">
                                <Input
                                  type="text"
                                  placeholder="Save current design name..."
                                  value={designName}
                                  onChange={(e) => setDesignName(e.target.value)}
                                />
                              </Col>
                              <Col md="4">
                                <Button color="success" block onClick={handleSaveDesign}>Save Locally</Button>
                              </Col>
                            </Row>

                            {savedDesigns.length > 0 && (
                              <Table size="sm" className="mt-3">
                                <tbody>
                                  {savedDesigns.map((d) => (
                                    <tr key={d.name}>
                                      <td>{d.name}</td>
                                      <td className="text-right">
                                        <Button
                                          size="sm"
                                          color="info"
                                          className="mr-2"
                                          onClick={() => { pushUndo(pixelGrid); setPixelGrid(d.grid); }}
                                        >
                                          Load
                                        </Button>
                                        <Button size="sm" color="danger" onClick={() => handleDeleteDesign(d.name)}>
                                          Delete
                                        </Button>
                                      </td>
                                    </tr>
                                  ))}
                                </tbody>
                              </Table>
                            )}
                          </CardBody>
                        </Card>
                      )}

                      {/* MODES TAB */}
                      {activeTab === 'modes' && (
                        <Row>
                          <Col md="4">
                            <Card>
                              <CardHeader><CardTitle tag="h4">Clock Mode</CardTitle></CardHeader>
                              <CardBody>
                                <FormGroup>
                                  <Label>Style (0–8)</Label>
                                  <Input type="select" value={clockStyle} onChange={(e) => setClockStyle(Number(e.target.value))}>
                                    {Array.from({ length: 9 }, (_, i) => (
                                      <option key={i} value={i}>Style {i}</option>
                                    ))}
                                  </Input>
                                </FormGroup>
                                <Row className="mb-3">
                                  <Col md="6">
                                    <Button color={format24 ? 'success' : 'secondary'} block onClick={() => setFormat24(!format24)}>
                                      24h: {format24 ? 'ON' : 'OFF'}
                                    </Button>
                                  </Col>
                                  <Col md="6">
                                    <Button color={showDate ? 'success' : 'secondary'} block onClick={() => setShowDate(!showDate)}>
                                      Date: {showDate ? 'ON' : 'OFF'}
                                    </Button>
                                  </Col>
                                </Row>
                                <Button color="primary" block onClick={handleSetClock} disabled={!status.connected}>
                                  Activate Clock
                                </Button>
                              </CardBody>
                            </Card>
                          </Col>

                          <Col md="4">
                            <Card>
                              <CardHeader><CardTitle tag="h4">Rhythm v1 (11 Bands)</CardTitle></CardHeader>
                              <CardBody>
                                <FormGroup>
                                  <Label>Style (0–4)</Label>
                                  <Input type="select" value={rhythmStyle} onChange={(e) => setRhythmStyle(Number(e.target.value))}>
                                    {[0, 1, 2, 3, 4].map((s) => (
                                      <option key={s} value={s}>Style {s}</option>
                                    ))}
                                  </Input>
                                </FormGroup>
                                <div className="d-flex justify-content-between mb-3" style={{ gap: 4 }}>
                                  {rhythmLevels.map((lv, idx) => (
                                    <div key={idx} style={{ flex: 1, textAlign: 'center' }}>
                                      <input
                                        type="range"
                                        min="0"
                                        max="15"
                                        value={lv}
                                        onChange={(e) => {
                                          const copy = [...rhythmLevels];
                                          copy[idx] = Number(e.target.value);
                                          setRhythmLevels(copy);
                                        }}
                                        style={{ writingMode: 'vertical-lr', direction: 'rtl', height: 90, width: 14 }}
                                      />
                                      <div style={{ fontSize: 10 }}>{lv}</div>
                                    </div>
                                  ))}
                                </div>
                                <Button color="primary" block onClick={handleSetRhythm1} disabled={!status.connected}>
                                  Apply Rhythm v1
                                </Button>
                              </CardBody>
                            </Card>
                          </Col>

                          <Col md="4">
                            <Card>
                              <CardHeader><CardTitle tag="h4">Rhythm v2</CardTitle></CardHeader>
                              <CardBody>
                                <FormGroup>
                                  <Label>Style (0–1)</Label>
                                  <Input type="select" value={rhythm2Style} onChange={(e) => setRhythm2Style(Number(e.target.value))}>
                                    <option value={0}>Style 0</option>
                                    <option value={1}>Style 1</option>
                                  </Input>
                                </FormGroup>
                                <FormGroup>
                                  <Label>Speed / Time: {rhythm2Time}</Label>
                                  <Input type="range" min="0" max="7" value={rhythm2Time} onChange={(e) => setRhythm2Time(Number(e.target.value))} />
                                </FormGroup>
                                <Button color="primary" block onClick={handleSetRhythm2} disabled={!status.connected}>
                                  Apply Rhythm v2
                                </Button>
                              </CardBody>
                            </Card>
                          </Col>
                        </Row>
                      )}
                    </div>
                  </CardBody>
                </Card>
              </Col>
            </Row>
          </Container>
        </div>
      </div>
    </div>
  );
}

export default App;
