import { setupServer } from 'msw/node';

/** MSW intercepts the app's real HTTP calls (axios → XHR) in tests; each test adds handlers with server.use(...). */
export const server = setupServer();
