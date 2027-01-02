import { UIAbility, AbilityConstant, Want } from '@kit.AbilityKit';
import { window } from '@kit.ArkUI';
import { deviceInfo } from '@kit.BasicServicesKit';
import { hilog } from '@kit.PerformanceAnalysisKit';

const TAG = 'AuraLensAbility';

export default class EntryAbility extends UIAbility {
  onCreate(want: Want, launchParam: AbilityConstant.LaunchParam): void {
    hilog.info(0x0000, TAG, 'EntryAbility onCreate');
    this.handleIncomingWant(want);
  }

  onNewWant(want: Want, launchParam: AbilityConstant.LaunchParam): void {
    hilog.info(0x0000, TAG, 'EntryAbility onNewWant');
    this.handleIncomingWant(want);
  }

  private handleIncomingWant(want: Want): void {
    if (want && want.uri && want.uri.length > 0) {
      hilog.info(0x0000, TAG, 'Incoming open-with uri=%{public}s', want.uri);
      AppStorage.setOrCreate('pendingOpenUri', want.uri);
    }
  }

  onWindowStageCreate(windowStage: window.WindowStage): void {
    if (deviceInfo.deviceType === 'phone' || deviceInfo.deviceType === 'tablet') {
      windowStage.getMainWindow((err, win) => {
        if (!err.code && win) {
          win.setWindowLayoutFullScreen(true).catch(() => {});
          try {
            if (canIUse('SystemCapability.Window.SessionManager')) {
              win.setWindowSystemBarEnable([]).catch(() => {});
              win.setSpecificSystemBarEnabled('navigationIndicator', false).catch(() => {});
              win.setWindowSystemBarProperties({
                statusBarColor: '#00000000',
                statusBarContentColor: '#FFFFFF',
                navigationBarColor: '#00000000',
                navigationBarContentColor: '#FFFFFF'
              }).catch(() => {});
            }
          } catch {
            // Ignore on unsupported devices
          }
        }
      });
    }

    windowStage.loadContent('pages/Index', (err) => {
      if (err.code) {
        hilog.error(0x0000, TAG, 'Failed to load Index: %{public}s', JSON.stringify(err));
      }
    });
  }
}
