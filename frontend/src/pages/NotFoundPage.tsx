import { Link } from 'react-router';

export function NotFoundPage() {
  return (
    <section className="mx-auto max-w-lg py-16 text-center">
      <p className="text-brand-700 text-sm font-semibold">404</p>
      <h1 className="mt-2 text-3xl font-bold tracking-tight">Page not found</h1>
      <p className="mt-2 text-slate-600">The page you are looking for does not exist or has moved.</p>
      <Link
        to="/"
        className="bg-brand-600 hover:bg-brand-700 mt-6 inline-block rounded-md px-4 py-2 text-sm font-semibold text-white"
      >
        Back to movies
      </Link>
    </section>
  );
}
