import { http } from '@kit.NetworkKit';
import { fileIo as fs } from '@kit.CoreFileKit';
import { resourceManager } from '@kit.LocalizationKit';
import tinyAsr from 'libtinyasr_napi.so';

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

// Primary: project GitHub Release (verified 200 OK). Fallback: hf-mirror (currently returns 401 on upstream).
const PRIMARY_BASE = 'https://github.com/tianhuoliuhun/Aura-face-VR-Player/releases/download/tinyasr-models-v1/';
const MIRROR_BASE = 'https://hf-mirror.com/dkaraush/tinyasr/resolve/main/';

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
      // Validate ONNX protobuf magic byte (0x08) to reject corrupted/redirect downloads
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

  /**
   * Extracts bundled rawfile/tinyasr/*.gz models (silero_vad, tinylid, zh, ja)
   * into filesDir/tinyasr_models/ on first launch so offline ASR works out of the box.
   */
  async installBundledModels(rm: resourceManager.ResourceManager): Promise<boolean> {
    let anyInstalled = false;
    const entries: Array<[string, string, () => boolean]> = [
      ['tinyasr/silero_vad.onnx.gz', 'silero_vad.onnx', () => this.isVadReady()],
      ['tinyasr/tinylid.bin.gz', 'tinylid.bin', () => this.isLidReady()],
      ['tinyasr/zh.tzf.gz', 'zh.tzf', () => this.isPackReady('zh')],
      ['tinyasr/ja.tzf.gz', 'ja.tzf', () => this.isPackReady('ja')]
    ];
    for (let i = 0; i < entries.length; i++) {
      const rawPath = entries[i][0];
      const outName = entries[i][1];
      const checkReady = entries[i][2];
      if (checkReady()) {
        continue;
      }
      const gzDst = `${this.modelsDir}/${outName}.gz`;
      const finalDst = `${this.modelsDir}/${outName}`;
      try {
        const rawBytes = await rm.getRawFileContent(rawPath);
        const f = fs.openSync(gzDst, fs.OpenMode.CREATE | fs.OpenMode.READ_WRITE | fs.OpenMode.TRUNC);
        fs.writeSync(f.fd, rawBytes.buffer as ArrayBuffer);
        fs.closeSync(f);
        const ok = tinyAsr.gunzipFile(gzDst, finalDst);
        try { fs.unlinkSync(gzDst); } catch {}
        if (ok) {
          anyInstalled = true;
        }
      } catch {
        try { fs.unlinkSync(gzDst); } catch {}
      }
    }
    return anyInstalled;
  }

  async downloadPack(pack: AsrPackInfo, onProgress: (pct: number, text: string) => void): Promise<boolean> {
    if (!this.isVadReady()) {
      const vadGz = `${this.modelsDir}/silero_vad.onnx.gz`;
      const vadDst = `${this.modelsDir}/silero_vad.onnx`;
      onProgress(5, '正在下载 silero_vad.onnx.gz…');
      const vadOk = await this.downloadWithFallback('silero_vad.onnx.gz', vadGz, (p) => {
        onProgress(Math.floor(p * 0.15), `silero_vad ${p}%`);
      });
      if (!vadOk) {
        onProgress(0, 'silero_vad.onnx.gz 下载失败');
        return false;
      }
      onProgress(15, '正在解压 silero_vad.onnx…');
      let unzVad = false;
      try {
        unzVad = tinyAsr.gunzipFile(vadGz, vadDst);
      } catch {
        unzVad = false;
      }
      try { fs.unlinkSync(vadGz); } catch {}
      if (!unzVad || !this.isVadReady()) {
        onProgress(0, 'silero_vad.onnx 解压或校验失败');
        return false;
      }
    }

    if (!this.isLidReady()) {
      const lidGz = `${this.modelsDir}/tinylid.bin.gz`;
      const lidDst = `${this.modelsDir}/tinylid.bin`;
      onProgress(16, '正在下载 tinylid 自动语种模型…');
      if (await this.downloadWithFallback('tinylid.bin.gz', lidGz, (p) => {
        onProgress(16 + Math.floor(p * 0.1), `tinylid ${p}%`);
      })) {
        try {
          tinyAsr.gunzipFile(lidGz, lidDst);
        } catch {
          // Optional
        }
        try {
          fs.unlinkSync(lidGz);
        } catch {
          // Ignore
        }
      }
    }

    if (this.isPackReady(pack.id)) {
      onProgress(100, `${pack.label} 已就绪`);
      return true;
    }

    const gzPath = `${this.modelsDir}/${pack.gzName}`;
    const dstPath = `${this.modelsDir}/${pack.id}.tzf`;
    onProgress(20, `正在下载 ${pack.label} 语言包…`);
    const dlOk = await this.downloadWithFallback(pack.gzName, gzPath, (p) => {
      onProgress(20 + Math.floor(p * 0.7), `${pack.label} ${p}%`);
    });
    if (!dlOk) {
      onProgress(0, `${pack.label} 下载失败`);
      return false;
    }

    onProgress(92, `正在解压 ${pack.label}…`);
    let unzOk = false;
    try {
      unzOk = tinyAsr.gunzipFile(gzPath, dstPath);
    } catch {
      unzOk = false;
    }
    try {
      fs.unlinkSync(gzPath);
    } catch {
      // Ignore cleanup
    }
    if (unzOk) {
      onProgress(100, `${pack.label} 已就绪`);
    } else {
      onProgress(0, `${pack.label} 解压失败`);
    }
    return unzOk;
  }

  private async downloadWithFallback(fileName: string, destPath: string, onPct: (pct: number) => void): Promise<boolean> {
    if (await this.downloadSingle(`${PRIMARY_BASE}${fileName}`, destPath, onPct)) {
      return true;
    }
    return await this.downloadSingle(`${MIRROR_BASE}${fileName}`, destPath, onPct);
  }

  private async downloadSingle(url: string, destPath: string, onPct: (pct: number) => void): Promise<boolean> {
    const req = http.createHttp();
    let file: fs.File | undefined;
    try {
      const tmpPath = `${destPath}.tmp`;
      file = fs.openSync(tmpPath, fs.OpenMode.CREATE | fs.OpenMode.READ_WRITE | fs.OpenMode.TRUNC);
      let written = 0;
      let total = 0;
      let httpStatus = 200;
      req.on('headersReceive', (headers: Object) => {
        const map = headers as Record<string, string>;
        const cl = map['content-length'] || map['Content-Length'];
        if (cl) {
          total = parseInt(cl, 10) || 0;
        }
        const st = map[':status'] || map['status'];
        if (st) {
          httpStatus = parseInt(st, 10) || 200;
        }
      });
      req.on('dataReceive', (chunk: ArrayBuffer) => {
        // Ignore intermediate 3xx redirect bodies (prevents corrupting binary model headers)
        if (httpStatus >= 300 && httpStatus < 400) {
          return;
        }
        if (file && chunk.byteLength > 0) {
          fs.writeSync(file.fd, chunk);
          written += chunk.byteLength;
          if (total > 0) {
            onPct(Math.min(100, Math.floor((written * 100) / total)));
          }
        }
      });
      const code = await req.requestInStream(url, {
        method: http.RequestMethod.GET,
        connectTimeout: 10000,
        readTimeout: 60000,
        header: { 'User-Agent': 'AuraLens-HarmonyOS/0.1' }
      });
      fs.closeSync(file);
      file = undefined;
      if (code >= 200 && code < 300 && written > 1024) {
        if (destPath.endsWith('.onnx')) {
          const check = fs.openSync(tmpPath, fs.OpenMode.READ_ONLY);
          const magic = new ArrayBuffer(1);
          fs.readSync(check.fd, magic);
          fs.closeSync(check);
          if (new Uint8Array(magic)[0] !== 0x08) {
            try { fs.unlinkSync(tmpPath); } catch {}
            return false;
          }
        }
        try { fs.renameSync(tmpPath, destPath); } catch {
          try { fs.unlinkSync(destPath); } catch {}
          fs.renameSync(tmpPath, destPath);
        }
        return true;
      }
      try { fs.unlinkSync(tmpPath); } catch {}
      return false;
    } catch {
      return false;
    } finally {
      if (file) {
        try {
          fs.closeSync(file);
        } catch {
          // Ignore
        }
      }
      req.destroy();
    }
  }
}
