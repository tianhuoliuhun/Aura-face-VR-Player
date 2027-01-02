import { common } from '@kit.AbilityKit';
import { moduleInstallManager } from '@kit.AppGalleryKit';

export const EXT_MODELS_MODULE = 'models_ext';
export const EXT_LLM_MODULE = 'llm_ext';

export type ExtModelsProgressCallback = (progress: number, status: string) => void;

/**
 * Wrapper around Huawei AppGallery native on-demand HSP delivery
 * (`deliveryWithInstall: false` in `models_ext/src/main/module.json5`).
 */
export class OnDemandModelsService {
  static isSupported(): boolean {
    try {
      return canIUse('SystemCapability.AppGalleryService.Distribution.OnDemandInstall');
    } catch {
      return false;
    }
  }

  static isInstalled(moduleName: string = EXT_MODELS_MODULE): boolean {
    if (!OnDemandModelsService.isSupported()) {
      return false;
    }
    try {
      const info = moduleInstallManager.getInstalledModule(moduleName);
      return info.installStatus === moduleInstallManager.InstallStatus.INSTALLED;
    } catch {
      return false;
    }
  }

  private static progressOf(state: moduleInstallManager.ModuleInstallSessionState): number {
    const ts = state.taskStatus;
    if (ts === moduleInstallManager.TaskStatus.INSTALL_SUCCESSFUL) {
      return 100;
    }
    if (ts === moduleInstallManager.TaskStatus.DOWNLOAD_SUCCESSFUL ||
      ts === moduleInstallManager.TaskStatus.INSTALL_WAITING ||
      ts === moduleInstallManager.TaskStatus.INSTALLING) {
      return 99;
    }
    const total = state.totalSize && state.totalSize > 0 ? state.totalSize : 0;
    const done = state.downloadedSize && state.downloadedSize > 0 ? state.downloadedSize : 0;
    if (total > 0 && done > 0) {
      return Math.min(98, Math.max(1, Math.floor((done * 100) / total)));
    }
    return 0;
  }

  static async fetch(
    context: common.UIAbilityContext,
    moduleName: string = EXT_MODELS_MODULE,
    onProgress?: ExtModelsProgressCallback
  ): Promise<boolean> {
    if (!OnDemandModelsService.isSupported()) {
      return false;
    }
    if (OnDemandModelsService.isInstalled(moduleName)) {
      if (onProgress) {
        onProgress(100, 'installed');
      }
      return true;
    }

    return await new Promise<boolean>((resolve) => {
      let settled = false;
      let registered = false;
      let watchdog = -1;

      let finish: (ok: boolean) => void = () => {};

      const listener: (state: moduleInstallManager.ModuleInstallSessionState) => void =
        (state: moduleInstallManager.ModuleInstallSessionState) => {
          if (settled) {
            return;
          }
          const pct = OnDemandModelsService.progressOf(state);
          if (onProgress) {
            onProgress(pct, `${state.code}:${state.taskStatus}`);
          }
          if (state.code === moduleInstallManager.RequestErrorCode.MODULE_ALREADY_EXISTS) {
            finish(true);
            return;
          }
          if (state.code === moduleInstallManager.RequestErrorCode.SUCCESS ||
            state.code === moduleInstallManager.RequestErrorCode.DOWNLOAD_WAIT_WIFI) {
            if (state.taskStatus === moduleInstallManager.TaskStatus.INSTALL_SUCCESSFUL) {
              finish(true);
            } else if (state.taskStatus === moduleInstallManager.TaskStatus.DOWNLOAD_FAILED ||
              state.taskStatus === moduleInstallManager.TaskStatus.INSTALL_FAILED ||
              state.taskStatus === moduleInstallManager.TaskStatus.CREATE_TASK_FAILED) {
              finish(false);
            } else if (state.taskStatus === moduleInstallManager.TaskStatus.DOWNLOAD_WAIT_WIFI) {
              if (state.taskId && state.taskId.length > 0) {
                try {
                  moduleInstallManager.showCellularDataConfirmation(context, state.taskId);
                } catch {
                  // Ignore if confirmation dialog cannot be shown
                }
              }
            }
            return;
          }
          finish(false);
        };

      finish = (ok: boolean) => {
        if (settled) {
          return;
        }
        settled = true;
        if (watchdog >= 0) {
          clearTimeout(watchdog);
          watchdog = -1;
        }
        if (registered) {
          try {
            moduleInstallManager.off('moduleInstallStatus', listener);
          } catch {
            // Ignore listener cleanup errors
          }
        }
        if (onProgress) {
          onProgress(ok ? 100 : 0, ok ? 'done' : 'failed');
        }
        resolve(ok);
      };

      try {
        const provider = new moduleInstallManager.ModuleInstallProvider();
        const req = provider.createModuleInstallRequest(context);
        const addRet = req.addModule(moduleName);
        if (addRet !== moduleInstallManager.ReturnCode.SUCCESS) {
          finish(false);
          return;
        }
        try {
          moduleInstallManager.on('moduleInstallStatus', listener, 30 * 60);
          registered = true;
        } catch {
          // Continue; fetchModules may still return a terminal state
        }
        watchdog = setTimeout(() => {
          finish(false);
        }, 25 * 60 * 1000);
        moduleInstallManager.fetchModules(req).then((state: moduleInstallManager.ModuleInstallSessionState) => {
          if (settled) {
            return;
          }
          if (state.code === moduleInstallManager.RequestErrorCode.MODULE_ALREADY_EXISTS) {
            finish(true);
            return;
          }
          if (state.code === moduleInstallManager.RequestErrorCode.DOWNLOAD_WAIT_WIFI) {
            if (state.taskId && state.taskId.length > 0) {
              try {
                moduleInstallManager.showCellularDataConfirmation(context, state.taskId);
              } catch {
                // Ignore
              }
            }
            if (onProgress) {
              onProgress(0, 'wait_wifi');
            }
            return;
          }
          if (state.code !== moduleInstallManager.RequestErrorCode.SUCCESS) {
            finish(false);
            return;
          }
          listener(state);
        }).catch(() => {
          finish(false);
        });
      } catch {
        finish(false);
      }
    });
  }
}
