import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useSearchParams } from 'react-router';
import { catalogKeys, searchMovies, type MovieSummary } from '../../../api/catalogApi';
import { Poster } from '../../../components/Poster';
import { QueryError } from '../../../components/QueryError';
import { Button, EmptyState, Skeleton } from '../../../components/ui';
import { formatDuration, formatReleaseDate } from '../../../lib/format';
import { useDebouncedCallback } from '../../../lib/useDebouncedCallback';
import { AdminPageHeader, TableFrame, linkStyle, td, th } from '../adminUi';
import { DeleteMovieDialog } from './DeleteMovieDialog';

const PAGE_SIZE = 20;

const buttonLink =
  'bg-brand-600 hover:bg-brand-700 inline-flex items-center rounded-md px-4 py-2 text-sm font-semibold text-white';

/** `?page=` is 1-based in the URL (what people read), 0-based for the API. */
function pageFrom(params: URLSearchParams): number {
  const page = Number(params.get('page') ?? '1');
  return Number.isInteger(page) && page >= 1 && page <= 10_000 ? page : 1;
}

/**
 * `/admin/movies`: every movie (catalog's search without city or date lists movies with or without shows), with a
 * title search in the URL (`?q=&page=`).
 */
export function MoviesAdminPage() {
  const [params, setParams] = useSearchParams();
  const q = (params.get('q') ?? '').slice(0, 100);
  const page = pageFrom(params);
  const [text, setText] = useState(q);
  const [shownQ, setShownQ] = useState(q);
  if (q !== shownQ) {
    // Back/Forward changed the URL: the box follows
    setShownQ(q);
    setText(q);
  }
  const [toDelete, setToDelete] = useState<MovieSummary | null>(null);

  const query = { q: q || undefined, page: page - 1, size: PAGE_SIZE };
  const movies = useQuery({
    queryKey: catalogKeys.movies(query),
    queryFn: () => searchMovies(query),
    placeholderData: keepPreviousData,
  });

  const [search] = useDebouncedCallback((term: string) => {
    const next = new URLSearchParams();
    if (term.trim()) next.set('q', term.trim());
    setParams(next, { replace: true });
  });

  const goTo = (target: number) => {
    const next = new URLSearchParams(params);
    if (target > 1) next.set('page', String(target));
    else next.delete('page');
    setParams(next);
  };

  const data = movies.data;
  return (
    <section>
      <AdminPageHeader
        title="Movies"
        actions={
          <Link to="/admin/movies/new" className={buttonLink}>
            Add a movie
          </Link>
        }
      />
      <div className="mb-4 max-w-sm">
        <label htmlFor="movie-search" className="block text-sm font-medium text-slate-700">
          Search by title
        </label>
        <input
          id="movie-search"
          type="search"
          value={text}
          maxLength={100}
          onChange={(e) => {
            setText(e.target.value);
            search(e.target.value);
          }}
          className="mt-1 block w-full rounded-md border border-slate-300 px-3 py-2 text-sm"
        />
      </div>

      {movies.isPending && (
        <div aria-busy="true" aria-label="Loading movies" className="space-y-2">
          <Skeleton className="h-14" />
          <Skeleton className="h-14" />
        </div>
      )}
      {movies.isError && <QueryError error={movies.error} onRetry={() => void movies.refetch()} />}
      {data?.totalElements === 0 &&
        (q ? (
          <EmptyState title={`No movies match “${q}”`} icon="🔎" />
        ) : (
          <EmptyState title="No movies yet">
            <p>
              <Link to="/admin/movies/new" className={linkStyle}>
                Add the first movie
              </Link>{' '}
              and upload its poster.
            </p>
          </EmptyState>
        ))}
      {data && data.content.length > 0 && (
        <>
          <TableFrame caption="Movies">
            <thead>
              <tr>
                <th scope="col" className={th}>
                  <span className="sr-only">Poster</span>
                </th>
                <th scope="col" className={th}>
                  Title
                </th>
                <th scope="col" className={th}>
                  Language
                </th>
                <th scope="col" className={th}>
                  Duration
                </th>
                <th scope="col" className={th}>
                  Released
                </th>
                <th scope="col" className={th}>
                  <span className="sr-only">Actions</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {data.content.map((movie) => (
                <tr key={movie.id}>
                  <td className={`${td} w-14`}>
                    <Poster url={movie.posterUrl} title={movie.title} className="w-10 rounded" />
                  </td>
                  <th scope="row" className={`${td} font-medium`}>
                    <Link to={`/admin/movies/${movie.id}`} className={linkStyle}>
                      {movie.title}
                    </Link>
                    {!movie.posterUrl && (
                      <span className="ml-2 text-xs font-normal text-amber-700">No poster</span>
                    )}
                  </th>
                  <td className={td}>{movie.language}</td>
                  <td className={`${td} tabular-nums`}>{formatDuration(movie.durationMinutes)}</td>
                  <td className={td}>{movie.releaseDate ? formatReleaseDate(movie.releaseDate) : '—'}</td>
                  <td className={`${td} text-right`}>
                    <Button
                      variant="ghost"
                      className="text-red-700"
                      aria-label={`Delete ${movie.title}`}
                      onClick={() => setToDelete(movie)}
                    >
                      Delete
                    </Button>
                  </td>
                </tr>
              ))}
            </tbody>
          </TableFrame>
          {data.totalPages > 1 && (
            <nav aria-label="Pages" className="mt-4 flex items-center gap-3 text-sm">
              <Button variant="secondary" disabled={page <= 1} onClick={() => goTo(page - 1)}>
                Previous
              </Button>
              <span>
                Page {page} of {data.totalPages}
              </span>
              <Button variant="secondary" disabled={page >= data.totalPages} onClick={() => goTo(page + 1)}>
                Next
              </Button>
            </nav>
          )}
        </>
      )}
      {toDelete && <DeleteMovieDialog movie={toDelete} onClose={() => setToDelete(null)} />}
    </section>
  );
}
