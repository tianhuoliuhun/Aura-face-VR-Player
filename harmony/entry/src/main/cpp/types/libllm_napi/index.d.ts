export const getVersion: () => number;
export const isLoaded: () => boolean;
export const initAsync: (modelPath: string, nCtx?: number, nThreads?: number) => Promise<boolean>;
export const completeAsync: (prompt: string, maxTokens?: number) => Promise<string>;
export const freeModel: () => void;
export const copyRawFile: (
  srcFd: number,
  offset: number,
  length: number,
  destPath: string
) => Promise<boolean>;
