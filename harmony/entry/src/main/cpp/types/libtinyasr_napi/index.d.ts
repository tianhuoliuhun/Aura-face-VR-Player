export const getVersion: () => number;
export const isLoaded: () => boolean;
export const gunzipFile: (gzPath: string, dstPath: string) => boolean;
export const startAudioAsr: (
  mediaUri: string,
  modelsDir: string,
  preferredLang: string,
  autoRoute?: boolean,
  startPosMs?: number
) => boolean;
export const stopAudioAsr: () => void;
export const updatePositionMs: (posMs: number) => void;
export const getCurrentSubtitle: () => string;
export const getUpcomingSubtitles: (posMs: number, limit?: number) => string[];
export const getAsrStatus: () => string;
export const getCueCount: () => number;
export const loadModel: (tzfPath: string, vadPath: string, threads?: number) => boolean;
export const freeModel: () => void;
export const createSession: (lang: string, beam?: number) => boolean;
export const pushPcm: (pcm: Float32Array) => string;
export const finishSession: () => string;
export const freeSession: () => void;
export const detectLanguage: (
  lidPath: string,
  vadPath: string,
  pcm: Float32Array,
  candidates: string,
  threads?: number
) => string;
