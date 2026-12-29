export const setProjectionMode: (mode: number) => void;
export const setStereoMode: (mode: number) => void;
export const setSwapEyes: (swap: boolean) => void;
export const setView: (yawDeg: number, pitchDeg: number, fovDeg: number) => void;
export const pan: (deltaYawDeg: number, deltaPitchDeg: number) => void;
export const resetView: () => void;
export const getVideoSurfaceId: () => string;
export const renderFrame: () => void;
