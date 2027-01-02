import { media } from '@kit.MediaKit';
import { photoAccessHelper } from '@kit.MediaLibraryKit';
import { fileIo as fs, picker } from '@kit.CoreFileKit';
import { image } from '@kit.ImageKit';
import vrRender from 'libvr_render.so';
import tinyAsr from 'libtinyasr_napi.so';
import {
  ACCENT_COLOR,
  ACCENT_ON_COLOR,
  BG_DARK,
  GLASS_BG,
  GLASS_BORDER,
  TEXT_LIGHT,
  TEXT_SOFT,
  InspectorTab,
  ProjectionMode,
  RecentMediaItem,
  StereoMode,
  SubtitleDisplayMode,
  autoDetectVrFromName,
  detectProjectionFromSize,
  extractTitleFromUrl,
  formatTimeMs
} from '../model/PlayerModels';
import { SubtitleTranslator } from '../services/SubtitleTranslator';
import { EXT_LLM_MODULE, EXT_MODELS_MODULE, OnDemandModelsService } from '../services/OnDemandModels';
import { LocalLlmService } from '../services/LocalLlmService';
import { ASR_PACKS, AsrPackInfo, TinyAsrModelManager } from '../services/TinyAsrModels';
import { SubtitleCue, findCueAt, findUpcomingCues, parseExternalSubtitle } from '../services/ExternalSubtitle';
import { common } from '@kit.AbilityKit';
import { window, display } from '@kit.ArkUI';
import { deviceInfo } from '@kit.BasicServicesKit';
import { preferences } from '@kit.ArkData';
import { sensor } from '@kit.SensorServiceKit';
import { resourceManager } from '@kit.LocalizationKit';
import { KeyCode } from '@kit.InputKit';

@Entry
@Component
struct Index {
  private pathStack: NavPathStack = new NavPathStack();
  private xComponentController: XComponentController = new XComponentController();
  private directXComponentController: XComponentController = new XComponentController();
  private surfaceId: string = '';
  private directSurfaceId: string = '';
  private avPlayer?: media.AVPlayer;
  private openFile?: fs.File;
  private translator: SubtitleTranslator = new SubtitleTranslator();
  private hideTimer: number = -1;

  @State hasMedia: boolean = false;
  @State sourceTitle: string = '';
  @State isPlaying: boolean = false;
  @State positionMs: number = 0;
  @State durationMs: number = 0;
  @State videoAspect: number = 0;
  @State stageW: number = 0;
  @State stageH: number = 0;
  private projectionUserAdjusted: boolean = false;
  private autoDetectedForCurrent: boolean = false;
  private autoOrientedForCurrent: boolean = false;
  @State volume: number = 0.85;
  @State projectionMode: ProjectionMode = '2D';
  @State stereoMode: StereoMode = 'MONO';
  @State swapEyes: boolean = false;
  @State fov: number = 90;
  @State fisheyeFovDeg: number = 180;
  @State mirrorH: boolean = false;
  @State audioMirror: boolean = false;
  @State splitScreenVr: boolean = false;
  @State ipdOffset: number = 0.0;
  @State lensDistortion: boolean = false;
  @State gyroInverted: boolean = false;
  @State glassLevel: number = 0; // 0=跟随系统, 1=超薄, 2=常规, 3=加厚, 4=关闭
  @State lock60Fps: boolean = false; // 默认跑满刷新率，可选锁定 60fps
  @State aiSubEnabled: boolean = false;
  @State autoAsrEnabled: boolean = false;
  @State autoLangDetect: boolean = true;
  @State subFontSize: number = 18;
  @State subTextColor: string = '#FFFFFF';
  @State subTransColor: string = ACCENT_COLOR;
  @State subBgAlpha: number = 0.58;
  @State subTopPct: number = 70;
  @State subBold: boolean = false;
  @State hideSubPunctuation: boolean = true;
  @State llmHspInstalled: boolean = false;
  @State llmModelReady: boolean = false;
  @State llmLoaded: boolean = false;
  @State llmBusy: boolean = false;
  @State llmProgress: number = 0;
  @State llmStatus: string = '';
  @State translateTargetLang: string = 'zh-CN';
  @State autoTranslateEnabled: boolean = false;
  @State isTranslating: boolean = false;
  private llmAutoRequested: boolean = false;
  @State tinyAsrVersion: number = 0;
  @State asrPack: string = 'zh';
  @State asrStatus: string = '空闲';
  @State asrCueCount: number = 0;
  @State dlProgress: number = 0;
  @State dlText: string = '';
  @State dlBusy: boolean = false;
  @State readyPacksKey: number = 0;
  @State currentMediaUri: string = '';
  private modelMgr?: TinyAsrModelManager;
  private prefs?: preferences.Preferences;
  private resMgr?: resourceManager.ResourceManager;
  private lastSavedPosSec: number = -1;
  private resumeSeekDone: boolean = false;
  @State subDisplayMode: SubtitleDisplayMode = 'bilingual';
  @State currentSubtitle: string = '';
  @State currentTranslation: string = '';
  @State extSubName: string = '';
  @State extSubCueCount: number = 0;
  private extCues: SubtitleCue[] = [];
  @State gyroEnabled: boolean = false;
  private lastGyroTs: number = 0;
  private gyroActive: boolean = false;
  private gyroVelX: number = 0;
  private gyroVelY: number = 0;
  private screenRotation: number = 0;

  @State chromeVisible: boolean = true;
  @State isUiLocked: boolean = false;
  @State drawerOpen: boolean = false;
  @State activeTab: InspectorTab = 'projection';
  @State toastText: string = '';
  @State recentItems: RecentMediaItem[] = [];
  @StorageLink('pendingOpenUri') @Watch('onPendingOpenUri') pendingOpenUri: string = '';

  private onPendingOpenUri(): void {
    if (this.pendingOpenUri.length === 0) {
      return;
    }
    const uri = this.pendingOpenUri;
    this.pendingOpenUri = '';
    this.openMediaUrl(uri);
  }

  aboutToAppear(): void {
    this.updateClockText();
    this.clockTimer = setInterval(() => {
      this.updateClockText();
      if (this.hasMedia && this.isPlaying) {
        this.watchSec++;
      }
    }, 1000);
    if (this.pendingOpenUri.length > 0) {
      setTimeout(() => {
        this.onPendingOpenUri();
      }, 250);
    }
    try {
      this.tinyAsrVersion = tinyAsr.getVersion();
    } catch {
      this.tinyAsrVersion = 0;
    }
    try {
      const ctx = this.getUIContext().getHostContext() as common.UIAbilityContext;
      if (ctx) {
        this.resMgr = ctx.resourceManager;
      }
      if (ctx && ctx.filesDir) {
        this.modelMgr = new TinyAsrModelManager(ctx.filesDir);
        this.translator.initCache(ctx.filesDir);
      }
      if (ctx) {
        this.refreshLlmState(ctx);
      }
      if (ctx) {
        preferences.getPreferences(ctx, 'aura_lens_prefs').then((p) => {
          this.prefs = p;
          const fs = p.getSync('subFontSize', 18) as number;
          if (fs >= 12 && fs <= 32) { this.subFontSize = fs; }
          const dm = p.getSync('subDisplayMode', 'bilingual') as string;
          if (dm === 'bilingual' || dm === 'translated' || dm === 'original') {
            this.subDisplayMode = dm as SubtitleDisplayMode;
          }
          this.hideSubPunctuation = p.getSync('hideSubPunctuation', true) as boolean;
          const tl = p.getSync('translateTargetLang', 'zh-CN') as string;
          if (tl === 'zh-CN' || tl === 'zh-TW' || tl === 'en' || tl === 'ja' || tl === 'ko'
            || tl === 'fr' || tl === 'de' || tl === 'es' || tl === 'ru') {
            this.translateTargetLang = tl;
            this.translator.targetLang = tl;
          }
          if (p.hasSync('autoTranslateEnabled')) {
            this.autoTranslateEnabled = p.getSync('autoTranslateEnabled', false) as boolean;
          } else {
            this.autoTranslateEnabled = this.llmModelReady;
          }
          const sc = p.getSync('subTextColor', '#FFFFFF') as string;
          if (sc.startsWith('#')) { this.subTextColor = sc; }
          const tc = p.getSync('subTransColor', ACCENT_COLOR) as string;
          if (tc.startsWith('#')) { this.subTransColor = tc; }
          const ba = p.getSync('subBgAlpha', 0.58) as number;
          if (ba >= 0 && ba <= 1) { this.subBgAlpha = ba; }
          const tp = p.getSync('subTopPct', 70) as number;
          if (tp >= 40 && tp <= 84) { this.subTopPct = tp; }
          this.subBold = p.getSync('subBold', false) as boolean;
          this.floatingBallsEnabled = p.getSync('floatingBallsEnabled', true) as boolean;
          try {
            const onRaw = p.getSync('ballOnJson', '') as string;
            if (onRaw.length > 0) {
              const parsed = JSON.parse(onRaw) as boolean[];
              if (Array.isArray(parsed) && parsed.length === 8) { this.ballOn = parsed; }
            }
            const dxRaw = p.getSync('ballDxJson', '') as string;
            const dyRaw = p.getSync('ballDyJson', '') as string;
            if (dxRaw.length > 0 && dyRaw.length > 0) {
              const px = JSON.parse(dxRaw) as number[];
              const py = JSON.parse(dyRaw) as number[];
              if (Array.isArray(px) && px.length === 8 && Array.isArray(py) && py.length === 8) {
                this.ballDx = px;
                this.ballDy = py;
              }
            }
          } catch {
            // Ignore corrupt prefs
          }
          const ss = p.getSync('seekStepSec', 10) as number;
          if (ss === 5 || ss === 10 || ss === 15 || ss === 30) { this.seekStepSec = ss; }
          this.autoAsrEnabled = p.getSync('autoAsrEnabled', false) as boolean;
          this.autoLangDetect = p.getSync('autoLangDetect', true) as boolean;
          this.beautySmooth = Number(p.getSync('beautySmooth', 0));
          this.beautyWhiten = Number(p.getSync('beautyWhiten', 0));
          this.beautyRosy = Number(p.getSync('beautyRosy', 0));
          this.beautySharpen = Number(p.getSync('beautySharpen', 0));
          this.fisheyeFovDeg = Number(p.getSync('fisheyeFovDeg', 180));
          this.mirrorH = p.getSync('mirrorH', false) as boolean;
          this.audioMirror = p.getSync('audioMirror', false) as boolean;
          this.splitScreenVr = p.getSync('splitScreenVr', false) as boolean;
          this.ipdOffset = Number(p.getSync('ipdOffset', 0));
          this.lensDistortion = p.getSync('lensDistortion', false) as boolean;
          this.gyroInverted = p.getSync('gyroInverted', false) as boolean;
          const gl = Number(p.getSync('glassLevel', 0));
          if (gl >= 0 && gl <= 4) { this.glassLevel = Math.floor(gl); }
          this.lock60Fps = p.getSync('lock60Fps', false) as boolean;
          try { vrRender.setLock60Fps(this.lock60Fps); } catch {}
          this.syncBeauty();
          this.syncLensOptions();
          const accepted = p.getSync('privacyAccepted', false) as boolean;
          this.privacyAccepted = accepted;
          if (!accepted) {
            this.disclaimerOpen = true;
          }
        }).catch(() => {});
      }
    } catch {
      // Ignore in previewer
    }
  }

  private t(name: string, fallback: string): string {
    if (!this.resMgr) {
      return fallback;
    }
    try {
      const s = this.resMgr.getStringByNameSync(name);
      return (s && s.length > 0) ? s : fallback;
    } catch {
      return fallback;
    }
  }

  private savePref(key: string, val: preferences.ValueType): void {
    if (!this.prefs) { return; }
    try {
      this.prefs.putSync(key, val);
      this.prefs.flush().catch(() => {});
    } catch {
      // Ignore
    }
  }

  private resumeKeyForUri(uri: string): string {
    let h = 2166136261;
    for (let i = 0; i < uri.length; i++) {
      h ^= uri.charCodeAt(i);
      h = Math.imul(h, 16777619) >>> 0;
    }
    return `resume_${h.toString(16)}`;
  }

  private saveResumePosition(force: boolean = false): void {
    if (!this.prefs || this.currentMediaUri.length === 0 || this.durationMs <= 0) {
      return;
    }
    if (this.positionMs >= this.durationMs - 5000) {
      this.savePref(this.resumeKeyForUri(this.currentMediaUri), 0);
      this.lastSavedPosSec = -1;
      return;
    }
    if (this.positionMs < 3000) {
      return;
    }
    const sec = Math.floor(this.positionMs / 1000);
    if (!force && Math.abs(sec - this.lastSavedPosSec) < 5) {
      return;
    }
    this.lastSavedPosSec = sec;
    this.savePref(this.resumeKeyForUri(this.currentMediaUri), this.positionMs);
  }

  private getSavedResumePosition(uri: string): number {
    if (!this.prefs || uri.length === 0) {
      return 0;
    }
    try {
      return Number(this.prefs.getSync(this.resumeKeyForUri(uri), 0));
    } catch {
      return 0;
    }
  }

  private formatDisplaySubtitle(raw: string): string {
    if (!this.hideSubPunctuation || raw.length === 0) {
      return raw;
    }
    return raw
      .replace(/[。？！?!，,、：:；;……—–·~“”"‘’'「」『』（）()【】\[\]《》<>]+/g, ' ')
      .replace(/\s+/g, ' ')
      .trim();
  }

  private refreshLlmState(ctx: common.UIAbilityContext): void {
    this.llmHspInstalled = OnDemandModelsService.isInstalled(EXT_LLM_MODULE);
    this.llmModelReady = LocalLlmService.isModelFileReady(ctx.filesDir);
    this.llmLoaded = LocalLlmService.isLoaded();
    if (this.llmLoaded) {
      this.llmStatus = this.t('llm_loaded', '本地翻译模型：已就绪 ✓');
    } else if (this.llmModelReady && !this.llmBusy && !this.llmAutoRequested) {
      this.llmAutoRequested = true;
      this.prepareLocalLlm();
    }
  }

  private async prepareLocalLlm(): Promise<void> {
    if (this.llmBusy) {
      return;
    }
    const ctx = this.getUIContext().getHostContext() as common.UIAbilityContext;
    if (!ctx) {
      return;
    }
    if (this.llmLoaded || LocalLlmService.isLoaded()) {
      this.llmLoaded = true;
      this.llmStatus = this.t('llm_loaded', '本地翻译模型：已就绪 ✓');
      return;
    }
    this.llmBusy = true;
    this.llmProgress = 0;
    try {
      let ready = LocalLlmService.isModelFileReady(ctx.filesDir);
      this.llmModelReady = ready;
      if (!ready) {
        if (!OnDemandModelsService.isInstalled(EXT_LLM_MODULE)) {
          if (!OnDemandModelsService.isSupported()) {
            this.llmStatus = this.t('ext_models_unsupported', '当前设备不支持应用市场按需分发');
            this.showToast(this.llmStatus);
            return;
          }
          this.llmStatus = this.t('llm_downloading', '正从应用市场按需下载本地翻译模型（约 1.5 GB）…');
          const fetched = await OnDemandModelsService.fetch(ctx, EXT_LLM_MODULE, (pct: number, status: string) => {
            this.llmProgress = Math.round(pct * 0.75);
            if (status === 'done' || status === 'installed') {
              this.llmHspInstalled = true;
            }
          });
          this.llmHspInstalled = fetched || OnDemandModelsService.isInstalled(EXT_LLM_MODULE);
          if (!this.llmHspInstalled) {
            this.llmStatus = this.t('llm_download_failed', '本地翻译模型下载失败，请稍后重试');
            this.showToast(this.llmStatus);
            return;
          }
        }
        this.llmStatus = this.t('llm_extracting', '正在解压本地翻译模型（约 1.5 GB）…');
        this.llmProgress = 78;
        ready = await LocalLlmService.extractModelFromHsp(ctx, (pct: number, text: string) => {
          this.llmProgress = 78 + Math.floor(pct * 0.1);
          if (text.length > 0) {
            this.llmStatus = text;
          }
        });
        this.llmModelReady = ready;
        if (!ready) {
          this.llmStatus = this.t('llm_extract_failed', '本地翻译模型解压失败');
          this.showToast(this.llmStatus);
          return;
        }
      }
      this.llmStatus = this.t('llm_loading', '正在加载本地翻译模型（Index-Translate 2B）…');
      this.llmProgress = 88;
      const loaded = await LocalLlmService.initModel(ctx.filesDir);
      this.llmLoaded = loaded;
      if (loaded) {
        this.llmProgress = 100;
        this.llmStatus = this.t('llm_loaded', '本地翻译模型：已就绪 ✓');
        if (!this.prefs || !this.prefs.hasSync('autoTranslateEnabled')) {
          this.autoTranslateEnabled = true;
        }
        this.showToast(this.t('llm_ready_toast', '本地翻译模型已就绪'));
        this.retryCurrentSubtitleTranslation();
      } else {
        this.llmStatus = this.t('llm_load_failed', '本地翻译模型加载失败（可能内存不足）');
        this.showToast(this.llmStatus);
      }
    } finally {
      this.llmBusy = false;
    }
  }

  private targetLangLabel(code: string): string {
    if (code === 'zh-TW') { return '繁中'; }
    if (code === 'en') { return 'EN'; }
    if (code === 'ja') { return '日本語'; }
    if (code === 'ko') { return '한국어'; }
    if (code === 'fr') { return '法语'; }
    if (code === 'de') { return '德语'; }
    if (code === 'es') { return '西语'; }
    if (code === 'ru') { return '俄语'; }
    return '简中';
  }

  private retryCurrentSubtitleTranslation(): void {
    const sub = this.currentSubtitle;
    if (!this.autoTranslateEnabled || sub.length === 0 || this.subDisplayMode === 'original') {
      return;
    }
    const looksChinese = /[\u4e00-\u9fff]/.test(sub) && !/[\u3040-\u30ff\uac00-\ud7af]/.test(sub);
    if (looksChinese && this.asrPack === 'zh' && this.translateTargetLang === 'zh-CN') {
      return;
    }
    if (this.llmLoaded) {
      this.isTranslating = true;
    }
    this.translator.translate(sub).then((t: string) => {
      if (this.currentSubtitle === sub && t !== sub) {
        this.currentTranslation = t;
      }
    }).catch(() => {}).finally(() => {
      this.isTranslating = false;
    });
    if (this.llmLoaded) {
      if (this.extCues.length > 0) {
        this.translator.prefetch(findUpcomingCues(this.extCues, this.positionMs + 300, 4));
      } else if (this.asrCueCount > 0) {
        try {
          this.translator.prefetch(tinyAsr.getUpcomingSubtitles(this.positionMs, 4));
        } catch {
          // Ignore
        }
      }
    }
  }

  private async ensurePackReady(pack: AsrPackInfo): Promise<boolean> {
    if (!this.modelMgr) {
      return false;
    }
    if (this.modelMgr.isAsrPackUsable(pack.id)) {
      return true;
    }
    if (this.dlBusy) {
      return false;
    }
    this.dlBusy = true;
    this.dlProgress = 0;
    this.dlText = `准备获取 ${pack.label} 模型…`;
    try {
      const ctx = this.getUIContext().getHostContext() as common.UIAbilityContext;
      if (!ctx) {
        this.showToast(this.t('ext_models_failed', '语音模型包获取失败，请稍后重试'));
        return false;
      }
      if (!OnDemandModelsService.isInstalled()) {
        if (!OnDemandModelsService.isSupported()) {
          this.showToast(this.t('ext_models_unsupported', '当前设备不支持应用市场按需分发'));
          return false;
        }
        this.dlText = this.t('ext_models_downloading', '正从应用市场按需下载语音模型包…');
        const fetched = await OnDemandModelsService.fetch(ctx, EXT_MODELS_MODULE, (pct: number, _status: string) => {
          this.dlProgress = Math.min(85, pct);
        });
        if (!fetched && !OnDemandModelsService.isInstalled()) {
          this.showToast(this.t('ext_models_failed', '语音模型包获取失败，请稍后重试'));
          return false;
        }
      }
      this.dlProgress = 85;
      this.dlText = `正在从模型包解压 ${pack.label}…`;
      const extracted = await this.modelMgr.installPackFromModule(ctx, pack, (pct: number, text: string) => {
        this.dlProgress = 85 + Math.floor(pct * 0.15);
        this.dlText = text;
      });
      if (extracted) {
        this.dlProgress = 100;
        this.dlText = `${pack.label} 模型已就绪`;
        this.readyPacksKey++;
        return true;
      }
      this.showToast(this.t('ext_models_failed', '语音模型包获取失败，请稍后重试'));
      return false;
    } finally {
      this.dlBusy = false;
    }
  }

  private async handlePackClick(pack: AsrPackInfo): Promise<void> {
    if (!this.modelMgr || this.dlBusy) {
      return;
    }
    if (this.modelMgr.isAsrPackUsable(pack.id)) {
      this.asrPack = pack.id;
      if (this.hasMedia && this.aiSubEnabled && this.currentMediaUri.length > 0) {
        this.startAsrForCurrent();
      }
      return;
    }
    const ok = await this.ensurePackReady(pack);
    if (ok) {
      this.asrPack = pack.id;
      if (this.hasMedia && this.aiSubEnabled && this.currentMediaUri.length > 0) {
        this.startAsrForCurrent();
      }
    }
  }

  private async startAsrForCurrent(): Promise<void> {
    if (!this.modelMgr || this.currentMediaUri.length === 0) {
      return;
    }
    const pack: AsrPackInfo = ASR_PACKS.find((p: AsrPackInfo) => p.id === this.asrPack) || ASR_PACKS[0];
    if (!this.modelMgr.isAsrPackUsable(pack.id)) {
      const ready = await this.ensurePackReady(pack);
      if (!ready) {
        this.asrStatus = '模型未就绪';
        return;
      }
    }
    try {
      const asrUri = this.openFile ? `fd://${this.openFile.fd}` : this.currentMediaUri;
      const startMs = this.positionMs > 1000 ? Math.floor(this.positionMs) : 0;
      tinyAsr.startAudioAsr(asrUri, this.modelMgr.modelsDir, this.asrPack, this.autoLangDetect, startMs);
      this.asrStatus = tinyAsr.getAsrStatus();
    } catch {
      this.asrStatus = '启动识别失败';
    }
  }

  private syncAsrFrame(): void {
    try {
      tinyAsr.updatePositionMs(this.positionMs);
      this.asrStatus = tinyAsr.getAsrStatus();
      this.asrCueCount = tinyAsr.getCueCount();
      const sub = tinyAsr.getCurrentSubtitle();
      if (sub !== this.currentSubtitle) {
        this.currentSubtitle = sub;
        // Translate whenever text is non-Chinese (handles tinylid auto-detected English/Japanese/Korean even if asrPack is 'zh')
        const looksChinese = /[\u4e00-\u9fff]/.test(sub) && !/[\u3040-\u30ff\uac00-\ud7af]/.test(sub);
        if (this.autoTranslateEnabled && sub.length > 0 && (!looksChinese || this.asrPack !== 'zh' || this.translateTargetLang !== 'zh-CN')) {
          if (!this.llmLoaded && !this.llmBusy && !this.llmAutoRequested) {
            this.llmAutoRequested = true;
            this.prepareLocalLlm();
          }
          if (this.llmLoaded) {
            this.isTranslating = true;
          }
          this.translator.translate(sub).then((t) => {
            if (this.currentSubtitle === sub && t !== sub) {
              this.currentTranslation = t;
            }
          }).finally(() => {
            this.isTranslating = false;
          });
        } else {
          this.currentTranslation = '';
        }
      }
      // Always prefetch upcoming recognized ASR cues so translations appear instantaneously
      if (this.autoTranslateEnabled && this.llmLoaded && this.asrCueCount > 0 && this.subDisplayMode !== 'original') {
        const upcoming = tinyAsr.getUpcomingSubtitles(this.positionMs, 10);
        const toPrefetch: string[] = [];
        for (let i = 0; i < upcoming.length; i++) {
          const item = upcoming[i];
          const looksCn = /[\u4e00-\u9fff]/.test(item) && !/[\u3040-\u30ff\uac00-\ud7af]/.test(item);
          if (item.length > 0 && (!looksCn || this.asrPack !== 'zh')) {
            toPrefetch.push(item);
          }
        }
        if (toPrefetch.length > 0) {
          this.translator.prefetch(toPrefetch);
        }
      }
    } catch {
      // Ignore
    }
  }

  private getGlassBlurStyle(tier: string): BlurStyle {
    if (this.glassLevel === 4) { return BlurStyle.NONE; }
    if (this.glassLevel === 1) { return BlurStyle.COMPONENT_ULTRA_THIN; }
    if (this.glassLevel === 2) { return BlurStyle.COMPONENT_REGULAR; }
    if (this.glassLevel === 3) { return BlurStyle.COMPONENT_THICK; }
    // 0 = Follow system default
    if (tier === 'ball') { return BlurStyle.COMPONENT_ULTRA_THIN; }
    if (tier === 'bar') { return BlurStyle.COMPONENT_REGULAR; }
    return BlurStyle.COMPONENT_THICK;
  }

  private getGlassOptions(): BackgroundBlurStyleOptions {
    return {
      colorMode: ThemeColorMode.DARK,
      adaptiveColor: AdaptiveColor.DEFAULT,
      policy: this.glassLevel === 0
        ? BlurStyleActivePolicy.FOLLOWS_WINDOW_ACTIVE_STATE
        : BlurStyleActivePolicy.ALWAYS_ACTIVE
    };
  }

  private getGlassFallbackBg(): string {
    return this.glassLevel === 4 ? GLASS_BG : '#00000000';
  }

  private syncLensOptions(): void {
    try {
      vrRender.setLensOptions(
        this.fisheyeFovDeg,
        this.mirrorH,
        this.splitScreenVr,
        this.ipdOffset,
        this.lensDistortion
      );
    } catch {
      // Ignore in previewer
    }
    this.syncSurfaceRouting();
  }

  private hasActiveBeauty(): boolean {
    return (this.beautySmooth + this.beautyWhiten + this.beautyRosy + this.beautySharpen) > 0.01;
  }

  private shouldUseVrSurface(): boolean {
    return !this.hasMedia || this.projectionMode !== '2D' || this.hasActiveBeauty() || this.mirrorH;
  }

  private syncAudioMirror(): void {
    try {
      if (this.audioMirror && this.hasMedia && this.currentMediaUri.length > 0) {
        const uri = this.openFile ? `fd://${this.openFile.fd}` : this.currentMediaUri;
        if (this.avPlayer) {
          this.avPlayer.setVolume(0);
        }
        vrRender.audioMirrorStart(uri, this.positionMs, this.volume);
        vrRender.audioMirrorSetPaused(!this.isPlaying);
      } else {
        vrRender.audioMirrorStop();
        if (this.avPlayer) {
          this.avPlayer.setVolume(this.volume);
        }
      }
    } catch {
      // Ignore if native audio mirror unavailable
    }
  }

  private syncSurfaceRouting(): void {
    if (this.avPlayer && this.hasMedia && this.projectionMode === '2D') {
      const sid = this.getActiveVideoSurfaceId();
      if (sid.length > 0) {
        try {
          this.avPlayer.surfaceId = sid;
        } catch {
          // Ignore
        }
      }
    }
  }

  private syncBeauty(): void {
    try {
      vrRender.setBeauty(this.beautySmooth, this.beautyWhiten, this.beautyRosy, this.beautySharpen);
    } catch {
      // Ignore in previewer
    }
    // Automatically route 2D video through GPU shader when beauty is active,
    // and back to hardware direct XComponent when beauty is off.
    if (this.avPlayer && this.hasMedia && this.projectionMode === '2D') {
      const sid = this.getActiveVideoSurfaceId();
      if (sid.length > 0) {
        try {
          this.avPlayer.surfaceId = sid;
        } catch {
          // Ignore
        }
      }
    }
  }

  private applyBeautyPreset(smooth: number, whiten: number, rosy: number, sharpen: number, label: string): void {
    this.beautySmooth = smooth;
    this.beautyWhiten = whiten;
    this.beautyRosy = rosy;
    this.beautySharpen = sharpen;
    this.savePref('beautySmooth', smooth);
    this.savePref('beautyWhiten', whiten);
    this.savePref('beautyRosy', rosy);
    this.savePref('beautySharpen', sharpen);
    this.syncBeauty();
    this.showToast(`已切换美颜预设：${label}`);
  }

  private toggleBall(idx: number): void {
    const next = this.ballOn.slice();
    next[idx] = !next[idx];
    this.ballOn = next;
    this.savePref('ballOnJson', JSON.stringify(this.ballOn));
  }

  private startBallDrag(idx: number): void {
    this.dragBaseX[idx] = this.ballDx[idx];
    this.dragBaseY[idx] = this.ballDy[idx];
  }

  private updateBallDrag(idx: number, ox: number, oy: number): void {
    const nx = this.ballDx.slice();
    const ny = this.ballDy.slice();
    nx[idx] = this.dragBaseX[idx] + ox;
    ny[idx] = this.dragBaseY[idx] + oy;
    this.ballDx = nx;
    this.ballDy = ny;
  }

  private endBallDrag(): void {
    this.savePref('ballDxJson', JSON.stringify(this.ballDx));
    this.savePref('ballDyJson', JSON.stringify(this.ballDy));
    this.wakeChrome();
  }

  private resetBallPositions(): void {
    this.ballDx = [0, 0, 0, 0, 0, 0, 0, 0];
    this.ballDy = [0, 0, 0, 0, 0, 0, 0, 0];
    this.savePref('ballDxJson', JSON.stringify(this.ballDx));
    this.savePref('ballDyJson', JSON.stringify(this.ballDy));
    this.showToast('悬浮球位置已重置');
  }

  private updateClockText(): void {
    const d = new Date();
    const hh = d.getHours() < 10 ? `0${d.getHours()}` : `${d.getHours()}`;
    const mm = d.getMinutes() < 10 ? `0${d.getMinutes()}` : `${d.getMinutes()}`;
    this.clockText = `${hh}:${mm}`;
  }

  private cycleSeekStep(): void {
    // Match Android SeekFloatingBall.kt: 5 -> 10 -> 15 -> 30 -> 5
    const steps: number[] = [5, 10, 15, 30];
    const idx = steps.indexOf(this.seekStepSec);
    const next = idx < 0 ? steps[0] : steps[(idx + 1) % steps.length];
    this.seekStepSec = next;
    this.savePref('seekStepSec', next);
    this.showToast(`快进/快退步长：${next}s`);
  }

  private resetVrView(): void {
    try {
      vrRender.resetView();
    } catch {
      // Ignore
    }
    this.showToast('视角已回正');
  }

  private applyImmersiveSystemBars(): void {
    if (deviceInfo.deviceType !== 'phone' && deviceInfo.deviceType !== 'tablet') {
      return;
    }
    try {
      const ctx = this.getUIContext().getHostContext() as common.UIAbilityContext;
      window.getLastWindow(ctx).then((win) => {
        win.setWindowLayoutFullScreen(true).catch(() => {});
        if (canIUse('SystemCapability.Window.SessionManager')) {
          win.setWindowSystemBarEnable([]).catch(() => {});
          win.setSpecificSystemBarEnabled('navigationIndicator', false).catch(() => {});
        }
      }).catch(() => {});
    } catch {
      // Ignore on unsupported devices
    }
  }

  private async toggleOrientation(): Promise<void> {
    try {
      const ctx = this.getUIContext().getHostContext() as common.UIAbilityContext;
      const win = await window.getLastWindow(ctx);
      const toLandscape = !this.isLandscape();
      const target = toLandscape ? window.Orientation.LANDSCAPE : window.Orientation.PORTRAIT;
      await win.setPreferredOrientation(target);
      setTimeout(() => {
        this.updateScreenRotation();
        this.applyImmersiveSystemBars();
      }, 150);
      this.showToast(toLandscape ? '已切换横屏' : '已切换竖屏');
    } catch {
      this.showToast('当前设备不支持屏幕旋转');
    }
    this.wakeChrome();
  }

  aboutToDisappear(): void {
    if (this.clockTimer >= 0) {
      clearInterval(this.clockTimer);
      this.clockTimer = -1;
    }
    this.stopGyro();
    this.clearHideTimer();
    this.releasePlayer();
    LocalLlmService.freeModel();
    this.llmLoaded = false;
  }

  onPageHide(): void {
    this.stopGyro();
    this.saveResumePosition(true);
    if (this.avPlayer && this.isPlaying) {
      this.avPlayer.pause().catch(() => {});
    }
  }

  onPageShow(): void {
    this.applyImmersiveSystemBars();
    this.updateScreenRotation();
    this.readyPacksKey++;
    try {
      const ctx = this.getUIContext().getHostContext() as common.UIAbilityContext;
      if (ctx) {
        this.refreshLlmState(ctx);
      }
    } catch {
      // Ignore
    }
    if (this.gyroEnabled && this.projectionMode !== '2D') {
      this.startGyro();
    }
  }

  private returnToHome(): void {
    this.stopGyro();
    this.clearHideTimer();
    try { tinyAsr.stopAudioAsr(); } catch {}
    try { vrRender.clearPanorama(); } catch {}
    this.releasePlayer();
    this.hasMedia = false;
    this.isPlaying = false;
    this.isUiLocked = false;
    this.drawerOpen = false;
    this.currentMediaUri = '';
    this.sourceTitle = '';
    this.positionMs = 0;
    this.durationMs = 0;
    this.videoAspect = 0;
    this.currentSubtitle = '';
    this.currentTranslation = '';
    this.projectionMode = '2D';
    this.stereoMode = 'MONO';
    this.chromeVisible = true;
    this.syncVrParams();
    if (this.isLandscape() && (deviceInfo.deviceType === 'phone' || deviceInfo.deviceType === 'tablet')) {
      try {
        const ctx = this.getUIContext().getHostContext() as common.UIAbilityContext;
        window.getLastWindow(ctx).then((win) => {
          win.setPreferredOrientation(window.Orientation.PORTRAIT).then(() => {
            setTimeout(() => {
              this.updateScreenRotation();
              this.applyImmersiveSystemBars();
            }, 150);
          }).catch(() => {});
        }).catch(() => {});
      } catch {
        // Ignore
      }
    }
  }

  onBackPress(): boolean {
    if (this.disclaimerOpen) {
      if (this.privacyAccepted) {
        this.disclaimerOpen = false;
      }
      return true;
    }
    if (this.drawerOpen) {
      this.drawerOpen = false;
      return true;
    }
    if (this.isUiLocked) {
      this.isUiLocked = false;
      this.wakeChrome();
      return true;
    }
    if (this.hasMedia) {
      this.returnToHome();
      return true;
    }
    return false;
  }

  private exitApp(): void {
    try {
      const ctx = this.getUIContext().getHostContext() as common.UIAbilityContext;
      ctx.terminateSelf().catch(() => {});
    } catch {
      // Ignore
    }
  }

  private clearLocalData(): void {
    this.recentItems = [];
    this.extCues = [];
    this.extSubCueCount = 0;
    this.extSubName = '';
    this.translator.clearCache();
    this.showToast('已清除历史记录与翻译缓存');
  }

  private updateScreenRotation(): void {
    try {
      const rot = display.getDefaultDisplaySync().rotation;
      if (rot !== this.screenRotation) {
        this.screenRotation = rot;
        this.gyroVelX = 0;
        this.gyroVelY = 0;
      }
    } catch {
      // Ignore
    }
  }

  private startGyro(): void {
    if (this.gyroActive) {
      return;
    }
    this.lastGyroTs = 0;
    this.gyroVelX = 0;
    this.gyroVelY = 0;
    this.updateScreenRotation();
    try {
      sensor.on(sensor.SensorId.GYROSCOPE, (data: sensor.GyroscopeResponse) => {
        if (!this.gyroEnabled || this.projectionMode === '2D') {
          return;
        }
        const now = data.timestamp > 0 ? data.timestamp : Date.now() * 1e6;
        if (this.lastGyroTs > 0) {
          const rawDt = (now - this.lastGyroTs) / 1e9;
          if (rawDt > 0 && rawDt < 0.2) {
            const dt = Math.max(0.002, Math.min(0.05, rawDt));
            // Remap device gyroscope axes into current display orientation
            let rawYaw = data.y;
            let rawPitch = data.x;
            const rot = this.screenRotation;
            if (rot === 1) {
              rawYaw = data.x;
              rawPitch = -data.y;
            } else if (rot === 2) {
              rawYaw = -data.y;
              rawPitch = -data.x;
            } else if (rot === 3) {
              rawYaw = -data.x;
              rawPitch = data.y;
            }
            // Low-pass filter angular velocity to remove sensor jitter
            this.gyroVelX = this.gyroVelX * 0.55 + rawYaw * 0.45;
            this.gyroVelY = this.gyroVelY * 0.55 + rawPitch * 0.45;
            const radToDeg = 57.2957795;
            const sign = this.gyroInverted ? -1 : 1;
            const dYaw = this.gyroVelX * dt * radToDeg * sign;
            const dPitch = this.gyroVelY * dt * radToDeg * sign;
            if (Math.abs(dYaw) > 0.0005 || Math.abs(dPitch) > 0.0005) {
              try {
                vrRender.pan(dYaw, dPitch);
              } catch {
                // Ignore
              }
            }
          }
        }
        this.lastGyroTs = now;
      }, { interval: 10000000 });
      this.gyroActive = true;
    } catch {
      this.gyroEnabled = false;
      this.showToast('当前设备不支持陀螺仪或权限未授予');
    }
  }

  private stopGyro(): void {
    if (!this.gyroActive) {
      return;
    }
    try {
      sensor.off(sensor.SensorId.GYROSCOPE);
    } catch {
      // Ignore
    }
    this.gyroActive = false;
    this.lastGyroTs = 0;
    this.gyroVelX = 0;
    this.gyroVelY = 0;
  }

  private toggleGyro(): void {
    this.gyroEnabled = !this.gyroEnabled;
    if (this.gyroEnabled && this.projectionMode !== '2D') {
      this.startGyro();
      this.showToast('已开启陀螺仪视角联动');
    } else {
      this.stopGyro();
      this.showToast('已关闭陀螺仪视角联动');
    }
  }

  private async pickExternalSubtitle(): Promise<void> {
    try {
      const ctx = this.getUIContext().getHostContext() as common.UIAbilityContext;
      const docPicker = new picker.DocumentViewPicker(ctx);
      const opts = new picker.DocumentSelectOptions();
      opts.maxSelectNumber = 1;
      opts.fileSuffixFilters = ['.srt', '.vtt', '.ass', '.ssa'];
      const uris = await docPicker.select(opts);
      if (uris.length === 0) {
        return;
      }
      const uri = uris[0];
      const f = fs.openSync(uri, fs.OpenMode.READ_ONLY);
      const content = fs.readTextSync(f.path || uri);
      fs.closeSync(f);
      const name = extractTitleFromUrl(uri);
      const cues = parseExternalSubtitle(content, name);
      if (cues.length === 0) {
        this.showToast('未解析到有效字幕条目');
        return;
      }
      this.extCues = cues;
      this.extSubName = name;
      this.extSubCueCount = cues.length;
      this.aiSubEnabled = true;
      this.showToast(`已加载外挂字幕：${cues.length} 条`);
    } catch {
      this.showToast('读取外挂字幕失败');
    }
  }

  private isLandscape(): boolean {
    return this.stageW > 0 && this.stageH > 0 && this.stageW > this.stageH;
  }

  private syncExtSubFrame(): void {
    if (this.extCues.length === 0) {
      return;
    }
    const text = findCueAt(this.extCues, this.positionMs);
    if (text !== this.currentSubtitle) {
      this.currentSubtitle = text;
      if (this.autoTranslateEnabled && text.length > 0 && this.subDisplayMode !== 'original') {
        if (!this.llmLoaded && !this.llmBusy && !this.llmAutoRequested) {
          this.llmAutoRequested = true;
          this.prepareLocalLlm();
        }
        if (this.llmLoaded) {
          this.isTranslating = true;
        }
        this.translator.translate(text).then((t) => {
          if (this.currentSubtitle === text && t !== text) {
            this.currentTranslation = t;
          }
        }).catch(() => {}).finally(() => {
          this.isTranslating = false;
        });
        // Prefetch upcoming cues aggressively to eliminate translation latency
        if (this.llmLoaded) {
          const upcoming = findUpcomingCues(this.extCues, this.positionMs + 300, 10);
          this.translator.prefetch(upcoming);
        }
      } else {
        this.currentTranslation = '';
      }
    }
  }

  private lastPanX: number = 0;
  private lastPanY: number = 0;
  private isPanning: boolean = false;
  private lastPanEndMs: number = 0;
  private pinchBaseFov: number = 90;
  private savedVolumeBeforeMute: number = 0.85;
  @State playbackSpeed: number = 1.0;
  @State beautySmooth: number = 0.0;
  @State beautyWhiten: number = 0.0;
  @State beautyRosy: number = 0.0;
  @State beautySharpen: number = 0.0;
  @State floatingBallsEnabled: boolean = true;
  @State ballOn: boolean[] = [true, true, true, true, true, true, true, true];
  @State ballDx: number[] = [0, 0, 0, 0, 0, 0, 0, 0];
  @State ballDy: number[] = [0, 0, 0, 0, 0, 0, 0, 0];
  private dragBaseX: number[] = [0, 0, 0, 0, 0, 0, 0, 0];
  private dragBaseY: number[] = [0, 0, 0, 0, 0, 0, 0, 0];
  @State seekStepSec: number = 30;
  @State markerMs: number = -1;
  @State watchSec: number = 0;
  @State clockText: string = '00:00';
  private clockTimer: number = -1;
  @State disclaimerOpen: boolean = false;
  @State privacyAccepted: boolean = false;

  private projModeToInt(m: ProjectionMode): number {
    if (m === 'VR360') { return 1; }
    if (m === 'VR180') { return 2; }
    if (m === 'EAC') { return 3; }
    if (m === 'Fisheye') { return 4; }
    return 0;
  }

  private stereoModeToInt(m: StereoMode): number {
    if (m === 'SBS') { return 1; }
    if (m === 'TAB') { return 2; }
    return 0;
  }

  private stereoLabel(m: StereoMode): string {
    if (m === 'SBS') { return this.t('stereo_sbs', '左右3D'); }
    if (m === 'TAB') { return this.t('stereo_tab', '上下3D'); }
    return this.t('stereo_mono', '平面2D');
  }

  private getActiveVideoSurfaceId(): string {
    if (!this.shouldUseVrSurface()) {
      return this.directSurfaceId;
    }
    try {
      const vrId = vrRender.getVideoSurfaceId();
      if (vrId.length > 0) {
        return vrId;
      }
    } catch {
      // Fallback
    }
    return this.surfaceId;
  }

  private syncVrParams(): void {
    try {
      vrRender.setProjectionMode(this.projModeToInt(this.projectionMode));
      vrRender.setStereoMode(this.stereoModeToInt(this.stereoMode));
      vrRender.setSwapEyes(this.swapEyes);
    } catch {
      // Ignore if native library not loaded in preview
    }
    if (this.gyroEnabled && this.projectionMode !== '2D') {
      this.startGyro();
    } else if (this.projectionMode === '2D') {
      this.stopGyro();
    }
    if (this.avPlayer && this.hasMedia) {
      try {
        const sid = this.getActiveVideoSurfaceId();
        if (sid.length > 0) {
          this.avPlayer.surfaceId = sid;
        }
      } catch {
        // Ignore
      }
    }
  }

  private applyPlaybackSpeed(spd: number): void {
    this.playbackSpeed = spd;
    if (!this.avPlayer) { return; }
    try {
      let mode = media.PlaybackSpeed.SPEED_FORWARD_1_00_X;
      if (spd <= 0.75) { mode = media.PlaybackSpeed.SPEED_FORWARD_0_75_X; }
      else if (spd >= 2.0) { mode = media.PlaybackSpeed.SPEED_FORWARD_2_00_X; }
      else if (spd >= 1.5) { mode = media.PlaybackSpeed.SPEED_FORWARD_1_75_X; }
      else if (spd >= 1.25) { mode = media.PlaybackSpeed.SPEED_FORWARD_1_25_X; }
      this.avPlayer.setSpeed(mode);
    } catch {
      // Ignore
    }
  }

  private wakeChrome(): void {
    this.chromeVisible = true;
    this.clearHideTimer();
    if (this.hasMedia && !this.drawerOpen) {
      this.hideTimer = setTimeout(() => {
        this.chromeVisible = false;
      }, 5000);
    }
  }

  private toggleChrome(): void {
    if (!this.hasMedia) {
      return;
    }
    if (this.drawerOpen) {
      this.drawerOpen = false;
      this.wakeChrome();
      return;
    }
    if (this.chromeVisible) {
      this.clearHideTimer();
      this.chromeVisible = false;
    } else {
      this.wakeChrome();
    }
  }

  private clearHideTimer(): void {
    if (this.hideTimer >= 0) {
      clearTimeout(this.hideTimer);
      this.hideTimer = -1;
    }
  }

  private showToast(msg: string): void {
    this.toastText = msg;
    setTimeout(() => {
      if (this.toastText === msg) {
        this.toastText = '';
      }
    }, 3200);
  }

  private async openDefaultPanorama(): Promise<void> {
    await this.releasePlayer();
    this.currentMediaUri = '';
    this.currentSubtitle = '';
    this.currentTranslation = '';
    try { tinyAsr.stopAudioAsr(); } catch {}
    this.sourceTitle = '【全景360°】美颜环绕画廊';
    this.projectionMode = 'VR360';
    this.stereoMode = 'MONO';
    this.fov = 75;
    this.hasMedia = true;
    this.isPlaying = false;
    this.syncVrParams();
    this.wakeChrome();
    this.showToast('正在生成 4096×2048 超清美颜环绕画廊…');
    try {
      const ctx = this.getUIContext().getHostContext() as common.UIAbilityContext;
      const rm = ctx.resourceManager;

      // 1:1 port of Android DemoMediaProvider.kt (4096x2048 physical pixels)
      // IMPORTANT: HarmonyOS OffscreenCanvas uses vp units, NOT px!
      // Convert with vp2px(1) so a 3x screen allocates 4096x2048 px (32MB), not 12288x6144 px (302MB).
      const panoW = 4096;
      const panoH = 2048;
      const dpr = Math.max(1, this.getUIContext().vp2px(1));
      const canvasVpW = panoW / dpr;
      const canvasVpH = panoH / dpr;
      const s = panoW / 2048.0; // 2.0 scale factor matching BASE_W
      const offscreen = new OffscreenCanvas(canvasVpW, canvasVpH);
      const gc = offscreen.getContext('2d');
      gc.scale(1 / dpr, 1 / dpr);

      // 1. Deep-space aurora night gradient
      const bgGrad = gc.createLinearGradient(0, 0, 0, panoH);
      bgGrad.addColorStop(0.0, '#050814');
      bgGrad.addColorStop(0.30, '#0B132B');
      bgGrad.addColorStop(0.50, '#132042');
      bgGrad.addColorStop(0.70, '#0E1730');
      bgGrad.addColorStop(1.0, '#070B16');
      gc.fillStyle = bgGrad;
      gc.fillRect(0, 0, panoW, panoH);

      // 2. Seamless radial aurora glows (matching ±180° wrap)
      const drawGlow = (cx: number, cy: number, rx: number, ry: number, color: string): void => {
        gc.save();
        gc.translate(cx, cy);
        gc.scale(1, ry / rx);
        const rg = gc.createRadialGradient(0, 0, 0, 0, 0, rx);
        rg.addColorStop(0, color);
        rg.addColorStop(1, 'rgba(0,0,0,0)');
        gc.fillStyle = rg;
        gc.beginPath();
        gc.arc(0, 0, rx, 0, Math.PI * 2);
        gc.fill();
        gc.restore();
      };
      drawGlow(panoW * 0.50, panoH * 0.44, panoW * 0.34, panoH * 0.24, 'rgba(0,242,254,0.16)');
      drawGlow(panoW * 0.25, panoH * 0.47, panoW * 0.22, panoH * 0.20, 'rgba(255,184,108,0.13)');
      drawGlow(panoW * 0.75, panoH * 0.47, panoW * 0.22, panoH * 0.20, 'rgba(179,136,255,0.14)');
      drawGlow(0, panoH * 0.48, panoW * 0.16, panoH * 0.18, 'rgba(56,189,248,0.11)');
      drawGlow(panoW, panoH * 0.48, panoW * 0.16, panoH * 0.18, 'rgba(56,189,248,0.11)');

      // 3. Deterministic starfield & bokeh dots (240 stars)
      let seed = 2026360;
      const rand = (): number => {
        seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0;
        return seed / 4294967296;
      };
      for (let i = 0; i < 240; i++) {
        const sx = rand() * panoW;
        const sy = rand() * panoH * 0.72;
        const sr = (0.7 + rand() * 1.9) * s;
        const alpha = (70 + Math.floor(rand() * 160)) / 255;
        if (i % 5 === 0) {
          gc.fillStyle = `rgba(165,243,252,${alpha.toFixed(2)})`;
        } else if (i % 5 === 1) {
          gc.fillStyle = `rgba(253,230,138,${alpha.toFixed(2)})`;
        } else {
          gc.fillStyle = `rgba(235,244,255,${alpha.toFixed(2)})`;
        }
        gc.beginPath();
        gc.arc(sx, sy, sr, 0, Math.PI * 2);
        gc.fill();
        if (i % 18 === 0) {
          gc.fillStyle = 'rgba(125,211,252,0.09)';
          gc.beginPath();
          gc.arc(sx, sy, sr * 4.5, 0, Math.PI * 2);
          gc.fill();
        }
      }

      // 4. Fine studio longitude/latitude grid + glowing cyan equator
      const lonStep = panoW / 16;
      for (let k = 0; k <= 16; k++) {
        const lx = k * lonStep;
        gc.lineWidth = 1.2 * s;
        gc.strokeStyle = (k % 4 === 0) ? 'rgba(0,242,254,0.19)' : 'rgba(148,163,184,0.09)';
        gc.beginPath();
        gc.moveTo(lx, 0);
        gc.lineTo(lx, panoH);
        gc.stroke();
      }
      const latStep = panoH / 8;
      for (let k = 1; k <= 7; k++) {
        const ly = k * latStep;
        const isEq = (k === 4);
        gc.lineWidth = (isEq ? 2.2 : 1.2) * s;
        gc.strokeStyle = isEq ? 'rgba(0,242,254,0.34)' : 'rgba(148,163,184,0.10)';
        gc.beginPath();
        gc.moveTo(0, ly);
        gc.lineTo(panoW, ly);
        gc.stroke();
      }

      // 5. Top HUD compass header & degree scale
      gc.textAlign = 'center';
      gc.textBaseline = 'middle';
      const rulerY = 230 * s;
      const degLabels: string[] = ['-180°', '-135°', '-90°', '-45°', '0°', '+45°', '+90°', '+135°', '+180°'];
      for (let i = 0; i < degLabels.length; i++) {
        const rx = (i / 8) * panoW;
        gc.strokeStyle = 'rgba(0,242,254,0.45)';
        gc.lineWidth = 2 * s;
        gc.beginPath();
        gc.moveTo(rx, rulerY - 10 * s);
        gc.lineTo(rx, rulerY + 10 * s);
        gc.stroke();
        gc.font = `bold ${14 * s}px sans-serif`;
        gc.fillStyle = (i === 4) ? '#00F2FE' : 'rgba(203,213,225,0.78)';
        gc.fillText(degLabels[i], rx === 0 ? 36 * s : (rx === panoW ? panoW - 36 * s : rx), rulerY - 26 * s);
      }
      gc.font = `bold ${26 * s}px sans-serif`;
      gc.fillStyle = 'rgba(224,242,254,0.92)';
      gc.fillText('AURA LENS · 360° BEAUTY STUDIO GALLERY (4K)', panoW * 0.5, 162 * s);

      // 6. Three glowing glass gallery booths (-90° / 0° / +90°)
      const files: string[] = ['demo/portrait_warm.webp', 'demo/portrait_primary.webp', 'demo/portrait_golden.webp'];
      const centers: number[] = [0.25, 0.50, 0.75];
      const radii: number[] = [148 * s, 174 * s, 148 * s];
      const cyOffsets: number[] = [0, -6 * s, 0];
      const accents: string[] = ['#FFB86C', '#00F2FE', '#B388FF'];
      const badges: string[] = ['WARM STUDIO', 'PRIMARY 0°', 'GOLDEN HOUR'];
      const labels: string[] = [
        '左侧展台 · 暖杏柔光 (B1)',
        '正前主展台 · 清透冷白 (A0)',
        '右侧展台 · 蜜糖暖调 (C2)'
      ];
      const baseCenterY = panoH * 0.51;

      for (let idx = 0; idx < files.length; idx++) {
        const cx = centers[idx] * panoW;
        const cy = baseCenterY + cyOffsets[idx];
        const half = radii[idx];
        const pad = 16 * s;
        const frameX = cx - half - pad;
        const frameY = cy - half - pad;
        const frameW = (half + pad) * 2;
        const frameH = (half + pad) * 2;

        // Soft glowing glass frame backdrop
        gc.save();
        gc.fillStyle = 'rgba(13,19,38,0.72)';
        gc.strokeStyle = accents[idx];
        gc.lineWidth = 4.5 * s;
        gc.shadowColor = accents[idx];
        gc.shadowBlur = 24 * s;
        gc.beginPath();
        gc.rect(frameX, frameY, frameW, frameH);
        gc.fill();
        gc.stroke();
        gc.restore();

        // Top badge pill
        const bw = 180 * s;
        const bh = 30 * s;
        gc.fillStyle = accents[idx];
        gc.fillRect(cx - bw / 2, frameY - bh - 12 * s, bw, bh);
        gc.font = `bold ${14 * s}px sans-serif`;
        gc.fillStyle = '#0B1020';
        gc.fillText(badges[idx], cx, frameY - bh / 2 - 12 * s);

        // Portrait image
        const raw = await rm.getRawFileContent(files[idx]);
        const src = image.createImageSource(raw.buffer as ArrayBuffer);
        const pm = await src.createPixelMap({
          desiredSize: { width: Math.round(half * 2), height: Math.round(half * 2) },
          desiredPixelFormat: image.PixelMapFormat.RGBA_8888
        });
        gc.drawImage(pm, cx - half, cy - half, half * 2, half * 2);
        await pm.release();
        await src.release();

        // Bottom label plate
        const lw = Math.max(280 * s, frameW * 0.92);
        const lh = 40 * s;
        gc.fillStyle = 'rgba(10,16,32,0.84)';
        gc.strokeStyle = 'rgba(255,255,255,0.22)';
        gc.lineWidth = 1.5 * s;
        gc.fillRect(cx - lw / 2, frameY + frameH + 14 * s, lw, lh);
        gc.strokeRect(cx - lw / 2, frameY + frameH + 14 * s, lw, lh);
        gc.font = `bold ${16 * s}px sans-serif`;
        gc.fillStyle = '#F1F5F9';
        gc.fillText(labels[idx], cx, frameY + frameH + 14 * s + lh / 2);
      }

      // 7. Back (±180°) color / skin calibration cards
      const swatches: string[] = ['#FFF0E6', '#FAD4BF', '#E3A882', '#C99E7B', '#E85D75', '#00F2FE', '#B388FF', '#FFB86C'];
      const drawCalibCard = (cx: number, cy: number): void => {
        const cw = 150 * s;
        const ch = 120 * s;
        gc.fillStyle = 'rgba(13,19,38,0.78)';
        gc.strokeStyle = 'rgba(148,163,184,0.35)';
        gc.lineWidth = 1.5 * s;
        gc.fillRect(cx - cw / 2, cy - ch / 2, cw, ch);
        gc.strokeRect(cx - cw / 2, cy - ch / 2, cw, ch);
        gc.font = `bold ${11 * s}px sans-serif`;
        gc.fillStyle = 'rgba(203,213,225,0.85)';
        gc.fillText('COLOR CALIB ±180°', cx, cy - ch / 2 + 18 * s);
        const sw = (cw - 24 * s) / 4;
        for (let i = 0; i < swatches.length; i++) {
          const col = i % 4;
          const row = Math.floor(i / 4);
          gc.fillStyle = swatches[i];
          gc.fillRect(cx - cw / 2 + 12 * s + col * sw + 2 * s, cy - 22 * s + row * 34 * s, sw - 4 * s, 26 * s);
        }
      };
      drawCalibCard(panoW * 0.06, panoH * 0.52);
      drawCalibCard(panoW * 0.94, panoH * 0.52);

      // Extract actual physical pixel buffer (matches vp*dpr) and upload to GLES3 sphere texture
      const finalPm = gc.getPixelMap(0, 0, canvasVpW, canvasVpH);
      const info = await finalPm.getImageInfo();
      const outW = info.size.width;
      const outH = info.size.height;
      const panoBuf = new ArrayBuffer(outW * outH * 4);
      await finalPm.readPixelsToBuffer(panoBuf);
      await finalPm.release();
      vrRender.setPanoramaRgba(new Uint8Array(panoBuf), outW, outH);
      vrRender.setView(0, 0, this.fov);
      this.showToast(`已加载 ${outW}×${outH} 美颜环绕画廊（拖动环视 / 双指缩放）`);
    } catch (e) {
      const msg = e instanceof Error ? e.message : JSON.stringify(e);
      this.showToast(`加载全景图失败：${msg}`);
    }
  }

  private async releasePlayer(): Promise<void> {
    try { vrRender.audioMirrorStop(); } catch {}
    this.saveResumePosition(true);
    if (this.avPlayer) {
      try {
        await this.avPlayer.release();
      } catch {
        // Ignore release error
      }
      this.avPlayer = undefined;
    }
    if (this.openFile) {
      try {
        fs.closeSync(this.openFile);
      } catch {
        // Ignore close error
      }
      this.openFile = undefined;
    }
  }

  private async openMediaUrl(
    url: string,
    titleHint?: string,
    referer?: string,
    cookie?: string,
    userAgent?: string
  ): Promise<void> {
    const clean = url.trim();
    if (clean.length === 0) {
      return;
    }
    try {
      vrRender.clearPanorama();
    } catch {
      // Ignore
    }
    const title = titleHint && titleHint.trim().length > 0 ? titleHint.trim() : extractTitleFromUrl(clean);
    const detected = autoDetectVrFromName(`${title} ${clean}`);
    this.projectionMode = detected.projection;
    this.stereoMode = detected.stereo;
    if (detected.fisheyeFovDeg !== undefined) {
      this.fisheyeFovDeg = detected.fisheyeFovDeg;
    }
    this.syncVrParams();
    this.syncLensOptions();
    this.sourceTitle = title;
    this.currentMediaUri = clean;
    this.hasMedia = true;
    this.positionMs = 0;
    this.durationMs = 0;
    this.videoAspect = 0;
    this.projectionUserAdjusted = false;
    this.autoDetectedForCurrent = false;
    this.autoOrientedForCurrent = false;
    this.lastSavedPosSec = -1;
    this.resumeSeekDone = false;
    this.wakeChrome();

    const filtered = this.recentItems.filter((item) => item.url !== clean);
    const entry: RecentMediaItem = {
      title: title,
      url: clean,
      projection: this.projectionMode,
      stereo: this.stereoMode
    };
    this.recentItems = [entry, ...filtered].slice(0, 6);

    await this.releasePlayer();
    if (!canIUse('SystemCapability.Multimedia.Media.AVPlayer')) {
      this.showToast('当前设备不支持 AVPlayer');
      return;
    }
    try {
      const player = await media.createAVPlayer();
      this.avPlayer = player;
      player.on('stateChange', async (state: string) => {
        if (state === 'initialized') {
          const targetSurface = this.getActiveVideoSurfaceId();
          if (targetSurface.length > 0) {
            player.surfaceId = targetSurface;
          }
          await player.prepare();
        } else if (state === 'prepared') {
          this.durationMs = player.duration > 0 ? player.duration : 0;
          if (player.width > 0 && player.height > 0) {
            this.videoAspect = player.width / player.height;
            this.applyAutoProjectionFromSize(player.width, player.height);
            this.applyAutoOrientation(player.width, player.height);
          }
          player.setVolume(this.audioMirror ? 0 : this.volume);
          if (!this.resumeSeekDone) {
            this.resumeSeekDone = true;
            const saved = this.getSavedResumePosition(clean);
            if (saved > 3000 && (this.durationMs <= 0 || saved < this.durationMs - 5000)) {
              try {
                player.seek(saved);
                this.positionMs = saved;
                this.showToast(`已恢复上次进度 ${formatTimeMs(saved)}`);
              } catch {
                // Ignore seek failure
              }
            }
          }
          await player.play();
          this.isPlaying = true;
          if (this.audioMirror) {
            this.syncAudioMirror();
          }
        } else if (state === 'playing') {
          this.isPlaying = true;
          if (this.audioMirror) {
            try { vrRender.audioMirrorSetPaused(false); } catch {}
          }
        } else if (state === 'paused' || state === 'stopped') {
          this.isPlaying = false;
          if (this.audioMirror) {
            try { vrRender.audioMirrorSetPaused(true); } catch {}
          }
          this.saveResumePosition(true);
        } else if (state === 'completed') {
          this.isPlaying = false;
          if (this.currentMediaUri.length > 0) {
            this.savePref(this.resumeKeyForUri(this.currentMediaUri), 0);
          }
        }
      });
      player.on('timeUpdate', (time: number) => {
        this.positionMs = time;
        this.saveResumePosition(false);
        if (this.extCues.length > 0 && this.aiSubEnabled) {
          this.syncExtSubFrame();
        } else if (this.aiSubEnabled) {
          this.syncAsrFrame();
        }
      });
      player.on('videoSizeChange', (width: number, height: number) => {
        if (width > 0 && height > 0) {
          this.videoAspect = width / height;
          this.applyAutoProjectionFromSize(width, height);
          this.applyAutoOrientation(width, height);
        }
      });
      player.on('error', (err) => {
        this.showToast(this.describePlaybackError(err.code, err.message || ''));
      });

      const headers: Record<string, string> = {};
      if (userAgent && userAgent.length > 0) {
        headers['User-Agent'] = userAgent;
      }
      if (referer && referer.length > 0) {
        headers['Referer'] = referer;
      }
      if (cookie && cookie.length > 0) {
        headers['Cookie'] = cookie;
      }
      if (Object.keys(headers).length > 0 && clean.startsWith('http')
        && canIUse('SystemCapability.Multimedia.Media.Core')) {
        player.setMediaSource(media.createMediaSourceWithUrl(clean, headers));
      } else if (clean.startsWith('http://') || clean.startsWith('https://') || clean.startsWith('fd://')) {
        player.url = clean;
      } else {
        // HarmonyOS AVPlayer requires fd://<fd> for file:// URIs returned by PhotoViewPicker / DocumentViewPicker
        const f = fs.openSync(clean, fs.OpenMode.READ_ONLY);
        this.openFile = f;
        player.url = `fd://${f.fd}`;
      }
      if (this.aiSubEnabled || this.autoAsrEnabled) {
        this.aiSubEnabled = true;
        this.startAsrForCurrent();
      }
      this.showToast(`已打开：${title} (${this.projectionMode} · ${this.stereoLabel(this.stereoMode)})`);
    } catch (e) {
      this.showToast(`播放器初始化失败：${JSON.stringify(e)}`);
    }
  }

  private async pickLocalVideo(): Promise<void> {
    try {
      const viewPicker = new photoAccessHelper.PhotoViewPicker();
      const opts = new photoAccessHelper.PhotoSelectOptions();
      opts.MIMEType = photoAccessHelper.PhotoViewMIMETypes.VIDEO_TYPE;
      opts.maxSelectNumber = 1;
      const res = await viewPicker.select(opts);
      if (res.photoUris.length > 0) {
        await this.openMediaUrl(res.photoUris[0]);
      }
    } catch {
      this.showToast('未选择视频文件');
    }
  }

  private async pickDocumentVideo(): Promise<void> {
    try {
      const ctx = this.getUIContext().getHostContext() as common.UIAbilityContext;
      const docPicker = new picker.DocumentViewPicker(ctx);
      const opts = new picker.DocumentSelectOptions();
      opts.maxSelectNumber = 1;
      opts.fileSuffixFilters = ['.mp4', '.mkv', '.webm', '.mov', '.flv', '.avi', '.m3u8'];
      const uris = await docPicker.select(opts);
      if (uris.length > 0) {
        await this.openMediaUrl(uris[0]);
      }
    } catch {
      this.showToast('未选择视频文件');
    }
  }

  private describePlaybackError(code: number, message: string): string {
    const m = (message || '').toLowerCase();
    // HarmonyOS AVPlayer error codes & capability messages
    if (code === 5400104 || m.includes('exceed') || m.includes('capability') || m.includes('resolution')
      || m.includes('profile') || m.includes('level') || m.includes('timeout')) {
      return `${this.t('err_codec_exceeded', '视频超出当前设备硬解上限，建议改用 4K H.264/HEVC 版本')} (${code})`;
    }
    if (code === 5400106 || code === 5400102 || code === 5400103 || code === 5400105
      || m.includes('unsupport') || m.includes('format') || m.includes('codec') || m.includes('demux')) {
      return `${this.t('err_format_unsupported', '暂不支持该视频封装或编码格式，建议转换为 MP4')} (${code})`;
    }
    if (code === 5400101 || code === 5400107 || code === 5410001 || code === 5410002 || code === 5410003
      || m.includes('permission') || m.includes('access') || m.includes('io') || m.includes('network')) {
      return `${this.t('err_io_network', '读取视频失败或文件权限受限')} (${code})`;
    }
    return `${this.t('err_decode_generic', '播放失败，当前视频可能超出系统解码能力')} (${code}${message ? `: ${message}` : ''})`;
  }

  private applyAutoOrientation(width: number, height: number): void {
    if (this.autoOrientedForCurrent || width <= 0 || height <= 0) {
      return;
    }
    this.autoOrientedForCurrent = true;
    if (width <= height || this.isLandscape()) {
      return;
    }
    if (deviceInfo.deviceType !== 'phone' && deviceInfo.deviceType !== 'tablet') {
      return;
    }
    try {
      const ctx = this.getUIContext().getHostContext() as common.UIAbilityContext;
      window.getLastWindow(ctx).then((win) => {
        win.setPreferredOrientation(window.Orientation.LANDSCAPE).then(() => {
          setTimeout(() => {
            this.updateScreenRotation();
            this.applyImmersiveSystemBars();
          }, 150);
        }).catch(() => {});
      }).catch(() => {});
    } catch {
      // Ignore on unsupported devices
    }
  }

  private applyAutoProjectionFromSize(width: number, height: number): void {
    if (this.projectionUserAdjusted || this.autoDetectedForCurrent || width <= 0 || height <= 0) {
      return;
    }
    const suggestion = detectProjectionFromSize(width, height, this.sourceTitle);
    if (!suggestion) {
      return;
    }
    this.autoDetectedForCurrent = true;
    const changed = suggestion.projection !== this.projectionMode || suggestion.stereo !== this.stereoMode;
    if (changed) {
      this.projectionMode = suggestion.projection;
      this.stereoMode = suggestion.stereo;
      if (suggestion.fisheyeFovDeg !== undefined) {
        this.fisheyeFovDeg = suggestion.fisheyeFovDeg;
      }
      this.syncVrParams();
      this.syncLensOptions();
      this.showToast(`智能识别：${suggestion.reason || suggestion.projection} (${this.stereoLabel(this.stereoMode)})`);
    }
  }

  private togglePlayPause(): void {
    if (!this.avPlayer) {
      return;
    }
    try {
      if (this.isPlaying) {
        this.avPlayer.pause().catch(() => {});
      } else {
        this.avPlayer.play().catch(() => {});
      }
    } catch {
      this.showToast('切换播放状态失败');
    }
    this.wakeChrome();
  }

  private seekBySeconds(deltaSec: number): void {
    if (!this.avPlayer || !this.hasMedia) {
      return;
    }
    const deltaMs = deltaSec * 1000;
    const rawTarget = this.positionMs + deltaMs;
    const maxPos = this.durationMs > 0 ? this.durationMs : Math.max(0, rawTarget);
    const target = Math.max(0, Math.min(maxPos, rawTarget));
    try {
      this.avPlayer.seek(target);
      this.positionMs = target;
      this.showToast(deltaSec > 0 ? `快进 ${deltaSec}s` : `快退 ${Math.abs(deltaSec)}s`);
    } catch {
      // Ignore
    }
    this.wakeChrome();
  }

  private adjustVolume(delta: number): void {
    const next = Math.max(0, Math.min(1, this.volume + delta));
    this.volume = Math.round(next * 100) / 100;
    if (this.volume > 0.01) {
      this.savedVolumeBeforeMute = this.volume;
    }
    if (this.avPlayer && !this.audioMirror) {
      try { this.avPlayer.setVolume(this.volume); } catch {}
    }
    this.showToast(`音量 ${Math.round(this.volume * 100)}%`);
    this.wakeChrome();
  }

  private toggleMute(): void {
    if (this.volume > 0.01) {
      this.savedVolumeBeforeMute = this.volume;
      this.volume = 0;
    } else {
      this.volume = this.savedVolumeBeforeMute > 0.01 ? this.savedVolumeBeforeMute : 0.85;
    }
    if (this.avPlayer && !this.audioMirror) {
      try { this.avPlayer.setVolume(this.volume); } catch {}
    }
    this.showToast(this.volume <= 0.01 ? this.t('vol_mute', '静音') : `音量 ${Math.round(this.volume * 100)}%`);
    this.wakeChrome();
  }

  private adjustFov(delta: number): void {
    if (this.projectionMode === '2D') {
      return;
    }
    this.fov = Math.max(45, Math.min(140, this.fov + delta));
    try {
      vrRender.setView(0, 0, this.fov);
    } catch {
      // Ignore
    }
  }

  private stepSpeed(dir: number): void {
    const steps: number[] = [0.75, 1.0, 1.25, 1.5, 2.0];
    let idx = steps.indexOf(this.playbackSpeed);
    if (idx < 0) { idx = 1; }
    const next = steps[Math.max(0, Math.min(steps.length - 1, idx + dir))];
    this.applyPlaybackSpeed(next);
    this.showToast(`${this.t('playback_speed', '倍速')} ${next}x`);
    this.wakeChrome();
  }

  private handleInputKeyEvent(event: KeyEvent): boolean {
    if (event.type !== KeyType.Down) {
      return false;
    }
    if (this.disclaimerOpen) {
      return false;
    }
    const code = event.keyCode;

    // Always-available cancel / menu / gamepad back
    if (code === KeyCode.KEYCODE_ESCAPE || code === KeyCode.KEYCODE_BUTTON_B) {
      if (this.drawerOpen) {
        this.drawerOpen = false;
        this.wakeChrome();
        return true;
      }
      if (this.isUiLocked) {
        this.isUiLocked = false;
        this.wakeChrome();
        return true;
      }
      return false;
    }

    if (code === KeyCode.KEYCODE_BUTTON_START || code === KeyCode.KEYCODE_MENU) {
      this.drawerOpen = !this.drawerOpen;
      this.wakeChrome();
      return true;
    }

    if (code === KeyCode.KEYCODE_BUTTON_SELECT) {
      this.isUiLocked = !this.isUiLocked;
      if (this.isUiLocked) {
        this.drawerOpen = false;
      }
      this.wakeChrome();
      return true;
    }

    // Media & Gamepad Play / Pause
    if (code === KeyCode.KEYCODE_MEDIA_PLAY_PAUSE || code === KeyCode.KEYCODE_BUTTON_A
      || code === KeyCode.KEYCODE_DPAD_CENTER) {
      if (this.hasMedia) {
        this.togglePlayPause();
        return true;
      }
    }
    if (code === KeyCode.KEYCODE_MEDIA_PLAY && this.hasMedia && !this.isPlaying) {
      this.togglePlayPause();
      return true;
    }
    if (code === KeyCode.KEYCODE_MEDIA_PAUSE && this.hasMedia && this.isPlaying) {
      this.togglePlayPause();
      return true;
    }

    // Media / Gamepad bumpers / PageUp / PageDown -> Seek
    if (code === KeyCode.KEYCODE_MEDIA_REWIND || code === KeyCode.KEYCODE_BUTTON_L1
      || code === KeyCode.KEYCODE_PAGE_UP) {
      this.seekBySeconds(-this.seekStepSec);
      return true;
    }
    if (code === KeyCode.KEYCODE_MEDIA_FAST_FORWARD || code === KeyCode.KEYCODE_BUTTON_R1
      || code === KeyCode.KEYCODE_PAGE_DOWN) {
      this.seekBySeconds(this.seekStepSec);
      return true;
    }

    // Gamepad L2 / R2 -> Zoom FOV in VR or Speed step in 2D
    if (code === KeyCode.KEYCODE_BUTTON_L2) {
      if (this.projectionMode !== '2D') {
        this.adjustFov(6);
      } else {
        this.stepSpeed(-1);
      }
      return true;
    }
    if (code === KeyCode.KEYCODE_BUTTON_R2) {
      if (this.projectionMode !== '2D') {
        this.adjustFov(-6);
      } else {
        this.stepSpeed(1);
      }
      return true;
    }

    // Gamepad X / Y / Thumb buttons
    if (code === KeyCode.KEYCODE_BUTTON_X || code === KeyCode.KEYCODE_BUTTON_THUMBL) {
      if (this.projectionMode !== '2D') {
        this.resetVrView();
        return true;
      }
    }
    if (code === KeyCode.KEYCODE_BUTTON_Y) {
      this.toggleGyro();
      return true;
    }
    if (code === KeyCode.KEYCODE_BUTTON_THUMBR) {
      this.aiSubEnabled = !this.aiSubEnabled;
      this.wakeChrome();
      return true;
    }

    // Volume hardware keys
    if (code === KeyCode.KEYCODE_VOLUME_UP) {
      this.adjustVolume(0.05);
      return true;
    }
    if (code === KeyCode.KEYCODE_VOLUME_DOWN) {
      this.adjustVolume(-0.05);
      return true;
    }
    if (code === KeyCode.KEYCODE_VOLUME_MUTE) {
      this.toggleMute();
      return true;
    }

    // D-pad / Arrow keys: VR camera pan OR 2D seek/volume
    if (code === KeyCode.KEYCODE_DPAD_LEFT) {
      if (this.projectionMode !== '2D' && !this.drawerOpen) {
        try { vrRender.pan(4.5, 0); } catch {}
        return true;
      }
      if (this.hasMedia) {
        this.seekBySeconds(-10);
        return true;
      }
    }
    if (code === KeyCode.KEYCODE_DPAD_RIGHT) {
      if (this.projectionMode !== '2D' && !this.drawerOpen) {
        try { vrRender.pan(-4.5, 0); } catch {}
        return true;
      }
      if (this.hasMedia) {
        this.seekBySeconds(10);
        return true;
      }
    }
    if (code === KeyCode.KEYCODE_DPAD_UP) {
      if (this.projectionMode !== '2D' && !this.drawerOpen) {
        try { vrRender.pan(0, 4.0); } catch {}
        return true;
      }
      if (this.hasMedia) {
        this.adjustVolume(0.10);
        return true;
      }
    }
    if (code === KeyCode.KEYCODE_DPAD_DOWN) {
      if (this.projectionMode !== '2D' && !this.drawerOpen) {
        try { vrRender.pan(0, -4.0); } catch {}
        return true;
      }
      if (this.hasMedia) {
        this.adjustVolume(-0.10);
        return true;
      }
    }

    // Keyboard shortcuts
    if (code === KeyCode.KEYCODE_SPACE || code === KeyCode.KEYCODE_ENTER || code === KeyCode.KEYCODE_K) {
      if (this.hasMedia) {
        this.togglePlayPause();
        return true;
      }
    }
    if (code === KeyCode.KEYCODE_J) {
      this.seekBySeconds(-this.seekStepSec);
      return true;
    }
    if (code === KeyCode.KEYCODE_L) {
      this.seekBySeconds(this.seekStepSec);
      return true;
    }
    if (code === KeyCode.KEYCODE_A && this.projectionMode !== '2D') {
      try { vrRender.pan(4.5, 0); } catch {}
      return true;
    }
    if (code === KeyCode.KEYCODE_D && this.projectionMode !== '2D') {
      try { vrRender.pan(-4.5, 0); } catch {}
      return true;
    }
    if (code === KeyCode.KEYCODE_W && this.projectionMode !== '2D') {
      try { vrRender.pan(0, 4.0); } catch {}
      return true;
    }
    if (code === KeyCode.KEYCODE_S && this.projectionMode !== '2D') {
      try { vrRender.pan(0, -4.0); } catch {}
      return true;
    }
    if (code === KeyCode.KEYCODE_R && this.projectionMode !== '2D') {
      this.resetVrView();
      return true;
    }
    if (code === KeyCode.KEYCODE_G) {
      this.toggleGyro();
      return true;
    }
    if (code === KeyCode.KEYCODE_M) {
      this.toggleMute();
      return true;
    }
    if (code === KeyCode.KEYCODE_C) {
      this.aiSubEnabled = !this.aiSubEnabled;
      this.wakeChrome();
      return true;
    }
    if (code === KeyCode.KEYCODE_B) {
      this.floatingBallsEnabled = !this.floatingBallsEnabled;
      this.savePref('floatingBallsEnabled', this.floatingBallsEnabled);
      this.wakeChrome();
      return true;
    }
    if (code === KeyCode.KEYCODE_F || code === KeyCode.KEYCODE_F11) {
      this.toggleOrientation();
      return true;
    }
    if (code === KeyCode.KEYCODE_TAB) {
      this.drawerOpen = !this.drawerOpen;
      this.wakeChrome();
      return true;
    }
    if (code === KeyCode.KEYCODE_PLUS || code === KeyCode.KEYCODE_EQUALS) {
      if (this.projectionMode !== '2D') {
        this.adjustFov(-5);
      } else {
        this.adjustVolume(0.05);
      }
      return true;
    }
    if (code === KeyCode.KEYCODE_MINUS) {
      if (this.projectionMode !== '2D') {
        this.adjustFov(5);
      } else {
        this.adjustVolume(-0.05);
      }
      return true;
    }
    if (code === KeyCode.KEYCODE_LEFT_BRACKET) {
      this.stepSpeed(-1);
      return true;
    }
    if (code === KeyCode.KEYCODE_RIGHT_BRACKET) {
      this.stepSpeed(1);
      return true;
    }
    return false;
  }

  private calcDirectWidth(): Length {
    if (this.videoAspect <= 0 || this.stageW <= 0 || this.stageH <= 0) {
      return '100%';
    }
    const stageAspect = this.stageW / this.stageH;
    return stageAspect > this.videoAspect ? this.stageH * this.videoAspect : '100%';
  }

  private calcDirectHeight(): Length {
    if (this.videoAspect <= 0 || this.stageW <= 0 || this.stageH <= 0) {
      return '100%';
    }
    const stageAspect = this.stageW / this.stageH;
    return stageAspect > this.videoAspect ? '100%' : this.stageW / this.videoAspect;
  }

  build() {
    Navigation(this.pathStack) {
      Stack({ alignContent: Alignment.Center }) {
        // VR OpenGL ES 3.0 XComponent Surface (always mounted behind home card so EGL + OH_NativeImage stay ready)
        XComponent({
          id: 'vrSurface',
          type: XComponentType.SURFACE,
          libraryname: 'vr_render',
          controller: this.xComponentController
        })
          .width('100%')
          .height('100%')
          .opacity(this.shouldUseVrSurface() ? 1 : 0)
          .onLoad(() => {
            this.surfaceId = this.xComponentController.getXComponentSurfaceId();
            this.syncVrParams();
          })

        // Solid black cinema backdrop & native 2D direct XComponent Surface
        // Conditionally mounted because HarmonyOS XComponent hardware overlay ignores ArkUI opacity(0).
        // When beauty is active in 2D mode, routes through vrSurface GPU shader automatically.
        if (this.hasMedia && this.projectionMode === '2D' && !this.hasActiveBeauty() && !this.mirrorH) {
          Column()
            .width('100%')
            .height('100%')
            .backgroundColor('#000000')
            .hitTestBehavior(HitTestMode.None)

          XComponent({
            id: 'directSurface',
            type: XComponentType.SURFACE,
            controller: this.directXComponentController
          })
            .width(this.calcDirectWidth())
            .height(this.calcDirectHeight())
            .hitTestBehavior(HitTestMode.None)
            .onLoad(() => {
              this.directSurfaceId = this.directXComponentController.getXComponentSurfaceId();
              if (this.avPlayer && this.hasMedia && !this.shouldUseVrSurface() && this.directSurfaceId.length > 0) {
                try {
                  this.avPlayer.surfaceId = this.directSurfaceId;
                } catch {
                  // Ignore
                }
              }
            })
        }

        // Transparent Gesture Overlay (Pan + Pinch + Tap always wake chrome reliably)
        Column()
          .width('100%')
          .height('100%')
          .backgroundColor('#01000000')
          .hitTestBehavior(HitTestMode.Block)
          .gesture(
            GestureGroup(GestureMode.Parallel,
              GestureGroup(GestureMode.Exclusive,
                TapGesture({ count: 2, distanceThreshold: 24 })
                  .onAction(() => {
                    if (this.isPanning || (Date.now() - this.lastPanEndMs) < 450) {
                      return;
                    }
                    if (this.hasMedia && this.projectionMode !== '2D') {
                      this.resetVrView();
                    } else if (this.hasMedia) {
                      this.togglePlayPause();
                    }
                  }),
                TapGesture({ count: 1 })
                  .onAction(() => {
                    if (this.isPanning || (Date.now() - this.lastPanEndMs) < 250) {
                      return;
                    }
                    this.toggleChrome();
                  })
              ),
              PanGesture({ distance: 10 })
                .onActionStart(() => {
                  this.isPanning = true;
                  this.lastPanX = 0;
                  this.lastPanY = 0;
                })
                .onActionUpdate((event: GestureEvent) => {
                  if (this.projectionMode !== '2D') {
                    const dx = event.offsetX - this.lastPanX;
                    const dy = event.offsetY - this.lastPanY;
                    this.lastPanX = event.offsetX;
                    this.lastPanY = event.offsetY;
                    const sens = event.sourceTool === SourceTool.Pen ? 0.22 : 0.25;
                    try {
                      vrRender.pan(dx * sens, dy * sens);
                    } catch {
                      // Ignore
                    }
                  }
                })
                .onActionEnd(() => {
                  this.isPanning = false;
                  this.lastPanEndMs = Date.now();
                })
                .onActionCancel(() => {
                  this.isPanning = false;
                  this.lastPanEndMs = Date.now();
                }),
              PinchGesture()
                .onActionStart(() => {
                  this.pinchBaseFov = this.fov;
                })
                .onActionUpdate((event: GestureEvent) => {
                  if (this.projectionMode !== '2D' && event.scale > 0) {
                    this.fov = Math.max(45, Math.min(140, this.pinchBaseFov / event.scale));
                    try {
                      vrRender.setView(0, 0, this.fov);
                    } catch {
                      // Ignore
                    }
                  }
                })
            )
          )
          .onHover((isHover: boolean) => {
            if (isHover && this.hasMedia && !this.isUiLocked) {
              this.wakeChrome();
            }
          })
          .onMouse((event: MouseEvent) => {
            if (event.action === MouseAction.Press) {
              if (event.button === MouseButton.Right) {
                this.drawerOpen = !this.drawerOpen;
                this.wakeChrome();
              } else if (event.button === MouseButton.Middle && this.projectionMode !== '2D') {
                this.resetVrView();
              }
            }
          })
          .onAxisEvent((event: AxisEvent) => {
            const v = event.getVerticalAxisValue();
            if (Math.abs(v) < 0.01) {
              return;
            }
            if (this.projectionMode !== '2D') {
              this.adjustFov(v > 0 ? 4 : -4);
            } else if (this.hasMedia) {
              this.adjustVolume(v > 0 ? -0.05 : 0.05);
            }
            this.wakeChrome();
          })

        // Home Empty State
        if (!this.hasMedia) {
          Image($r('app.media.home_bg'))
            .width('100%')
            .height('100%')
            .objectFit(ImageFit.Cover)
            .hitTestBehavior(HitTestMode.None)

          Column({ space: 16 }) {
            Image($r('app.media.app_icon'))
              .width(68)
              .height(68)
              .borderRadius(34)

            Text('AURA LENS')
              .fontSize(26)
              .fontWeight(FontWeight.Bold)
              .letterSpacing(4)
              .fontColor(ACCENT_COLOR)

            Text($r('app.string.home_subtitle'))
              .fontSize(13)
              .fontColor('#B4C0D0')

            Column({ space: 8 }) {
              Row({ space: 8 }) {
                Button($r('app.string.open_local_video'))
                  .layoutWeight(1)
                  .height(40)
                  .fontSize(12)
                  .fontWeight(FontWeight.Bold)
                  .fontColor('#081016')
                  .backgroundColor(ACCENT_COLOR)
                  .borderRadius(10)
                  .onClick(() => this.pickLocalVideo())

                Button($r('app.string.open_file_manager'))
                  .layoutWeight(1)
                  .height(40)
                  .fontSize(12)
                  .fontColor('#E8EFF7')
                  .backgroundColor('rgba(255,255,255,0.10)')
                  .borderRadius(10)
                  .onClick(() => this.pickDocumentVideo())
              }.width('100%')

              Row({ space: 8 }) {
                Button($r('app.string.privacy_and_license'))
                  .layoutWeight(1)
                  .height(38)
                  .fontSize(12)
                  .fontColor('#E8EFF7')
                  .backgroundColor('rgba(255,255,255,0.10)')
                  .borderRadius(10)
                  .onClick(() => { this.disclaimerOpen = true; })

                Button($r('app.string.demo_surround'))
                  .layoutWeight(1)
                  .height(38)
                  .fontSize(12)
                  .fontColor(ACCENT_COLOR)
                  .backgroundColor('rgba(92,224,230,0.14)')
                  .border({ width: 1, color: 'rgba(92,224,230,0.35)' })
                  .borderRadius(10)
                  .onClick(() => this.openDefaultPanorama())
              }.width('100%')
            }.width('100%')

            if (this.recentItems.length > 0) {
              Column({ space: 6 }) {
                Text($r('app.string.recent_media'))
                  .fontSize(11)
                  .fontColor('#8A99B0')
                  .alignSelf(ItemAlign.Start)
                ForEach(this.recentItems, (item: RecentMediaItem) => {
                  Row() {
                    Text(item.title)
                      .fontSize(12)
                      .fontColor('#DCE4EF')
                      .maxLines(1)
                      .textOverflow({ overflow: TextOverflow.Ellipsis })
                      .layoutWeight(1)
                    Text(item.projection)
                      .fontSize(10)
                      .fontColor(ACCENT_COLOR)
                  }
                  .width('100%')
                  .height(34)
                  .padding({ left: 10, right: 10 })
                  .backgroundColor('rgba(255,255,255,0.06)')
                  .borderRadius(8)
                  .onClick(() => this.openMediaUrl(item.url, item.title))
                })
              }
              .width('100%')
              .margin({ top: 6 })
            }
          }
          .width('86%')
          .constraintSize({ maxWidth: 460 })
          .padding(28)
          .backgroundBlurStyle(this.getGlassBlurStyle('panel'), this.getGlassOptions())
          .backgroundColor(this.getGlassFallbackBg())
          .shadow(ShadowStyle.OUTER_FLOATING_SM)
          .border({ width: 0.5, color: GLASS_BORDER })
          .borderRadius(22)
        }

        // Top Bar (1:1 Android: left title + subtitle, right 3 circular frosted icon buttons)
        if ((this.chromeVisible && !this.isUiLocked) || !this.hasMedia) {
          Row({ space: 10 }) {
            Column({ space: 2 }) {
              Text('Aura Lens')
                .fontSize(17)
                .fontWeight(FontWeight.Bold)
                .fontColor('#F5F2FF')
              Text(this.hasMedia ? `${this.sourceTitle} · ${this.projectionMode}` : this.t('top_demo_subtitle', '演示媒体 · VR / 2D 播放器'))
                .fontSize(11)
                .fontColor('rgba(255,255,255,0.78)')
                .maxLines(1)
                .textOverflow({ overflow: TextOverflow.Ellipsis })
            }
            .alignItems(HorizontalAlign.Start)
            .layoutWeight(1)

            Button({ type: ButtonType.Circle }) {
              SymbolGlyph($r('sys.symbol.plus'))
                .fontSize(20)
                .fontColor(['#FFFFFF'])
            }
              .width(40)
              .height(40)
              .padding(0)
              .backgroundBlurStyle(this.getGlassBlurStyle('ball'), this.getGlassOptions())
              .backgroundColor(this.getGlassFallbackBg())
              .shadow(ShadowStyle.OUTER_FLOATING_SM)
              .border({ width: 0.5, color: GLASS_BORDER })
              .onClick(() => this.pickLocalVideo())

            Button({ type: ButtonType.Circle }) {
              SymbolGlyph($r('sys.symbol.gearshape'))
                .fontSize(20)
                .fontColor(['#FFFFFF'])
            }
              .width(40)
              .height(40)
              .padding(0)
              .backgroundBlurStyle(this.getGlassBlurStyle('ball'), this.getGlassOptions())
              .backgroundColor(this.getGlassFallbackBg())
              .shadow(ShadowStyle.OUTER_FLOATING_SM)
              .border({ width: 0.5, color: GLASS_BORDER })
              .onClick(() => { this.drawerOpen = !this.drawerOpen; })
          }
          .width('100%')
          .padding({ left: 16, right: 16, top: this.isLandscape() ? 14 : 42, bottom: this.isLandscape() ? 14 : 26 })
          .linearGradient({
            direction: GradientDirection.Bottom,
            colors: [['rgba(28, 27, 31, 0.88)', 0.0], ['rgba(28, 27, 31, 0.62)', 0.55], ['rgba(28, 27, 31, 0.0)', 1.0]]
          })
          .position({ x: 0, y: 0 })
        }

        // Center-Left Circular UI Lock Button (1:1 Android)
        if (this.hasMedia && this.chromeVisible) {
          Button({ type: ButtonType.Circle }) {
            SymbolGlyph(this.isUiLocked ? $r('sys.symbol.lock_fill') : $r('sys.symbol.lock_open_fill'))
              .fontSize(20)
              .fontColor([this.isUiLocked ? '#FF6B6B' : ACCENT_COLOR])
          }
            .width(54)
            .height(54)
            .padding(0)
            .backgroundBlurStyle(this.getGlassBlurStyle('bar'), this.getGlassOptions())
            .backgroundColor(this.getGlassFallbackBg())
            .shadow(ShadowStyle.OUTER_FLOATING_SM)
            .border({ width: 0.5, color: GLASS_BORDER })
            .position({ x: 16, y: '44%' })
            .onClick(() => {
              this.isUiLocked = !this.isUiLocked;
              if (this.isUiLocked) {
                this.drawerOpen = false;
                this.showToast('已锁定控制界面');
              } else {
                this.showToast('已解锁控制界面');
              }
              this.wakeChrome();
            })
        }

        // Left-Side Floating Info & Marker Balls (Clock / Watch Time / Marker)
        // Always stay visible when chrome auto-hides; sit above dock (20) and below drawer (100).
        if (this.hasMedia && this.floatingBallsEnabled && !this.isUiLocked) {
          Column({ space: 8 }) {
            // Clock Ball
            if (this.ballOn[0]) {
              Button({ type: ButtonType.Circle }) {
                Column({ space: 0 }) {
                  Text(this.clockText).fontSize(10).fontWeight(FontWeight.Bold).fontColor('#FFFFFF')
                  Text('24H').fontSize(8).fontColor('#D4D0E2')
                }.alignItems(HorizontalAlign.Center)
              }
                .width(44)
                .height(44)
                .padding(0)
                .translate({ x: this.ballDx[0], y: this.ballDy[0] })
                .backgroundBlurStyle(this.getGlassBlurStyle('ball'), this.getGlassOptions())
              .backgroundColor(this.getGlassFallbackBg())
                .shadow(ShadowStyle.OUTER_FLOATING_SM)
                .border({ width: 0.5, color: GLASS_BORDER })
                .onClick(() => {
                  this.showToast(`当前时间 ${this.clockText}`);
                  this.wakeChrome();
                })
                .gesture(
                  PanGesture({ distance: 4 })
                    .onActionStart(() => this.startBallDrag(0))
                    .onActionUpdate((e: GestureEvent) => this.updateBallDrag(0, e.offsetX, e.offsetY))
                    .onActionEnd(() => this.endBallDrag())
                )
            }

            // Watch Time Ball
            if (this.ballOn[1]) {
              Button({ type: ButtonType.Circle }) {
                Column({ space: 0 }) {
                  Text(formatTimeMs(this.watchSec * 1000)).fontSize(9).fontWeight(FontWeight.Bold).fontColor('#FFFFFF')
                  Text($r('app.string.ball_watch')).fontSize(8).fontColor('#D4D0E2')
                }.alignItems(HorizontalAlign.Center)
              }
                .width(44)
                .height(44)
                .padding(0)
                .translate({ x: this.ballDx[1], y: this.ballDy[1] })
                .backgroundBlurStyle(this.getGlassBlurStyle('ball'), this.getGlassOptions())
              .backgroundColor(this.getGlassFallbackBg())
                .shadow(ShadowStyle.OUTER_FLOATING_SM)
                .border({ width: 0.5, color: GLASS_BORDER })
                .onClick(() => {
                  this.watchSec = 0;
                  this.showToast('观看时长已清零');
                  this.wakeChrome();
                })
                .gesture(
                  PanGesture({ distance: 4 })
                    .onActionStart(() => this.startBallDrag(1))
                    .onActionUpdate((e: GestureEvent) => this.updateBallDrag(1, e.offsetX, e.offsetY))
                    .onActionEnd(() => this.endBallDrag())
                )
            }

            // Timestamp Marker Ball
            if (this.ballOn[2]) {
              Button({ type: ButtonType.Circle }) {
                Column({ space: 0 }) {
                  Text(this.markerMs >= 0 ? '★' : '☆').fontSize(11).fontWeight(FontWeight.Bold).fontColor(this.markerMs >= 0 ? ACCENT_COLOR : '#FFFFFF')
                  Text(this.markerMs >= 0 ? formatTimeMs(this.markerMs) : this.t('ball_marker', '标记')).fontSize(8).fontColor('#D4D0E2')
                }.alignItems(HorizontalAlign.Center)
              }
                .width(44)
                .height(44)
                .padding(0)
                .translate({ x: this.ballDx[2], y: this.ballDy[2] })
                .backgroundBlurStyle(this.getGlassBlurStyle('ball'), this.getGlassOptions())
              .backgroundColor(this.getGlassFallbackBg())
                .shadow(ShadowStyle.OUTER_FLOATING_SM)
                .border({ width: 0.5, color: GLASS_BORDER })
                .onClick(() => {
                  if (this.markerMs < 0) {
                    this.markerMs = this.positionMs;
                    this.showToast(`已标记 ${formatTimeMs(this.markerMs)}`);
                  } else if (this.avPlayer) {
                    this.avPlayer.seek(this.markerMs);
                    this.showToast(`已跳转标记 ${formatTimeMs(this.markerMs)}`);
                  }
                  this.wakeChrome();
                })
                .gesture(
                  GestureGroup(GestureMode.Parallel,
                    PanGesture({ distance: 4 })
                      .onActionStart(() => this.startBallDrag(2))
                      .onActionUpdate((e: GestureEvent) => this.updateBallDrag(2, e.offsetX, e.offsetY))
                      .onActionEnd(() => this.endBallDrag()),
                    LongPressGesture()
                      .onAction(() => {
                        this.markerMs = -1;
                        this.showToast('已清除时间标记');
                        this.wakeChrome();
                      })
                  )
                )
            }
          }
          .position({ x: 16, y: this.isLandscape() ? '16%' : '18%' })
          .zIndex(50)
        }

        // Right-Side Floating Quick Balls (Speed / Play / +Step / -Step / Volume)
        if (this.hasMedia && this.floatingBallsEnabled && !this.isUiLocked) {
          Column({ space: 8 }) {
            if (this.ballOn[3]) {
              Button(`${this.playbackSpeed}X`, { type: ButtonType.Circle })
                .width(44)
                .height(44)
                .padding(0)
                .translate({ x: this.ballDx[3], y: this.ballDy[3] })
                .fontSize(11)
                .fontWeight(FontWeight.Bold)
                .fontColor('#FFFFFF')
                .backgroundBlurStyle(this.getGlassBlurStyle('ball'), this.getGlassOptions())
              .backgroundColor(this.getGlassFallbackBg())
                .shadow(ShadowStyle.OUTER_FLOATING_SM)
                .border({ width: 0.5, color: GLASS_BORDER })
                .onClick(() => {
                  const steps: number[] = [0.75, 1.0, 1.25, 1.5, 2.0];
                  const next = steps[(steps.indexOf(this.playbackSpeed) + 1) % steps.length];
                  this.applyPlaybackSpeed(next);
                  this.showToast(`倍速 ${next}x`);
                  this.wakeChrome();
                })
                .gesture(
                  PanGesture({ distance: 4 })
                    .onActionStart(() => this.startBallDrag(3))
                    .onActionUpdate((e: GestureEvent) => this.updateBallDrag(3, e.offsetX, e.offsetY))
                    .onActionEnd(() => this.endBallDrag())
                )
            }

            if (this.ballOn[4]) {
              Button({ type: ButtonType.Circle }) {
                SymbolGlyph(this.isPlaying ? $r('sys.symbol.pause_fill') : $r('sys.symbol.play_fill'))
                  .fontSize(18)
                  .fontColor(['#FFFFFF'])
              }
                .width(44)
                .height(44)
                .padding(0)
                .translate({ x: this.ballDx[4], y: this.ballDy[4] })
                .backgroundBlurStyle(this.getGlassBlurStyle('ball'), this.getGlassOptions())
              .backgroundColor(this.getGlassFallbackBg())
                .shadow(ShadowStyle.OUTER_FLOATING_SM)
                .border({ width: 0.5, color: GLASS_BORDER })
                .onClick(() => this.togglePlayPause())
                .gesture(
                  PanGesture({ distance: 4 })
                    .onActionStart(() => this.startBallDrag(4))
                    .onActionUpdate((e: GestureEvent) => this.updateBallDrag(4, e.offsetX, e.offsetY))
                    .onActionEnd(() => this.endBallDrag())
                )
            }

            if (this.ballOn[5]) {
              Button({ type: ButtonType.Circle }) {
                Column({ space: 0 }) {
                  Text('»').fontSize(11).fontWeight(FontWeight.Bold).fontColor('#FFFFFF')
                  Text(`${this.seekStepSec}s`).fontSize(9).fontColor('#E8E4F3')
                }.alignItems(HorizontalAlign.Center)
              }
                .width(44)
                .height(44)
                .padding(0)
                .translate({ x: this.ballDx[5], y: this.ballDy[5] })
                .backgroundBlurStyle(this.getGlassBlurStyle('ball'), this.getGlassOptions())
              .backgroundColor(this.getGlassFallbackBg())
                .shadow(ShadowStyle.OUTER_FLOATING_SM)
                .border({ width: 0.5, color: GLASS_BORDER })
                .gesture(
                  GestureGroup(GestureMode.Parallel,
                    PanGesture({ distance: 6 })
                      .onActionStart(() => this.startBallDrag(5))
                      .onActionUpdate((e: GestureEvent) => this.updateBallDrag(5, e.offsetX, e.offsetY))
                      .onActionEnd(() => this.endBallDrag()),
                    GestureGroup(GestureMode.Exclusive,
                      TapGesture({ count: 2 })
                        .onAction(() => {
                          this.cycleSeekStep();
                          this.wakeChrome();
                        }),
                      TapGesture({ count: 1 })
                        .onAction(() => {
                          this.seekBySeconds(this.seekStepSec);
                        })
                    )
                  )
                )
            }

            if (this.ballOn[6]) {
              Button({ type: ButtonType.Circle }) {
                Column({ space: 0 }) {
                  Text('«').fontSize(11).fontWeight(FontWeight.Bold).fontColor('#FFFFFF')
                  Text(`${this.seekStepSec}s`).fontSize(9).fontColor('#E8E4F3')
                }.alignItems(HorizontalAlign.Center)
              }
                .width(44)
                .height(44)
                .padding(0)
                .translate({ x: this.ballDx[6], y: this.ballDy[6] })
                .backgroundBlurStyle(this.getGlassBlurStyle('ball'), this.getGlassOptions())
              .backgroundColor(this.getGlassFallbackBg())
                .shadow(ShadowStyle.OUTER_FLOATING_SM)
                .border({ width: 0.5, color: GLASS_BORDER })
                .gesture(
                  GestureGroup(GestureMode.Parallel,
                    PanGesture({ distance: 6 })
                      .onActionStart(() => this.startBallDrag(6))
                      .onActionUpdate((e: GestureEvent) => this.updateBallDrag(6, e.offsetX, e.offsetY))
                      .onActionEnd(() => this.endBallDrag()),
                    GestureGroup(GestureMode.Exclusive,
                      TapGesture({ count: 2 })
                        .onAction(() => {
                          this.cycleSeekStep();
                          this.wakeChrome();
                        }),
                      TapGesture({ count: 1 })
                        .onAction(() => {
                          this.seekBySeconds(-this.seekStepSec);
                        })
                    )
                  )
                )
            }

            if (this.ballOn[7]) {
              Button({ type: ButtonType.Circle }) {
                Column({ space: 0 }) {
                  Text(this.volume <= 0.01 ? this.t('vol_mute', '静音') : `${Math.round(this.volume * 100)}%`).fontSize(9).fontWeight(FontWeight.Bold).fontColor('#FFFFFF')
                  Text($r('app.string.ball_vol')).fontSize(8).fontColor('#D4D0E2')
                }.alignItems(HorizontalAlign.Center)
              }
                .width(44)
                .height(44)
                .padding(0)
                .translate({ x: this.ballDx[7], y: this.ballDy[7] })
                .backgroundBlurStyle(this.getGlassBlurStyle('ball'), this.getGlassOptions())
              .backgroundColor(this.getGlassFallbackBg())
                .shadow(ShadowStyle.OUTER_FLOATING_SM)
                .border({ width: 0.5, color: GLASS_BORDER })
                .onClick(() => {
                  const levels: number[] = [0.0, 0.35, 0.70, 1.0];
                  let idx = 0;
                  for (let i = 0; i < levels.length; i++) {
                    if (this.volume < levels[i] - 0.05) { idx = i; break; }
                    idx = 0;
                  }
                  this.volume = levels[idx];
                  if (this.avPlayer) {
                    try { this.avPlayer.setVolume(this.volume); } catch {}
                  }
                  this.showToast(`音量 ${Math.round(this.volume * 100)}%`);
                  this.wakeChrome();
                })
                .gesture(
                  PanGesture({ distance: 4 })
                    .onActionStart(() => this.startBallDrag(7))
                    .onActionUpdate((e: GestureEvent) => this.updateBallDrag(7, e.offsetX, e.offsetY))
                    .onActionEnd(() => this.endBallDrag())
                )
            }
          }
          .position({ x: '100%', y: this.isLandscape() ? '16%' : '36%' })
          .translate({ x: -60 })
          .zIndex(50)
        }

        // Toast Pill (compact wrap-content, centered cleanly near top)
        if (this.toastText.length > 0) {
          Row() {
            Text(this.toastText)
              .constraintSize({ maxWidth: '74%' })
              .textAlign(TextAlign.Center)
              .fontSize(12)
              .fontColor('#E8EFF7')
              .padding({ left: 16, right: 16, top: 7, bottom: 7 })
              .backgroundColor('rgba(16, 22, 32, 0.88)')
              .border({ width: 0.5, color: GLASS_BORDER })
              .borderRadius(20)
          }
          .width('100%')
          .justifyContent(FlexAlign.Center)
          .position({ x: 0, y: this.isLandscape() ? 20 : 88 })
          .hitTestBehavior(HitTestMode.None)
          .zIndex(120)
        }

        // Floating Subtitle Overlay (centered cleanly above bottom controls)
        if (this.hasMedia && (this.aiSubEnabled || this.extCues.length > 0) && (this.currentSubtitle.length > 0 || this.currentTranslation.length > 0)) {
          Column({ space: 4 }) {
            if (this.subDisplayMode !== 'translated' && this.currentSubtitle.length > 0) {
              Text(this.formatDisplaySubtitle(this.currentSubtitle))
                .fontSize(this.subFontSize)
                .fontWeight(this.subBold ? FontWeight.Bold : FontWeight.Normal)
                .fontColor(this.subTextColor)
                .textShadow(this.subBgAlpha <= 0.1 ? { radius: 4, color: '#CC000000', offsetX: 0, offsetY: 1 } : { radius: 0, color: '#00000000' })
                .textAlign(TextAlign.Center)
            }
            if (this.subDisplayMode !== 'original' && this.currentTranslation.length > 0) {
              Text(this.formatDisplaySubtitle(this.currentTranslation))
                .fontSize(Math.max(12, this.subFontSize - 2))
                .fontWeight(this.subBold ? FontWeight.Bold : FontWeight.Normal)
                .fontColor(this.subTransColor)
                .textShadow(this.subBgAlpha <= 0.1 ? { radius: 4, color: '#CC000000', offsetX: 0, offsetY: 1 } : { radius: 0, color: '#00000000' })
                .textAlign(TextAlign.Center)
            }
          }
          .width('88%')
          .padding({ left: 14, right: 14, top: 8, bottom: 8 })
          .backgroundColor(`rgba(0,0,0,${this.subBgAlpha})`)
          .borderRadius(8)
          .position({ x: '6%', y: `${this.subTopPct}%` })
        }

        // Right Glass Inspector Drawer
        if (this.drawerOpen) {
          Column({ space: 12 }) {
            Row({ space: 6 }) {
              Text($r('app.string.drawer_title'))
                .fontSize(15)
                .fontWeight(FontWeight.Bold)
                .fontColor('#E8EFF7')
              Blank()
              Button(this.floatingBallsEnabled ? this.t('balls_on', '悬浮球：开') : this.t('balls_off', '悬浮球：关'))
                .height(28)
                .padding({ left: 10, right: 10 })
                .fontSize(10)
                .fontWeight(FontWeight.Bold)
                .fontColor(this.floatingBallsEnabled ? ACCENT_ON_COLOR : '#DCE4EF')
                .backgroundColor(this.floatingBallsEnabled ? ACCENT_COLOR : 'rgba(255,255,255,0.10)')
                .onClick(() => {
                  this.floatingBallsEnabled = !this.floatingBallsEnabled;
                  this.savePref('floatingBallsEnabled', this.floatingBallsEnabled);
                  this.showToast(this.floatingBallsEnabled ? '已显示悬浮球' : '已隐藏悬浮球');
                })
              Button({ type: ButtonType.Circle }) {
                SymbolGlyph($r('sys.symbol.xmark'))
                  .fontSize(15)
                  .fontColor(['#E8EFF7'])
              }
                .width(32)
                .height(32)
                .padding(0)
                .backgroundColor('rgba(255,255,255,0.12)')
                .onClick(() => { this.drawerOpen = false; })
            }.width('100%')

            Row({ space: 5 }) {
              this.TabPill($r('app.string.tab_projection'), 'projection')
              this.TabPill($r('app.string.tab_subtitle'), 'subtitle')
              this.TabPill($r('app.string.tab_enhance'), 'enhance')
              this.TabPill($r('app.string.tab_transport'), 'transport')
            }.width('100%')

            Scroll() {
              Column({ space: 10 }) {

            if (this.activeTab === 'projection') {
              Text($r('app.string.projection_mode')).fontSize(11).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
              Flex({ wrap: FlexWrap.Wrap }) {
                ForEach(['2D', 'VR360', 'VR180', 'EAC', 'Fisheye'], (m: string) => {
                  Button(m)
                    .height(30)
                    .fontSize(11)
                    .margin({ right: 6, bottom: 6 })
                    .fontColor(this.projectionMode === m ? '#081016' : '#DCE4EF')
                    .backgroundColor(this.projectionMode === m ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                    .onClick(() => {
                      this.projectionUserAdjusted = true;
                      this.projectionMode = m as ProjectionMode;
                      this.syncVrParams();
                    })
                })
              }
              Text($r('app.string.jp_vr_presets')).fontSize(11).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
              Row({ space: 6 }) {
                Button(`VR180 ${this.t('stereo_sbs', '左右3D')}`)
                  .layoutWeight(1).height(28).padding(0).fontSize(9)
                  .fontColor('#DCE4EF')
                  .backgroundColor('rgba(255,255,255,0.08)')
                  .onClick(() => {
                    this.projectionMode = 'VR180';
                    this.stereoMode = 'SBS';
                    this.swapEyes = false;
                    this.syncVrParams();
                  })
                Button(`VR180 ${this.t('stereo_tab', '上下3D')}`)
                  .layoutWeight(1).height(28).padding(0).fontSize(9)
                  .fontColor('#DCE4EF')
                  .backgroundColor('rgba(255,255,255,0.08)')
                  .onClick(() => {
                    this.projectionMode = 'VR180';
                    this.stereoMode = 'TAB';
                    this.swapEyes = false;
                    this.syncVrParams();
                  })
                Button(`Fisheye200° ${this.t('stereo_sbs', '左右3D')}`)
                  .layoutWeight(1).height(28).padding(0).fontSize(9)
                  .fontColor('#DCE4EF')
                  .backgroundColor('rgba(255,255,255,0.08)')
                  .onClick(() => {
                    this.projectionMode = 'Fisheye';
                    this.stereoMode = 'SBS';
                    this.fisheyeFovDeg = 200;
                    this.swapEyes = false;
                    this.syncVrParams();
                    this.syncLensOptions();
                  })
              }.width('100%')
              Text($r('app.string.stereo_format')).fontSize(11).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
              Row({ space: 6 }) {
                ForEach(['MONO', 'SBS', 'TAB'], (s: string) => {
                  Button(this.stereoLabel(s as StereoMode))
                    .layoutWeight(1)
                    .height(30)
                    .fontSize(11)
                    .fontColor(this.stereoMode === s ? '#081016' : '#DCE4EF')
                    .backgroundColor(this.stereoMode === s ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                    .onClick(() => {
                      this.projectionUserAdjusted = true;
                      this.stereoMode = s as StereoMode;
                      this.syncVrParams();
                    })
                })
              }.width('100%')
              if (this.stereoMode !== 'MONO') {
                Row({ space: 6 }) {
                  Button($r('app.string.left_eye'))
                    .layoutWeight(1)
                    .height(30)
                    .fontSize(11)
                    .fontColor(!this.swapEyes ? '#081016' : '#DCE4EF')
                    .backgroundColor(!this.swapEyes ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                    .onClick(() => {
                      this.swapEyes = false;
                      this.syncVrParams();
                    })
                  Button($r('app.string.right_eye'))
                    .layoutWeight(1)
                    .height(30)
                    .fontSize(11)
                    .fontColor(this.swapEyes ? '#081016' : '#DCE4EF')
                    .backgroundColor(this.swapEyes ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                    .onClick(() => {
                      this.swapEyes = true;
                      this.syncVrParams();
                    })
                }.width('100%')
              }
              if (this.projectionMode === 'Fisheye') {
                Text(`${this.t('fisheye_fov_label', '鱼眼视场角')} (${this.fisheyeFovDeg}°)`).fontSize(11).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
                Row({ space: 6 }) {
                  ForEach([180, 190, 200, 220], (ff: number) => {
                    Button(`${ff}°`)
                      .layoutWeight(1)
                      .height(28)
                      .padding(0)
                      .fontSize(10)
                      .fontColor(this.fisheyeFovDeg === ff ? ACCENT_ON_COLOR : '#DCE4EF')
                      .backgroundColor(this.fisheyeFovDeg === ff ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                      .onClick(() => {
                        this.fisheyeFovDeg = ff;
                        this.savePref('fisheyeFovDeg', ff);
                        this.syncLensOptions();
                      })
                  })
                }.width('100%')
              }
              Text($r('app.string.mirror_split_label')).fontSize(11).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
              Row({ space: 6 }) {
                Button(this.mirrorH ? this.t('mirror_h_on', '画面镜像：开 ✓') : this.t('mirror_h_off', '画面镜像：关'))
                  .layoutWeight(1)
                  .height(28)
                  .padding(0)
                  .fontSize(10)
                  .fontColor(this.mirrorH ? ACCENT_ON_COLOR : '#DCE4EF')
                  .backgroundColor(this.mirrorH ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                  .onClick(() => {
                    this.mirrorH = !this.mirrorH;
                    this.savePref('mirrorH', this.mirrorH);
                    this.syncLensOptions();
                  })
                Button(this.audioMirror ? this.t('audio_mirror_on', '音频镜像：开 ✓') : this.t('audio_mirror_off', '音频镜像：关'))
                  .layoutWeight(1)
                  .height(28)
                  .padding(0)
                  .fontSize(10)
                  .fontColor(this.audioMirror ? ACCENT_ON_COLOR : '#DCE4EF')
                  .backgroundColor(this.audioMirror ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                  .onClick(() => {
                    this.audioMirror = !this.audioMirror;
                    this.savePref('audioMirror', this.audioMirror);
                    this.syncAudioMirror();
                    this.showToast(this.audioMirror ? '已开启音频镜像（OH_AudioRenderer 左右声道互换）' : '已恢复系统正常声道');
                  })
                Button(this.splitScreenVr ? this.t('split_vr_on', 'VR 分屏：开') : this.t('split_vr_off', 'VR 分屏：关'))
                  .layoutWeight(1)
                  .height(28)
                  .padding(0)
                  .fontSize(10)
                  .fontColor(this.splitScreenVr ? ACCENT_ON_COLOR : '#DCE4EF')
                  .backgroundColor(this.splitScreenVr ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                  .onClick(() => {
                    this.splitScreenVr = !this.splitScreenVr;
                    this.savePref('splitScreenVr', this.splitScreenVr);
                    this.syncLensOptions();
                  })
              }.width('100%')
              if (this.splitScreenVr) {
                Text(`${this.t('ipd_offset_label', '瞳距偏移')} ${Math.round(this.ipdOffset * 100)}%`).fontSize(10).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
                Slider({ value: (this.ipdOffset + 0.10) * 500, min: 0, max: 100 })
                  .width('100%').selectedColor(ACCENT_COLOR).trackColor('rgba(255,255,255,0.18)')
                  .onChange((v) => {
                    this.ipdOffset = v / 500 - 0.10;
                    this.savePref('ipdOffset', this.ipdOffset);
                    this.syncLensOptions();
                  })
                Button(this.lensDistortion ? this.t('distortion_on', '透镜畸变矫正 (Cardboard)：开 ✓') : this.t('distortion_off', '透镜畸变矫正 (Cardboard)：关'))
                  .width('100%')
                  .height(28)
                  .padding(0)
                  .fontSize(10)
                  .fontColor(this.lensDistortion ? ACCENT_ON_COLOR : '#DCE4EF')
                  .backgroundColor(this.lensDistortion ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                  .onClick(() => {
                    this.lensDistortion = !this.lensDistortion;
                    this.savePref('lensDistortion', this.lensDistortion);
                    this.syncLensOptions();
                  })
              }
              if (this.projectionMode !== '2D') {
                Text(`${this.t('fov_label', '视场角 FOV')} ${Math.round(this.fov)}°`).fontSize(10).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
                Slider({ value: this.fov, min: 45, max: 140 })
                  .width('100%').selectedColor(ACCENT_COLOR).trackColor('rgba(255,255,255,0.18)')
                  .onChange((v) => {
                    this.fov = v;
                    try { vrRender.setView(0, 0, this.fov); } catch {}
                  })
                Row({ space: 6 }) {
                  Button($r('app.string.reset_view'))
                    .layoutWeight(1)
                    .height(30)
                    .fontSize(11)
                    .fontColor('#DCE4EF')
                    .backgroundColor('rgba(255,255,255,0.08)')
                    .onClick(() => {
                      try {
                        vrRender.resetView();
                      } catch {
                        // Ignore
                      }
                    })
                  Button(this.gyroEnabled ? this.t('gyro_on', '陀螺仪：开') : this.t('gyro_off', '陀螺仪：关'))
                    .layoutWeight(1)
                    .height(30)
                    .padding(0)
                    .fontSize(11)
                    .fontColor(this.gyroEnabled ? ACCENT_ON_COLOR : '#DCE4EF')
                    .backgroundColor(this.gyroEnabled ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                    .onClick(() => { this.toggleGyro(); })
                  Button(this.gyroInverted ? this.t('gyro_invert_on', '方向反转：开') : this.t('gyro_invert_off', '方向反转：关'))
                    .layoutWeight(1)
                    .height(30)
                    .padding(0)
                    .fontSize(10)
                    .fontColor(this.gyroInverted ? ACCENT_ON_COLOR : '#DCE4EF')
                    .backgroundColor(this.gyroInverted ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                    .onClick(() => {
                      this.gyroInverted = !this.gyroInverted;
                      this.savePref('gyroInverted', this.gyroInverted);
                    })
                }.width('100%')
              }
              Row({ space: 6 }) {
                Button(this.floatingBallsEnabled ? this.t('balls_master_on', '悬浮球总开关：开 ✓') : this.t('balls_master_off', '悬浮球总开关：关'))
                  .layoutWeight(1)
                  .height(28)
                  .padding(0)
                  .fontSize(11)
                  .fontColor(this.floatingBallsEnabled ? ACCENT_ON_COLOR : '#DCE4EF')
                  .backgroundColor(this.floatingBallsEnabled ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                  .onClick(() => {
                    this.floatingBallsEnabled = !this.floatingBallsEnabled;
                    this.savePref('floatingBallsEnabled', this.floatingBallsEnabled);
                  })
                Button($r('app.string.reset_positions'))
                  .width(72)
                  .height(28)
                  .padding(0)
                  .fontSize(10)
                  .fontColor('#DCE4EF')
                  .backgroundColor('rgba(255,255,255,0.08)')
                  .onClick(() => { this.resetBallPositions(); })
              }.width('100%')
              if (this.floatingBallsEnabled) {
                Flex({ wrap: FlexWrap.Wrap }) {
                  ForEach([
                    this.t('ball_clock', '时钟'),
                    this.t('ball_watch', '观看'),
                    this.t('ball_marker', '标记'),
                    this.t('ball_speed', '倍速'),
                    this.t('ball_play', '播放'),
                    this.t('ball_fwd', '快进'),
                    this.t('ball_bwd', '快退'),
                    this.t('ball_vol', '音量')
                  ], (label: string, idx: number) => {
                    Button(this.ballOn[idx] ? `${label} ✓` : label)
                      .height(26)
                      .padding({ left: 8, right: 8 })
                      .margin({ right: 5, bottom: 5 })
                      .fontSize(10)
                      .fontColor(this.ballOn[idx] ? ACCENT_ON_COLOR : '#DCE4EF')
                      .backgroundColor(this.ballOn[idx] ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                      .onClick(() => { this.toggleBall(idx); })
                  })
                }.width('100%')
              }
              Text($r('app.string.playback_speed')).fontSize(11).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
              Row({ space: 4 }) {
                ForEach([0.75, 1.0, 1.25, 1.5, 2.0], (spd: number) => {
                  Button(`${spd}x`)
                    .layoutWeight(1)
                    .height(28)
                    .padding(0)
                    .fontSize(10)
                    .fontColor(this.playbackSpeed === spd ? '#081016' : '#DCE4EF')
                    .backgroundColor(this.playbackSpeed === spd ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                    .onClick(() => { this.applyPlaybackSpeed(spd); })
                })
              }.width('100%')
            } else if (this.activeTab === 'subtitle') {
              Text(this.tinyAsrVersion > 0
                ? `AI 字幕（TinyASR v${this.tinyAsrVersion}）`
                : 'AI 字幕（真机 arm64-v8a 可用）')
                .fontSize(12)
                .fontColor('#DCE4EF')
                .alignSelf(ItemAlign.Start)
              Flex({ wrap: FlexWrap.Wrap }) {
                ForEach(ASR_PACKS, (pack: AsrPackInfo) => {
                  Button((this.readyPacksKey >= 0 && this.modelMgr && this.modelMgr.isPackReady(pack.id))
                    ? `${pack.label} ✓` : `${pack.label} ${pack.sizeLabel}`)
                    .height(28)
                    .fontSize(10)
                    .margin({ right: 5, bottom: 5 })
                    .enabled(!this.dlBusy)
                    .fontColor(this.asrPack === pack.id ? '#081016' : '#DCE4EF')
                    .backgroundColor(this.asrPack === pack.id ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                    .onClick(() => { this.handlePackClick(pack); })
                })
              }
              if (this.dlBusy || this.dlText.length > 0) {
                Text(`${this.dlText} (${this.dlProgress}%)`)
                  .fontSize(10)
                  .fontColor(ACCENT_COLOR)
                  .alignSelf(ItemAlign.Start)
                Progress({ value: Math.max(0, Math.min(100, this.dlProgress)), total: 100, type: ProgressType.Linear })
                  .width('100%')
                  .height(4)
                  .color(ACCENT_COLOR)
                  .backgroundColor('rgba(255,255,255,0.12)')
              }
              Text(`状态：${this.asrStatus}（已生成 ${this.asrCueCount} 条）`)
                .fontSize(10)
                .fontColor('#8A99B0')
                .alignSelf(ItemAlign.Start)
              Row({ space: 6 }) {
                Button(this.autoAsrEnabled ? this.t('auto_asr_on', '自动识别：开 ✓') : this.t('auto_asr_off', '自动识别：关'))
                  .layoutWeight(1)
                  .height(28)
                  .padding(0)
                  .fontSize(10)
                  .fontColor(this.autoAsrEnabled ? ACCENT_ON_COLOR : '#DCE4EF')
                  .backgroundColor(this.autoAsrEnabled ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                  .onClick(() => {
                    this.autoAsrEnabled = !this.autoAsrEnabled;
                    this.savePref('autoAsrEnabled', this.autoAsrEnabled);
                    if (this.autoAsrEnabled && this.hasMedia && this.currentMediaUri.length > 0) {
                      this.aiSubEnabled = true;
                      this.startAsrForCurrent();
                    }
                  })
                Button(this.autoLangDetect ? this.t('auto_lang_on', '自动语种：开 ✓') : this.t('auto_lang_off', '自动语种：关'))
                  .layoutWeight(1)
                  .height(28)
                  .padding(0)
                  .fontSize(10)
                  .fontColor(this.autoLangDetect ? ACCENT_ON_COLOR : '#DCE4EF')
                  .backgroundColor(this.autoLangDetect ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                  .onClick(() => {
                    this.autoLangDetect = !this.autoLangDetect;
                    this.savePref('autoLangDetect', this.autoLangDetect);
                    this.showToast(this.autoLangDetect
                      ? ((this.modelMgr && this.modelMgr.isLidReady()) ? '已开启自动识别语言 (tinylid 就绪)' : '已开启自动识别语言（解压模型包时自动准备 tinylid）')
                      : '已关闭自动识别语言，将直接使用当前选中语种');
                  })
              }.width('100%')
              Row({ space: 6 }) {
                Button($r('app.string.asr_start'))
                  .layoutWeight(1)
                  .height(32)
                  .fontSize(11)
                  .fontColor('#081016')
                  .backgroundColor(ACCENT_COLOR)
                  .enabled(this.hasMedia)
                  .onClick(() => {
                    this.aiSubEnabled = true;
                    this.startAsrForCurrent();
                  })
                Button($r('app.string.asr_stop'))
                  .layoutWeight(1)
                  .height(32)
                  .fontSize(11)
                  .fontColor('#DCE4EF')
                  .backgroundColor('rgba(255,255,255,0.08)')
                  .onClick(() => {
                    try {
                      tinyAsr.stopAudioAsr();
                    } catch {
                      // Ignore
                    }
                    this.asrStatus = '已停止';
                  })
              }.width('100%')
              Button(this.aiSubEnabled ? this.t('asr_layer_off', '关闭字幕层') : this.t('asr_layer_on', '开启字幕层'))
                .width('100%')
                .height(32)
                .fontSize(11)
                .fontColor(this.aiSubEnabled ? '#081016' : '#DCE4EF')
                .backgroundColor(this.aiSubEnabled ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                .onClick(() => { this.aiSubEnabled = !this.aiSubEnabled; })
              Text($r('app.string.translate_engine')).fontSize(10).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
              Row({ space: 6 }) {
                Text(this.t('llm_engine_name', '本地 Index-Translate 2B（B站开源 · 离线）'))
                  .fontSize(11)
                  .fontColor('#DCE4EF')
                  .layoutWeight(1)
                Button(this.autoTranslateEnabled
                  ? this.t('auto_translate_on', '自动翻译：开 ✓')
                  : this.t('auto_translate_off', '自动翻译：关'))
                  .height(26)
                  .padding({ left: 10, right: 10 })
                  .fontSize(10)
                  .fontColor(this.autoTranslateEnabled ? ACCENT_ON_COLOR : '#DCE4EF')
                  .backgroundColor(this.autoTranslateEnabled ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                  .onClick(() => {
                    this.autoTranslateEnabled = !this.autoTranslateEnabled;
                    this.savePref('autoTranslateEnabled', this.autoTranslateEnabled);
                    this.showToast(this.autoTranslateEnabled
                      ? this.t('auto_translate_on', '自动翻译：开 ✓')
                      : this.t('auto_translate_off', '自动翻译：关'));
                    if (this.autoTranslateEnabled) {
                      if (!this.llmLoaded && !this.llmBusy) {
                        this.llmAutoRequested = true;
                        this.prepareLocalLlm();
                      } else {
                        this.retryCurrentSubtitleTranslation();
                      }
                    } else {
                      this.currentTranslation = '';
                      this.isTranslating = false;
                      LocalLlmService.freeModel();
                      this.llmLoaded = false;
                      this.llmStatus = '';
                    }
                  })
              }.width('100%').alignItems(VerticalAlign.Center)
              Button(this.llmLoaded
                ? this.t('llm_loaded', '本地翻译模型：已就绪 ✓')
                : (this.llmBusy
                  ? `${this.llmStatus.length > 0 ? this.llmStatus : this.t('llm_preparing', '正在准备本地翻译模型…')} ${this.llmProgress}%`
                  : (this.llmModelReady
                    ? this.t('llm_loading', '正在加载本地翻译模型（Index-Translate 2B）…')
                    : this.t('llm_download', '本地翻译模型（按需下载 · 约 1.5GB）'))))
                .width('100%')
                .height(30)
                .padding(0)
                .fontSize(10)
                .fontColor(this.llmLoaded ? ACCENT_ON_COLOR : '#DCE4EF')
                .backgroundColor(this.llmLoaded ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                .enabled(!this.llmBusy)
                .onClick(() => {
                  this.llmAutoRequested = true;
                  this.prepareLocalLlm();
                })
              if (this.llmBusy) {
                Progress({ value: Math.max(0, Math.min(100, this.llmProgress)), total: 100, type: ProgressType.Linear })
                  .width('100%')
                  .height(4)
                  .color(ACCENT_COLOR)
                  .backgroundColor('rgba(255,255,255,0.12)')
              }
              if (this.isTranslating) {
                Text('正在翻译当前字幕…')
                  .fontSize(10)
                  .fontColor(ACCENT_COLOR)
                  .alignSelf(ItemAlign.Start)
              }
              if (!this.llmBusy && this.llmStatus.length > 0 && !this.llmLoaded) {
                Text(this.llmStatus)
                  .fontSize(10)
                  .fontColor(ACCENT_COLOR)
                  .alignSelf(ItemAlign.Start)
              }
              Text($r('app.string.translate_target_lang')).fontSize(10).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
              Flex({ wrap: FlexWrap.Wrap }) {
                ForEach(['zh-CN', 'zh-TW', 'en', 'ja', 'ko', 'fr', 'de', 'es', 'ru'], (lang: string) => {
                  Button(this.targetLangLabel(lang))
                    .height(26)
                    .fontSize(10)
                    .margin({ right: 5, bottom: 5 })
                    .fontColor(this.translateTargetLang === lang ? ACCENT_ON_COLOR : '#DCE4EF')
                    .backgroundColor(this.translateTargetLang === lang ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                    .onClick(() => {
                      if (this.translateTargetLang === lang) {
                        return;
                      }
                      this.translateTargetLang = lang;
                      this.translator.targetLang = lang;
                      this.translator.clearCache();
                      this.savePref('translateTargetLang', lang);
                      this.currentTranslation = '';
                      this.showToast(`${this.t('translate_target_lang', '目标语言')}：${this.targetLangLabel(lang)}`);
                      this.retryCurrentSubtitleTranslation();
                    })
                })
              }
              Text(`字幕样式（字号 ${this.subFontSize}）`).fontSize(10).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
              Row({ space: 4 }) {
                Button('A-')
                  .width(46)
                  .height(30)
                  .padding(0)
                  .fontSize(12)
                  .fontColor('#E8EFF7')
                  .backgroundColor('rgba(255,255,255,0.12)')
                  .onClick(() => {
                    this.subFontSize = Math.max(12, this.subFontSize - 2);
                    this.savePref('subFontSize', this.subFontSize);
                  })
                Button('A+')
                  .width(46)
                  .height(30)
                  .padding(0)
                  .fontSize(12)
                  .fontColor('#E8EFF7')
                  .backgroundColor('rgba(255,255,255,0.12)')
                  .onClick(() => {
                    this.subFontSize = Math.min(32, this.subFontSize + 2);
                    this.savePref('subFontSize', this.subFontSize);
                  })
                Button(this.subDisplayMode === 'bilingual'
                  ? this.t('sub_mode_bilingual', '双语')
                  : (this.subDisplayMode === 'translated'
                    ? this.t('sub_mode_translated', '仅译')
                    : this.t('sub_mode_original', '仅原')))
                  .layoutWeight(1)
                  .height(28)
                  .padding(0)
                  .fontSize(11)
                  .fontColor('#DCE4EF')
                  .backgroundColor('rgba(255,255,255,0.08)')
                  .onClick(() => {
                    this.subDisplayMode = this.subDisplayMode === 'bilingual'
                      ? 'translated' : (this.subDisplayMode === 'translated' ? 'original' : 'bilingual');
                    this.savePref('subDisplayMode', this.subDisplayMode);
                  })
              }.width('100%')
              Row({ space: 6 }) {
                Button(this.hideSubPunctuation ? this.t('hide_punct_on', '隐藏标点：开 ✓') : this.t('hide_punct_off', '隐藏标点：关'))
                  .layoutWeight(1)
                  .height(28)
                  .padding(0)
                  .fontSize(11)
                  .fontColor(this.hideSubPunctuation ? '#081016' : '#DCE4EF')
                  .backgroundColor(this.hideSubPunctuation ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                  .onClick(() => {
                    this.hideSubPunctuation = !this.hideSubPunctuation;
                    this.savePref('hideSubPunctuation', this.hideSubPunctuation);
                  })
                Button(this.subBold ? this.t('bold_on', '粗体：开') : this.t('bold_off', '粗体：关'))
                  .width(82)
                  .height(28)
                  .padding(0)
                  .fontSize(11)
                  .fontColor(this.subBold ? '#2A1E46' : '#DCE4EF')
                  .backgroundColor(this.subBold ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                  .onClick(() => {
                    this.subBold = !this.subBold;
                    this.savePref('subBold', this.subBold);
                  })
              }.width('100%')
              Text($r('app.string.sub_orig_color')).fontSize(10).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
              Row({ space: 6 }) {
                ForEach(['#FFFFFF', '#FFE082', '#80DEEA', '#D0BCFF'], (c: string) => {
                  Button(this.subTextColor === c ? '✓' : '')
                    .layoutWeight(1)
                    .height(24)
                    .padding(0)
                    .fontSize(11)
                    .fontColor('#1A1625')
                    .backgroundColor(c)
                    .border({ width: this.subTextColor === c ? 2 : 0.5, color: this.subTextColor === c ? ACCENT_COLOR : 'rgba(255,255,255,0.25)' })
                    .onClick(() => {
                      this.subTextColor = c;
                      this.savePref('subTextColor', c);
                    })
                })
              }.width('100%')
              Text($r('app.string.sub_trans_color')).fontSize(10).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
              Row({ space: 6 }) {
                ForEach(['#D0BCFF', '#FFE082', '#80DEEA', '#FFFFFF'], (c: string) => {
                  Button(this.subTransColor === c ? '✓' : '')
                    .layoutWeight(1)
                    .height(24)
                    .padding(0)
                    .fontSize(11)
                    .fontColor('#1A1625')
                    .backgroundColor(c)
                    .border({ width: this.subTransColor === c ? 2 : 0.5, color: this.subTransColor === c ? '#FFFFFF' : 'rgba(255,255,255,0.25)' })
                    .onClick(() => {
                      this.subTransColor = c;
                      this.savePref('subTransColor', c);
                    })
                })
              }.width('100%')
              Text($r('app.string.sub_bg_alpha')).fontSize(10).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
              Row({ space: 4 }) {
                ForEach([0, 0.35, 0.58, 0.82], (a: number) => {
                  Button(a === 0 ? this.t('sub_bg_none', '无') : `${Math.round(a * 100)}%`)
                    .layoutWeight(1)
                    .height(26)
                    .padding(0)
                    .fontSize(10)
                    .fontColor(Math.abs(this.subBgAlpha - a) < 0.05 ? '#2A1E46' : '#DCE4EF')
                    .backgroundColor(Math.abs(this.subBgAlpha - a) < 0.05 ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                    .onClick(() => {
                      this.subBgAlpha = a;
                      this.savePref('subBgAlpha', a);
                    })
                })
              }.width('100%')
              Text($r('app.string.sub_pos_label')).fontSize(10).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
              Row({ space: 4 }) {
                ForEach([80, 70, 60, 50], (pct: number) => {
                  Button(pct === 80
                    ? this.t('sub_pos_bottom', '贴底')
                    : (pct === 70
                      ? this.t('sub_pos_mid', '适中')
                      : (pct === 60
                        ? this.t('sub_pos_high', '偏高')
                        : this.t('sub_pos_center', '居中'))))
                    .layoutWeight(1)
                    .height(26)
                    .padding(0)
                    .fontSize(10)
                    .fontColor(this.subTopPct === pct ? '#2A1E46' : '#DCE4EF')
                    .backgroundColor(this.subTopPct === pct ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                    .onClick(() => {
                      this.subTopPct = pct;
                      this.savePref('subTopPct', pct);
                    })
                })
              }.width('100%')
              Button($r('app.string.sub_reset_style'))
                .width('100%')
                .height(26)
                .fontSize(10)
                .fontColor('#B4C0D0')
                .backgroundColor('rgba(255,255,255,0.06)')
                .onClick(() => {
                  this.subFontSize = 18;
                  this.subTextColor = '#FFFFFF';
                  this.subTransColor = ACCENT_COLOR;
                  this.subBgAlpha = 0.58;
                  this.subTopPct = 70;
                  this.subBold = false;
                  this.hideSubPunctuation = true;
                  this.savePref('subFontSize', 18);
                  this.savePref('subTextColor', '#FFFFFF');
                  this.savePref('subTransColor', ACCENT_COLOR);
                  this.savePref('subBgAlpha', 0.58);
                  this.savePref('subTopPct', 70);
                  this.savePref('subBold', false);
                  this.savePref('hideSubPunctuation', true);
                  this.showToast('已恢复默认字幕样式');
                })
              Row({ space: 6 }) {
                Button(this.extSubCueCount > 0 ? `${this.t('load_ext_sub', '外挂字幕')} (${this.extSubCueCount})` : this.t('load_ext_sub', '加载外挂字幕 (.srt/.vtt/.ass)'))
                  .layoutWeight(1)
                  .height(28)
                  .fontSize(11)
                  .fontColor(this.extSubCueCount > 0 ? '#2A1E46' : '#DCE4EF')
                  .backgroundColor(this.extSubCueCount > 0 ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                  .onClick(() => { this.pickExternalSubtitle(); })
                if (this.extSubCueCount > 0) {
                  Button($r('app.string.clear_btn'))
                    .width(54)
                    .height(28)
                    .padding(0)
                    .fontSize(11)
                    .fontColor('#DCE4EF')
                    .backgroundColor('rgba(255,255,255,0.10)')
                    .onClick(() => {
                      this.extCues = [];
                      this.extSubCueCount = 0;
                      this.extSubName = '';
                      this.currentSubtitle = '';
                      this.currentTranslation = '';
                    })
                }
              }.width('100%')
            } else if (this.activeTab === 'enhance') {
              Text($r('app.string.beauty_header'))
                .fontSize(12)
                .fontWeight(FontWeight.Bold)
                .fontColor('#E6E1E5')
                .alignSelf(ItemAlign.Start)
              Row({ space: 4 }) {
                Button($r('app.string.beauty_orig'))
                  .layoutWeight(1).height(28).padding(0).fontSize(10)
                  .fontColor((this.beautySmooth + this.beautyWhiten + this.beautyRosy + this.beautySharpen) < 0.02 ? ACCENT_ON_COLOR : '#DCE4EF')
                  .backgroundColor((this.beautySmooth + this.beautyWhiten + this.beautyRosy + this.beautySharpen) < 0.02 ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                  .onClick(() => this.applyBeautyPreset(0, 0, 0, 0, this.t('beauty_orig', '原图')))
                Button($r('app.string.beauty_natural'))
                  .layoutWeight(1).height(28).padding(0).fontSize(10)
                  .fontColor('#DCE4EF')
                  .backgroundColor('rgba(255,255,255,0.08)')
                  .onClick(() => this.applyBeautyPreset(0.35, 0.25, 0.20, 0.15, this.t('beauty_natural', '自然')))
                Button($r('app.string.beauty_clear'))
                  .layoutWeight(1).height(28).padding(0).fontSize(10)
                  .fontColor('#DCE4EF')
                  .backgroundColor('rgba(255,255,255,0.08)')
                  .onClick(() => this.applyBeautyPreset(0.55, 0.50, 0.25, 0.30, this.t('beauty_clear', '清透')))
                Button($r('app.string.beauty_cream'))
                  .layoutWeight(1).height(28).padding(0).fontSize(10)
                  .fontColor('#DCE4EF')
                  .backgroundColor('rgba(255,255,255,0.08)')
                  .onClick(() => this.applyBeautyPreset(0.80, 0.60, 0.45, 0.10, this.t('beauty_cream', '奶油')))
              }.width('100%')
              Text(`${this.t('beauty_smooth', '磨皮')} ${Math.round(this.beautySmooth * 100)}%`).fontSize(10).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
              Slider({ value: this.beautySmooth * 100, min: 0, max: 100 })
                .width('100%').selectedColor(ACCENT_COLOR).trackColor('rgba(255,255,255,0.18)')
                .onChange((v) => { this.beautySmooth = v / 100; this.savePref('beautySmooth', this.beautySmooth); this.syncBeauty(); })
              Text(`${this.t('beauty_whiten', '美白')} ${Math.round(this.beautyWhiten * 100)}%`).fontSize(10).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
              Slider({ value: this.beautyWhiten * 100, min: 0, max: 100 })
                .width('100%').selectedColor(ACCENT_COLOR).trackColor('rgba(255,255,255,0.18)')
                .onChange((v) => { this.beautyWhiten = v / 100; this.savePref('beautyWhiten', this.beautyWhiten); this.syncBeauty(); })
              Text(`${this.t('beauty_rosy', '红润')} ${Math.round(this.beautyRosy * 100)}%`).fontSize(10).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
              Slider({ value: this.beautyRosy * 100, min: 0, max: 100 })
                .width('100%').selectedColor(ACCENT_COLOR).trackColor('rgba(255,255,255,0.18)')
                .onChange((v) => { this.beautyRosy = v / 100; this.savePref('beautyRosy', this.beautyRosy); this.syncBeauty(); })
              Text(`${this.t('beauty_sharpen', '锐化')} ${Math.round(this.beautySharpen * 100)}%`).fontSize(10).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
              Slider({ value: this.beautySharpen * 100, min: 0, max: 100 })
                .width('100%').selectedColor(ACCENT_COLOR).trackColor('rgba(255,255,255,0.18)')
                .onChange((v) => { this.beautySharpen = v / 100; this.savePref('beautySharpen', this.beautySharpen); this.syncBeauty(); })
              Text($r('app.string.beauty_note')).fontSize(9).fontColor('#7D889B').alignSelf(ItemAlign.Start)
            } else {
              Text($r('app.string.local_media_privacy')).fontSize(11).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
              Row({ space: 6 }) {
                Button($r('app.string.open_local_video'))
                  .layoutWeight(1)
                  .height(34)
                  .fontSize(11)
                  .fontColor('#E8EFF7')
                  .backgroundColor('rgba(255,255,255,0.08)')
                  .onClick(() => this.pickLocalVideo())
                Button($r('app.string.open_file_manager'))
                  .layoutWeight(1)
                  .height(34)
                  .fontSize(11)
                  .fontColor('#E8EFF7')
                  .backgroundColor('rgba(255,255,255,0.08)')
                  .onClick(() => this.pickDocumentVideo())
              }.width('100%')
              Row({ space: 6 }) {
                Button($r('app.string.privacy_and_license'))
                  .layoutWeight(1)
                  .height(30)
                  .fontSize(11)
                  .fontColor('#C7D2E0')
                  .backgroundColor('rgba(255,255,255,0.06)')
                  .onClick(() => { this.disclaimerOpen = true; })
                Button($r('app.string.clear_cache'))
                  .layoutWeight(1)
                  .height(30)
                  .fontSize(11)
                  .fontColor('#FFAB91')
                  .backgroundColor('rgba(255,110,110,0.10)')
                  .onClick(() => { this.clearLocalData(); })
              }.width('100%')
              Button(this.lock60Fps ? '帧率限制：锁定 60fps ✓' : '帧率限制：跑满刷新率（默认）')
                .width('100%')
                .height(30)
                .padding(0)
                .fontSize(11)
                .fontColor(this.lock60Fps ? ACCENT_ON_COLOR : '#DCE4EF')
                .backgroundColor(this.lock60Fps ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                .onClick(() => {
                  this.lock60Fps = !this.lock60Fps;
                  this.savePref('lock60Fps', this.lock60Fps);
                  try { vrRender.setLock60Fps(this.lock60Fps); } catch {}
                  this.showToast(this.lock60Fps ? '已锁定 60fps（更省电）' : '已解除限制，跑满屏幕刷新率');
                })
              Text($r('app.string.glass_level_label')).fontSize(11).fontColor('#9AA7BA').alignSelf(ItemAlign.Start)
              Row({ space: 4 }) {
                ForEach([
                  this.t('glass_sys', '系统'),
                  this.t('glass_thin', '超薄'),
                  this.t('glass_reg', '常规'),
                  this.t('glass_thick', '加厚'),
                  this.t('glass_off', '关闭')
                ], (label: string, idx: number) => {
                  Button(label)
                    .layoutWeight(1)
                    .height(28)
                    .padding(0)
                    .fontSize(10)
                    .fontColor(this.glassLevel === idx ? ACCENT_ON_COLOR : '#DCE4EF')
                    .backgroundColor(this.glassLevel === idx ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
                    .onClick(() => {
                      this.glassLevel = idx;
                      this.savePref('glassLevel', idx);
                      this.showToast(`玻璃特效：${label}`);
                    })
                })
              }.width('100%')
            }
              }
              .width('100%')
            }
            .scrollBar(BarState.Auto)
            .constraintSize({
              maxHeight: this.isLandscape()
                ? (this.stageH > 0 ? Math.max(180, this.stageH - 110) : '74%')
                : (this.stageH > 0 ? Math.max(260, this.stageH * 0.56) : '56%')
            })
          }
          .width(296)
          .padding(this.isLandscape() ? 12 : 16)
          .backgroundBlurStyle(this.getGlassBlurStyle('panel'), this.getGlassOptions())
          .backgroundColor(this.getGlassFallbackBg())
          .shadow(ShadowStyle.OUTER_FLOATING_SM)
          .border({ width: 0.5, color: GLASS_BORDER })
          .borderRadius(16)
          .position({ x: '100%', y: this.isLandscape() ? 12 : 84 })
          .translate({ x: -312 })
          .zIndex(100)
        }

        // Bottom Rounded Frosted Glass Control Dock (1:1 Android PlayerControlBar)
        if ((this.chromeVisible && !this.isUiLocked) && this.hasMedia) {
          Column({ space: 10 }) {
            if (this.currentMediaUri.length === 0) {
              Row() {
                Text($r('app.string.pano_hint'))
                  .fontSize(11)
                  .fontColor('#FFE082')
                  .layoutWeight(1)
                Text($r('app.string.pinch_hint'))
                  .fontSize(10)
                  .fontColor('rgba(255,255,255,0.68)')
              }.width('100%')
            } else {
              Row({ space: 8 }) {
                Text(formatTimeMs(this.positionMs)).fontSize(10).fontColor('#D4D0E2')
                Slider({
                  value: this.durationMs > 0 ? Math.min(this.positionMs, this.durationMs) : 0,
                  min: 0,
                  max: this.durationMs > 0 ? this.durationMs : 1
                })
                  .layoutWeight(1)
                  .selectedColor(ACCENT_COLOR)
                  .trackColor('rgba(255,255,255,0.24)')
                  .onChange((v, mode) => {
                    if (mode === SliderChangeMode.End && this.avPlayer) {
                      this.avPlayer.seek(Math.floor(v));
                    }
                  })
                Text(formatTimeMs(this.durationMs)).fontSize(10).fontColor('#D4D0E2')
              }.width('100%')
            }

            // Single 3-group Android PlayerControlBar row (Left: Gyro/Lock · Center: Play · Right: Reset/VR/CC/Settings)
            Row() {
              // Left group (Gyroscope + Orientation + Lock)
              Row({ space: 6 }) {
                Button({ type: ButtonType.Circle }) {
                  SymbolGlyph($r('sys.symbol.compass'))
                    .fontSize(17)
                    .fontColor([this.gyroEnabled ? ACCENT_ON_COLOR : '#FFFFFF'])
                }
                  .width(36)
                  .height(36)
                  .padding(0)
                  .backgroundColor(this.gyroEnabled ? ACCENT_COLOR : 'rgba(255,255,255,0.12)')
                  .onClick(() => {
                    this.toggleGyro();
                    this.wakeChrome();
                  })

                Button({ type: ButtonType.Circle }) {
                  SymbolGlyph($r('sys.symbol.screen_rotation'))
                    .fontSize(17)
                    .fontColor(['#FFFFFF'])
                }
                  .width(36)
                  .height(36)
                  .padding(0)
                  .backgroundColor('rgba(255,255,255,0.12)')
                  .onClick(() => { this.toggleOrientation(); })

                Button({ type: ButtonType.Circle }) {
                  SymbolGlyph(this.isUiLocked ? $r('sys.symbol.lock_fill') : $r('sys.symbol.lock_open_fill'))
                    .fontSize(16)
                    .fontColor([this.isUiLocked ? ACCENT_ON_COLOR : '#FFFFFF'])
                }
                  .width(36)
                  .height(36)
                  .padding(0)
                  .backgroundColor(this.isUiLocked ? ACCENT_COLOR : 'rgba(255,255,255,0.12)')
                  .onClick(() => {
                    this.isUiLocked = true;
                    this.drawerOpen = false;
                    this.showToast('已锁定控制界面');
                  })
              }

              Blank()

              // Center lavender primary circular play/pause button (54dp Android match)
              Button({ type: ButtonType.Circle }) {
                SymbolGlyph(this.isPlaying ? $r('sys.symbol.pause_fill') : $r('sys.symbol.play_fill'))
                  .fontSize(24)
                  .fontColor([ACCENT_ON_COLOR])
              }
                .width(54)
                .height(54)
                .padding(0)
                .backgroundColor(ACCENT_COLOR)
                .onClick(() => this.togglePlayPause())

              Blank()

              // Right group (Reset View + VR/2D + CC + Settings)
              Row({ space: 6 }) {
                Button({ type: ButtonType.Circle }) {
                  SymbolGlyph($r('sys.symbol.arrow_counterclockwise'))
                    .fontSize(16)
                    .fontColor(['#FFFFFF'])
                }
                  .width(36)
                  .height(36)
                  .padding(0)
                  .backgroundColor('rgba(255,255,255,0.12)')
                  .onClick(() => {
                    try { vrRender.resetView(); } catch {}
                    this.showToast('视角已回正');
                    this.wakeChrome();
                  })

                Button(this.projectionMode === '2D' ? '2D' : 'VR', { type: ButtonType.Circle })
                  .width(36)
                  .height(36)
                  .padding(0)
                  .fontSize(10)
                  .fontWeight(FontWeight.Bold)
                  .fontColor(this.projectionMode !== '2D' ? ACCENT_ON_COLOR : '#FFFFFF')
                  .backgroundColor(this.projectionMode !== '2D' ? ACCENT_COLOR : 'rgba(255,255,255,0.12)')
                  .onClick(() => {
                    this.activeTab = 'projection';
                    this.drawerOpen = !this.drawerOpen;
                  })

                Button('CC', { type: ButtonType.Circle })
                  .width(36)
                  .height(36)
                  .padding(0)
                  .fontSize(10)
                  .fontWeight(FontWeight.Bold)
                  .fontColor(this.aiSubEnabled ? ACCENT_ON_COLOR : '#FFFFFF')
                  .backgroundColor(this.aiSubEnabled ? ACCENT_COLOR : 'rgba(255,255,255,0.12)')
                  .onClick(() => {
                    this.activeTab = 'subtitle';
                    this.drawerOpen = true;
                  })
              }
            }.width('100%').alignItems(VerticalAlign.Center)
          }
          .width(this.isLandscape() ? '74%' : '94%')
          .padding({ left: 16, right: 16, top: this.isLandscape() ? 10 : 14, bottom: this.isLandscape() ? 10 : 14 })
          .backgroundBlurStyle(this.getGlassBlurStyle('panel'), this.getGlassOptions())
          .backgroundColor(this.getGlassFallbackBg())
          .shadow(ShadowStyle.OUTER_FLOATING_SM)
          .border({ width: 0.5, color: GLASS_BORDER })
          .borderRadius(24)
          .position({ x: this.isLandscape() ? '13%' : '3%', y: '100%' })
          .translate({ y: this.isLandscape() ? -124 : -158 })
          .zIndex(20)
        }
        if (this.disclaimerOpen) {
          Column({ space: 10 }) {
            Text(this.privacyAccepted
              ? this.t('privacy_modal_title_accepted', '隐私政策、免责声明与开源许可')
              : this.t('privacy_modal_title_first', '隐私保护指引与免责声明'))
              .fontSize(15)
              .fontWeight(FontWeight.Bold)
              .fontColor(ACCENT_COLOR)
            Text($r('app.string.privacy_modal_body'))
              .fontSize(11)
              .fontColor('#C7D2E0')
              .lineHeight(17)
            if (this.privacyAccepted) {
              Button($r('app.string.disclaimer_ack'))
                .width('100%')
                .height(36)
                .fontSize(12)
                .fontWeight(FontWeight.Bold)
                .fontColor('#2A1E46')
                .backgroundColor(ACCENT_COLOR)
                .onClick(() => { this.disclaimerOpen = false; })
            } else {
              Row({ space: 8 }) {
                Button($r('app.string.privacy_disagree_exit'))
                  .layoutWeight(1)
                  .height(36)
                  .fontSize(12)
                  .fontColor('#E8EFF7')
                  .backgroundColor('rgba(255,255,255,0.12)')
                  .onClick(() => { this.exitApp(); })
                Button($r('app.string.privacy_agree_continue'))
                  .layoutWeight(1)
                  .height(36)
                  .fontSize(12)
                  .fontWeight(FontWeight.Bold)
                  .fontColor('#2A1E46')
                  .backgroundColor(ACCENT_COLOR)
                  .onClick(() => {
                    this.privacyAccepted = true;
                    this.disclaimerOpen = false;
                    this.savePref('privacyAccepted', true);
                  })
              }.width('100%')
            }
          }
          .width('86%')
          .constraintSize({ maxWidth: 420 })
          .padding(20)
          .backgroundBlurStyle(this.getGlassBlurStyle('panel'), this.getGlassOptions())
          .backgroundColor(this.getGlassFallbackBg())
          .shadow(ShadowStyle.OUTER_FLOATING_SM)
          .border({ width: 0.5, color: GLASS_BORDER })
          .borderRadius(16)
          .zIndex(150)
        }
      }
      .width('100%')
      .height('100%')
      .backgroundColor(BG_DARK)
      .focusable(true)
      .defaultFocus(true)
      .onKeyEvent((event: KeyEvent): boolean => this.handleInputKeyEvent(event))
      .onAreaChange((_oldArea: Area, newArea: Area) => {
        this.stageW = Number(newArea.width);
        this.stageH = Number(newArea.height);
        this.updateScreenRotation();
      })
    }
    .mode(NavigationMode.Stack)
    .hideTitleBar(true)
    .width('100%')
    .height('100%')
    .backgroundColor(BG_DARK)
  }

  @Builder
  TabPill(label: ResourceStr, tab: InspectorTab) {
    Button(label)
      .layoutWeight(1)
      .height(28)
      .fontSize(11)
      .fontColor(this.activeTab === tab ? '#081016' : '#C7D2E0')
      .backgroundColor(this.activeTab === tab ? ACCENT_COLOR : 'rgba(255,255,255,0.06)')
      .onClick(() => { this.activeTab = tab; })
  }
}
