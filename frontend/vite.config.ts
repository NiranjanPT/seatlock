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

/**
 * CI (Jenkins sets CI=true) runs the tests on a shared laptop next to Maven, SonarQube and Nexus:
 * - maxWorkers 2: a bounded number of jsdom workers (~1.5 GB) instead of one per CPU core;
 * - testTimeout 15 s instead of Vitest's 5 s: under that load a heavy render (the Recharts analytics page) once took
 *   longer than 5 s locally (P11/P12). The assertions are unchanged; a test only gets more time, not weaker checks;
 * - a JUnit XML report for Jenkins' test view and a Cobertura coverage report for its coverage view (lcov stays for
 *   SonarQube).
 * Local runs are unchanged.
 */
const CI = Boolean(process.env.CI);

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
    ...(CI && {
      maxWorkers: 2,
      testTimeout: 15_000,
      reporters: ['default', 'junit'],
      outputFile: { junit: './reports/junit.xml' },
    }),
    coverage: {
      provider: 'v8',
      reporter: CI ? ['text-summary', 'lcov', 'cobertura'] : ['text', 'lcov'],
      reportsDirectory: './coverage',
      include: ['src/**/*.{ts,tsx}'],
      exclude: ['src/main.tsx', 'src/test/**', 'src/**/*.test.{ts,tsx}', 'src/**/*.d.ts'],
    },
  },
});
