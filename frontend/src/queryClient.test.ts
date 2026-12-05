import { AxiosError, AxiosHeaders, type AxiosResponse } from 'axios';
import { describe, expect, it } from 'vitest';
import { useToastStore } from './components/toastStore';
import { onQueryError } from './queryClient';

function httpError(status: number, body: object = {}) {
  const response = {
    status,
    statusText: '',
    data: body,
    headers: {},
    config: { headers: new AxiosHeaders() },
  } as AxiosResponse;
  return new AxiosError('failed', 'ERR_BAD_RESPONSE', response.config, undefined, response);
}

describe('onQueryError (QueryCache): one toast per failed query', () => {
  it('toasts a 5xx with its title, detail and correlation id', () => {
    onQueryError(
      httpError(500, { title: 'Internal error', detail: 'Boom', correlationId: 'corr-1' }),
      undefined,
    );

    expect(useToastStore.getState().toasts).toEqual([
      expect.objectContaining({
        kind: 'error',
        title: 'Internal error',
        detail: 'Boom',
        correlationId: 'corr-1',
      }),
    ]);
  });

  it('stays quiet for 401 (session flow), 404 (the page renders not-found) and silent queries', () => {
    onQueryError(httpError(401), undefined);
    onQueryError(httpError(404), undefined);
    onQueryError(httpError(503), { silent: true });

    expect(useToastStore.getState().toasts).toEqual([]);
  });
});
