import { mergeConfig } from 'vite';
import app from './vite.config';

// The mutating browser suite always uses the isolated API and a distinct Vite cache.
export default mergeConfig(app, {
  cacheDir: 'node_modules/.vite-e2e',
  server: {
    host: '127.0.0.1',
    port: 5181,
    strictPort: true,
    proxy: { '/api': { target: 'http://127.0.0.1:8782', changeOrigin:false } },
  },
});
