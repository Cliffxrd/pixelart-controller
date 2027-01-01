/**
 * TypeScript types for PixelArt Controller Local BLE API
 */

export interface Device {
  name: string;
  address: string;
  rssi?: number | null;
  is_ipixel?: boolean;
  service_uuids?: string[];
}

export interface DeviceStatus {
  connected: boolean;
  device_address?: string;
  device_name?: string;
}

export interface DeviceInfo {
  width: number;
  height: number;
  device_type: number;
  led_type: number | null;
  mcu_version?: string;
  wifi_version?: string;
  has_wifi: boolean;
  password_flag?: number;
  device_name?: string | null;
}

export type TextRenderMode = 'offscreen' | 'hardware';

export interface TextRequest {
  text: string;
  color?: string;
  bg_color?: string | null;
  font?: string;
  animation?: number;
  speed?: number;
  rainbow_mode?: number;
  char_height?: number;
  save_slot?: number;
  render_mode?: TextRenderMode;
}

export interface BrightnessRequest {
  brightness: number; // 0-100 (0 powers off cleanly on MCU 14.19)
}

export interface OrientationRequest {
  orientation: number; // 0-3 (0°, 90°, 180°, 270°)
}

export interface PixelData {
  x: number;
  y: number;
  color: string; // Hex format "RRGGBB"
}

export type PixelUploadMode = 'png' | 'diy';

export interface PixelUploadOptions {
  mode?: PixelUploadMode;
  width?: number;
  height?: number;
  bg_color?: string;
  save_slot?: number;
}

export interface PixelPreset {
  id: string;
  name: string;
  description: string;
  width: number;
  height: number;
  pixels: Record<string, string>;
}

export interface ClockSettings {
  style: number; // 0-8
  format_24: boolean;
  show_date: boolean;
}

export interface RhythmSettings {
  style: number; // 0-4
  levels: number[]; // 11 values 0-15
}

export interface RhythmSettings2 {
  style: number; // 0-1
  time: number; // 0-7
}

export interface PowerRequest {
  on: boolean;
}

export type ResizeMethod = 'crop' | 'fit';

export interface ApiResponse {
  status: string;
  [key: string]: any;
}

export interface WebSocketMessage {
  type: string;
  connected: boolean;
  device_address?: string;
  device_name?: string;
}

export type PanelMode = 'clock' | 'rhythm' | 'diy';
