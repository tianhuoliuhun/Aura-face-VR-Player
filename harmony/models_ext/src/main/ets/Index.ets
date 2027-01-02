export interface ExtModelPackMeta {
  id: string;
  label: string;
  version: string;
}

export const EXT_MODELS_MODULE_VERSION = '1.0.0';

/**
 * Placeholder entry for future on-demand offline translation / extra ASR packs
 * delivered via Huawei AppGallery HSP (deliveryWithInstall: false).
 */
export function getExtModelsInfo(): string {
  return `models_ext v${EXT_MODELS_MODULE_VERSION} ready`;
}
