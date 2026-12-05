import { render } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { createMemoryRouter } from 'react-router';
import { RouterProvider } from 'react-router/dom';
import { AppProviders } from '../App';
import { createQueryClient } from '../queryClient';
import { routes } from '../router';
import { createFakeSeatEvents } from './seatEvents';
import { server } from './server';
import { makeAccessToken, tokenResponse } from './tokens';
import type { Role } from '../auth/jwt';

interface RenderOptions {
  /** For tests with fake timers: let user-event advance them */
  advanceTimers?: (ms: number) => unknown;
}

/**
 * Renders the whole app (providers, session restore, routes) at `path`. Live seat updates come from a fake source
 * (`live`), never a real WebSocket.
 */
export function renderApp(path = '/', { advanceTimers }: RenderOptions = {}) {
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  const user = userEvent.setup(advanceTimers ? { advanceTimers } : {});
  const live = createFakeSeatEvents();
  render(
    <AppProviders queryClient={createQueryClient({ retryDelay: 0 })} seatEvents={live.source}>
      <RouterProvider router={router} />
    </AppProviders>,
  );
  return { router, user, live };
}

/** The browser has a valid refresh cookie: the app's silent refresh on load restores this user. */
export function withSessionCookie(options: { name?: string; role?: Role } = {}) {
  const accessToken = makeAccessToken(options);
  server.use(http.post('/api/v1/auth/refresh', () => HttpResponse.json(tokenResponse(accessToken))));
  return accessToken;
}

/** No (valid) refresh cookie: the silent refresh on load gets 401 and the user is anonymous. */
export function withoutSessionCookie() {
  server.use(
    http.post('/api/v1/auth/refresh', () =>
      HttpResponse.json(
        {
          type: 'urn:seatlock:problem:invalid-refresh-token',
          title: 'Invalid refresh token',
          status: 401,
          detail: 'The refresh token is invalid, expired or has already been used. Please log in again.',
        },
        { status: 401 },
      ),
    ),
  );
}
