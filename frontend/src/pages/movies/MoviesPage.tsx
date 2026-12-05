import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useId, useState, type FormEvent } from 'react';
import { Link, useSearchParams } from 'react-router';
import {
  catalogKeys,
  catalogStaleTime,
  getMovieFilters,
  searchMovies,
  type MovieSearchParams,
} from '../../api/catalogApi';
import { useAuthStore } from '../../auth/authStore';
import { QueryError } from '../../components/QueryError';
import { Button, EmptyState, PageHeading } from '../../components/ui';
import { useDebouncedCallback } from '../../lib/useDebouncedCallback';
import { MovieCard, MovieCardSkeleton } from './MovieCard';
import {
  hasActiveFilters,
  MAX_FILTER_LENGTH,
  NO_FILTERS,
  PAGE_SIZE,
  parseBrowseParams,
  toSearchParams,
  type BrowseState,
} from './browseParams';

const SEARCH_DEBOUNCE_MS = 300;

/** Home page: the movie grid with filters, search and pagination, all kept in the URL. */
export function MoviesPage() {
  const [searchParams, setSearchParams] = useSearchParams();
  const state = parseBrowseParams(searchParams);
  const filtersActive = hasActiveFilters(state);

  const apiParams: MovieSearchParams = {
    q: state.q || undefined,
    city: state.city || undefined,
    genre: state.genre || undefined,
    language: state.language || undefined,
    page: state.page - 1,
    size: PAGE_SIZE,
  };
  const movies = useQuery({
    queryKey: catalogKeys.movies(apiParams),
    queryFn: () => searchMovies(apiParams),
    staleTime: catalogStaleTime.movies,
    // Keep showing the previous page while the next one loads, instead of flashing skeletons
    placeholderData: keepPreviousData,
  });
  const filterOptions = useQuery({
    queryKey: catalogKeys.filters(),
    queryFn: getMovieFilters,
    staleTime: catalogStaleTime.filters,
  });

  /**
   * A filter change starts again at page 1. Selects and Reset push a history entry (Back undoes them); typed search
   * replaces the current one, so a search does not leave one entry per pause in typing. No scroll jump either way.
   */
  const update = (changes: Partial<BrowseState>, replace = false) => {
    setSearchParams(toSearchParams({ ...state, page: 1, ...changes }), { replace, preventScrollReset: true });
  };
  const [searchSoon, cancelSearch] = useDebouncedCallback((q: string) => {
    if (q.trim() !== state.q) update({ q }, true);
  }, SEARCH_DEBOUNCE_MS);

  const reset = () => {
    cancelSearch();
    update(NO_FILTERS);
  };

  const data = movies.data;
  return (
    <section>
      <PageHeading>Now showing</PageHeading>

      <form
        role="search"
        aria-label="Filter movies"
        onSubmit={(event: FormEvent) => event.preventDefault()}
        className="mb-6 grid gap-3 sm:grid-cols-2 lg:grid-cols-[2fr_1fr_1fr_1fr_auto] lg:items-end"
      >
        <SearchBox
          value={state.q}
          onType={searchSoon}
          onSubmit={(q) => {
            cancelSearch();
            if (q.trim() !== state.q) update({ q });
          }}
        />
        <FilterSelect
          label="City"
          allLabel="All cities"
          value={state.city}
          options={filterOptions.data?.cities}
          onChange={(city) => update({ city })}
        />
        <FilterSelect
          label="Genre"
          allLabel="All genres"
          value={state.genre}
          options={filterOptions.data?.genres}
          onChange={(genre) => update({ genre })}
        />
        <FilterSelect
          label="Language"
          allLabel="All languages"
          value={state.language}
          options={filterOptions.data?.languages}
          onChange={(language) => update({ language })}
        />
        <Button type="button" variant="ghost" onClick={reset} disabled={!filtersActive}>
          Reset filters
        </Button>
      </form>

      {movies.isPending && (
        <ul aria-busy="true" aria-label="Loading movies" className={GRID}>
          {Array.from({ length: 8 }, (_, i) => (
            <MovieCardSkeleton key={i} />
          ))}
        </ul>
      )}

      {movies.isError && !data && <QueryError error={movies.error} onRetry={() => void movies.refetch()} />}

      {data && data.totalElements === 0 && !filtersActive && <SystemEmpty />}

      {data && data.content.length === 0 && (filtersActive || data.totalElements > 0) && (
        <EmptyState title="No movies match these filters" icon="🔍">
          {data.totalElements > 0 ? (
            <p>
              This page is past the last one.{' '}
              <Link
                to={{ search: toSearchParams({ ...state, page: 1 }).toString() }}
                className="text-brand-700 font-semibold underline"
              >
                Go to page 1
              </Link>
            </p>
          ) : (
            <>
              <p>Try another city, genre or language, or a shorter search.</p>
              <Button variant="secondary" className="mt-4" onClick={reset}>
                Show all movies
              </Button>
            </>
          )}
        </EmptyState>
      )}

      {data && data.content.length > 0 && (
        <>
          <p aria-live="polite" className="mb-4 text-sm text-slate-600">
            {data.totalElements === 1 ? '1 movie' : `${data.totalElements} movies`}
          </p>
          <ul
            aria-label="Movies"
            aria-busy={movies.isPlaceholderData || undefined}
            className={`${GRID} transition-opacity ${movies.isPlaceholderData ? 'opacity-60' : ''}`}
          >
            {data.content.map((movie) => (
              <MovieCard key={movie.id} movie={movie} city={state.city} />
            ))}
          </ul>
          <Pagination state={state} totalPages={data.totalPages} />
        </>
      )}
    </section>
  );
}

const GRID = 'grid grid-cols-1 gap-6 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4';

/** The system starts empty (decision 10): a normal state with a way forward, not an error. */
function SystemEmpty() {
  const isAdmin = useAuthStore((s) => s.user?.role === 'ADMIN');
  return (
    <EmptyState title="No movies yet">
      {isAdmin ? (
        <p>
          Add a theatre, a screen, a movie and a show in the{' '}
          <Link to="/admin" className="text-brand-700 font-semibold underline">
            admin area
          </Link>{' '}
          to open bookings.
        </p>
      ) : (
        <p>Movies appear here as soon as they are scheduled. Check back soon.</p>
      )}
    </EmptyState>
  );
}

/**
 * The search box keeps what is typed in local state and reports it (debounced) upwards. When the URL changes from
 * outside (Back/Forward, Reset), the box follows: the "adjust state during render" pattern, which React recommends
 * over syncing in an effect (one render, no flash of the old text).
 */
function SearchBox({
  value,
  onType,
  onSubmit,
}: {
  value: string;
  onType: (q: string) => void;
  onSubmit: (q: string) => void;
}) {
  const [text, setText] = useState(value);
  const [lastValue, setLastValue] = useState(value);
  if (value !== lastValue) {
    setLastValue(value);
    setText(value);
  }
  const id = useId();
  return (
    <div className="flex flex-col gap-1">
      <label htmlFor={id} className="text-sm font-medium text-slate-700">
        Search
      </label>
      <input
        id={id}
        type="search"
        value={text}
        maxLength={MAX_FILTER_LENGTH}
        placeholder="Movie title"
        autoComplete="off"
        onChange={(event) => {
          setText(event.target.value);
          onType(event.target.value);
        }}
        onKeyDown={(event) => {
          if (event.key === 'Enter') onSubmit(text);
        }}
        className="focus:border-brand-600 rounded-md border border-slate-300 bg-white px-3 py-2 text-sm"
      />
    </div>
  );
}

function FilterSelect({
  label,
  allLabel,
  value,
  options = [],
  onChange,
}: {
  label: string;
  allLabel: string;
  value: string;
  options?: string[];
  onChange: (value: string) => void;
}) {
  const id = useId();
  // A shared link may carry a value in another case ("pune"), or one that no longer exists: show it anyway, so the
  // select never claims "All" while the list is filtered
  const match = options.find((option) => option.toLowerCase() === value.toLowerCase());
  const choices = value && !match ? [value, ...options] : options;
  return (
    <div className="flex flex-col gap-1">
      <label htmlFor={id} className="text-sm font-medium text-slate-700">
        {label}
      </label>
      <select
        id={id}
        value={match ?? value}
        onChange={(event) => onChange(event.target.value)}
        className="focus:border-brand-600 rounded-md border border-slate-300 bg-white px-3 py-2 text-sm"
      >
        <option value="">{allLabel}</option>
        {choices.map((option) => (
          <option key={option} value={option}>
            {option}
          </option>
        ))}
      </select>
    </div>
  );
}

/** Links, not buttons: every page has its own URL (shareable, Back works), and the browser scrolls to the top. */
function Pagination({ state, totalPages }: { state: BrowseState; totalPages: number }) {
  if (totalPages <= 1) return null;
  const pageLink = (page: number) => ({ search: toSearchParams({ ...state, page }).toString() });
  const linkClass =
    'rounded-md border border-slate-300 bg-white px-4 py-2 text-sm font-semibold text-slate-900 hover:bg-slate-50';
  const disabledClass = 'rounded-md border border-slate-200 px-4 py-2 text-sm font-semibold text-slate-400';
  return (
    <nav aria-label="Pagination" className="mt-8 flex items-center justify-between gap-4">
      {state.page > 1 ? (
        <Link to={pageLink(state.page - 1)} className={linkClass}>
          Previous
        </Link>
      ) : (
        <span aria-disabled="true" className={disabledClass}>
          Previous
        </span>
      )}
      <p className="text-sm text-slate-600">
        Page {state.page} of {totalPages}
      </p>
      {state.page < totalPages ? (
        <Link to={pageLink(state.page + 1)} className={linkClass}>
          Next
        </Link>
      ) : (
        <span aria-disabled="true" className={disabledClass}>
          Next
        </span>
      )}
    </nav>
  );
}
