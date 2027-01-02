import { LocalLlmService } from './LocalLlmService';

interface TranslateTask {
  text: string;
  key: string;
  priority: number;
  seq: number;
  resolve: (value: string) => void;
}

const PRIORITY_LIVE = 3;
const PRIORITY_PREFETCH = 1;

/**
 * Offline subtitle translator backed by Index-Translate Omni 2B (llama.cpp CPU),
 * ported from the Android local-LLM prompt / ChatML / greedy decoding scheme.
 */
export class SubtitleTranslator {
  targetLang: string = 'zh-CN';
  private cache: Map<string, string> = new Map();
  private inflight: Map<string, Promise<string>> = new Map();
  private queue: TranslateTask[] = [];
  private seq: number = 0;
  private draining: boolean = false;

  clearCache(): void {
    this.cache.clear();
  }

  private targetLanguageName(): string {
    if (this.targetLang === 'zh-TW' || this.targetLang === 'zh-Hant') {
      return '繁体中文';
    }
    if (this.targetLang === 'en') {
      return '英语';
    }
    if (this.targetLang === 'ja') {
      return '日语';
    }
    if (this.targetLang === 'ko') {
      return '韩语';
    }
    if (this.targetLang === 'fr') {
      return '法语';
    }
    if (this.targetLang === 'de') {
      return '德语';
    }
    if (this.targetLang === 'es') {
      return '西班牙语';
    }
    if (this.targetLang === 'ru') {
      return '俄语';
    }
    return '简体中文';
  }

  private buildUserPrompt(text: string): string {
    const langName = this.targetLanguageName();
    const prefix = `请将以下文本翻译为${langName}，直接输出翻译结果，不要进行任何解释。\n\n`;
    const budget = 600;
    let body = text;
    if (body.length > budget) {
      body = body.substring(body.length - budget);
    }
    return prefix + body;
  }

  /**
   * ChatML template matching Android LocalLlmManager.buildChatML (Qwen3.5),
   * with empty <think> block to suppress reasoning output.
   */
  private buildChatML(system: string, user: string): string {
    return '<|im_start|>system\n' + system +
      '<|im_end|>\n<|im_start|>user\n<think>\n\n</think>\n\n' + user +
      '<|im_end|>\n<|im_start|>assistant\n';
  }

  private cleanOutput(out: string): string {
    if (out.length === 0) {
      return '';
    }
    const cleaned = out.replace(/<think>[\s\S]*?(<\/think>|$)/gi, '').trim();
    if (cleaned.length === 0) {
      return '';
    }
    const lines = cleaned.split(/\r?\n/);
    for (let i = 0; i < lines.length; i++) {
      const line = lines[i].trim();
      if (line.length > 0) {
        return line;
      }
    }
    return '';
  }

  private enqueue(raw: string, priority: number): Promise<string> {
    const text = raw.trim();
    if (text.length === 0) {
      return Promise.resolve('');
    }
    const key = `${this.targetLang}:${text}`;
    const hit = this.cache.get(key);
    if (hit !== undefined) {
      return Promise.resolve(hit);
    }
    const existing = this.inflight.get(key);
    if (existing) {
      return existing;
    }
    const job = new Promise<string>((resolve: (value: string) => void) => {
      this.queue.push({
        text: text,
        key: key,
        priority: priority,
        seq: this.seq++,
        resolve: resolve
      });
    });
    this.inflight.set(key, job);
    this.queue.sort((a: TranslateTask, b: TranslateTask) => {
      if (b.priority !== a.priority) {
        return b.priority - a.priority;
      }
      return a.seq - b.seq;
    });
    this.drain();
    return job;
  }

  private async drain(): Promise<void> {
    if (this.draining) {
      return;
    }
    this.draining = true;
    try {
      while (this.queue.length > 0) {
        this.queue.sort((a: TranslateTask, b: TranslateTask) => {
          if (b.priority !== a.priority) {
            return b.priority - a.priority;
          }
          return a.seq - b.seq;
        });
        const task = this.queue.shift() as TranslateTask;
        let result = '';
        try {
          if (LocalLlmService.isLoaded()) {
            const system = '你是专业的字幕翻译。只输出译文本身，不要解释、不要引号、不要任何多余文字。';
            const user = this.buildUserPrompt(task.text);
            const chatml = this.buildChatML(system, user);
            // Match Android native's system + "\n\n" + prompt (prompt empty) behavior
            const out = await LocalLlmService.complete(`${chatml}\n\n`, 128);
            result = this.cleanOutput(out);
          }
        } catch {
          result = '';
        }
        if (result.length > 0) {
          this.cache.set(task.key, result);
        }
        this.inflight.delete(task.key);
        task.resolve(result);
      }
    } finally {
      this.draining = false;
    }
  }

  translate(text: string): Promise<string> {
    return this.enqueue(text, PRIORITY_LIVE);
  }

  prefetch(texts: string[]): void {
    const limit = Math.min(texts.length, 4);
    for (let i = 0; i < limit; i++) {
      const t = texts[i].trim();
      if (t.length === 0) {
        continue;
      }
      const key = `${this.targetLang}:${t}`;
      if (!this.cache.has(key) && !this.inflight.has(key)) {
        this.enqueue(t, PRIORITY_PREFETCH).catch(() => {});
      }
    }
  }
}
