/**
 * Reads the claims of our access token (CLAUDE.md decision 5: `sub`, `email`, `name`, `role`, `exp`).
 *
 * For display and scheduling only: the browser cannot (and need not) verify the signature, because it has no secret.
 * Every service re-validates the token on each request (decision 6), so a tampered token gets the user nothing.
 */
export type Role = 'USER' | 'ADMIN';

export interface AccessTokenClaims {
  id: string;
  email: string;
  name: string;
  role: Role;
  /** Expiry, epoch milliseconds */
  expiresAt: number;
}

function base64UrlDecode(segment: string): string {
  const base64 = segment.replace(/-/g, '+').replace(/_/g, '/');
  const padded = base64.padEnd(base64.length + ((4 - (base64.length % 4)) % 4), '=');
  const bytes = Uint8Array.from(atob(padded), (c) => c.charCodeAt(0));
  return new TextDecoder().decode(bytes); // names may be non-ASCII
}

/** @throws Error if the token is not a JWT carrying the claims we need */
export function decodeAccessToken(token: string): AccessTokenClaims {
  const payload = token.split('.')[1];
  if (!payload) throw new Error('Not a JWT');
  const claims = JSON.parse(base64UrlDecode(payload)) as Record<string, unknown>;
  const { sub, email, name, role, exp } = claims;
  if (
    typeof sub !== 'string' ||
    typeof email !== 'string' ||
    typeof name !== 'string' ||
    (role !== 'USER' && role !== 'ADMIN') ||
    typeof exp !== 'number'
  ) {
    throw new Error('Access token is missing required claims');
  }
  return { id: sub, email, name, role, expiresAt: exp * 1000 };
}
