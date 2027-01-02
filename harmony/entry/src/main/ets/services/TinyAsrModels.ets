import { common, application } from '@kit.AbilityKit';
import { fileIo as fs } from '@kit.CoreFileKit';
import tinyAsr from 'libtinyasr_napi.so';
import { EXT_MODELS_MODULE } from './OnDemandModels';

export interface AsrPackInfo {
  id: string;
  label: string;
  gzName: string;
  sizeLabel: string;
}

export const ASR_PACKS: AsrPackInfo[] = [
  { id: 'zh', label: '中文', gzName: 'zh.tzf.gz', sizeLabel: '36M' },
  { id: 'ja', label: '日语', gzName: 'ja.tzf.gz', sizeLabel: '37M' },
  { id: 'ko', label: '韩语', gzName: 'ko.tzf.gz', sizeLabel: '36M' },
  { id: 'yue', label: '粤语', gzName: 'yue.tzf.gz', sizeLabel: '38M' },
  { id: 'en-es-it-pt', label: '英/西', gzName: 'en-es-it-pt.tzf.gz', sizeLabel: '31M' },
  { id: 'en-ru-uk', label: '俄/乌', gzName: 'en-ru-uk.tzf.gz', sizeLabel: '32M' },
  { id: 'fr-de', label: '法/德', gzName: 'fr-de.tzf.gz', sizeLabel: '31M' },
  { id: 'vi', label: '越南', gzName: 'vi.tzf.gz', sizeLabel: '35M' }
];

/**
 * Manages TinyASR language packs.
 * All model weights (zh, ja, ... plus silero_vad and tinylid) are packaged in the
 * `models_ext` on-demand HSP and delivered via Huawei AppGallery. On first use of a
 * pack, the HSP is fetched through AppGalleryKit and required rawfiles are extracted
 * into app filesDir; no third-party download server is used.
 */
export class TinyAsrModelManager {
  readonly modelsDir: string;

  constructor(filesDir: string) {
    this.modelsDir = `${filesDir}/tinyasr_models`;
    try {
      if (!fs.accessSync(this.modelsDir)) {
        fs.mkdirSync(this.modelsDir);
      }
    } catch {
      try {
        fs.mkdirSync(this.modelsDir);
      } catch {
        // Already exists
      }
    }
  }

  isPackReady(packId: string): boolean {
    try {
      return fs.accessSync(`${this.modelsDir}/${packId}.tzf`);
    } catch {
      return false;
    }
  }

  isVadReady(): boolean {
    const vadPath = `${this.modelsDir}/silero_vad.onnx`;
    try {
      const st = fs.statSync(vadPath);
      if (st.size < 1000000) {
        return false;
      }
      // Validate ONNX protobuf magic byte (0x08) to reject corrupted files
      const f = fs.openSync(vadPath, fs.OpenMode.READ_ONLY);
      const buf = new ArrayBuffer(1);
      fs.readSync(f.fd, buf);
      fs.closeSync(f);
      return new Uint8Array(buf)[0] === 0x08;
    } catch {
      return false;
    }
  }

  isLidReady(): boolean {
    try {
      return fs.accessSync(`${this.modelsDir}/tinylid.bin`);
    } catch {
      return false;
    }
  }

  isAsrPackUsable(packId: string): boolean {
    return this.isPackReady(packId) && this.isVadReady() && this.isLidReady();
  }

  private static async delay(ms: number): Promise<void> {
    await new Promise<void>((resolve) => {
      setTimeout(() => resolve(), ms);
    });
  }

  /**
   * Extracts silero_vad, tinylid and the requested language pack from the installed
   * `models_ext` HSP rawfile into filesDir. Caller must ensure the HSP is installed first.
   */
  async installPackFromModule(
    context: common.UIAbilityContext,
    pack: AsrPackInfo,
    onProgress: (pct: number, text: string) => void
  ): Promise<boolean> {
    let moduleCtx: common.Context | undefined;
    for (let attempt = 0; attempt < 3; attempt++) {
      try {
        moduleCtx = await application.createModuleContext(context, EXT_MODELS_MODULE);
        break;
      } catch {
        if (attempt < 2) {
          await TinyAsrModelManager.delay(300);
        }
      }
    }
    if (!moduleCtx) {
      onProgress(0, '扩展模型包尚未就绪');
      return false;
    }
    const rm = moduleCtx.resourceManager;
    const tasks: Array<[string, string, () => boolean, string]> = [
      ['silero_vad.onnx.gz', 'silero_vad.onnx', () => this.isVadReady(), '正在准备语音活动检测模型…'],
      ['tinylid.bin.gz', 'tinylid.bin', () => this.isLidReady(), '正在准备自动语种模型…'],
      [pack.gzName, `${pack.id}.tzf`, () => this.isPackReady(pack.id), `正在解压 ${pack.label} 模型…`]
    ];
    const total = tasks.length;
    for (let i = 0; i < total; i++) {
      const srcName = tasks[i][0];
      const outName = tasks[i][1];
      const checkReady = tasks[i][2];
      const label = tasks[i][3];
      if (checkReady()) {
        onProgress(Math.floor(((i + 1) * 100) / total), label);
        continue;
      }
      onProgress(Math.floor((i * 100) / total), label);
      const gzDst = `${this.modelsDir}/${outName}.gz`;
      const finalDst = `${this.modelsDir}/${outName}`;
      try {
        const rawBytes = await rm.getRawFileContent(`tinyasr/${srcName}`);
        const tmpFile = fs.openSync(gzDst, fs.OpenMode.CREATE | fs.OpenMode.READ_WRITE | fs.OpenMode.TRUNC);
        fs.writeSync(tmpFile.fd, rawBytes.buffer as ArrayBuffer);
        fs.closeSync(tmpFile);
        const ok = tinyAsr.gunzipFile(gzDst, finalDst);
        try {
          fs.unlinkSync(gzDst);
        } catch {
          // Ignore cleanup error
        }
        if (!ok) {
          try {
            fs.unlinkSync(finalDst);
          } catch {
            // Ignore
          }
          onProgress(0, `${pack.label} 模型解压失败`);
          return false;
        }
        if (outName === 'silero_vad.onnx' && !this.isVadReady()) {
          onProgress(0, 'silero_vad.onnx 校验失败');
          return false;
        }
      } catch {
        try {
          fs.unlinkSync(gzDst);
        } catch {
          // Ignore
        }
        onProgress(0, `${pack.label} 模型解压失败`);
        return false;
      }
    }
    const ready = this.isPackReady(pack.id) && this.isVadReady() && this.isLidReady();
    onProgress(100, ready ? `${pack.label} 已就绪` : `${pack.label} 模型校验失败`);
    return ready;
  }
}
