import { useEffect, useRef, useState } from 'react';
import { Link, NavLink, useNavigate } from 'react-router';
import { toProblem } from '../api/problem';
import { useAuthStore } from '../auth/authStore';
import { logout } from '../auth/session';
import { toast } from './toastStore';
import { Skeleton } from './ui';

const linkClass = ({ isActive }: { isActive: boolean }) =>
  `block rounded-md px-3 py-2 text-sm font-medium ${
    isActive ? 'bg-brand-50 text-brand-700' : 'text-slate-700 hover:bg-slate-100'
  }`;

function NavLinks({ onNavigate }: { onNavigate?: () => void }) {
  const isAdmin = useAuthStore((s) => s.user?.role === 'ADMIN');
  return (
    <>
      <li>
        <NavLink to="/" end className={linkClass} onClick={onNavigate}>
          Movies
        </NavLink>
      </li>
      <li>
        <NavLink to="/bookings" className={linkClass} onClick={onNavigate}>
          My bookings
        </NavLink>
      </li>
      {isAdmin && (
        <li>
          <NavLink to="/admin" className={linkClass} onClick={onNavigate}>
            Admin
          </NavLink>
        </li>
      )}
    </>
  );
}

/** Disclosure button + list (not an ARIA menu): simple, and fully usable with Tab, Enter and Escape. */
function UserMenu() {
  const user = useAuthStore((s) => s.user);
  const [open, setOpen] = useState(false);
  const [busy, setBusy] = useState(false);
  const ref = useRef<HTMLDivElement>(null);
  const navigate = useNavigate();

  useEffect(() => {
    if (!open) return;
    const onPointer = (e: PointerEvent) => {
      if (!ref.current?.contains(e.target as Node)) setOpen(false);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setOpen(false);
    };
    document.addEventListener('pointerdown', onPointer);
    document.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('pointerdown', onPointer);
      document.removeEventListener('keydown', onKey);
    };
  }, [open]);

  if (!user) return null;

  const onLogout = async () => {
    setBusy(true);
    try {
      await logout();
    } catch (error) {
      // Logged out locally anyway; the server session expires on its own
      toast.problem(toProblem(error));
    } finally {
      setBusy(false);
      setOpen(false);
      void navigate('/login', { replace: true });
    }
  };

  return (
    <div ref={ref} className="relative">
      <button
        type="button"
        aria-expanded={open}
        aria-controls="user-menu"
        onClick={() => setOpen((o) => !o)}
        className="flex items-center gap-2 rounded-full py-1 pr-3 pl-1 text-sm font-medium text-slate-700 hover:bg-slate-100"
      >
        <span
          aria-hidden="true"
          className="bg-brand-600 flex size-8 items-center justify-center rounded-full font-semibold text-white"
        >
          {user.name.charAt(0).toUpperCase()}
        </span>
        <span className="max-w-40 truncate">{user.name}</span>
      </button>
      {open && (
        <ul
          id="user-menu"
          className="absolute right-0 z-20 mt-2 w-48 rounded-md border border-slate-200 bg-white py-1 shadow-lg"
        >
          <li>
            <Link
              to="/profile"
              onClick={() => setOpen(false)}
              className="block px-4 py-2 text-sm hover:bg-slate-100"
            >
              Profile
            </Link>
          </li>
          <li>
            <button
              type="button"
              disabled={busy}
              onClick={() => void onLogout()}
              className="block w-full px-4 py-2 text-left text-sm hover:bg-slate-100"
            >
              Log out
            </button>
          </li>
        </ul>
      )}
    </div>
  );
}

function AccountArea() {
  const status = useAuthStore((s) => s.status);
  if (status === 'loading') return <Skeleton className="h-8 w-28 rounded-full" />;
  if (status === 'authenticated') return <UserMenu />;
  return (
    <div className="flex items-center gap-2">
      <Link
        to="/login"
        className="rounded-md px-3 py-2 text-sm font-medium text-slate-700 hover:bg-slate-100"
      >
        Log in
      </Link>
      <Link
        to="/register"
        className="bg-brand-600 hover:bg-brand-700 rounded-md px-3 py-2 text-sm font-semibold text-white"
      >
        Register
      </Link>
    </div>
  );
}

export function Navbar() {
  const [mobileOpen, setMobileOpen] = useState(false);

  return (
    <header className="border-b border-slate-200 bg-white">
      <nav aria-label="Main" className="mx-auto flex max-w-6xl items-center gap-4 px-4 py-3">
        <Link to="/" className="flex items-center gap-2 text-lg font-bold text-slate-900">
          <img src="/favicon.svg" alt="" className="size-7" />
          SeatLock
        </Link>
        <ul className="hidden items-center gap-1 md:flex">
          <NavLinks />
        </ul>
        <div className="ml-auto flex items-center gap-2">
          <AccountArea />
          <button
            type="button"
            className="rounded-md p-2 text-slate-700 hover:bg-slate-100 md:hidden"
            aria-expanded={mobileOpen}
            aria-controls="mobile-nav"
            aria-label={mobileOpen ? 'Close navigation' : 'Open navigation'}
            onClick={() => setMobileOpen((o) => !o)}
          >
            <span aria-hidden="true">{mobileOpen ? '✕' : '☰'}</span>
          </button>
        </div>
      </nav>
      {mobileOpen && (
        <ul id="mobile-nav" className="space-y-1 border-t border-slate-200 px-4 py-2 md:hidden">
          <NavLinks onNavigate={() => setMobileOpen(false)} />
        </ul>
      )}
    </header>
  );
}
