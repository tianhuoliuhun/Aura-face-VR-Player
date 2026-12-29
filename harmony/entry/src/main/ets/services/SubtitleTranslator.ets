import { http } from '@kit.NetworkKit';

export type TranslateEngine = 'bilibili' | 'bing' | 'mymemory';

export class SubtitleTranslator {
  engine: TranslateEngine = 'bilibili';
  targetLang: string = 'zh-CN';
  private cache: Map<string, string> = new Map();

  async translate(text: string): Promise<string> {
    const trimmed = text.trim();
    if (trimmed.length === 0) {
      return '';
    }
    const key = `${this.engine}:${this.targetLang}:${trimmed}`;
    const hit = this.cache.get(key);
    if (hit !== undefined) {
      return hit;
    }

    let result = '';
    try {
      if (this.engine === 'bilibili') {
        result = await this.translateBilibili(trimmed);
      } else if (this.engine === 'mymemory') {
        result = await this.translateMyMemory(trimmed);
      }
    } catch {
      result = '';
    }

    if (result.length === 0) {
      try {
        result = await this.translateMyMemory(trimmed);
      } catch {
        result = '';
      }
    }

    if (result.length > 0) {
      this.cache.set(key, result);
    }
    return result;
  }

  private async translateBilibili(text: string): Promise<string> {
    const req = http.createHttp();
    try {
      const resp = await req.request('https://index-translate.bilibili.com/api/v1/translate', {
        method: http.RequestMethod.POST,
        header: {
          'Content-Type': 'application/json',
          'User-Agent': 'Index-Translate-Client/1.0'
        },
        extraData: JSON.stringify({
          text: text,
          target_lang: this.targetLang === 'zh-CN' ? 'zh' : this.targetLang
        }),
        readTimeout: 8000,
        connectTimeout: 5000
      });
      if (resp.responseCode === 200 && typeof resp.result === 'string') {
        const obj = JSON.parse(resp.result) as Record<string, Object>;
        const data = obj['data'] as Record<string, Object> | undefined;
        const translated = data ? data['translated_text'] : obj['translated_text'];
        return typeof translated === 'string' ? translated.trim() : '';
      }
      return '';
    } catch {
      return '';
    } finally {
      req.destroy();
    }
  }

  private async translateMyMemory(text: string): Promise<string> {
    const req = http.createHttp();
    try {
      const q = encodeURIComponent(text);
      const url = `https://api.mymemory.translated.net/get?q=${q}&langpair=autodetect|${this.targetLang}`;
      const resp = await req.request(url, {
        method: http.RequestMethod.GET,
        readTimeout: 8000,
        connectTimeout: 5000
      });
      if (resp.responseCode === 200 && typeof resp.result === 'string') {
        const obj = JSON.parse(resp.result) as Record<string, Object>;
        const rd = obj['responseData'] as Record<string, Object> | undefined;
        const translated = rd ? rd['translatedText'] : '';
        return typeof translated === 'string' ? translated.trim() : '';
      }
      return '';
    } catch {
      return '';
    } finally {
      req.destroy();
    }
  }
}
