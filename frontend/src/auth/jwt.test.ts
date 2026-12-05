import { describe, expect, it } from 'vitest';
import { makeAccessToken } from '../test/tokens';
import { decodeAccessToken } from './jwt';

describe('decodeAccessToken', () => {
  it('reads our claims, including non-ASCII names', () => {
    const before = Date.now();
    const claims = decodeAccessToken(
      makeAccessToken({ name: 'Zoë Ñúñez 日本', role: 'ADMIN', expiresIn: 900 }),
    );

    expect(claims).toMatchObject({ name: 'Zoë Ñúñez 日本', email: 'asha@example.com', role: 'ADMIN' });
    expect(claims.expiresAt).toBeGreaterThan(before + 890_000);
  });

  it.each([
    ['not a JWT', 'garbage'],
    ['a payload that is not JSON', 'a.b.c'],
    ['an unknown role', makeAccessToken({ role: 'ROOT' as 'ADMIN' })],
  ])('rejects %s', (_case, token) => {
    expect(() => decodeAccessToken(token)).toThrow();
  });
});
