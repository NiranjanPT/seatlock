import { screen, waitFor } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import { renderApp, withoutSessionCookie, withSessionCookie } from '../test/render';
import { server } from '../test/server';
import { useAuthStore } from './authStore';
import { AUTH_CHANNEL } from './session';

describe('session restore on app load', () => {
  it('shows a loading state, then restores the session from the refresh cookie', async () => {
    withSessionCookie({ name: 'Asha Rao' });

    renderApp('/profile');

    // Protected page: waits for the silent refresh instead of bouncing to /login
    expect(screen.getByRole('status')).toHaveTextContent('Restoring your session');
    server.use(
      http.get('/api/v1/users/me', () =>
        HttpResponse.json({
          id: 'u1',
          name: 'Asha Rao',
          email: 'asha@example.com',
          role: 'USER',
          createdAt: '2026-12-01T10:00:00Z',
        }),
      ),
    );
    expect(await screen.findByRole('button', { name: /Asha Rao/ })).toBeInTheDocument();
    expect(await screen.findByRole('heading', { name: 'Your profile' })).toBeInTheDocument();
  });

  it('without a cookie the user is anonymous', async () => {
    withoutSessionCookie();

    renderApp('/');

    expect(await screen.findByRole('link', { name: 'Log in' })).toBeInTheDocument();
    expect(useAuthStore.getState().status).toBe('anonymous');
  });

  it('an unreachable server also ends the loading state (anonymous)', async () => {
    server.use(http.post('/api/v1/auth/refresh', () => HttpResponse.error()));

    renderApp('/');

    expect(await screen.findByRole('link', { name: 'Log in' })).toBeInTheDocument();
  });
});

describe('logout', () => {
  it('revokes the session, forgets it, tells the other tabs and shows the login page', async () => {
    withSessionCookie({ name: 'Asha Rao' });
    let loggedOut = false;
    server.use(
      http.post('/api/v1/auth/logout', ({ request }) => {
        loggedOut = request.headers.get('x-auth-client') === 'web';
        return new HttpResponse(null, { status: 204 });
      }),
    );
    const otherTab = new BroadcastChannel(AUTH_CHANNEL);
    const messages: unknown[] = [];
    otherTab.onmessage = (event: MessageEvent) => messages.push(event.data);

    const { user, router } = renderApp('/');
    await user.click(await screen.findByRole('button', { name: /Asha Rao/ }));
    await user.click(screen.getByRole('button', { name: 'Log out' }));

    expect(await screen.findByRole('heading', { name: 'Log in' })).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/login');
    expect(loggedOut).toBe(true);
    expect(useAuthStore.getState().accessToken).toBeNull();
    await waitFor(() => expect(messages).toEqual([{ type: 'logout' }]));
    otherTab.close();
  });

  it('a logout in another tab logs this tab out', async () => {
    withSessionCookie({ name: 'Asha Rao' });
    const { router } = renderApp('/bookings');
    expect(await screen.findByRole('heading', { name: 'My bookings' })).toBeInTheDocument();

    const otherTab = new BroadcastChannel(AUTH_CHANNEL);
    otherTab.postMessage({ type: 'logout' });
    otherTab.close();

    expect(await screen.findByRole('heading', { name: 'Log in' })).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/login');
    expect(router.state.location.search).toBe('?next=%2Fbookings');
  });
});

describe('storage', () => {
  it('never writes the session to localStorage or sessionStorage', async () => {
    withSessionCookie();
    renderApp('/');
    await screen.findByRole('button', { name: /Asha Rao/ });

    expect(localStorage.length).toBe(0);
    expect(sessionStorage.length).toBe(0);
  });
});
