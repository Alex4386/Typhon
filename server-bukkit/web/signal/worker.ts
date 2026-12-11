// The signalling mailbox on Cloudflare: a Worker on /signal/* of the web app's host, and one Durable
// Object per slot, so that a waiting GET is woken by the PUT of the other side. See mailbox.ts.
import { CORS, MemorySlots, TTL_MS, isMessage, route, waitSeconds } from './mailbox';

// the few Workers types this file uses (no @cloudflare/workers-types needed)
interface DurableObjectStorage {
  get<T>(key: string): Promise<T | undefined>;
  put(key: string, value: unknown): Promise<void>;
  delete(key: string): Promise<boolean>;
  deleteAll(): Promise<void>;
  getAlarm(): Promise<number | null>;
  setAlarm(time: number): Promise<void>;
}
interface DurableObjectState {
  storage: DurableObjectStorage;
}
interface DurableObjectNamespace {
  idFromName(name: string): unknown;
  get(id: unknown): { fetch(request: Request): Promise<Response> };
}
interface Env {
  MAILBOX: DurableObjectNamespace;
}

function reply(status: number, body?: string): Response {
  return new Response(body ?? null, {
    status,
    headers: body ? { ...CORS, 'Content-Type': 'application/json' } : CORS,
  });
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    if (request.method === 'OPTIONS') return reply(204);
    const r = route(new URL(request.url).pathname);
    if (!r) return reply(404);
    return env.MAILBOX.get(env.MAILBOX.idFromName(r.slot)).fetch(request);
  },
};

/** One slot: its offer and its answer, kept for five minutes. */
export class Mailbox {
  private memory = new MemorySlots();

  constructor(private state: DurableObjectState) {}

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);
    const r = route(url.pathname);
    if (!r) return reply(404);
    const storage = this.state.storage;
    if (request.method === 'PUT') {
      const body = await request.text();
      if (!isMessage(body)) return reply(400);
      if ((await storage.get<string>(r.kind)) !== undefined) return reply(409);
      await storage.put(r.kind, body);
      if ((await storage.getAlarm()) === null) await storage.setAlarm(Date.now() + TTL_MS);
      this.memory.put(r.kind, body);
      return reply(204);
    }
    if (request.method === 'DELETE') {
      // only an offer: the server drops one whose MAC is wrong (an answer is the server's own)
      if (r.kind !== 'offer') return reply(405);
      await storage.delete(r.kind);
      this.memory.delete(r.kind);
      return reply(204);
    }
    if (request.method === 'GET') {
      const body = (await storage.get<string>(r.kind)) ?? (await this.memory.get(r.kind, waitSeconds(url.searchParams.get('wait')) * 1000));
      return body ? reply(200, body) : reply(204);
    }
    return reply(405);
  }

  async alarm(): Promise<void> {
    await this.state.storage.deleteAll();
  }
}
