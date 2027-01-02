import { common, application } from '@kit.AbilityKit';
import { fileIo as fs } from '@kit.CoreFileKit';
import llmNative from 'libllm_napi.so';
import { EXT_LLM_MODULE } from './OnDemandModels';

export const LLM_MODEL_FILE = 'Index-Translate-omni-2B.Q4_K_M.gguf';
export const LLM_MODEL_RAW_PATH = 'llm/Index-Translate-omni-2B.Q4_K_M.gguf';
export const LLM_MODEL_EXPECTED_BYTES = 1560461056;
export const LLM_MIN_VALID_BYTES = 1500000000;
export const LLM_CONTEXT_SIZE = 1024;

export type LlmProgressCallback = (progress: number, status: string) => void;

export class LocalLlmService {
  private static delay(ms: number): Promise<void> {
    return new Promise<void>((resolve) => {
      setTimeout(() => resolve(), ms);
    });
  }

  static modelDir(filesDir: string): string {
    return `${filesDir}/llm`;
  }

  static modelPath(filesDir: string): string {
    return `${LocalLlmService.modelDir(filesDir)}/${LLM_MODEL_FILE}`;
  }

  static isNativeAvailable(): boolean {
    try {
      return llmNative.getVersion() > 0;
    } catch {
      return false;
    }
  }

  static isLoaded(): boolean {
    try {
      return llmNative.isLoaded();
    } catch {
      return false;
    }
  }

  static isModelFileReady(filesDir: string): boolean {
    const p = LocalLlmService.modelPath(filesDir);
    try {
      const st = fs.statSync(p);
      if (st.size < LLM_MIN_VALID_BYTES) {
        return false;
      }
      if (Math.abs(st.size - LLM_MODEL_EXPECTED_BYTES) > 1048576) {
        return false;
      }
      const f = fs.openSync(p, fs.OpenMode.READ_ONLY);
      const buf = new ArrayBuffer(4);
      fs.readSync(f.fd, buf);
      fs.closeSync(f);
      const u = new Uint8Array(buf);
      return u[0] === 0x47 && u[1] === 0x47 && u[2] === 0x55 && u[3] === 0x46;
    } catch {
      return false;
    }
  }

  /**
   * Copies the GGUF model out of the installed `llm_ext` HSP rawfile using raw-fd
   * chunked copy (avoids loading 1.5GB into JS memory), then validates GGUF magic.
   */
  static async extractModelFromHsp(
    context: common.UIAbilityContext,
    onProgress?: LlmProgressCallback
  ): Promise<boolean> {
    const filesDir = context.filesDir;
    if (LocalLlmService.isModelFileReady(filesDir)) {
      if (onProgress) {
        onProgress(100, '本地翻译模型已就绪');
      }
      return true;
    }
    const dir = LocalLlmService.modelDir(filesDir);
    try {
      if (!fs.accessSync(dir)) {
        fs.mkdirSync(dir);
      }
    } catch {
      try {
        fs.mkdirSync(dir);
      } catch {
        // Already exists
      }
    }
    const dst = LocalLlmService.modelPath(filesDir);
    const tmp = `${dst}.tmp`;
    let moduleCtx: common.Context | undefined;
    for (let attempt = 0; attempt < 3; attempt++) {
      try {
        moduleCtx = await application.createModuleContext(context, EXT_LLM_MODULE);
        break;
      } catch {
        if (attempt < 2) {
          await LocalLlmService.delay(300);
        }
      }
    }
    if (!moduleCtx) {
      return false;
    }
    try {
      const rm = moduleCtx.resourceManager;
      if (onProgress) {
        onProgress(5, '正在读取本地翻译模型文件…');
      }
      const desc = await rm.getRawFd(LLM_MODEL_RAW_PATH);
      try {
        if (desc.length < LLM_MIN_VALID_BYTES) {
          return false;
        }
        if (onProgress) {
          onProgress(15, '正在解压本地翻译模型（约 1.5 GB）…');
        }
        const copied = await llmNative.copyRawFile(desc.fd, desc.offset, desc.length, tmp);
        if (!copied) {
          try {
            fs.unlinkSync(tmp);
          } catch {
            // Ignore
          }
          return false;
        }
      } finally {
        try {
          await rm.closeRawFd(LLM_MODEL_RAW_PATH);
        } catch {
          // Ignore
        }
      }
      try {
        const st = fs.statSync(tmp);
        if (Math.abs(st.size - LLM_MODEL_EXPECTED_BYTES) > 1048576) {
          try {
            fs.unlinkSync(tmp);
          } catch {
            // Ignore
          }
          return false;
        }
        const f = fs.openSync(tmp, fs.OpenMode.READ_ONLY);
        const buf = new ArrayBuffer(4);
        fs.readSync(f.fd, buf);
        fs.closeSync(f);
        const u = new Uint8Array(buf);
        if (!(u[0] === 0x47 && u[1] === 0x47 && u[2] === 0x55 && u[3] === 0x46)) {
          try {
            fs.unlinkSync(tmp);
          } catch {
            // Ignore
          }
          return false;
        }
        if (fs.accessSync(dst)) {
          fs.unlinkSync(dst);
        }
        fs.renameSync(tmp, dst);
      } catch {
        try {
          fs.unlinkSync(tmp);
        } catch {
          // Ignore
        }
        return false;
      }
      if (onProgress) {
        onProgress(100, '本地翻译模型解压完成');
      }
      return LocalLlmService.isModelFileReady(filesDir);
    } catch {
      try {
        fs.unlinkSync(tmp);
      } catch {
        // Ignore
      }
      return false;
    }
  }

  static async initModel(filesDir: string): Promise<boolean> {
    if (LocalLlmService.isLoaded()) {
      return true;
    }
    if (!LocalLlmService.isModelFileReady(filesDir)) {
      return false;
    }
    try {
      return await llmNative.initAsync(LocalLlmService.modelPath(filesDir), LLM_CONTEXT_SIZE, 0);
    } catch {
      return false;
    }
  }

  static async complete(chatmlPrompt: string, maxTokens: number = 128): Promise<string> {
    try {
      return await llmNative.completeAsync(chatmlPrompt, maxTokens);
    } catch {
      return '';
    }
  }

  static freeModel(): void {
    try {
      llmNative.freeModel();
    } catch {
      // Ignore
    }
  }
}
