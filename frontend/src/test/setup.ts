import '@testing-library/jest-dom/vitest';
import { cleanup } from '@testing-library/react';
import { afterAll, afterEach, beforeAll } from 'vitest';
import { useAuthStore } from '../auth/authStore';
import { useToastStore } from '../components/toastStore';
import { server } from './server';

// jsdom has no layout: React Router's <ScrollRestoration> calls window.scrollTo, which jsdom only logs as unimplemented
window.scrollTo = () => {};

// Any request without a handler fails the test: no silent real network calls
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));

afterEach(() => {
  cleanup();
  server.resetHandlers();
  useAuthStore.setState({ status: 'loading', accessToken: null, expiresAt: null, user: null });
  useToastStore.setState({ toasts: [] });
  sessionStorage.clear();
});

afterAll(() => server.close());
