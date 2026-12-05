import { screen } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import { useAuthStore } from '../auth/authStore';
import { renderApp, withoutSessionCookie } from '../test/render';
import { server } from '../test/server';
import { makeAccessToken, tokenResponse } from '../test/tokens';

async function openRegister() {
  withoutSessionCookie();
  const app = renderApp('/register');
  await screen.findByRole('heading', { name: 'Create your account' });
  return app;
}

async function fillIn(user: ReturnType<typeof renderApp>['user'], password = 'correct-horse') {
  await user.type(screen.getByLabelText('Name'), 'Asha Rao');
  await user.type(screen.getByLabelText('Email'), 'asha@example.com');
  await user.type(screen.getByLabelText('Password'), password);
  await user.click(screen.getByRole('button', { name: 'Create account' }));
}

describe('RegisterPage', () => {
  it('validates name, email and password length on the client', async () => {
    const { user } = await openRegister();

    await user.click(screen.getByRole('button', { name: 'Create account' }));
    expect(await screen.findByText('Enter your name.')).toBeInTheDocument();
    expect(screen.getByText('Enter your email address.')).toBeInTheDocument();

    await user.type(screen.getByLabelText('Password'), 'short');
    await user.click(screen.getByRole('button', { name: 'Create account' }));
    expect(await screen.findByText('Use at least 8 characters.')).toBeInTheDocument();
  });

  it('rejects passwords over 72 UTF-8 bytes, like the server (BCrypt limit)', async () => {
    const { user } = await openRegister();

    await fillIn(user, 'é'.repeat(37)); // 37 characters, 74 bytes
    expect(await screen.findByText('Password is too long (at most 72 bytes).')).toBeInTheDocument();
  });

  it('shows "email already registered" (409) on the email field', async () => {
    server.use(
      http.post('/api/v1/auth/register', () =>
        HttpResponse.json(
          {
            type: 'urn:seatlock:problem:email-already-registered',
            title: 'Email already registered',
            status: 409,
          },
          { status: 409 },
        ),
      ),
    );
    const { user } = await openRegister();

    await fillIn(user);

    expect(await screen.findByText('An account with this email already exists.')).toBeInTheDocument();
    expect(screen.getByLabelText('Email')).toHaveAttribute('aria-invalid', 'true');
  });

  it("maps the server's validation errors onto the fields", async () => {
    server.use(
      http.post('/api/v1/auth/register', () =>
        HttpResponse.json(
          {
            type: 'urn:seatlock:problem:validation-failed',
            title: 'Validation failed',
            status: 400,
            errors: { email: 'must be a well-formed email address', name: 'size must be between 0 and 100' },
          },
          { status: 400 },
        ),
      ),
    );
    const { user } = await openRegister();

    await fillIn(user);

    expect(await screen.findByText('must be a well-formed email address')).toBeInTheDocument();
    expect(screen.getByText('size must be between 0 and 100')).toBeInTheDocument();
  });

  it('registers, logs straight in and goes home', async () => {
    const calls: string[] = [];
    server.use(
      http.post('/api/v1/auth/register', () => {
        calls.push('register');
        return HttpResponse.json(
          {
            id: 'u1',
            name: 'Asha Rao',
            email: 'asha@example.com',
            role: 'USER',
            createdAt: '2026-12-05T00:00:00Z',
          },
          { status: 201 },
        );
      }),
      http.post('/api/v1/auth/login', () => {
        calls.push('login');
        return HttpResponse.json(tokenResponse(makeAccessToken({ name: 'Asha Rao' })));
      }),
    );
    const { user, router } = await openRegister();

    await fillIn(user);

    expect(await screen.findByRole('heading', { name: 'Now showing' })).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/');
    expect(calls).toEqual(['register', 'login']);
    expect(useAuthStore.getState().status).toBe('authenticated');
    expect(await screen.findByRole('status')).toHaveTextContent('Welcome, Asha Rao!');
  });
});
