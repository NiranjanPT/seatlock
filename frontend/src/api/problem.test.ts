import axios, { AxiosError, AxiosHeaders, type InternalAxiosRequestConfig } from 'axios';
import { describe, expect, it } from 'vitest';
import { toProblem } from './problem';

function axiosError(status: number | null, data?: unknown, responseHeaders: Record<string, string> = {}) {
  const config = {
    headers: new AxiosHeaders({ 'X-Correlation-Id': 'sent-id' }),
  } as InternalAxiosRequestConfig;
  const response =
    status === null ? undefined : { status, statusText: 'Status', data, headers: responseHeaders, config };
  return new AxiosError('failed', 'ERR', config, null, response);
}

describe('toProblem', () => {
  it('reads a ProblemDetail body with field errors', () => {
    const problem = toProblem(
      axiosError(400, {
        type: 'urn:seatlock:problem:validation-failed',
        title: 'Validation failed',
        detail: 'One or more fields are invalid.',
        errors: { email: 'must be a well-formed email address' },
      }),
    );

    expect(problem).toEqual({
      status: 400,
      type: 'urn:seatlock:problem:validation-failed',
      title: 'Validation failed',
      detail: 'One or more fields are invalid.',
      errors: { email: 'must be a well-formed email address' },
      correlationId: 'sent-id',
    });
  });

  it('takes the correlation id from the body first (gateway errors), then the response header, then the request', () => {
    expect(
      toProblem(axiosError(429, { correlationId: 'body-id' }, { 'x-correlation-id': 'hdr' })).correlationId,
    ).toBe('body-id');
    expect(toProblem(axiosError(500, {}, { 'x-correlation-id': 'header-id' })).correlationId).toBe(
      'header-id',
    );
    expect(toProblem(axiosError(500, 'not json')).correlationId).toBe('sent-id');
  });

  it('describes a network error (no response)', () => {
    expect(toProblem(axiosError(null))).toMatchObject({
      status: 0,
      title: "Can't reach the server",
      correlationId: 'sent-id',
    });
  });

  it('falls back to a generic message for a body without ProblemDetail fields', () => {
    expect(toProblem(axiosError(502, '<html>bad gateway</html>'))).toMatchObject({
      status: 502,
      detail: 'The server answered 502.',
    });
  });

  it('handles errors that are not from axios', () => {
    expect(axios.isAxiosError(new Error('boom'))).toBe(false);
    expect(toProblem(new Error('boom'))).toMatchObject({ status: 0, detail: 'boom' });
  });

  it('reads Retry-After and the booking problem properties the UI reacts to', () => {
    const problem = toProblem(
      axiosError(
        409,
        { type: 'urn:seatlock:problem:seats-unavailable', seatIds: ['A2', 'A3'], bookingId: 'b-1' },
        { 'retry-after': '7' },
      ),
    );
    expect(problem).toMatchObject({ retryAfterSeconds: 7, seatIds: ['A2', 'A3'], bookingId: 'b-1' });
    const odd = toProblem(axiosError(429, { seatIds: ['A1', 2] }, { 'retry-after': 'soon' }));
    expect(odd.retryAfterSeconds).toBeUndefined();
    expect(odd.seatIds).toBeUndefined();
  });

  it('reads the show in the way from a show-overlap 409, and ignores an incomplete one', () => {
    const conflictingShow = {
      id: 's-1',
      movieTitle: 'Orbit Nine',
      startTime: '2026-12-06T08:30:00Z',
      endTime: '2026-12-06T10:40:00Z',
    };
    expect(
      toProblem(axiosError(409, { type: 'urn:seatlock:problem:show-overlap', conflictingShow }))
        .conflictingShow,
    ).toEqual(conflictingShow);
    expect(
      toProblem(axiosError(409, { conflictingShow: { ...conflictingShow, endTime: 5 } })).conflictingShow,
    ).toBeUndefined();
  });
});
