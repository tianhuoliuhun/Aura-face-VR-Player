import { webview } from '@kit.ArkWeb';
import { ACCENT_COLOR, BG_DARK, DESKTOP_UA, PlaybackPayload } from '../model/PlayerModels';

@Component
export struct BrowserPageView {
  pathStack: NavPathStack = new NavPathStack();
  initialUrl: string = 'https://www.bilibili.com';

  private controller: webview.WebviewController = new webview.WebviewController();
  @State urlText: string = 'https://www.bilibili.com';
  @State currentPageUrl: string = '';
  @State pageTitle: string = '';
  @State sniffedUrls: string[] = [];

  aboutToAppear(): void {
    const trimmed = this.initialUrl.trim();
    if (trimmed.length > 0) {
      this.urlText = trimmed;
    }
  }

  private isMediaUrl(raw: string): boolean {
    const lower = raw.toLowerCase();
    if (!lower.startsWith('http://') && !lower.startsWith('https://')) {
      return false;
    }
    const clean = lower.split('?')[0];
    // Skip non-media assets and individual HLS/DASH segments (e.g. .mp4/seg-11-v1-a1.ts)
    if (clean.endsWith('.html') || clean.endsWith('.htm') || clean.endsWith('.js')
      || clean.endsWith('.css') || clean.endsWith('.png') || clean.endsWith('.jpg')
      || clean.endsWith('.jpeg') || clean.endsWith('.webp') || clean.endsWith('.gif')
      || clean.endsWith('.ts') || clean.endsWith('.m4s') || clean.endsWith('.vtt')
      || clean.endsWith('.srt') || clean.includes('/seg-') || clean.includes('/segment-')
      || clean.includes('/chunk-') || clean.includes('init.mp4')) {
      return false;
    }
    return clean.includes('.m3u8') || clean.endsWith('.mp4') || clean.endsWith('.webm')
      || clean.endsWith('.flv') || clean.endsWith('.mkv');
  }

  private pickBestUrl(): string {
    for (let i = this.sniffedUrls.length - 1; i >= 0; i--) {
      const p = this.sniffedUrls[i].toLowerCase().split('?')[0];
      if (p.includes('.m3u8') && (p.includes('master') || p.includes('index'))) {
        return this.sniffedUrls[i];
      }
    }
    for (let i = this.sniffedUrls.length - 1; i >= 0; i--) {
      if (this.sniffedUrls[i].toLowerCase().split('?')[0].includes('.m3u8')) {
        return this.sniffedUrls[i];
      }
    }
    return this.sniffedUrls[this.sniffedUrls.length - 1];
  }

  private silencePage(): void {
    try {
      this.controller.runJavaScript("document.querySelectorAll('video,audio').forEach(e=>{e.pause();e.muted=true;});");
    } catch {
      // Ignore
    }
  }

  private recordSniffed(url: string): void {
    if (!this.isMediaUrl(url)) {
      return;
    }
    if (!this.sniffedUrls.includes(url)) {
      this.sniffedUrls = [...this.sniffedUrls, url];
    }
  }

  private navigate(target: string): void {
    let url = target.trim();
    if (url.length === 0) {
      return;
    }
    if (!url.startsWith('http://') && !url.startsWith('https://')) {
      url = `https://${url}`;
    }
    this.sniffedUrls = [];
    this.urlText = url;
    try {
      this.controller.loadUrl(url);
    } catch {
      // Controller may not be attached yet
    }
  }

  aboutToDisappear(): void {
    this.silencePage();
    try {
      this.controller.loadUrl('about:blank');
    } catch {
      // Ignore
    }
  }

  private playLatestWithCookies(): void {
    if (this.sniffedUrls.length === 0) {
      return;
    }
    const streamUrl = this.pickBestUrl();
    this.silencePage();
    let cookie = '';
    try {
      const lookup = this.currentPageUrl.length > 0 ? this.currentPageUrl : streamUrl;
      cookie = webview.WebCookieManager.fetchCookieSync(lookup).replace(/[\r\n]+/g, '').trim();
    } catch {
      cookie = '';
    }
    const payload: PlaybackPayload = {
      url: streamUrl,
      title: this.pageTitle,
      referer: this.currentPageUrl,
      cookie: cookie,
      userAgent: DESKTOP_UA
    };
    AppStorage.setOrCreate('pendingWebPlayback', JSON.stringify(payload));
    this.pathStack.pop();
  }

  build() {
    NavDestination() {
      Column() {
        Row({ space: 6 }) {
          Button('←')
            .width(34)
            .height(34)
            .fontSize(14)
            .fontColor('#E8EFF7')
            .backgroundColor('rgba(255,255,255,0.08)')
            .onClick(() => {
              if (this.controller.accessBackward()) {
                this.controller.backward();
              } else {
                this.pathStack.pop();
              }
            })

          Button('↻')
            .width(34)
            .height(34)
            .fontSize(14)
            .fontColor('#E8EFF7')
            .backgroundColor('rgba(255,255,255,0.08)')
            .onClick(() => this.controller.refresh())

          TextInput({ text: this.urlText, placeholder: '输入网址…' })
            .layoutWeight(1)
            .height(34)
            .fontSize(12)
            .fontColor('#E8EFF7')
            .placeholderColor('#708098')
            .backgroundColor('#151C28')
            .borderRadius(8)
            .onChange((v) => { this.urlText = v; })
            .onSubmit(() => this.navigate(this.urlText))

          Button(this.sniffedUrls.length > 0 ? `播放(${this.sniffedUrls.length})` : '嗅探中')
            .height(34)
            .fontSize(12)
            .fontWeight(FontWeight.Bold)
            .fontColor(this.sniffedUrls.length > 0 ? '#081016' : '#708098')
            .backgroundColor(this.sniffedUrls.length > 0 ? ACCENT_COLOR : 'rgba(255,255,255,0.08)')
            .enabled(this.sniffedUrls.length > 0)
            .onClick(() => this.playLatestWithCookies())
        }
        .width('100%')
        .padding({ left: 10, right: 10, top: 38, bottom: 8 })
        .backgroundColor('#0D121B')

        Web({ src: this.urlText, controller: this.controller })
          .layoutWeight(1)
          .width('100%')
          .javaScriptAccess(true)
          .domStorageAccess(true)
          .mixedMode(MixedMode.All)
          .onControllerAttached(() => {
            try {
              this.controller.setCustomUserAgent(DESKTOP_UA);
            } catch {
              // Ignore if unsupported
            }
          })
          .onPageBegin((event) => {
            if (event && event.url) {
              this.currentPageUrl = event.url;
              this.urlText = event.url;
              this.sniffedUrls = [];
            }
          })
          .onTitleReceive((event) => {
            if (event && event.title) {
              this.pageTitle = event.title;
            }
          })
          .onResourceLoad((event) => {
            if (event && event.url) {
              this.recordSniffed(event.url);
            }
          })
      }
      .width('100%')
      .height('100%')
      .backgroundColor(BG_DARK)
    }
    .hideTitleBar(true)
  }
}

@Entry
@Component
struct BrowserPage {
  build() {
    Column() {
      BrowserPageView()
    }
    .width('100%')
    .height('100%')
  }
}
