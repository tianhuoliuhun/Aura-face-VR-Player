export type ProjectionMode = '2D' | 'VR360' | 'VR180' | 'EAC' | 'Fisheye';
export type StereoMode = 'MONO' | 'SBS' | 'TAB';
export type InspectorTab = 'projection' | 'subtitle' | 'enhance' | 'transport';
export type SubtitleDisplayMode = 'bilingual' | 'translated' | 'original';

export interface DetectedVrFormat {
  projection: ProjectionMode;
  stereo: StereoMode;
}

export interface RecentMediaItem {
  title: string;
  url: string;
  projection: ProjectionMode;
  stereo: StereoMode;
}

export interface PlaybackPayload {
  url: string;
  title?: string;
  referer?: string;
  cookie?: string;
  userAgent?: string;
}

export const DESKTOP_UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';

// Synced 1:1 with Android UiThemes[0] (Material 3 Violet)
export const ACCENT_COLOR = '#D0BCFF';
export const ACCENT_ON_COLOR = '#381E72';
export const BG_DARK = '#1C1B1F';
export const GLASS_BG = 'rgba(43, 41, 48, 0.92)';
export const GLASS_BORDER = 'rgba(255, 255, 255, 0.16)';
export const TEXT_LIGHT = '#E6E1E5';
export const TEXT_SOFT = '#9095A6';

export function autoDetectVrFromName(nameOrUrl: string): DetectedVrFormat {
  const s = nameOrUrl.toLowerCase();
  let stereo: StereoMode = 'MONO';
  if (/(^|[^a-z])(sbs|lr|3dh|hsbs)([^a-z]|$)/.test(s)) {
    stereo = 'SBS';
  } else if (/(^|[^a-z])(tab|ou|tb|3dv|htab)([^a-z]|$)/.test(s)) {
    stereo = 'TAB';
  }

  let projection: ProjectionMode = '2D';
  if (/vr180|180x180|_180_|180deg/.test(s)) {
    projection = 'VR180';
  } else if (/vr360|360x180|_360_|360deg|equirect/.test(s)) {
    projection = 'VR360';
  } else if (/\beac\b|cubemap/.test(s)) {
    projection = 'EAC';
  } else if (/fisheye|mkx200|vr190/.test(s)) {
    projection = 'Fisheye';
  } else if (stereo !== 'MONO') {
    projection = 'VR180';
  }
  const result: DetectedVrFormat = { projection, stereo };
  return result;
}

export function formatTimeMs(ms: number): string {
  const totalSec = Math.max(0, Math.floor(ms / 1000));
  const h = Math.floor(totalSec / 3600);
  const m = Math.floor((totalSec % 3600) / 60);
  const s = totalSec % 60;
  const pad = (n: number): string => (n < 10 ? `0${n}` : `${n}`);
  return h > 0 ? `${h}:${pad(m)}:${pad(s)}` : `${pad(m)}:${pad(s)}`;
}

export function extractTitleFromUrl(url: string): string {
  const clean = url.split('?')[0].split('#')[0];
  const parts = clean.split('/').filter((p) => p.length > 0);
  const last = parts.length > 0 ? parts[parts.length - 1] : url;
  try {
    return decodeURIComponent(last).slice(0, 64);
  } catch {
    return last.slice(0, 64);
  }
}
