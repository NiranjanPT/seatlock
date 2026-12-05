/// <reference types="vitest/config" />
import tailwindcss from '@tailwindcss/vite';
import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

// The gateway (Spring Cloud Gateway) that serves every API and the STOMP WebSocket.
const GATEWAY = 'http://localhost:8080';

/**
 * Same-origin API: the browser only ever talks to the origin that served the page. In development Vite forwards
 * /api and /ws to the gateway; in containers nginx does the same (P12). The app therefore uses relative URLs only,
 * needs no CORS, and the HttpOnly refresh cookie (SameSite=Strict, Path=/api/v1/auth) is a first-party cookie.
 *
 * changeOrigin stays false on purpose: the gateway then sees Host = localhost:5173 = the browser's Origin, exactly as
 * behind nginx with `proxy_set_header Host $http_host`, so it treats these as same-origin requests.
 */
const proxy = {
  '/api': { target: GATEWAY, changeOrigin: false },
  '/ws': { target: GATEWAY, changeOrigin: false, ws: true },
};

export default defineConfig({
  plugins: [react(), tailwindcss()],
  server: { port: 5173, strictPort: true, proxy },
  preview: { port: 4173, strictPort: true, proxy },
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
    // Each test file gets a fresh module graph, so module-level state (auth store, in-flight refresh) never leaks
    isolate: true,
    restoreMocks: true,
    coverage: {
      provider: 'v8',
      reporter: ['text', 'lcov'],
      reportsDirectory: './coverage',
      include: ['src/**/*.{ts,tsx}'],
      exclude: ['src/main.tsx', 'src/test/**', 'src/**/*.test.{ts,tsx}', 'src/**/*.d.ts'],
    },
  },
});
