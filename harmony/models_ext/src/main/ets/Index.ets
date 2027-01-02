export interface ExtModelPackMeta {
  id: string;
  label: string;
  version: string;
}

export const EXT_MODELS_MODULE_VERSION = '1.0.0';

/**
 * Entry for the `models_ext` on-demand HSP delivered via Huawei AppGallery
 * (`deliveryWithInstall: false`). Contains all TinyASR language packs under
 * `resources/rawfile/tinyasr/`: zh, ja, ko, yue, en-es-it-pt, en-ru-uk, fr-de,
 * vi, silero_vad.onnx.gz and tinylid.bin.gz.
 */
export function getExtModelsInfo(): string {
  return `models_ext v${EXT_MODELS_MODULE_VERSION} ready`;
}
