import { defineConfig, type Plugin } from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';
import fs from 'fs';
import path from 'path';

/** The licences of the libraries in the build (connect-es, protobuf-es, ...), next to the app. */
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
  plugins: [react(), tailwindcss(), notices()],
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
