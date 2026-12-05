import { QueryCache, QueryClient } from '@tanstack/react-query';
import axios from 'axios';
import { toProblem } from './api/problem';
import { toast } from './components/toastStore';

declare module '@tanstack/react-query' {
  interface Register {
    queryMeta: {
      /** No error toast for this query: the page shows the failure in its own way only */
      silent?: boolean;
    };
  }
}

function statusOf(error: unknown): number | undefined {
  return axios.isAxiosError(error) ? error.response?.status : undefined;
}

/**
 * A failed query shows one error toast with the request's correlation id ("Ref"), from one place: the query cache
 * reports each failed fetch once, after its retries, however many components use the query. Pages also render an
 * inline error state. Not toasted:
 * - 401: the session flow handles it (refresh, else back to /login);
 * - 404: the page renders its own "not found";
 * - queries with `meta: { silent: true }`.
 */
export function onQueryError(error: unknown, meta: { silent?: boolean } | undefined) {
  const status = statusOf(error);
  if (meta?.silent || status === 401 || status === 404) return;
  toast.problem(toProblem(error));
}

/** `retryDelay` is only overridden by tests, so a retried 5xx fails in milliseconds instead of seconds. */
export function createQueryClient(options: { retryDelay?: number } = {}) {
  return new QueryClient({
    queryCache: new QueryCache({ onError: (error, query) => onQueryError(error, query.meta) }),
    defaultOptions: {
      queries: {
        // A 4xx will not fix itself; retry only network errors and 5xx (twice)
        retry: (failureCount, error) => {
          const status = statusOf(error);
          return failureCount < 2 && (status === undefined || status >= 500);
        },
        ...(options.retryDelay !== undefined && { retryDelay: options.retryDelay }),
        refetchOnWindowFocus: false,
        staleTime: 30_000,
      },
    },
  });
}
