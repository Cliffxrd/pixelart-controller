/**
 * API Client for PixelArt Controller Local FastAPI Backend
 */

import type {
  Device,
  DeviceStatus,
  DeviceInfo,
  TextRequest,
  BrightnessRequest,
  OrientationRequest,
  PixelData,
  PixelUploadOptions,
  ClockSettings,
  RhythmSettings,
  RhythmSettings2,
  PowerRequest,
  ResizeMethod,
  ApiResponse,
  WebSocketMessage,
  PanelMode,
} from '../types/led-panel';

async function parseError(response: Response, fallback: string): Promise<string> {
  try {
    const data = await response.json();
    return data.detail || fallback;
  } catch {
    return `${fallback} (${response.statusText})`;
  }
}

class LEDPanelAPI {
  private baseUrl: string;
  private ws: WebSocket | null = null;
  private wsReconnectTimer: number | null = null;
  private statusCallbacks: ((message: WebSocketMessage) => void)[] = [];

  constructor(baseUrl: string = 'http://127.0.0.1:8000') {
    this.baseUrl = baseUrl;
  }

  async ping(): Promise<boolean> {
    try {
      const response = await fetch(`${this.baseUrl}/`);
      const data = await response.json();
      return data.status === 'ok';
    } catch {
      return false;
    }
  }

  async scanDevices(): Promise<Device[]> {
    const response = await fetch(`${this.baseUrl}/devices/scan`);
    if (!response.ok) {
      throw new Error(await parseError(response, 'Scan failed'));
    }
    return response.json();
  }

  async scanAllDevices(): Promise<Device[]> {
    const response = await fetch(`${this.baseUrl}/devices/scan/all`);
    if (!response.ok) {
      throw new Error(await parseError(response, 'Full BLE scan failed'));
    }
    return response.json();
  }

  async connect(deviceAddress: string, deviceName?: string): Promise<ApiResponse> {
    const response = await fetch(`${this.baseUrl}/devices/connect`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ address: deviceAddress, name: deviceName }),
    });
    if (!response.ok) {
      throw new Error(await parseError(response, 'Connection failed'));
    }
    return response.json();
  }

  async disconnect(): Promise<ApiResponse> {
    const response = await fetch(`${this.baseUrl}/devices/disconnect`, {
      method: 'POST',
    });
    if (!response.ok) {
      throw new Error(await parseError(response, 'Disconnection failed'));
    }
    return response.json();
  }

  async getStatus(): Promise<DeviceStatus> {
    const response = await fetch(`${this.baseUrl}/devices/status`);
    if (!response.ok) {
      throw new Error(await parseError(response, 'Failed to get status'));
    }
    return response.json();
  }

  async getDeviceInfo(): Promise<DeviceInfo> {
    const response = await fetch(`${this.baseUrl}/panel/device-info`);
    if (!response.ok) {
      throw new Error(await parseError(response, 'Failed to get device info'));
    }
    return response.json();
  }

  async sendText(request: TextRequest): Promise<ApiResponse> {
    const response = await fetch(`${this.baseUrl}/panel/text`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(request),
    });
    if (!response.ok) {
      throw new Error(await parseError(response, 'Failed to send text'));
    }
    return response.json();
  }

  async sendImage(
    file: File,
    resizeMethod: ResizeMethod = 'crop',
    saveSlot: number = 0
  ): Promise<ApiResponse> {
    const formData = new FormData();
    formData.append('file', file);
    formData.append('resize_method', resizeMethod);
    formData.append('save_slot', String(saveSlot));

    const response = await fetch(`${this.baseUrl}/panel/image`, {
      method: 'POST',
      body: formData,
    });
    if (!response.ok) {
      throw new Error(await parseError(response, 'Failed to send image'));
    }
    return response.json();
  }

  async sendPixels(
    pixels: PixelData[],
    options: PixelUploadOptions = {}
  ): Promise<ApiResponse> {
    const response = await fetch(`${this.baseUrl}/panel/pixels`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        pixels,
        mode: options.mode ?? 'png',
        width: options.width,
        height: options.height,
        bg_color: options.bg_color ?? '000000',
        save_slot: options.save_slot ?? 0,
      }),
    });
    if (!response.ok) {
      throw new Error(await parseError(response, 'Failed to send pixels'));
    }
    return response.json();
  }

  async sendSinglePixel(pixel: PixelData): Promise<ApiResponse> {
    const response = await fetch(`${this.baseUrl}/panel/pixel`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(pixel),
    });
    if (!response.ok) {
      throw new Error(await parseError(response, 'Failed to set pixel'));
    }
    return response.json();
  }

  async setMode(mode: PanelMode): Promise<ApiResponse> {
    const response = await fetch(`${this.baseUrl}/panel/mode/${mode}`, {
      method: 'POST',
    });
    if (!response.ok) {
      throw new Error(await parseError(response, `Failed to set ${mode} mode`));
    }
    return response.json();
  }

  async setBrightness(request: BrightnessRequest): Promise<ApiResponse> {
    const response = await fetch(`${this.baseUrl}/panel/brightness`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(request),
    });
    if (!response.ok) {
      throw new Error(await parseError(response, 'Failed to set brightness'));
    }
    return response.json();
  }

  async setOrientation(request: OrientationRequest): Promise<ApiResponse> {
    const response = await fetch(`${this.baseUrl}/panel/orientation`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(request),
    });
    if (!response.ok) {
      throw new Error(await parseError(response, 'Failed to set orientation'));
    }
    return response.json();
  }

  async setClockMode(settings: ClockSettings): Promise<ApiResponse> {
    const response = await fetch(`${this.baseUrl}/panel/mode/clock`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(settings),
    });
    if (!response.ok) {
      throw new Error(await parseError(response, 'Failed to set clock mode'));
    }
    return response.json();
  }

  async setRhythmMode(settings: RhythmSettings): Promise<ApiResponse> {
    const response = await fetch(`${this.baseUrl}/panel/mode/rhythm`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(settings),
    });
    if (!response.ok) {
      throw new Error(await parseError(response, 'Failed to set rhythm mode'));
    }
    return response.json();
  }

  async setRhythmMode2(settings: RhythmSettings2): Promise<ApiResponse> {
    const response = await fetch(`${this.baseUrl}/panel/mode/rhythm2`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(settings),
    });
    if (!response.ok) {
      throw new Error(await parseError(response, 'Failed to set rhythm mode v2'));
    }
    return response.json();
  }

  async setPower(request: PowerRequest): Promise<ApiResponse> {
    const response = await fetch(`${this.baseUrl}/panel/power`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(request),
    });
    if (!response.ok) {
      throw new Error(await parseError(response, 'Failed to set power'));
    }
    return response.json();
  }

  async clearRom(): Promise<ApiResponse> {
    const response = await fetch(`${this.baseUrl}/panel/clear`, {
      method: 'POST',
    });
    if (!response.ok) {
      throw new Error(await parseError(response, 'Failed to clear ROM'));
    }
    return response.json();
  }

  async showSlot(slot: number): Promise<ApiResponse> {
    const response = await fetch(`${this.baseUrl}/panel/slot/show`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ slot }),
    });
    if (!response.ok) {
      throw new Error(await parseError(response, 'Failed to show slot'));
    }
    return response.json();
  }

  async deleteSlot(slot: number): Promise<ApiResponse> {
    const response = await fetch(`${this.baseUrl}/panel/slot/delete`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ slot }),
    });
    if (!response.ok) {
      throw new Error(await parseError(response, 'Failed to delete slot'));
    }
    return response.json();
  }

  async syncTime(): Promise<ApiResponse> {
    const response = await fetch(`${this.baseUrl}/panel/time/sync`, {
      method: 'POST',
    });
    if (!response.ok) {
      throw new Error(await parseError(response, 'Failed to sync time'));
    }
    return response.json();
  }

  connectWebSocket(onMessage: (message: WebSocketMessage) => void): void {
    this.statusCallbacks.push(onMessage);
    if (this.ws?.readyState === WebSocket.OPEN) {
      return;
    }

    const wsUrl = this.baseUrl.replace('http', 'ws') + '/ws';
    try {
      this.ws = new WebSocket(wsUrl);
      this.ws.onopen = () => {
        if (this.wsReconnectTimer) {
          clearTimeout(this.wsReconnectTimer);
          this.wsReconnectTimer = null;
        }
      };
      this.ws.onmessage = (event) => {
        try {
          const message: WebSocketMessage = JSON.parse(event.data);
          this.statusCallbacks.forEach((callback) => callback(message));
        } catch (error) {
          console.error('Failed to parse WebSocket message:', error);
        }
      };
      this.ws.onclose = () => {
        this.wsReconnectTimer = setTimeout(() => {
          this.connectWebSocket(onMessage);
        }, 3000) as unknown as number;
      };
    } catch (error) {
      console.error('Failed to create WebSocket:', error);
    }
  }

  disconnectWebSocket(): void {
    if (this.wsReconnectTimer) {
      clearTimeout(this.wsReconnectTimer);
      this.wsReconnectTimer = null;
    }
    if (this.ws) {
      this.ws.close();
      this.ws = null;
    }
    this.statusCallbacks = [];
  }

  removeStatusCallback(callback: (message: WebSocketMessage) => void): void {
    const index = this.statusCallbacks.indexOf(callback);
    if (index > -1) {
      this.statusCallbacks.splice(index, 1);
    }
  }
}

export const api = new LEDPanelAPI();
export { LEDPanelAPI };
