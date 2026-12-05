import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { Link, useSearchParams } from 'react-router';
import { adminKeys, listAdminShows, listTheatres, type AdminShowsParams } from '../../../api/adminApi';
import { catalogKeys, searchMovies } from '../../../api/catalogApi';
import { QueryError } from '../../../components/QueryError';
import { Button, EmptyState, Skeleton } from '../../../components/ui';
import { isIsoDate, todayInCinema } from '../../../lib/cinemaTime';
import { formatPrice, formatShowDateTime, formatShowTime } from '../../../lib/format';
import { isUuid } from '../../../lib/ids';
import { useServerNow } from '../../../lib/useServerTime';
import { CATEGORY_LABEL, CATEGORY_ORDER } from '../../show/seatLabels';
import { AdminPageHeader, TableFrame, linkStyle, td, th } from '../adminUi';

const PAGE_SIZE = 20;
const MOVIE_FILTER_OPTIONS = 50;

const buttonLink =
  'bg-brand-600 hover:bg-brand-700 inline-flex items-center rounded-md px-4 py-2 text-sm font-semibold text-white';
const input = 'mt-1 block w-full rounded-md border border-slate-300 bg-white px-3 py-2 text-sm';

/**
 * Filters live in the URL. `from` defaults to today (IST) when absent; an empty `from=` means "every date", which is
 * how past shows are listed.
 */
function filtersFrom(params: URLSearchParams, today: string) {
  const from = params.get('from');
  const to = params.get('to') ?? '';
  const theatreId = params.get('theatreId') ?? '';
  const movieId = params.get('movieId') ?? '';
  const page = Number(params.get('page') ?? '1');
  return {
    from: from === null ? today : isIsoDate(from) ? from : '',
    to: isIsoDate(to) ? to : '',
    theatreId: isUuid(theatreId) ? theatreId : '',
    movieId: isUuid(movieId) ? movieId : '',
    page: Number.isInteger(page) && page >= 1 ? page : 1,
  };
}

/** `/admin/shows`: every show, past ones included, by date range (IST), theatre and movie. */
export function ShowsAdminPage() {
  const now = useServerNow(30_000);
  const today = todayInCinema(new Date(now));
  const [params, setParams] = useSearchParams();
  const filters = filtersFrom(params, today);

  const query: AdminShowsParams = {
    from: filters.from || undefined,
    to: filters.to || undefined,
    theatreId: filters.theatreId || undefined,
    movieId: filters.movieId || undefined,
    page: filters.page - 1,
    size: PAGE_SIZE,
  };
  const shows = useQuery({
    queryKey: adminKeys.shows(query),
    queryFn: () => listAdminShows(query),
    placeholderData: keepPreviousData,
  });
  const theatres = useQuery({ queryKey: adminKeys.theatres(), queryFn: listTheatres });
  const movieOptions = { page: 0, size: MOVIE_FILTER_OPTIONS };
  const movies = useQuery({
    queryKey: catalogKeys.movies(movieOptions),
    queryFn: () => searchMovies(movieOptions),
  });

  const setFilter = (name: string, value: string) => {
    const next = new URLSearchParams(params);
    next.set(name, value); // keep an empty `from=`: it means "every date", not "today"
    if (value === '' && name !== 'from') next.delete(name);
    next.delete('page');
    setParams(next, { replace: true });
  };
  const goTo = (page: number) => {
    const next = new URLSearchParams(params);
    if (page > 1) next.set('page', String(page));
    else next.delete('page');
    setParams(next);
  };

  const data = shows.data;
  return (
    <section>
      <AdminPageHeader
        title="Shows"
        actions={
          <Link to="/admin/shows/new" className={buttonLink}>
            Schedule a show
          </Link>
        }
      >
        Times are the cinemas&apos; time (IST). Clear “From” to include past shows.
      </AdminPageHeader>

      <form
        aria-label="Filter shows"
        className="mb-4 grid gap-3 sm:grid-cols-4"
        onSubmit={(e) => e.preventDefault()}
      >
        <div>
          <label htmlFor="shows-from" className="block text-sm font-medium text-slate-700">
            From
          </label>
          <input
            id="shows-from"
            type="date"
            value={filters.from}
            onChange={(e) => setFilter('from', e.target.value)}
            className={input}
          />
        </div>
        <div>
          <label htmlFor="shows-to" className="block text-sm font-medium text-slate-700">
            To
          </label>
          <input
            id="shows-to"
            type="date"
            value={filters.to}
            min={filters.from || undefined}
            onChange={(e) => setFilter('to', e.target.value)}
            className={input}
          />
        </div>
        <div>
          <label htmlFor="shows-theatre" className="block text-sm font-medium text-slate-700">
            Theatre
          </label>
          <select
            id="shows-theatre"
            value={filters.theatreId}
            onChange={(e) => setFilter('theatreId', e.target.value)}
            className={input}
          >
            <option value="">All theatres</option>
            {theatres.data?.map((t) => (
              <option key={t.id} value={t.id}>
                {t.name} ({t.city})
              </option>
            ))}
          </select>
        </div>
        <div>
          <label htmlFor="shows-movie" className="block text-sm font-medium text-slate-700">
            Movie
          </label>
          <select
            id="shows-movie"
            value={filters.movieId}
            onChange={(e) => setFilter('movieId', e.target.value)}
            className={input}
          >
            <option value="">All movies</option>
            {movies.data?.content.map((m) => (
              <option key={m.id} value={m.id}>
                {m.title}
              </option>
            ))}
          </select>
        </div>
      </form>

      {shows.isPending && (
        <div aria-busy="true" aria-label="Loading shows" className="space-y-2">
          <Skeleton className="h-12" />
          <Skeleton className="h-12" />
        </div>
      )}
      {shows.isError && <QueryError error={shows.error} onRetry={() => void shows.refetch()} />}
      {data?.totalElements === 0 && (
        <EmptyState title="No shows match these filters" icon="🗓️">
          <p>
            <Link to="/admin/shows/new" className={linkStyle}>
              Schedule a show
            </Link>{' '}
            or widen the dates.
          </p>
        </EmptyState>
      )}
      {data && data.content.length > 0 && (
        <>
          <TableFrame caption="Shows">
            <thead>
              <tr>
                <th scope="col" className={th}>
                  Starts (IST)
                </th>
                <th scope="col" className={th}>
                  Movie
                </th>
                <th scope="col" className={th}>
                  Theatre · screen
                </th>
                <th scope="col" className={th}>
                  Prices
                </th>
                <th scope="col" className={th}>
                  Status
                </th>
              </tr>
            </thead>
            <tbody>
              {data.content.map((show) => {
                const started = Date.parse(show.startTime) <= now;
                return (
                  <tr key={show.id}>
                    <th scope="row" className={`${td} font-medium whitespace-nowrap`}>
                      <Link
                        to={`/admin/shows/${show.id}`}
                        className={linkStyle}
                        aria-label={`${show.movieTitle}, ${formatShowDateTime(show.startTime)}, ${show.screenName}`}
                      >
                        {formatShowDateTime(show.startTime)}
                      </Link>
                      <span className="block text-xs font-normal text-slate-500">
                        until {formatShowTime(show.endTime)}
                      </span>
                    </th>
                    <td className={td}>{show.movieTitle}</td>
                    <td className={td}>
                      {show.theatreName} · {show.screenName}
                      <span className="block text-xs text-slate-500">{show.city}</span>
                    </td>
                    <td className={`${td} text-xs`}>
                      {CATEGORY_ORDER.filter((c) => show.prices[c] !== undefined).map((c) => (
                        <span key={c} className="block whitespace-nowrap">
                          {CATEGORY_LABEL[c]} {formatPrice(show.prices[c]!)}
                        </span>
                      ))}
                    </td>
                    <td className={td}>
                      <span
                        className={`rounded-full px-2 py-0.5 text-xs font-semibold ${
                          started ? 'bg-slate-200 text-slate-700' : 'bg-emerald-100 text-emerald-800'
                        }`}
                      >
                        {started ? 'Started' : 'Upcoming'}
                      </span>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </TableFrame>
          {data.totalPages > 1 && (
            <nav aria-label="Pages" className="mt-4 flex items-center gap-3 text-sm">
              <Button variant="secondary" disabled={filters.page <= 1} onClick={() => goTo(filters.page - 1)}>
                Previous
              </Button>
              <span>
                Page {filters.page} of {data.totalPages}
              </span>
              <Button
                variant="secondary"
                disabled={filters.page >= data.totalPages}
                onClick={() => goTo(filters.page + 1)}
              >
                Next
              </Button>
            </nav>
          )}
        </>
      )}
    </section>
  );
}
