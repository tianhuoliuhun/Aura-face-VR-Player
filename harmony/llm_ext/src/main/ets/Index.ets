export const LLM_EXT_MODULE_VERSION = '1.0.0';
export const LLM_MODEL_ID = 'index-translate-omni-2b-q4km';
export const LLM_MODEL_FILE = 'Index-Translate-omni-2B.Q4_K_M.gguf';
export const LLM_MODEL_SIZE_BYTES = 1560461056;

/**
 * Entry for the `llm_ext` on-demand HSP delivered via Huawei AppGallery
 * (`deliveryWithInstall: false`). Contains the local translation model
 * `resources/rawfile/llm/Index-Translate-omni-2B.Q4_K_M.gguf`
 * (bilibili Index-Translate Omni 2B, Apache-2.0).
 */
export function getLlmExtInfo(): string {
  return `llm_ext v${LLM_EXT_MODULE_VERSION} (${LLM_MODEL_ID})`;
}
