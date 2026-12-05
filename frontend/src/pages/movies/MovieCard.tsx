import { Link } from 'react-router';
import type { MovieSummary } from '../../api/catalogApi';
import { Poster } from '../../components/Poster';
import { formatDuration } from '../../lib/format';

/**
 * One movie in the grid. The title is the only link: screen readers hear one short link per card instead of the whole
 * card's text, and its `::after` overlay stretches the click target over the card.
 */
export function MovieCard({ movie, city }: { movie: MovieSummary; city: string }) {
  const href = `/movies/${movie.id}${city ? `?${new URLSearchParams({ city }).toString()}` : ''}`;
  return (
    <li className="group has-focus-visible:ring-brand-600 relative flex flex-col overflow-hidden rounded-xl border border-slate-200 bg-white shadow-sm transition-shadow hover:shadow-md has-focus-visible:ring-2">
      <Poster url={movie.posterUrl} title={movie.title} />
      <div className="flex flex-1 flex-col gap-1 p-4">
        <h2 className="leading-snug font-semibold">
          <Link
            to={href}
            className="group-hover:text-brand-700 after:absolute after:inset-0 focus-visible:outline-none"
          >
            {movie.title}
          </Link>
        </h2>
        {movie.genres.length > 0 && <p className="text-sm text-slate-600">{movie.genres.join(', ')}</p>}
        <p className="mt-auto flex flex-wrap items-center gap-x-2 gap-y-1 pt-2 text-xs text-slate-500">
          <span>{movie.language}</span>
          <span aria-hidden="true">·</span>
          <span>{formatDuration(movie.durationMinutes)}</span>
          {movie.rating && (
            <span className="rounded border border-slate-300 px-1.5 py-0.5 font-semibold text-slate-700">
              <span className="sr-only">Rated </span>
              {movie.rating}
            </span>
          )}
        </p>
      </div>
    </li>
  );
}

export function MovieCardSkeleton() {
  return (
    <li aria-hidden="true" className="overflow-hidden rounded-xl border border-slate-200 bg-white shadow-sm">
      <div className="aspect-2/3 animate-pulse bg-slate-200" />
      <div className="space-y-2 p-4">
        <div className="h-5 w-3/4 animate-pulse rounded bg-slate-200" />
        <div className="h-4 w-1/2 animate-pulse rounded bg-slate-200" />
        <div className="h-3 w-1/3 animate-pulse rounded bg-slate-200" />
      </div>
    </li>
  );
}
