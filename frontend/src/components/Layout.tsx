import { Outlet, ScrollRestoration } from 'react-router';
import { Navbar } from './Navbar';

export function Layout() {
  return (
    <div className="flex min-h-screen flex-col">
      <a
        href="#main"
        className="sr-only focus:not-sr-only focus:fixed focus:top-2 focus:left-2 focus:z-50 focus:rounded-md focus:bg-white focus:px-4 focus:py-2 focus:shadow"
      >
        Skip to content
      </a>
      <Navbar />
      <main id="main" tabIndex={-1} className="mx-auto w-full max-w-6xl flex-1 px-4 py-8">
        <Outlet />
      </main>
      {/* New pages start at the top; Back/Forward restore the scroll position they had */}
      <ScrollRestoration />
      <footer className="border-t border-slate-200 py-6 text-center text-xs text-slate-500">
        SeatLock: real-time seat booking
      </footer>
    </div>
  );
}
