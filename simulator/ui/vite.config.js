// Builds the UI into dist, which simulator/Dockerfile copies into sim-api's static/simulator. The chamber drawing is the
// voters UI's js/chamber.js, and the styles its css/app.css, shared rather than copied. npm run dev proxies the APIs to SIM_API and VOTERS_API.
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { fileURLToPath } from 'node:url';

const votersStatic = fileURLToPath(new URL('../../voters-api/src/main/resources/static', import.meta.url));

export default defineConfig({
  base: '/simulator/',
  plugins: [react()],
  resolve: { alias: { '@voters-js': `${votersStatic}/js`, '@voters-css': `${votersStatic}/css` } },
  server: {
    fs: { allow: ['.', votersStatic] },
    proxy: {
      '/api/simulator': process.env.SIM_API || 'http://localhost:8081',
      '/api': process.env.VOTERS_API || 'http://localhost:8080',
    },
  },
  build: { outDir: 'dist', emptyOutDir: true },
});
