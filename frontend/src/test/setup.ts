import '@testing-library/jest-dom/vitest';
import { cleanup } from '@testing-library/react';
import { afterAll, afterEach, beforeAll } from 'vitest';
import { useAuthStore } from '../auth/authStore';
import { server } from './server';

// Any request without a handler fails the test: no silent real network calls
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));

afterEach(() => {
  cleanup();
  server.resetHandlers();
  useAuthStore.setState({ status: 'loading', accessToken: null, expiresAt: null, user: null });
});

afterAll(() => server.close());
