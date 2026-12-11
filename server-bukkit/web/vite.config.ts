import { defineConfig, type Plugin } from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';
import fs from 'fs';
import path from 'path';
import { CORS, MemorySlots, isMessage, route, waitSeconds } from './signal/mailbox';

/**
 * The signalling mailbox in memory, on /signal of the dev server, so that `npm run dev` works without
 * Cloudflare. Point a test server at it with web.signal: http://<this host>:5173/signal in config.yml.
 */
function devMailbox(): Plugin {
  const slots = new MemorySlots();
  return {
    name: 'typhon-dev-mailbox',
    configureServer(server) {
      server.middlewares.use(async (req, res, next) => {
        const url = new URL(req.url ?? '/', 'http://localhost');
        if (!url.pathname.startsWith('/signal/')) return next();
        const send = (status: number, body?: string) => {
          res.writeHead(status, body ? { ...CORS, 'Content-Type': 'application/json' } : CORS);
          res.end(body);
        };
        if (req.method === 'OPTIONS') return send(204);
        const r = route(url.pathname);
        if (!r) return send(404);
        const key = `${r.slot}/${r.kind}`;
        if (req.method === 'PUT') {
          let body = '';
          for await (const chunk of req) body += chunk;
          if (!isMessage(body)) return send(400);
          return send(slots.put(key, body) ? 204 : 409);
        }
        if (req.method === 'DELETE') {
          if (r.kind !== 'offer') return send(405);
          slots.delete(key);
          return send(204);
        }
        if (req.method === 'GET') {
          const body = await slots.get(key, waitSeconds(url.searchParams.get('wait')) * 1000);
          return body ? send(200, body) : send(204);
        }
        return send(405);
      });
    },
  };
}

/** The licences of the libraries in the build (json-rpc-2.0, ...), next to the app. */
function notices(): Plugin {
  return {
    name: 'typhon-notices',
    apply: 'build',
    generateBundle() {
      this.emitFile({
        type: 'asset',
        fileName: 'THIRD-PARTY-NOTICES.txt',
        source: fs.readFileSync(path.resolve(__dirname, '../../THIRD-PARTY-NOTICES.txt'), 'utf-8'),
      });
    },
  };
}

export default defineConfig({
  plugins: [react(), tailwindcss(), devMailbox(), notices()],
  base: '/web/',
  build: {
    outDir: 'dist',
  },
  resolve: {
    alias: {
      '@': path.resolve(__dirname, './src'),
    },
  },
});
