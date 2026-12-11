// The signalling mailbox: one slot per /typhon web link, where the browser leaves its WebRTC offer and
// the server its answer. It only stores and hands out; both messages are MACed with the link's secret,
// which never reaches the mailbox. Used by the Cloudflare Worker (worker.ts) and by `npm run dev`.
//
//   PUT    /signal/<slot>/<offer|answer>          {"sdp": "...", "mac": "..."}  -> 204, 409 when taken
//   GET    /signal/<slot>/<offer|answer>?wait=25  -> 200 {"sdp", "mac"}, or 204 when nothing came in time
//   DELETE /signal/<slot>/offer                   -> 204: the server drops an offer whose MAC is wrong,
//                                                    so that the slot takes the real browser's offer

export const TTL_MS = 5 * 60 * 1000;
export const MAX_BODY = 64 * 1024;
export const MAX_WAIT_S = 25;

const PATH = /^\/signal\/([A-Za-z0-9_-]{16,64})\/(offer|answer)$/;

export interface Route {
  slot: string;
  kind: 'offer' | 'answer';
}

export function route(pathname: string): Route | null {
  const m = PATH.exec(pathname);
  return m ? { slot: m[1], kind: m[2] as Route['kind'] } : null;
}

/** Whether a body is a message: JSON with a string sdp and mac, small enough. */
export function isMessage(body: string): boolean {
  if (body.length > MAX_BODY) return false;
  try {
    const m = JSON.parse(body) as { sdp?: unknown; mac?: unknown };
    return typeof m.sdp === 'string' && typeof m.mac === 'string';
  } catch {
    return false;
  }
}

export function waitSeconds(param: string | null): number {
  const n = Number(param ?? 0);
  return Number.isFinite(n) ? Math.max(0, Math.min(MAX_WAIT_S, n)) : 0;
}

export const CORS: Record<string, string> = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Methods': 'GET, PUT, DELETE, OPTIONS',
  'Access-Control-Allow-Headers': 'Content-Type',
  'Cache-Control': 'no-store',
};

/** Slots in memory, with waiters for a slot that is still empty. */
export class MemorySlots {
  private slots = new Map<string, { body: string; expires: number }>();
  private waiters = new Map<string, ((body: string) => void)[]>();

  /** Stores a message; false when the slot is taken. */
  put(key: string, body: string): boolean {
    this.sweep();
    if (this.slots.has(key)) return false;
    this.slots.set(key, { body, expires: Date.now() + TTL_MS });
    for (const wake of this.waiters.get(key) ?? []) wake(body);
    this.waiters.delete(key);
    return true;
  }

  /** Empties a slot. */
  delete(key: string): void {
    this.slots.delete(key);
  }

  /** The message of a slot, waiting up to `waitMs` for it; null when none came. */
  get(key: string, waitMs: number): Promise<string | null> {
    this.sweep();
    const now = this.slots.get(key);
    if (now) return Promise.resolve(now.body);
    if (waitMs <= 0) return Promise.resolve(null);
    return new Promise((resolve) => {
      const list = this.waiters.get(key) ?? [];
      const wake = (body: string | null) => {
        clearTimeout(timer);
        resolve(body);
      };
      const timer = setTimeout(() => {
        const left = (this.waiters.get(key) ?? []).filter((w) => w !== wake);
        if (left.length > 0) this.waiters.set(key, left);
        else this.waiters.delete(key);
        resolve(null);
      }, waitMs);
      list.push(wake);
      this.waiters.set(key, list);
    });
  }

  private sweep() {
    const now = Date.now();
    for (const [key, slot] of this.slots) if (slot.expires < now) this.slots.delete(key);
  }
}
