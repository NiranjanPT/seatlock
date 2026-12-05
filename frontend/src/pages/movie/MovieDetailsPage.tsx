import { useQuery } from '@tanstack/react-query';
import axios from 'axios';
import { Link, useParams, useSearchParams } from 'react-router';
import { catalogKeys, catalogStaleTime, getMovie, getMovieFilters, getShowtimes } from '../../api/catalogApi';
import { FilterSelect } from '../../components/FilterSelect';
import { Poster } from '../../components/Poster';
import { QueryError } from '../../components/QueryError';
import { Button, EmptyState, Skeleton } from '../../components/ui';
import { isIsoDate, nextDays, todayInCinema } from '../../lib/cinemaTime';
import {
  formatDayLabel,
  formatDuration,
  formatPrice,
  formatReleaseDate,
  formatShowTime,
  lowestPrice,
} from '../../lib/format';
import { isUuid } from '../../lib/ids';
import { useNow } from '../../lib/useNow';
import { NotFoundPage } from '../NotFoundPage';
import { groupShowtimes } from './showtimes';

/** How many days the date strip offers, today included. */
const DAYS_AHEAD = 7;

function isNotFound(error: unknown) {
  return axios.isAxiosError(error) && error.response?.status === 404;
}

function MovieNotFound() {
  return <NotFoundPage title="Movie not found" message="This movie does not exist or is no longer listed." />;
}

/** `/movies/:movieId?date=YYYY-MM-DD&city=…`: the movie and its showtimes on one day. */
export function MovieDetailsPage() {
  const { movieId } = useParams();
  // A malformed id cannot exist: no request (the API would answer 400, not 404)
  if (!isUuid(movieId)) return <MovieNotFound />;
  return <MovieDetails movieId={movieId} />;
}

function MovieDetails({ movieId }: { movieId: string }) {
  const [searchParams, setSearchParams] = useSearchParams();
  const now = useNow();
  // Dates are the cinemas' (IST) dates, whatever the browser's zone; the URL's date counts only within the strip
  const days = nextDays(todayInCinema(new Date(now)), DAYS_AHEAD);
  const requestedDate = searchParams.get('date');
  const date = isIsoDate(requestedDate) && days.includes(requestedDate) ? requestedDate : days[0]!;
  const city = (searchParams.get('city') ?? '').trim();

  const movie = useQuery({
    queryKey: catalogKeys.movie(movieId),
    queryFn: () => getMovie(movieId),
    staleTime: catalogStaleTime.movie,
  });
  const filterOptions = useQuery({
    queryKey: catalogKeys.filters(),
    queryFn: getMovieFilters,
    staleTime: catalogStaleTime.filters,
  });

  const setParam = (key: 'date' | 'city', value: string) => {
    const next = new URLSearchParams(searchParams);
    if (value) next.set(key, value);
    else next.delete(key);
    // flushSync: the date buttons and city select are driven by the URL (see MoviesPage)
    setSearchParams(next, { preventScrollReset: true, flushSync: true });
  };

  if (movie.isError && isNotFound(movie.error)) return <MovieNotFound />;

  return (
    <article>
      <Link to="/" className="text-brand-700 mb-4 inline-block text-sm font-semibold hover:underline">
        ← All movies
      </Link>

      {movie.isPending && <MovieInfoSkeleton />}
      {movie.isError && <QueryError error={movie.error} onRetry={() => void movie.refetch()} />}
      {movie.data && (
        <div className="grid gap-6 sm:grid-cols-[200px_1fr] md:grid-cols-[240px_1fr]">
          <Poster
            url={movie.data.posterUrl}
            title={movie.data.title}
            eager
            className="rounded-xl shadow-sm"
          />
          <div>
            <h1 className="text-2xl font-bold tracking-tight sm:text-3xl">{movie.data.title}</h1>
            <p className="mt-2 flex flex-wrap items-center gap-x-2 gap-y-1 text-sm text-slate-600">
              <span>{movie.data.language}</span>
              <span aria-hidden="true">·</span>
              <span>{formatDuration(movie.data.durationMinutes)}</span>
              {movie.data.rating && (
                <span className="rounded border border-slate-300 px-1.5 py-0.5 text-xs font-semibold text-slate-700">
                  <span className="sr-only">Rated </span>
                  {movie.data.rating}
                </span>
              )}
            </p>
            {movie.data.genres.length > 0 && (
              <ul aria-label="Genres" className="mt-3 flex flex-wrap gap-2">
                {movie.data.genres.map((genre) => (
                  <li
                    key={genre}
                    className="bg-brand-50 text-brand-700 rounded-full px-3 py-1 text-xs font-semibold"
                  >
                    {genre}
                  </li>
                ))}
              </ul>
            )}
            {movie.data.releaseDate && (
              <p className="mt-3 text-sm text-slate-600">
                Released {formatReleaseDate(movie.data.releaseDate)}
              </p>
            )}
            {movie.data.description && (
              <p className="mt-4 max-w-prose text-slate-700">{movie.data.description}</p>
            )}
          </div>
        </div>
      )}

      <section aria-labelledby="showtimes-heading" className="mt-10">
        <h2 id="showtimes-heading" className="mb-4 text-xl font-bold tracking-tight">
          Showtimes
        </h2>
        <div className="mb-6 flex flex-col gap-4 lg:flex-row lg:items-end lg:justify-between">
          <DateStrip days={days} selected={date} onSelect={(day) => setParam('date', day)} />
          <div className="lg:w-56">
            <FilterSelect
              label="City"
              allLabel="All cities"
              value={city}
              options={filterOptions.data?.cities}
              onChange={(value) => setParam('city', value)}
            />
          </div>
        </div>
        <Showtimes
          movieId={movieId}
          date={date}
          city={city}
          now={now}
          onAllCities={() => setParam('city', '')}
        />
      </section>
    </article>
  );
}

function MovieInfoSkeleton() {
  return (
    <div
      aria-busy="true"
      aria-label="Loading movie"
      className="grid gap-6 sm:grid-cols-[200px_1fr] md:grid-cols-[240px_1fr]"
    >
      <div className="aspect-2/3 animate-pulse rounded-xl bg-slate-200" />
      <div className="space-y-3">
        <Skeleton className="h-8 w-2/3" />
        <Skeleton className="h-4 w-1/3" />
        <Skeleton className="h-4 w-1/2" />
        <Skeleton className="h-20 w-full" />
      </div>
    </div>
  );
}

/** Today and the next days as toggle buttons; the dates are IST calendar dates. */
function DateStrip({
  days,
  selected,
  onSelect,
}: {
  days: string[];
  selected: string;
  onSelect: (day: string) => void;
}) {
  return (
    <div role="group" aria-label="Show date" className="-mx-1 flex gap-2 overflow-x-auto px-1 pb-1">
      {days.map((day, index) => {
        const label = formatDayLabel(day); // "Mon 8 Dec"
        const [weekday, ...rest] = label.split(' ');
        const top = index === 0 ? 'Today' : index === 1 ? 'Tomorrow' : weekday;
        const pressed = day === selected;
        return (
          <button
            key={day}
            type="button"
            aria-pressed={pressed}
            aria-label={index < 2 ? `${top}, ${label}` : label}
            onClick={() => onSelect(day)}
            className={`min-w-20 shrink-0 rounded-lg border px-3 py-2 text-center text-sm transition-colors ${
              pressed
                ? 'border-brand-600 bg-brand-600 text-white'
                : 'hover:border-brand-600 border-slate-300 bg-white text-slate-900'
            }`}
          >
            <span className="block text-xs">{top}</span>
            <span className="block font-semibold">{rest.join(' ')}</span>
          </button>
        );
      })}
    </div>
  );
}

function Showtimes({
  movieId,
  date,
  city,
  now,
  onAllCities,
}: {
  movieId: string;
  date: string;
  city: string;
  now: number;
  onAllCities: () => void;
}) {
  const showtimes = useQuery({
    queryKey: catalogKeys.showtimes(movieId, date, city || undefined),
    queryFn: () => getShowtimes(movieId, date, city || undefined),
    staleTime: catalogStaleTime.showtimes,
  });

  if (showtimes.isPending) {
    return (
      <div aria-busy="true" aria-label="Loading showtimes" className="space-y-4">
        <Skeleton className="h-24 w-full" />
        <Skeleton className="h-24 w-full" />
      </div>
    );
  }
  if (showtimes.isError) {
    // The movie's own 404 already shows the not-found page
    if (isNotFound(showtimes.error)) return null;
    return <QueryError error={showtimes.error} onRetry={() => void showtimes.refetch()} />;
  }

  const theatres = groupShowtimes(showtimes.data, now);
  if (theatres.length === 0) {
    return (
      <EmptyState title={`No shows on ${formatDayLabel(date)}${city ? ` in ${city}` : ''}`} icon="🗓️">
        {city ? (
          <Button variant="secondary" className="mt-2" onClick={onAllCities}>
            Show all cities
          </Button>
        ) : (
          <p>Try another date.</p>
        )}
      </EmptyState>
    );
  }

  return (
    <ul className="space-y-4">
      {theatres.map(({ theatre, screens }) => (
        <li key={theatre.id}>
          <section
            aria-labelledby={`theatre-${theatre.id}`}
            className="rounded-xl border border-slate-200 bg-white p-4 shadow-sm sm:p-6"
          >
            <h3 id={`theatre-${theatre.id}`} className="font-semibold">
              {theatre.name}
            </h3>
            <p className="text-sm text-slate-600">
              {theatre.address}, {theatre.city}
            </p>
            {screens.map((screen) => (
              <div
                key={screen.screenId}
                role="group"
                aria-labelledby={`screen-${screen.screenId}`}
                className="mt-4"
              >
                <h4 id={`screen-${screen.screenId}`} className="mb-2 text-sm font-medium text-slate-700">
                  {screen.screenName}
                </h4>
                <ul className="flex flex-wrap gap-2">
                  {screen.shows.map((show) => {
                    const from = lowestPrice(show.prices);
                    return (
                      <li key={show.id}>
                        <Link
                          to={`/shows/${show.id}`}
                          className="hover:border-brand-600 hover:bg-brand-50 block rounded-lg border border-slate-300 px-4 py-2 text-center"
                        >
                          <span className="block font-semibold">{formatShowTime(show.startTime)}</span>{' '}
                          {from !== undefined && (
                            <span className="block text-xs text-slate-500">from {formatPrice(from)}</span>
                          )}
                        </Link>
                      </li>
                    );
                  })}
                </ul>
              </div>
            ))}
          </section>
        </li>
      ))}
    </ul>
  );
}
