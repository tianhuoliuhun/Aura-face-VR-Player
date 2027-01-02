export type ProjectionMode = '2D' | 'VR360' | 'VR180' | 'EAC' | 'Fisheye';
export type StereoMode = 'MONO' | 'SBS' | 'TAB';
export type InspectorTab = 'projection' | 'subtitle' | 'enhance' | 'transport';
export type SubtitleDisplayMode = 'bilingual' | 'translated' | 'original';

export interface DetectedVrFormat {
  projection: ProjectionMode;
  stereo: StereoMode;
  fisheyeFovDeg?: number;
  reason?: string;
}

// Ported from Android ProjectionAutoDetector.kt (single source of truth)
export const EQUIRECT_ASPECT_MIN = 1.95;
export const EQUIRECT_ASPECT_MAX = 2.05;
export const SBS_360_ASPECT_MIN = 3.90;
export const SBS_360_ASPECT_MAX = 4.10;
export const TAB_PANO_ASPECT_MIN = 0.95;
export const TAB_PANO_ASPECT_MAX = 1.05;
export const SBS_PLANAR_ASPECT_MIN = 3.20;
export const SBS_PLANAR_ASPECT_MAX = 3.70;
export const TAB_PANO_MIN_SIDE = 1024;

export function detectProjectionFromSize(width: number, height: number, mediaName?: string): DetectedVrFormat | undefined {
  if (width <= 0 || height <= 0) {
    return undefined;
  }
  const byName = mediaName ? autoDetectVrFromName(mediaName) : undefined;
  // Explicit projection tags in filename (VR180 / VR360 / EAC / Fisheye) always win
  if (byName && byName.projection !== '2D') {
    return byName;
  }
  const aspect = width / height;
  if (aspect >= SBS_360_ASPECT_MIN && aspect <= SBS_360_ASPECT_MAX) {
    return { projection: 'VR360', stereo: 'SBS', reason: '4:1 SBS 360°' };
  }
  if (aspect >= TAB_PANO_ASPECT_MIN && aspect <= TAB_PANO_ASPECT_MAX && Math.min(width, height) >= TAB_PANO_MIN_SIDE) {
    return { projection: 'VR360', stereo: 'TAB', reason: '1:1 TAB 360°' };
  }
  if (aspect >= EQUIRECT_ASPECT_MIN && aspect <= EQUIRECT_ASPECT_MAX) {
    return { projection: 'VR360', stereo: byName && byName.stereo !== 'MONO' ? byName.stereo : 'MONO', reason: '2:1 360°' };
  }
  if ((aspect >= SBS_PLANAR_ASPECT_MIN && aspect <= SBS_PLANAR_ASPECT_MAX) || (byName && byName.stereo === 'SBS')) {
    return { projection: '2D', stereo: 'SBS', reason: 'Full-SBS 3D' };
  }
  if (byName && byName.stereo === 'TAB') {
    return { projection: '2D', stereo: 'TAB', reason: 'TAB 3D' };
  }
  return { projection: '2D', stereo: 'MONO', reason: '2D' };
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

function toHalfWidth(s: string): string {
  let out = '';
  for (let i = 0; i < s.length; i++) {
    const c = s.charCodeAt(i);
    if (c === 0x3000) {
      out += ' ';
    } else if (c >= 0xFF01 && c <= 0xFF5E) {
      out += String.fromCharCode(c - 0xFEE0);
    } else {
      out += s[i];
    }
  }
  return out;
}

export function autoDetectVrFromName(nameOrUrl: string): DetectedVrFormat {
  const s = toHalfWidth(nameOrUrl).toLowerCase();
  let stereo: StereoMode = 'MONO';
  if (/(^|[^a-z])(sbs|lr|3dh|hsbs|side[-_ ]?by[-_ ]?side)([^a-z]|$)/.test(s)
    || s.includes('サイドバイサイド') || s.includes('左右') || s.includes('並列')) {
    stereo = 'SBS';
  } else if (/(^|[^a-z])(tab|ou|tb|3dv|htab|top[-_ ]?bottom)([^a-z]|$)/.test(s)
    || s.includes('上下') || s.includes('天地')) {
    stereo = 'TAB';
  }

  // Japanese VR common fisheye FOVs (MKX200 / VR190 / VR220 / RF52 / 魚眼)
  let fisheyeFovDeg: number | undefined = undefined;
  if (/mkx\s*220|vr\s*220|220\s*°|220deg|fisheye\s*220/.test(s)) {
    fisheyeFovDeg = 220;
  } else if (/mkx\s*200|vr\s*200|200\s*°|200deg|fisheye\s*200/.test(s)) {
    fisheyeFovDeg = 200;
  } else if (/vr\s*190|190\s*°|190deg|fisheye\s*190/.test(s)) {
    fisheyeFovDeg = 190;
  } else if (/fisheye|fish[-_ ]?eye|魚眼|mkx|rf\s*52|canon\s*rf|dual[-_ ]?fisheye/.test(s)) {
    fisheyeFovDeg = 200;
  }

  let projection: ProjectionMode = '2D';
  if (fisheyeFovDeg !== undefined) {
    projection = 'Fisheye';
  } else if (/vr\s*180|180\s*°|180\s*度|180\s*x\s*180|180_sbs|180sbs|_180_|180deg|qoocam|zcam|k1[-_ ]?pro|dome|半球|半ドーム/.test(s)) {
    projection = 'VR180';
  } else if (/vr\s*360|360\s*°|360\s*度|360\s*x\s*180|_360_|360deg|equirect|equirectangular|正距円筒|天球|insta360|spherical/.test(s)) {
    projection = 'VR360';
  } else if (/\beac\b|cubemap|cube[-_ ]?map|キューブ/.test(s)) {
    projection = 'EAC';
  }
  // Note: SBS/TAB alone (without VR180/360 keyword) maps to planar 2D + SBS/TAB,
  // matching Android ProjectionAutoDetector.kt (avoids forcing flat 3D movies into VR180).
  const result: DetectedVrFormat = { projection, stereo, fisheyeFovDeg };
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
