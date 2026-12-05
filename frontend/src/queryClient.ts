import { QueryClient } from '@tanstack/react-query';
import axios from 'axios';

export function createQueryClient() {
  return new QueryClient({
    defaultOptions: {
      queries: {
        // A 4xx will not fix itself; retry only network errors and 5xx (twice)
        retry: (failureCount, error) => {
          const status = axios.isAxiosError(error) ? error.response?.status : undefined;
          return failureCount < 2 && (status === undefined || status >= 500);
        },
        refetchOnWindowFocus: false,
        staleTime: 30_000,
      },
    },
  });
}
