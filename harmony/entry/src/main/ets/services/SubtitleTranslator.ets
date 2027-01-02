import { http } from '@kit.NetworkKit';

export type TranslateEngine = 'bilibili' | 'bing' | 'mymemory' | 'openai';

interface BingToken {
  ig: string;
  iid: string;
  key: string;
  token: string;
  expireAt: number;
}

interface ChatMessage {
  role: string;
  content: string;
}

interface ChatRequest {
  model: string;
  temperature: number;
  messages: ChatMessage[];
}

export class SubtitleTranslator {
  engine: TranslateEngine = 'bilibili';
  targetLang: string = 'zh-CN';
  openaiEndpoint: string = '';
  openaiModel: string = 'gpt-4o-mini';
  openaiApiKey: string = '';
  private cache: Map<string, string> = new Map();
  private inflight: Map<string, Promise<string>> = new Map();
  private bingToken?: BingToken;
  private bingTokenInflight?: Promise<BingToken | undefined>;

  clearCache(): void {
    this.cache.clear();
  }

  prefetch(texts: string[]): void {
    const limit = Math.min(texts.length, 12);
    for (let i = 0; i < limit; i++) {
      const t = texts[i].trim();
      if (t.length === 0) {
        continue;
      }
      const key = `${this.engine}:${this.targetLang}:${t}`;
      if (!this.cache.has(key) && !this.inflight.has(key)) {
        this.translate(t).catch(() => {});
      }
    }
  }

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
    const existing = this.inflight.get(key);
    if (existing) {
      return await existing;
    }
    const job = this.doTranslate(trimmed, key);
    this.inflight.set(key, job);
    try {
      return await job;
    } finally {
      this.inflight.delete(key);
    }
  }

  private async doTranslate(trimmed: string, key: string): Promise<string> {
    let result = '';
    try {
      if (this.engine === 'bilibili') {
        result = await this.translateBilibili(trimmed);
      } else if (this.engine === 'bing') {
        result = await this.translateBing(trimmed);
      } else if (this.engine === 'openai') {
        result = await this.translateOpenAi(trimmed);
      } else {
        result = await this.translateMyMemory(trimmed);
      }
    } catch {
      result = '';
    }

    if (result.length === 0 && this.engine !== 'mymemory' && this.engine !== 'openai') {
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

  private async translateOpenAi(text: string): Promise<string> {
    const base = this.openaiEndpoint.trim();
    const apiKey = this.openaiApiKey.trim();
    if (base.length === 0 || apiKey.length === 0) {
      return '';
    }
    const endpoint = base.endsWith('/chat/completions')
      ? base
      : `${base.replace(/\/+$/, '')}/chat/completions`;
    const model = this.openaiModel.trim().length > 0 ? this.openaiModel.trim() : 'gpt-4o-mini';
    const req = http.createHttp();
    try {
      const payload: ChatRequest = {
        model: model,
        temperature: 0.2,
        messages: [
          {
            role: 'system',
            content: `Translate the subtitle cleanly into ${this.targetLang}. Output only the translation.`
          },
          { role: 'user', content: text }
        ]
      };
      const resp = await req.request(endpoint, {
        method: http.RequestMethod.POST,
        header: {
          'Content-Type': 'application/json',
          'Authorization': `Bearer ${apiKey}`
        },
        extraData: JSON.stringify(payload),
        readTimeout: 12000,
        connectTimeout: 6000
      });
      if (resp.responseCode === 200 && typeof resp.result === 'string') {
        const obj = JSON.parse(resp.result) as Record<string, Object>;
        const choices = obj['choices'] as Array<Record<string, Object>> | undefined;
        if (choices && choices.length > 0) {
          const msg = choices[0]['message'] as Record<string, Object> | undefined;
          if (msg && typeof msg['content'] === 'string') {
            return (msg['content'] as string).trim();
          }
        }
      }
      return '';
    } catch {
      return '';
    } finally {
      req.destroy();
    }
  }

  private async translateBilibili(text: string): Promise<string> {
    const req = http.createHttp();
    try {
      const targetName = this.targetLang === 'zh-CN' ? '简体中文' : this.targetLang;
      const payload: ChatRequest = {
        model: 'Index-Translate-35B-A3B',
        temperature: 0,
        messages: [
          {
            role: 'user',
            content: `请将以下文本翻译为${targetName}，直接输出翻译结果，不要进行任何解释。\n${text}`
          }
        ]
      };
      const resp = await req.request('https://index-translate.bilibili.com/v1/chat/completions', {
        method: http.RequestMethod.POST,
        header: {
          'Content-Type': 'application/json',
          'User-Agent': 'Index-Translate-Client/1.0'
        },
        extraData: JSON.stringify(payload),
        readTimeout: 10000,
        connectTimeout: 5000
      });
      if (resp.responseCode === 200 && typeof resp.result === 'string') {
        const obj = JSON.parse(resp.result) as Record<string, Object>;
        const choices = obj['choices'] as Array<Record<string, Object>> | undefined;
        if (choices && choices.length > 0) {
          const msg = choices[0]['message'] as Record<string, Object> | undefined;
          if (msg && typeof msg['content'] === 'string') {
            return (msg['content'] as string).trim();
          }
        }
      }
      return '';
    } catch {
      return '';
    } finally {
      req.destroy();
    }
  }

  private async getBingToken(): Promise<BingToken | undefined> {
    if (this.bingToken && Date.now() < this.bingToken.expireAt) {
      return this.bingToken;
    }
    if (this.bingTokenInflight) {
      return await this.bingTokenInflight;
    }
    this.bingTokenInflight = this.fetchBingToken();
    const res = await this.bingTokenInflight;
    this.bingTokenInflight = undefined;
    return res;
  }

  private async fetchBingToken(): Promise<BingToken | undefined> {
    const req = http.createHttp();
    try {
      const resp = await req.request('https://cn.bing.com/translator', {
        method: http.RequestMethod.GET,
        header: {
          'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36'
        },
        readTimeout: 8000,
        connectTimeout: 5000
      });
      if (resp.responseCode === 200 && typeof resp.result === 'string') {
        const html = resp.result;
        const igMatch = html.match(/IG:"([^"]+)"/);
        const iidMatch = html.match(/data-iid="([^"]+)"/);
        const paramsMatch = html.match(/params_AbusePreventionHelper\s*=\s*\[(\d+),"([^"]+)"/);
        if (igMatch && iidMatch && paramsMatch) {
          const tok: BingToken = {
            ig: igMatch[1],
            iid: iidMatch[1],
            key: paramsMatch[1],
            token: paramsMatch[2],
            expireAt: Date.now() + 8 * 60 * 1000
          };
          this.bingToken = tok;
          return tok;
        }
      }
      return undefined;
    } catch {
      return undefined;
    } finally {
      req.destroy();
    }
  }

  private async translateBing(text: string): Promise<string> {
    const tok = await this.getBingToken();
    if (!tok) {
      return '';
    }
    const req = http.createHttp();
    try {
      const toLang = this.targetLang === 'zh-CN' ? 'zh-Hans' : this.targetLang;
      const url = `https://cn.bing.com/ttranslatev3?isVertical=1&&IG=${encodeURIComponent(tok.ig)}&IID=${encodeURIComponent(tok.iid)}.1`;
      const body = `fromLang=auto-detect&text=${encodeURIComponent(text)}&to=${encodeURIComponent(toLang)}&token=${encodeURIComponent(tok.token)}&key=${encodeURIComponent(tok.key)}`;
      const resp = await req.request(url, {
        method: http.RequestMethod.POST,
        header: {
          'Content-Type': 'application/x-www-form-urlencoded',
          'Origin': 'https://cn.bing.com',
          'Referer': 'https://cn.bing.com/translator',
          'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36'
        },
        extraData: body,
        readTimeout: 8000,
        connectTimeout: 5000
      });
      if (resp.responseCode === 200 && typeof resp.result === 'string') {
        const arr = JSON.parse(resp.result) as Array<Record<string, Object>>;
        if (arr.length > 0) {
          const trans = arr[0]['translations'] as Array<Record<string, Object>> | undefined;
          if (trans && trans.length > 0 && typeof trans[0]['text'] === 'string') {
            return (trans[0]['text'] as string).trim();
          }
        }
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
        if (typeof translated !== 'string') {
          return '';
        }
        const cleaned = translated.trim();
        const upper = cleaned.toUpperCase();
        // Filter MyMemory error strings returned as HTTP 200 text
        if (upper.includes('PLEASE SELECT TWO DISTINCT LANGUAGES')
          || upper.includes('MYMEMORY WARNING')
          || upper.includes('QUERY LENGTH LIMIT')) {
          return '';
        }
        return cleaned;
      }
      return '';
    } catch {
      return '';
    } finally {
      req.destroy();
    }
  }
}
