import { screen } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import { useAuthStore } from '../auth/authStore';
import { renderApp, withoutSessionCookie } from '../test/render';
import { server } from '../test/server';
import { makeAccessToken, tokenResponse } from '../test/tokens';

async function openLogin(path = '/login') {
  withoutSessionCookie();
  const app = renderApp(path);
  await screen.findByRole('heading', { name: 'Log in' });
  return app;
}

describe('LoginPage', () => {
  it('validates on the client before sending anything', async () => {
    const { user } = await openLogin();

    await user.click(screen.getByRole('button', { name: 'Log in' }));

    expect(await screen.findByText('Enter your email address.')).toBeInTheDocument();
    expect(screen.getByText('Enter your password.')).toBeInTheDocument();
    expect(screen.getByLabelText('Email')).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByLabelText('Email')).toHaveAccessibleDescription('Enter your email address.');

    await user.type(screen.getByLabelText('Email'), 'not-an-email');
    await user.click(screen.getByRole('button', { name: 'Log in' }));
    expect(await screen.findByText('Enter a valid email address.')).toBeInTheDocument();
  });

  it('shows wrong credentials (401) as a form alert', async () => {
    server.use(
      http.post('/api/v1/auth/login', () =>
        HttpResponse.json(
          { type: 'urn:seatlock:problem:invalid-credentials', title: 'Invalid credentials', status: 401 },
          { status: 401 },
        ),
      ),
    );
    const { user } = await openLogin();

    await user.type(screen.getByLabelText('Email'), 'asha@example.com');
    await user.type(screen.getByLabelText('Password'), 'wrong-password');
    await user.click(screen.getByRole('button', { name: 'Log in' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('Wrong email or password.');
  });

  it("maps the server's validation errors onto the fields", async () => {
    server.use(
      http.post('/api/v1/auth/login', () =>
        HttpResponse.json(
          {
            type: 'urn:seatlock:problem:validation-failed',
            title: 'Validation failed',
            status: 400,
            errors: { password: 'must be at most 72 bytes' },
          },
          { status: 400 },
        ),
      ),
    );
    const { user } = await openLogin();

    await user.type(screen.getByLabelText('Email'), 'asha@example.com');
    await user.type(screen.getByLabelText('Password'), 'whatever');
    await user.click(screen.getByRole('button', { name: 'Log in' }));

    expect(await screen.findByText('must be at most 72 bytes')).toBeInTheDocument();
    expect(screen.getByLabelText('Password')).toHaveAttribute('aria-invalid', 'true');
  });

  it('shows other errors in a toast with the correlation id', async () => {
    server.use(
      http.post('/api/v1/auth/login', () =>
        HttpResponse.json(
          {
            title: 'Too many requests',
            status: 429,
            detail: 'Rate limit exceeded. Try again later.',
            correlationId: 'abc-123',
          },
          { status: 429 },
        ),
      ),
    );
    const { user } = await openLogin();

    await user.type(screen.getByLabelText('Email'), 'asha@example.com');
    await user.type(screen.getByLabelText('Password'), 'whatever');
    await user.click(screen.getByRole('button', { name: 'Log in' }));

    const toast = await screen.findByRole('alert');
    expect(toast).toHaveTextContent('Too many requests');
    expect(toast).toHaveTextContent('Rate limit exceeded. Try again later.');
    expect(toast).toHaveTextContent('Ref: abc-123');
  });

  it('logs in in browser mode and continues to `next`', async () => {
    let body: unknown;
    let mode: string | null = null;
    server.use(
      http.post('/api/v1/auth/login', async ({ request }) => {
        body = await request.json();
        mode = request.headers.get('x-auth-client');
        return HttpResponse.json(tokenResponse(makeAccessToken({ name: 'Asha Rao' })));
      }),
      http.get('/api/v1/users/me', () =>
        HttpResponse.json({
          id: 'u1',
          name: 'Asha Rao',
          email: 'asha@example.com',
          role: 'USER',
          createdAt: '2026-12-01T00:00:00Z',
        }),
      ),
    );
    const { user, router } = await openLogin('/login?next=%2Fprofile');

    await user.type(screen.getByLabelText('Email'), ' asha@example.com ');
    await user.type(screen.getByLabelText('Password'), 'correct-horse');
    await user.click(screen.getByRole('button', { name: 'Log in' }));

    expect(await screen.findByRole('heading', { name: 'Your profile' })).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/profile');
    expect(body).toEqual({ email: 'asha@example.com', password: 'correct-horse' });
    expect(mode).toBe('web');
    expect(useAuthStore.getState().user?.name).toBe('Asha Rao');
  });

  it('ignores an unsafe `next` (open redirect) and goes home', async () => {
    server.use(http.post('/api/v1/auth/login', () => HttpResponse.json(tokenResponse(makeAccessToken()))));
    const { user, router } = await openLogin('/login?next=%2F%2Fevil.example');

    await user.type(screen.getByLabelText('Email'), 'asha@example.com');
    await user.type(screen.getByLabelText('Password'), 'correct-horse');
    await user.click(screen.getByRole('button', { name: 'Log in' }));

    expect(await screen.findByRole('heading', { name: 'Now showing' })).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/');
  });
});
