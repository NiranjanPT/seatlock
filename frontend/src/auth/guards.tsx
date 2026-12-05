import type { ReactNode } from 'react';
import { Navigate, Outlet, useLocation } from 'react-router';
import { FullPageLoader } from '../components/ui';
import { ForbiddenPage } from '../pages/ForbiddenPage';
import { useAuthStore } from './authStore';
import type { Role } from './jwt';
import { loginPath } from './redirect';

/**
 * Pages for logged-in users. While the session is being restored (app start) it waits; anonymous users go to
 * /login?next=<this page>. A session that ends mid-use (refresh failed) lands here too, through the store.
 *
 * Guards are UX only: the API enforces every rule again (gateway + each service, decision 6).
 */
export function RequireAuth({ children }: { children?: ReactNode }) {
  const status = useAuthStore((s) => s.status);
  const location = useLocation();

  if (status === 'loading') return <FullPageLoader label="Restoring your session" />;
  if (status === 'anonymous') {
    return <Navigate to={loginPath(location.pathname + location.search)} replace />;
  }
  return children ?? <Outlet />;
}

/** Pages for one role (ADMIN); place inside RequireAuth. Others see a 403 page, not a redirect. */
export function RequireRole({ role, children }: { role: Role; children?: ReactNode }) {
  const userRole = useAuthStore((s) => s.user?.role);
  if (userRole !== role) return <ForbiddenPage />;
  return children ?? <Outlet />;
}
