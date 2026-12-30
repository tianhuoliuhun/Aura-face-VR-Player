export interface SubtitleCue {
  startMs: number;
  endMs: number;
  text: string;
}

function parseClockToMs(raw: string): number {
  const s = raw.trim().replace(',', '.');
  const parts = s.split(':');
  if (parts.length === 3) {
    const h = parseFloat(parts[0]) || 0;
    const m = parseFloat(parts[1]) || 0;
    const sec = parseFloat(parts[2]) || 0;
    return Math.round((h * 3600 + m * 60 + sec) * 1000);
  }
  if (parts.length === 2) {
    const m = parseFloat(parts[0]) || 0;
    const sec = parseFloat(parts[1]) || 0;
    return Math.round((m * 60 + sec) * 1000);
  }
  return 0;
}

function stripTags(raw: string): string {
  return raw
    .replace(/\{[^}]*\}/g, '')
    .replace(/<[^>]+>/g, '')
    .replace(/\\N/g, '\n')
    .replace(/\\n/g, '\n')
    .replace(/\\h/g, ' ')
    .trim();
}

export function parseExternalSubtitle(content: string, fileName: string): SubtitleCue[] {
  const lower = fileName.toLowerCase();
  const normalized = content.replace(/^\uFEFF/, '').replace(/\r\n/g, '\n').replace(/\r/g, '\n');
  if (lower.endsWith('.ass') || lower.endsWith('.ssa') || normalized.includes('[Events]')) {
    return parseAss(normalized);
  }
  return parseSrtOrVtt(normalized);
}

function parseSrtOrVtt(text: string): SubtitleCue[] {
  const blocks = text.split(/\n{2,}/);
  const cues: SubtitleCue[] = [];
  for (let i = 0; i < blocks.length; i++) {
    const lines = blocks[i].split('\n').map((l) => l.trim()).filter((l) => l.length > 0);
    if (lines.length === 0) {
      continue;
    }
    let timeIdx = -1;
    for (let j = 0; j < lines.length; j++) {
      if (lines[j].includes('-->')) {
        timeIdx = j;
        break;
      }
    }
    if (timeIdx < 0 || timeIdx + 1 >= lines.length) {
      continue;
    }
    const pair = lines[timeIdx].split('-->');
    if (pair.length < 2) {
      continue;
    }
    const startMs = parseClockToMs(pair[0]);
    const endRaw = pair[1].trim().split(/\s+/)[0];
    const endMs = parseClockToMs(endRaw);
    const body = stripTags(lines.slice(timeIdx + 1).join('\n'));
    if (endMs > startMs && body.length > 0) {
      cues.push({ startMs: startMs, endMs: endMs, text: body });
    }
  }
  cues.sort((a, b) => a.startMs - b.startMs);
  return cues;
}

function parseAss(text: string): SubtitleCue[] {
  const lines = text.split('\n');
  const cues: SubtitleCue[] = [];
  let inEvents = false;
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i].trim();
    if (line.toLowerCase() === '[events]') {
      inEvents = true;
      continue;
    }
    if (inEvents && line.startsWith('[')) {
      break;
    }
    if (!line.startsWith('Dialogue:')) {
      continue;
    }
    const rest = line.substring('Dialogue:'.length).trim();
    const parts = rest.split(',');
    if (parts.length < 10) {
      continue;
    }
    const startMs = parseClockToMs(parts[1]);
    const endMs = parseClockToMs(parts[2]);
    const rawText = parts.slice(9).join(',');
    const body = stripTags(rawText);
    if (endMs > startMs && body.length > 0) {
      cues.push({ startMs: startMs, endMs: endMs, text: body });
    }
  }
  cues.sort((a, b) => a.startMs - b.startMs);
  return cues;
}

export function findCueAt(cues: SubtitleCue[], posMs: number): string {
  if (cues.length === 0) {
    return '';
  }
  let lo = 0;
  let hi = cues.length - 1;
  while (lo <= hi) {
    const mid = (lo + hi) >> 1;
    const c = cues[mid];
    if (posMs < c.startMs) {
      hi = mid - 1;
    } else if (posMs > c.endMs) {
      lo = mid + 1;
    } else {
      return c.text;
    }
  }
  return '';
}

export function findUpcomingCues(cues: SubtitleCue[], posMs: number, count: number = 3): string[] {
  const out: string[] = [];
  if (cues.length === 0 || count <= 0) {
    return out;
  }
  for (let i = 0; i < cues.length && out.length < count; i++) {
    if (cues[i].startMs >= posMs && cues[i].startMs <= posMs + 25000) {
      out.push(cues[i].text);
    }
  }
  return out;
}
