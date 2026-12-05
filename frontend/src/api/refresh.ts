import axios from 'axios';
import { useAuthStore } from '../auth/authStore';
import { CORRELATION_HEADER } from './problem';

/** Name of the Web Lock that serialises refreshes across all tabs of this origin. */
export const REFRESH_LOCK = 'seatlock-token-refresh';

/** A token closer than this to its expiry counts as expired (clock skew, request latency). */
const EXPIRY_MARGIN_MS = 30_000;

/**
 * A bare client for the refresh call: no interceptors, so a 401 from /auth/refresh can never trigger another refresh.
 * The refresh token itself is the HttpOnly cookie the browser attaches (Path=/api/v1/auth); JavaScript never sees it.
 */
const refreshClient = axios.create({ baseURL: '/api/v1', headers: { 'X-Auth-Client': 'web' } });

let inFlight: Promise<string> | null = null;

/**
 * Gets a new access token from the refresh cookie. **Single-flight:** every caller that arrives while a refresh is
 * running gets the same promise, so N parallel 401s cause exactly one refresh call.
 *
 * Why it matters: refresh tokens rotate and are single-use. Two refreshes presenting the same cookie would look like
 * a stolen token being replayed; auth-service then revokes the whole session (reuse detection).
 */
export function refreshAccessToken(): Promise<string> {
  inFlight ??= withRefreshLock(doRefresh).finally(() => {
    inFlight = null;
  });
  return inFlight;
}

/**
 * An access token that stays valid for at least 30 s: the one in memory, or a fresh one from the (single-flight)
 * refresh. For connections that authenticate once instead of per request, such as the STOMP WebSocket (P10): call it
 * in `beforeConnect`, so a reconnect after the token expired still works.
 */
export async function getValidAccessToken(): Promise<string> {
  const { accessToken, expiresAt } = useAuthStore.getState();
  if (accessToken && expiresAt !== null && expiresAt - Date.now() > EXPIRY_MARGIN_MS) {
    return accessToken;
  }
  return refreshAccessToken();
}

/**
 * Across tabs, the single-flight promise does not help: each tab has its own JavaScript. The tabs share the cookie,
 * though, so two tabs refreshing at once would both present it. The Web Locks API gives one lock per origin: the
 * second tab waits until the first tab's response, and with it the rotated cookie, has arrived, then presents the
 * new cookie. Browsers without Web Locks (all current ones have it) just skip the lock.
 */
async function withRefreshLock<T>(task: () => Promise<T>): Promise<T> {
  if (typeof navigator !== 'undefined' && 'locks' in navigator && navigator.locks) {
    return navigator.locks.request(REFRESH_LOCK, task);
  }
  return task();
}

async function doRefresh(): Promise<string> {
  try {
    const { data } = await refreshClient.post<{ accessToken: string }>('/auth/refresh', undefined, {
      headers: { [CORRELATION_HEADER]: crypto.randomUUID() },
    });
    useAuthStore.getState().setSession(data.accessToken);
    return data.accessToken;
  } catch (error) {
    // 401 (no cookie, expired, revoked, reused) is definitive: the session is over. RequireAuth then sends the user
    // to /login. A network error or 5xx says nothing about the session, so the state is kept.
    if (axios.isAxiosError(error) && error.response?.status === 401) {
      useAuthStore.getState().clear();
    }
    throw error;
  }
}
