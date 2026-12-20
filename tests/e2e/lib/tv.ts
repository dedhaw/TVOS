import { execFileSync } from 'child_process';
import * as path from 'path';
import { PNG } from 'pngjs';

export const PKG = 'com.halo.tvhome';
export const REPO_ROOT = path.resolve(__dirname, '..', '..', '..');

export interface Rect { x: number; y: number; w: number; h: number }

function adbBase(): string[] {
  return process.env.ADB_SERIAL ? ['-s', process.env.ADB_SERIAL] : [];
}

function run(file: string, args: string[], opts: { cwd?: string; maxBuffer?: number } = {}): Buffer {
  return execFileSync(file, args, {
    stdio: ['ignore', 'pipe', 'pipe'], // never let adb consume our stdin
    maxBuffer: opts.maxBuffer ?? 64 * 1024 * 1024,
    cwd: opts.cwd,
  });
}

export function adb(args: string[]): string {
  return run(process.env.ADB_BIN || 'adb', [...adbBase(), ...args]).toString('utf8').replace(/\r/g, '');
}

export function shell(cmd: string): string {
  return adb(['shell', '-n', cmd]);
}

export function key(code: number | string): void {
  shell(`input keyevent ${code}`);
}

export function sleep(ms: number): Promise<void> {
  return new Promise((r) => setTimeout(r, ms));
}

const PNG_SIG = Buffer.from([0x89, 0x50, 0x4e, 0x47]);

export function screenshot(): Buffer {
  let lastErr: unknown;
  for (let i = 0; i < 3; i++) {
    try {
      const raw = run(process.env.ADB_BIN || 'adb', [...adbBase(), 'exec-out', 'screencap', '-p']);
      const at = raw.indexOf(PNG_SIG);
      if (at < 0) throw new Error('screencap output has no PNG signature');
      const buf = raw.subarray(at);
      PNG.sync.read(buf); // validate
      return Buffer.from(buf);
    } catch (e) {
      lastErr = e;
    }
  }
  throw new Error(`screenshot failed after 3 attempts: ${lastErr}`);
}

export function decode(buf: Buffer): PNG {
  return PNG.sync.read(buf);
}

/** Mean absolute RGB difference (0..255) over rect, given in 1920x1080 coordinates (scaled to image size). */
export function regionMeanDiff(a: PNG, b: PNG, rect: Rect, refW = 1920, refH = 1080): number {
  const sc = (img: PNG) => ({
    x0: Math.max(0, Math.round((rect.x * img.width) / refW)),
    y0: Math.max(0, Math.round((rect.y * img.height) / refH)),
    x1: Math.min(img.width, Math.round(((rect.x + rect.w) * img.width) / refW)),
    y1: Math.min(img.height, Math.round(((rect.y + rect.h) * img.height) / refH)),
  });
  const ra = sc(a);
  const w = ra.x1 - ra.x0;
  const h = ra.y1 - ra.y0;
  const rb = sc(b);
  let sum = 0;
  let n = 0;
  for (let y = 0; y < h; y += 4) {
    for (let x = 0; x < w; x += 4) {
      // sample b at the same relative position (handles differing sizes)
      const ia = ((ra.y0 + y) * a.width + (ra.x0 + x)) * 4;
      const bx = Math.min(b.width - 1, rb.x0 + Math.round((x * (rb.x1 - rb.x0)) / Math.max(1, w)));
      const by = Math.min(b.height - 1, rb.y0 + Math.round((y * (rb.y1 - rb.y0)) / Math.max(1, h)));
      const ib = (by * b.width + bx) * 4;
      sum += Math.abs(a.data[ia] - b.data[ib]) + Math.abs(a.data[ia + 1] - b.data[ib + 1]) + Math.abs(a.data[ia + 2] - b.data[ib + 2]);
      n += 3;
    }
  }
  return n ? sum / n : 0;
}

export function focusedWindow(): string {
  const out = shell('dumpsys window windows');
  const m = out.match(/mCurrentFocus=.*/);
  return m ? m[0] : '';
}

/** PlaybackState state=N for the package's media session, or -1 if no session. */
export function mediaState(pkg: string): number {
  const out = shell('dumpsys media_session');
  const lines = out.split('\n');
  for (let i = 0; i < lines.length; i++) {
    if (/^\s*\S+ \S+\/\S+ \(userId=\d+\)/.test(lines[i]) || /package=/.test(lines[i])) {
      // session header: look ahead for this package within the block
      if (!lines[i].includes(pkg)) continue;
      for (let j = i; j < Math.min(lines.length, i + 40); j++) {
        const m = lines[j].match(/state=PlaybackState\s*\{state=(\d+)/) || lines[j].match(/\bstate=(\d+)/);
        if (m) return parseInt(m[1], 10);
      }
    }
  }
  return -1;
}

/** Whether a view whose class name contains `className` is visible (first flag char 'V') in Halo's top activity. */
export function viewVisible(className: string): boolean {
  const out = shell('dumpsys activity top');
  const lines = out.split('\n');
  let inSection = false;
  for (const line of lines) {
    if (/^\s*ACTIVITY /.test(line)) {
      inSection = line.includes(`${PKG}/`);
      continue;
    }
    if (!inSection || !line.includes(className)) continue;
    // View hierarchy line: "<class>{hash VFED..... ...}"
    const m = line.match(/\{[0-9a-f]+ ([A-Z.])/);
    if (m) return m[1] === 'V';
  }
  return false;
}

export function isInstalled(pkg: string): boolean {
  return shell(`pm list packages ${pkg}`).split('\n').some((l) => l.trim() === `package:${pkg}`);
}

function lock(sub: string, note?: string): void {
  const args = ['./tv-lock.sh', sub];
  if (note !== undefined) args.push(note);
  try {
    execFileSync(args[0], args.slice(1), { cwd: REPO_ROOT, stdio: ['ignore', 'inherit', 'inherit'] });
  } catch (e) {
    throw new Error(`tv-lock.sh ${sub} failed (is another agent using the TV?): ${e}`);
  }
}

export const claimTv = (note: string) => lock('claim', note);
export const releaseTv = (note: string) => lock('release', note);
export const tvCheck = () => lock('check');
