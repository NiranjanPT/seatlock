import { screen, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import { useAuthStore } from './auth/authStore';
import { renderApp, withoutSessionCookie, withSessionCookie } from './test/render';
import { overviewHandler } from './test/admin';
import { server } from './test/server';
import { makeAccessToken, tokenResponse } from './test/tokens';

describe('route guards', () => {
  it('RequireAuth sends anonymous users to /login with the page as `next`', async () => {
    withoutSessionCookie();

    const { router } = renderApp('/bookings?page=2');

    expect(await screen.findByRole('heading', { name: 'Log in' })).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/login');
    expect(new URLSearchParams(router.state.location.search).get('next')).toBe('/bookings?page=2');
  });

  it('RequireRole(ADMIN) shows 403 to a USER', async () => {
    withSessionCookie({ role: 'USER' });

    renderApp('/admin');

    expect(await screen.findByRole('heading', { name: 'Access denied' })).toBeInTheDocument();
  });

  it('RequireRole(ADMIN) lets an ADMIN in', async () => {
    withSessionCookie({ role: 'ADMIN', name: 'Admin' });
    server.use(overviewHandler());

    renderApp('/admin');

    expect(await screen.findByRole('heading', { name: 'Admin' })).toBeInTheDocument();
  });

  it('unknown paths show the 404 page inside the layout', async () => {
    withoutSessionCookie();

    renderApp('/no/such/page');

    expect(await screen.findByRole('heading', { name: 'Page not found' })).toBeInTheDocument();
    expect(screen.getByRole('navigation', { name: 'Main' })).toBeInTheDocument();
  });
});

describe('navbar', () => {
  it('shows the Admin link to admins only', async () => {
    withSessionCookie({ role: 'ADMIN', name: 'Admin' });
    renderApp('/');
    const nav = screen.getByRole('navigation', { name: 'Main' });
    expect(await within(nav).findByRole('link', { name: 'Admin' })).toBeInTheDocument();
  });

  it('hides the Admin link from users', async () => {
    withSessionCookie({ role: 'USER', name: 'Asha Rao' });
    renderApp('/');
    const nav = screen.getByRole('navigation', { name: 'Main' });
    await within(nav).findByRole('button', { name: /Asha Rao/ });
    expect(within(nav).queryByRole('link', { name: 'Admin' })).not.toBeInTheDocument();
    expect(within(nav).getByRole('link', { name: 'My bookings' })).toBeInTheDocument();
  });

  it('the empty home page points admins to the admin area', async () => {
    withSessionCookie({ role: 'ADMIN', name: 'Admin' });
    renderApp('/');
    expect(await screen.findByRole('heading', { name: 'No movies yet' })).toBeInTheDocument();
    expect(await screen.findByRole('link', { name: 'admin area' })).toHaveAttribute('href', '/admin');
  });
});

describe('session ending mid-use', () => {
  it('a failed refresh after a 401 clears the session and redirects to /login?next=<page>', async () => {
    // The cookie restores the session once (app load); then the access token is rejected and the cookie is no longer
    // valid (expired or revoked elsewhere)
    let refreshes = 0;
    server.use(
      http.post('/api/v1/auth/refresh', () =>
        ++refreshes === 1
          ? HttpResponse.json(tokenResponse(makeAccessToken({ name: 'Asha Rao' })))
          : HttpResponse.json({ title: 'Invalid refresh token' }, { status: 401 }),
      ),
      http.get('/api/v1/users/me', () => HttpResponse.json({ title: 'Unauthorized' }, { status: 401 })),
    );

    const { router } = renderApp('/profile');

    expect(await screen.findByRole('heading', { name: 'Log in' })).toBeInTheDocument();
    expect(useAuthStore.getState().status).toBe('anonymous');
    expect(router.state.location.pathname).toBe('/login');
    expect(new URLSearchParams(router.state.location.search).get('next')).toBe('/profile');
    expect(refreshes).toBe(2);
  });
});
