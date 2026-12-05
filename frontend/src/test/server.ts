import { setupServer } from 'msw/node';
import { emptyCatalogHandlers } from './catalog';

/**
 * MSW intercepts the app's real HTTP calls (axios → XHR) in tests; each test adds handlers with server.use(...).
 * By default the catalog is empty, as a new system is (decision 10); `resetHandlers()` returns to this after each test.
 */
export const server = setupServer(...emptyCatalogHandlers);
