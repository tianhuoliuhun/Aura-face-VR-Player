import { image } from '@kit.ImageKit';
import { imageSuperResolution, visionBase } from '@kit.CoreVisionKit';
import { speechRecognizer } from '@kit.CoreSpeechKit';

/**
 * Wrapper around native HarmonyOS AI capabilities (CoreVisionKit & CoreSpeechKit).
 * All calls are strictly guarded by canIUse() so they degrade safely on emulators
 * and devices that do not ship the corresponding AI system capability.
 */
export class HuaweiAiService {
  static isSuperResolutionSupported(): boolean {
    try {
      return canIUse('SystemCapability.AI.Vision.VisionBase');
    } catch {
      return false;
    }
  }

  static isSystemSpeechSupported(): boolean {
    try {
      return canIUse('SystemCapability.AI.SpeechRecognizer');
    } catch {
      return false;
    }
  }

  /**
   * Runs HarmonyOS native image super-resolution on a PixelMap.
   * Returns a newly created PixelMap on success, or undefined if unavailable/failed.
   */
  static async enhancePixelMap(source: image.PixelMap): Promise<image.PixelMap | undefined> {
    if (!HuaweiAiService.isSuperResolutionSupported()) {
      return undefined;
    }
    let analyzer: imageSuperResolution.ImageSRAnalyzer | undefined = undefined;
    try {
      analyzer = await imageSuperResolution.ImageSRAnalyzer.create();
      const req: visionBase.Request = new visionBase.Request();
      req.inputData = { pixelMap: source };
      req.scene = visionBase.SceneMode.FOREGROUND;
      const resp = await analyzer.process(req);
      return resp ? resp.pixelMap : undefined;
    } catch {
      return undefined;
    } finally {
      if (analyzer) {
        try {
          await analyzer.destroy();
        } catch {
          // Ignore destroy errors
        }
      }
    }
  }

  /**
   * Probes languages supported by HarmonyOS native offline speech recognizer.
   */
  static async probeSystemSpeechLanguages(): Promise<string[]> {
    if (!HuaweiAiService.isSystemSpeechSupported()) {
      return [];
    }
    let engine: speechRecognizer.SpeechRecognitionEngine | undefined = undefined;
    try {
      engine = await speechRecognizer.createEngine({
        language: 'zh-CN',
        online: 1
      });
      const langs = await engine.listLanguages({
        sessionId: 'aura_probe'
      });
      return langs ? langs : [];
    } catch {
      return [];
    } finally {
      if (engine) {
        try {
          engine.shutdown();
        } catch {
          // Ignore shutdown errors
        }
      }
    }
  }
}
