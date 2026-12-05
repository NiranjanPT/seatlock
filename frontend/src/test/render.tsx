import { render } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { createMemoryRouter } from 'react-router';
import { RouterProvider } from 'react-router/dom';
import { AppProviders } from '../App';
import { createQueryClient } from '../queryClient';
import { routes } from '../router';
import { server } from './server';
import { makeAccessToken, tokenResponse } from './tokens';
import type { Role } from '../auth/jwt';

/** Renders the whole app (providers, session restore, routes) at `path`. */
export function renderApp(path = '/') {
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  const user = userEvent.setup();
  render(
    <AppProviders queryClient={createQueryClient({ retryDelay: 0 })}>
      <RouterProvider router={router} />
    </AppProviders>,
  );
  return { router, user };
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
