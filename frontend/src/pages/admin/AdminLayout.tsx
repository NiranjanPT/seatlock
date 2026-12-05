import { NavLink, Outlet } from 'react-router';

/** The admin sections. Each page is its own lazily loaded chunk (router.tsx). */
const SECTIONS = [
  { to: '/admin', label: 'Overview', end: true },
  { to: '/admin/theatres', label: 'Theatres', end: false },
  { to: '/admin/movies', label: 'Movies', end: false },
  { to: '/admin/shows', label: 'Shows', end: false },
  { to: '/admin/analytics', label: 'Analytics', end: false },
] as const;

const tabClass = ({ isActive }: { isActive: boolean }) =>
  `block rounded-md px-3 py-1.5 text-sm font-medium whitespace-nowrap ${
    isActive ? 'bg-slate-900 text-white' : 'text-slate-700 hover:bg-slate-200'
  }`;

/** Shell of the admin area: a section bar above the page. Loaded only when an admin opens /admin. */
export function AdminLayout() {
  return (
    <div>
      <nav aria-label="Admin" className="mb-6 overflow-x-auto rounded-lg bg-slate-100 p-1">
        <ul className="flex gap-1">
          {SECTIONS.map((section) => (
            <li key={section.to}>
              <NavLink to={section.to} end={section.end} className={tabClass}>
                {section.label}
              </NavLink>
            </li>
          ))}
        </ul>
      </nav>
      <Outlet />
    </div>
  );
}
