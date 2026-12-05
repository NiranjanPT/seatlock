import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import { server } from '../test/server';
import { checkout, getMyBookings, getMyHold } from './bookingApi';

const SHOW = '01937a6e-0000-7000-9000-000000000001';

describe('bookingApi', () => {
  it('getMyHold: 204 means no hold', async () => {
    server.use(http.get(`/api/v1/shows/${SHOW}/holds/me`, () => new HttpResponse(null, { status: 204 })));
    await expect(getMyHold(SHOW)).resolves.toBeNull();
  });

  it('checkout sends the Idempotency-Key and reports a replayed answer', async () => {
    const seen: (string | null)[] = [];
    server.use(
      http.post('/api/v1/bookings', ({ request }) => {
        seen.push(request.headers.get('Idempotency-Key'));
        return HttpResponse.json(
          { bookingId: 'b-1', status: 'CONFIRMED' },
          { status: 201, headers: { 'Idempotent-Replayed': seen.length > 1 ? 'true' : 'false' } },
        );
      }),
    );
    expect((await checkout('h-1', 'SUCCESS', 'key-1')).replayed).toBe(false);
    expect((await checkout('h-1', 'SUCCESS', 'key-1')).replayed).toBe(true);
    expect(seen).toEqual(['key-1', 'key-1']);
  });

  it('getMyBookings asks for a 0-based page of 10', async () => {
    let query = '';
    server.use(
      http.get('/api/v1/bookings/me', ({ request }) => {
        query = new URL(request.url).search;
        return HttpResponse.json({ content: [], page: 2, size: 10, totalElements: 0, totalPages: 0 });
      }),
    );
    await getMyBookings(2);
    expect(query).toBe('?page=2&size=10');
  });
});
