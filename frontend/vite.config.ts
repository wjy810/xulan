import { fileURLToPath, URL } from 'node:url';
import { readFileSync, readdirSync } from 'node:fs';
import { defineConfig } from 'vite';
import vue from '@vitejs/plugin-vue';

export default defineConfig({
  plugins: [
    vue(),
    {
      name: 'pdfjs-local-resources',
      apply: 'build',
      buildStart() {
        const root = new URL('./node_modules/pdfjs-dist/', import.meta.url);
        const emit = (name: string) => this.emitFile({
          type: 'asset',
          fileName: 'pdfjs/' + name,
          source: readFileSync(new URL(name, root)),
        });
        emit('LICENSE');
        for (const name of ['cmaps', 'standard_fonts', 'iccs', 'wasm']) {
          for (const entry of readdirSync(new URL(name + '/', root), { withFileTypes: true })) {
            if (entry.isFile() && !entry.name.startsWith('quickjs-')) emit(name + '/' + entry.name);
          }
        }
      },
    },
  ],
  build: { target: 'es2022' },
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  server: {
    host: '127.0.0.1',
    port: 5180,
    strictPort: true,
    proxy: {
      '/api': {
        target: 'http://127.0.0.1:8781',
        changeOrigin: false,
      },
    },
  },
  preview: {
    host: '127.0.0.1',
    port: 5180,
  },
});
