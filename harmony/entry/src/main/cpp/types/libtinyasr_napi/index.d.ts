export const getVersion: () => number;
export const isLoaded: () => boolean;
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
