import { webview } from '@kit.ArkWeb';
import { http } from '@kit.NetworkKit';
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
  @State isResolving: boolean = false;
  private lastMainPageUrl: string = '';
  private probeTimer: number = -1;

  aboutToAppear(): void {
    const trimmed = this.initialUrl.trim();
    if (trimmed.length > 0) {
      this.urlText = trimmed;
    }
    this.probeTimer = setInterval(() => {
      this.probeDomVideos();
    }, 1800);
  }

  private isMediaUrl(raw: string): boolean {
    const lower = raw.toLowerCase();
    if (!lower.startsWith('http://') && !lower.startsWith('https://')) {
      return false;
    }
    if (lower.startsWith('blob:') || lower.startsWith('data:')) {
      return false;
    }
    const clean = lower.split('?')[0];
    // Skip non-media assets and individual HLS/DASH segments (e.g. .mp4/seg-11-v1-a1.ts)
    if (clean.endsWith('.html') || clean.endsWith('.htm') || clean.endsWith('.php')
      || clean.endsWith('.js') || clean.endsWith('.css') || clean.endsWith('.json')
      || clean.endsWith('.png') || clean.endsWith('.jpg') || clean.endsWith('.jpeg')
      || clean.endsWith('.webp') || clean.endsWith('.gif') || clean.endsWith('.svg')
      || clean.endsWith('.ts') || clean.endsWith('.m4s') || clean.endsWith('.vtt')
      || clean.endsWith('.srt') || clean.endsWith('.woff') || clean.endsWith('.woff2')
      || clean.includes('/seg-') || clean.includes('/segment-')
      || clean.includes('/chunk-') || clean.includes('init.mp4')
      || clean.includes('/embed/')) {
      return false;
    }
    if (clean.includes('.m3u8') || clean.endsWith('.mp4') || clean.endsWith('.webm')
      || clean.endsWith('.flv') || clean.endsWith('.mkv') || clean.endsWith('.mov')) {
      return true;
    }
    if (lower.includes('mime_type=video') || lower.includes('content_type=video')) {
      return true;
    }
    return false;
  }

  private isBilibiliVideoPage(url: string): boolean {
    const lower = url.toLowerCase();
    return lower.includes('bilibili.com/video/bv') || lower.includes('bilibili.com/video/av')
      || lower.includes('m.bilibili.com/video/bv') || lower.includes('m.bilibili.com/video/av');
  }

  private canPlayNow(): boolean {
    return this.sniffedUrls.length > 0 || this.isBilibiliVideoPage(this.currentPageUrl || this.urlText);
  }

  private probeDomVideos(): void {
    const js = `(function(){
      var out=[];
      document.querySelectorAll('video,source').forEach(function(el){
        var s=el.currentSrc||el.src||'';
        if(s&&s.indexOf('http')===0) out.push(s);
      });
      try{
        if(window.__playinfo__&&window.__playinfo__.data&&window.__playinfo__.data.durl){
          window.__playinfo__.data.durl.forEach(function(d){if(d&&d.url) out.push(d.url);});
        }
      }catch(e){}
      return JSON.stringify(out);
    })();`;
    try {
      this.controller.runJavaScript(js, (err, result) => {
        if (err || !result) {
          return;
        }
        try {
          let parsed: Object = JSON.parse(result) as Object;
          if (typeof parsed === 'string') {
            parsed = JSON.parse(parsed) as Object;
          }
          if (Array.isArray(parsed)) {
            const list: Object[] = parsed as Object[];
            for (let i = 0; i < list.length; i++) {
              const item: Object = list[i];
              if (typeof item === 'string') {
                this.recordSniffed(item);
              }
            }
          }
        } catch {
          // Ignore malformed JS response
        }
      });
    } catch {
      // Ignore before Web attached
    }
  }

  private async resolveBilibiliMp4(pageUrl: string, cookie: string): Promise<string> {
    const bvMatch = pageUrl.match(/\/video\/(BV[0-9A-Za-z]+)/i);
    const avMatch = pageUrl.match(/\/video\/av(\d+)/i);
    if (!bvMatch && !avMatch) {
      return '';
    }
    const idQuery = bvMatch ? `bvid=${bvMatch[1]}` : `aid=${avMatch![1]}`;
    const client = http.createHttp();
    try {
      const headers: Record<string, string> = {
        'User-Agent': DESKTOP_UA,
        'Referer': 'https://www.bilibili.com/',
        'Cookie': cookie
      };
      const viewRes = await client.request(
        `https://api.bilibili.com/x/web-interface/view?${idQuery}`,
        { method: http.RequestMethod.GET, header: headers, expectDataType: http.HttpDataType.STRING, connectTimeout: 8000, readTimeout: 8000 }
      );
      if (viewRes.responseCode !== 200 || typeof viewRes.result !== 'string') {
        return '';
      }
      const viewJson = JSON.parse(viewRes.result) as Record<string, Object>;
      const viewData = viewJson['data'] as Record<string, Object> | undefined;
      if (!viewData) {
        return '';
      }
      const cid = Number(viewData['cid'] ?? 0);
      const aid = Number(viewData['aid'] ?? 0);
      if (cid <= 0) {
        return '';
      }
      const pQuery = bvMatch ? `bvid=${bvMatch[1]}&cid=${cid}` : `avid=${aid}&cid=${cid}`;
      const playRes = await client.request(
        `https://api.bilibili.com/x/player/playurl?${pQuery}&qn=64&fnval=1&platform=html5&high_quality=1`,
        { method: http.RequestMethod.GET, header: headers, expectDataType: http.HttpDataType.STRING, connectTimeout: 8000, readTimeout: 8000 }
      );
      if (playRes.responseCode !== 200 || typeof playRes.result !== 'string') {
        return '';
      }
      const playJson = JSON.parse(playRes.result) as Record<string, Object>;
      const playData = playJson['data'] as Record<string, Object> | undefined;
      const durl = playData ? (playData['durl'] as Array<Record<string, Object>> | undefined) : undefined;
      if (durl && durl.length > 0 && typeof durl[0]['url'] === 'string') {
        return durl[0]['url'] as string;
      }
    } catch {
      return '';
    } finally {
      client.destroy();
    }
    return '';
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
    if (this.probeTimer >= 0) {
      clearInterval(this.probeTimer);
      this.probeTimer = -1;
    }
    this.silencePage();
    try {
      this.controller.loadUrl('about:blank');
    } catch {
      // Ignore
    }
  }

  private async playLatestWithCookies(): Promise<void> {
    if (this.isResolving || !this.canPlayNow()) {
      return;
    }
    this.isResolving = true;
    const pageUrl = this.currentPageUrl.length > 0 ? this.currentPageUrl : this.urlText;
    let cookie = '';
    try {
      cookie = webview.WebCookieManager.fetchCookieSync(pageUrl).replace(/[\r\n]+/g, '').trim();
    } catch {
      cookie = '';
    }
    let streamUrl = '';
    if (this.isBilibiliVideoPage(pageUrl)) {
      streamUrl = await this.resolveBilibiliMp4(pageUrl, cookie);
    }
    if (streamUrl.length === 0 && this.sniffedUrls.length > 0) {
      streamUrl = this.pickBestUrl();
    }
    this.isResolving = false;
    if (streamUrl.length === 0) {
      return;
    }
    this.silencePage();
    const payload: PlaybackPayload = {
      url: streamUrl,
      title: this.pageTitle,
      referer: this.isBilibiliVideoPage(pageUrl) ? 'https://www.bilibili.com/' : pageUrl,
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
          Button({ type: ButtonType.Circle }) {
            SymbolGlyph($r('sys.symbol.arrow_left'))
              .fontSize(18)
              .fontColor(['#E8EFF7'])
          }
            .width(34)
            .height(34)
            .padding(0)
            .backgroundColor('rgba(255,255,255,0.10)')
            .onClick(() => {
              if (this.controller.accessBackward()) {
                this.controller.backward();
              } else {
                this.pathStack.pop();
              }
            })

          Button({ type: ButtonType.Circle }) {
            SymbolGlyph($r('sys.symbol.arrow_clockwise'))
              .fontSize(17)
              .fontColor(['#E8EFF7'])
          }
            .width(34)
            .height(34)
            .padding(0)
            .backgroundColor('rgba(255,255,255,0.10)')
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

          Button(this.isResolving
            ? '解析中…'
            : (this.sniffedUrls.length > 0
              ? `播放(${this.sniffedUrls.length})`
              : (this.isBilibiliVideoPage(this.currentPageUrl || this.urlText) ? '解析播放' : '嗅探中')))
            .height(34)
            .padding({ left: 10, right: 10 })
            .fontSize(12)
            .fontWeight(FontWeight.Bold)
            .fontColor(this.canPlayNow() ? '#081016' : '#9AA7BA')
            .backgroundColor(this.canPlayNow() ? ACCENT_COLOR : 'rgba(255,255,255,0.10)')
            .enabled(this.canPlayNow() && !this.isResolving)
            .onClick(() => { this.playLatestWithCookies(); })

          Button({ type: ButtonType.Circle }) {
            SymbolGlyph($r('sys.symbol.xmark'))
              .fontSize(15)
              .fontColor(['#E8EFF7'])
          }
            .width(34)
            .height(34)
            .padding(0)
            .backgroundColor('rgba(255,255,255,0.10)')
            .onClick(() => this.pathStack.pop())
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
            if (event && event.url && event.url.startsWith('http')) {
              const baseNew = event.url.split('#')[0];
              const baseOld = this.lastMainPageUrl.split('#')[0];
              if (baseNew !== baseOld && !event.url.includes('player.bilibili.com')) {
                this.sniffedUrls = [];
                this.lastMainPageUrl = event.url;
              }
              this.currentPageUrl = event.url;
              this.urlText = event.url;
            }
          })
          .onPageEnd(() => {
            this.probeDomVideos();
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
