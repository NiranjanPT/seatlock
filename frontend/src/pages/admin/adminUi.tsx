import type { ReactNode } from 'react';
import { Link } from 'react-router';

/** Small building blocks shared by the admin pages. */

export const linkStyle = 'text-brand-700 font-semibold underline underline-offset-2 hover:text-brand-600';

/** The page's h1, an optional "back" link above it and actions on the right. */
export function AdminPageHeader({
  title,
  back,
  actions,
  children,
}: {
  title: string;
  back?: { to: string; label: string };
  actions?: ReactNode;
  children?: ReactNode;
}) {
  return (
    <header className="mb-6">
      {back && (
        <Link to={back.to} className="text-sm text-slate-600 hover:text-slate-900">
          <span aria-hidden="true">← </span>
          {back.label}
        </Link>
      )}
      <div className="mt-1 flex flex-wrap items-center justify-between gap-3">
        <h1 className="text-2xl font-bold tracking-tight">{title}</h1>
        {actions && <div className="flex flex-wrap gap-2">{actions}</div>}
      </div>
      {children && <div className="mt-2 text-sm text-slate-600">{children}</div>}
    </header>
  );
}

/** A white panel; `title` becomes an h2 that labels the region. */
export function Card({
  title,
  children,
  className = '',
}: {
  title?: string;
  children: ReactNode;
  className?: string;
}) {
  return (
    <section
      aria-label={title}
      className={`rounded-xl border border-slate-200 bg-white p-4 shadow-sm sm:p-6 ${className}`}
    >
      {title && <h2 className="mb-4 font-semibold">{title}</h2>}
      {children}
    </section>
  );
}

/** A table that scrolls sideways on small screens instead of squeezing its columns. */
export function TableFrame({ caption, children }: { caption: string; children: ReactNode }) {
  return (
    <div className="overflow-x-auto rounded-xl border border-slate-200 bg-white shadow-sm">
      <table className="w-full min-w-[36rem] text-left text-sm">
        <caption className="sr-only">{caption}</caption>
        {children}
      </table>
    </div>
  );
}

export const th = 'border-b border-slate-200 bg-slate-50 px-4 py-2 font-semibold text-slate-700';
export const td = 'border-b border-slate-100 px-4 py-2 align-middle';

/** Why something cannot be changed (a business rule, not an error). */
export function LockNotice({ title, children }: { title: string; children: ReactNode }) {
  return (
    <div role="note" className="rounded-lg border border-amber-300 bg-amber-50 p-4 text-sm text-amber-900">
      <p className="font-semibold">
        <span aria-hidden="true">🔒 </span>
        {title}
      </p>
      <div className="mt-1">{children}</div>
    </div>
  );
}
