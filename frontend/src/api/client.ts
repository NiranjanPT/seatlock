import axios, { type InternalAxiosRequestConfig } from 'axios';
import { useAuthStore } from '../auth/authStore';
import { recordServerDate } from '../lib/serverClock';
import { CORRELATION_HEADER } from './problem';
import { refreshAccessToken } from './refresh';

/**
 * The one HTTP client for the API. Relative base URL: the page and the API share an origin (Vite proxy in
 * development, nginx in containers), so there is no CORS and no absolute URL anywhere in the code.
 */
export const api = axios.create({ baseURL: '/api/v1' });

type RetriableConfig = InternalAxiosRequestConfig & { _retried?: boolean };
type TimedConfig = InternalAxiosRequestConfig & { _sentAt?: number };

/** Login, register, refresh and logout answer 401 for their own reasons; refreshing would not help. */
function isAuthEndpoint(url: string | undefined): boolean {
  return url?.startsWith('/auth/') ?? false;
}

api.interceptors.request.use((config) => {
  // A new id per request (also per retry): the backend logs it in every service, and error toasts show it
  config.headers.set(CORRELATION_HEADER, crypto.randomUUID());
  // Browser mode: auth-service keeps the refresh token in an HttpOnly cookie instead of the JSON body
  config.headers.set('X-Auth-Client', 'web');
  const token = useAuthStore.getState().accessToken;
  if (token) {
    config.headers.set('Authorization', `Bearer ${token}`);
  }
  // For the server clock estimate (serverClock.ts): when the request left
  (config as TimedConfig)._sentAt = Date.now();
  return config;
});

/** Every response (errors too) carries the server's `Date`: feed it to the clock-skew estimate. */
function sampleServerClock(config: InternalAxiosRequestConfig | undefined, headers: unknown) {
  const sentAt = (config as TimedConfig | undefined)?._sentAt;
  if (sentAt !== undefined) {
    recordServerDate((headers as Record<string, unknown> | undefined)?.date, sentAt, Date.now());
  }
}

// Registered before the 401 handler, so it sees the original response
api.interceptors.response.use(
  (response) => {
    sampleServerClock(response.config, response.headers);
    return response;
  },
  (error: unknown) => {
    if (axios.isAxiosError(error) && error.response) {
      sampleServerClock(error.config, error.response.headers);
    }
    throw error;
  },
);

api.interceptors.response.use(undefined, async (error: unknown) => {
  if (!axios.isAxiosError(error) || error.response?.status !== 401 || !error.config) {
    throw error;
  }
  const config = error.config as RetriableConfig;
  if (config._retried || isAuthEndpoint(config.url)) {
    throw error;
  }
  // The access token expired (or was never there): refresh once, shared by every request that failed meanwhile, then
  // retry this request once. The request interceptor puts the new token on the retry.
  config._retried = true;
  try {
    await refreshAccessToken();
  } catch {
    throw error; // the session is over; the store is cleared and the route guard redirects to /login
  }
  return api.request(config);
});
