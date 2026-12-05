import { describe, expect, it } from 'vitest';
import { loginPath, safeNext } from './redirect';

describe('safeNext (open-redirect guard)', () => {
  it.each(['/profile', '/admin?tab=shows', '/movies/42#times'])('accepts the local path %s', (next) => {
    expect(safeNext(next)).toBe(next);
  });

  it.each([null, '', 'https://evil.example', '//evil.example', '/\\evil.example', 'javascript:alert(1)'])(
    'rejects %s',
    (next) => {
      expect(safeNext(next)).toBe('/');
    },
  );

  it('builds the login path with the current location encoded', () => {
    expect(loginPath('/bookings?page=2')).toBe('/login?next=%2Fbookings%3Fpage%3D2');
  });
});
