import { logoutRequest } from '../api/authApi';
import { refreshAccessToken } from '../api/refresh';
import { useAuthStore } from './authStore';

/** Channel shared by every tab of this origin. */
export const AUTH_CHANNEL = 'seatlock-auth';

type AuthMessage = { type: 'logout' };

/**
 * App start: the access token lived only in memory, so a reload lost it. If the browser still has the HttpOnly
 * refresh cookie, one refresh restores the session silently; otherwise the user is anonymous. Goes through the
 * single-flight refresh, so React StrictMode's double effect still sends one request.
 */
export async function bootstrapSession(): Promise<void> {
  try {
    await refreshAccessToken();
  } catch {
    // No cookie (401) or the server is unreachable: either way, start anonymous
    useAuthStore.getState().clear();
  }
}

/**
 * Logout: revoke server-side, forget locally, then tell the other tabs. They share the cookie, which the server has
 * just deleted, so they are logged out too; the message only makes them notice now instead of at their next 401.
 */
export async function logout(): Promise<void> {
  try {
    await logoutRequest();
  } finally {
    useAuthStore.getState().clear();
    broadcast({ type: 'logout' });
  }
}

function broadcast(message: AuthMessage): void {
  if (typeof BroadcastChannel === 'undefined') return;
  const channel = new BroadcastChannel(AUTH_CHANNEL);
  channel.postMessage(message);
  channel.close();
}

/** Listens for logouts in other tabs; returns the unsubscribe function (use in an effect). */
export function listenForLogoutInOtherTabs(): () => void {
  if (typeof BroadcastChannel === 'undefined') return () => undefined;
  const channel = new BroadcastChannel(AUTH_CHANNEL);
  channel.onmessage = (event: MessageEvent<AuthMessage>) => {
    if (event.data?.type === 'logout') {
      useAuthStore.getState().clear();
    }
  };
  return () => channel.close();
}
