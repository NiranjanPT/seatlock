import type { Role } from '../auth/jwt';

function base64Url(value: object): string {
  const bytes = new TextEncoder().encode(JSON.stringify(value));
  return btoa(String.fromCharCode(...bytes))
    .replace(/\+/g, '-')
    .replace(/\//g, '_')
    .replace(/=+$/, '');
}

interface TokenOptions {
  name?: string;
  email?: string;
  role?: Role;
  sub?: string;
  /** Seconds until expiry; negative = already expired */
  expiresIn?: number;
}

let counter = 0;

/** An unsigned access token with our claims. The browser never verifies signatures, so tests need none. */
export function makeAccessToken({
  name = 'Asha Rao',
  email = 'asha@example.com',
  role = 'USER',
  sub = '0b8d2f4e-1c1a-4f6e-9d55-5b7c1d1e0001',
  expiresIn = 900,
}: TokenOptions = {}): string {
  const now = Math.floor(Date.now() / 1000);
  const payload = { sub, email, name, role, iat: now, exp: now + expiresIn, jti: `t-${++counter}` };
  return `${base64Url({ alg: 'HS256', typ: 'JWT' })}.${base64Url(payload)}.signature`;
}

export function tokenResponse(accessToken: string) {
  return { accessToken, tokenType: 'Bearer', expiresIn: 900, refreshExpiresIn: 604800 };
}
