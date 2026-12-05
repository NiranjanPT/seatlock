import { create } from 'zustand';
import { decodeAccessToken, type Role } from './jwt';

export interface CurrentUser {
  id: string;
  email: string;
  name: string;
  role: Role;
}

/**
 * - `loading`: the app has just started and is restoring the session from the refresh cookie.
 * - `authenticated` / `anonymous`: settled.
 */
export type AuthStatus = 'loading' | 'authenticated' | 'anonymous';

interface AuthState {
  status: AuthStatus;
  accessToken: string | null;
  /** Access token expiry, epoch ms */
  expiresAt: number | null;
  user: CurrentUser | null;
  setSession: (accessToken: string) => void;
  clear: () => void;
}

/**
 * The session, in memory only. Deliberately no `persist` middleware: a token in localStorage/sessionStorage outlives
 * the tab and can be read by any script on the page. After a reload the session comes back from the HttpOnly refresh
 * cookie instead (see session.ts).
 */
export const useAuthStore = create<AuthState>()((set) => ({
  status: 'loading',
  accessToken: null,
  expiresAt: null,
  user: null,
  setSession: (accessToken) => {
    const { expiresAt, ...user } = decodeAccessToken(accessToken);
    set({ status: 'authenticated', accessToken, expiresAt, user });
  },
  clear: () => set({ status: 'anonymous', accessToken: null, expiresAt: null, user: null }),
}));
