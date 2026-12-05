import { zodResolver } from '@hookform/resolvers/zod';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import {
  useCallback,
  useEffect,
  useId,
  useMemo,
  useRef,
  useState,
  type ReactNode,
  type SelectHTMLAttributes,
} from 'react';
import {
  useForm,
  useWatch,
  type FieldError,
  type Resolver,
  type UseFormRegisterReturn,
} from 'react-hook-form';
import { Link } from 'react-router';
import { adminKeys, getLayout, getTheatre, listTheatres, type ShowInput } from '../../../api/adminApi';
import { searchMovies, type SeatCategory } from '../../../api/catalogApi';
import { ProblemType, toProblem } from '../../../api/problem';
import { FormField } from '../../../components/FormField';
import { applyFieldErrors } from '../../../components/forms';
import { toast } from '../../../components/toastStore';
import { Button } from '../../../components/ui';
import { formatDuration, formatShowTime } from '../../../lib/format';
import { useDebouncedCallback } from '../../../lib/useDebouncedCallback';
import { serverNow } from '../../../lib/serverClock';
import { cinemaLocalToInstant, isTime } from '../../../lib/zonedTime';
import { isIsoDate } from '../../../lib/cinemaTime';
import { CATEGORY_LABEL, CATEGORY_ORDER } from '../../show/seatLabels';
import { linkStyle } from '../adminUi';
import { overlapMessage, showSchema, toShowInput, type ShowValues } from './showSchema';

/** How many movies the picker loads per search; a title search narrows a longer list. */
const MOVIE_OPTIONS = 50;

function SelectField({
  label,
  registration,
  error,
  children,
  ...props
}: {
  label: string;
  registration: UseFormRegisterReturn;
  error?: FieldError;
  children: ReactNode;
} & Omit<SelectHTMLAttributes<HTMLSelectElement>, 'id'>) {
  const id = useId();
  return (
    <div>
      <label htmlFor={id} className="block text-sm font-medium text-slate-700">
        {label}
      </label>
      <select
        id={id}
        {...props}
        {...registration}
        aria-invalid={error ? true : undefined}
        aria-describedby={error ? `${id}-error` : undefined}
        className={`mt-1 block w-full rounded-md border bg-white px-3 py-2 text-sm shadow-sm disabled:bg-slate-100 ${
          error ? 'border-red-500' : 'border-slate-300'
        }`}
      >
        {children}
      </select>
      {error?.message && (
        <p id={`${id}-error`} className="mt-1 text-sm text-red-700">
          {error.message}
        </p>
      )}
    </div>
  );
}

/** A show that already exists: its movie and screen are fixed (catalog 409 show-locked). */
export interface FixedShow {
  movie: { id: string; title: string; durationMinutes: number };
  theatre: { id: string; name: string };
  screen: { id: string; name: string };
  categories: SeatCategory[];
}

/**
 * Schedule a show (no `fixed`: pick movie, theatre, screen) or change one (`fixed`: only time and prices). Date and
 * time are entered in IST and sent as a UTC instant; the price fields are exactly the categories of the screen's
 * layout. `readOnly` (a started show) disables everything.
 */
export function ShowForm({
  fixed,
  initial,
  readOnly = false,
  submitLabel,
  onSave,
}: {
  fixed?: FixedShow;
  initial: ShowValues;
  readOnly?: boolean;
  submitLabel: string;
  onSave: (input: ShowInput) => Promise<unknown>;
}) {
  const [movieSearch, setMovieSearch] = useState('');
  const [searchMoviesLater] = useDebouncedCallback(setMovieSearch);

  // ---- choices (create only)
  const movieQuery = { q: movieSearch || undefined, page: 0, size: MOVIE_OPTIONS };
  const movies = useQuery({
    queryKey: adminKeys.movieOptions(movieSearch),
    queryFn: () => searchMovies(movieQuery),
    enabled: !fixed,
    placeholderData: keepPreviousData,
  });
  const theatres = useQuery({ queryKey: adminKeys.theatres(), queryFn: listTheatres, enabled: !fixed });

  // The schema depends on the chosen screen's layout (which prices to ask for) and on "now" (start in the future),
  // both only known after the form exists: the resolver builds it when it validates, from the latest categories
  const categoriesRef = useRef<SeatCategory[]>(fixed?.categories ?? []);
  const resolver = useCallback<Resolver<ShowValues>>(
    (values, context, options) =>
      zodResolver(showSchema(categoriesRef.current, serverNow()))(values, context, options),
    [],
  );
  const {
    register,
    handleSubmit,
    setError,
    setValue,
    control,
    formState: { errors, isSubmitting },
  } = useForm<ShowValues>({ resolver, defaultValues: initial });

  const [movieId, theatreId, screenId, date, time] = useWatch({
    control,
    name: ['movieId', 'theatreId', 'screenId', 'date', 'time'],
  });
  const theatre = useQuery({
    queryKey: adminKeys.theatre(theatreId),
    queryFn: () => getTheatre(theatreId),
    enabled: !fixed && theatreId !== '',
  });
  const layout = useQuery({
    queryKey: adminKeys.layout(theatreId, screenId),
    queryFn: () => getLayout(theatreId, screenId),
    enabled: !fixed && theatreId !== '' && screenId !== '',
  });

  // The chosen screen's categories decide which prices the form asks for
  const categories = useMemo(() => {
    if (fixed) return fixed.categories;
    const present = new Set(layout.data?.seats.map((seat) => seat.category));
    return CATEGORY_ORDER.filter((category) => present.has(category));
  }, [fixed, layout.data]);
  useEffect(() => {
    categoriesRef.current = categories;
  }, [categories]);

  const movie = fixed?.movie ?? movies.data?.content.find((m) => m.id === movieId);
  const screenName =
    fixed?.screen.name ?? theatre.data?.screens.find((s) => s.id === screenId)?.name ?? 'This screen';
  const noLayout = !fixed && screenId !== '' && layout.data === null;

  const schedule =
    isIsoDate(date) && isTime(time)
      ? (() => {
          const start = cinemaLocalToInstant(date, time);
          const end = movie
            ? new Date(Date.parse(start) + movie.durationMinutes * 60_000).toISOString()
            : null;
          return { start, end };
        })()
      : null;

  const onSubmit = async (values: ShowValues) => {
    try {
      await onSave(toShowInput(values, categories));
    } catch (error) {
      const problem = toProblem(error);
      if (problem.type === ProblemType.showOverlap) {
        setError('root', { message: overlapMessage(screenName, problem.conflictingShow) });
      } else if (problem.type === ProblemType.showStarted) {
        setError('root', { message: 'This show has started, so it can no longer be changed or deleted.' });
      } else if (
        problem.type === ProblemType.missingPrices ||
        problem.type === ProblemType.screenWithoutLayout ||
        problem.type === ProblemType.showLocked
      ) {
        setError('root', { message: problem.detail });
      } else {
        // The API's startTime is the form's date + time: show it on the time field
        const startError = problem.errors?.startTime;
        if (startError) setError('time', { type: 'server', message: startError });
        const fields = ['movieId', 'screenId', ...categories.map((c) => `prices.${c}` as const)] as const;
        if (!applyFieldErrors(problem, setError, fields) && !startError) toast.problem(problem);
      }
    }
  };

  return (
    <form noValidate onSubmit={(e) => void handleSubmit(onSubmit)(e)} className="space-y-5">
      {errors.root?.message && (
        <div role="alert" className="rounded-md border border-red-200 bg-red-50 p-3 text-sm text-red-800">
          {errors.root.message}
        </div>
      )}

      {fixed ? (
        <dl className="grid gap-3 rounded-lg bg-slate-50 p-4 text-sm sm:grid-cols-3">
          <div>
            <dt className="text-xs text-slate-600">Movie</dt>
            <dd className="font-medium">{fixed.movie.title}</dd>
          </div>
          <div>
            <dt className="text-xs text-slate-600">Theatre</dt>
            <dd className="font-medium">{fixed.theatre.name}</dd>
          </div>
          <div>
            <dt className="text-xs text-slate-600">Screen</dt>
            <dd className="font-medium">{fixed.screen.name}</dd>
          </div>
          <p className="text-xs text-slate-600 sm:col-span-3">
            A show keeps its movie and screen: booking keys its seats and tickets to them. To change either,
            delete this show and schedule a new one.
          </p>
        </dl>
      ) : (
        <>
          <div className="grid gap-4 sm:grid-cols-2">
            <div>
              <label htmlFor="show-movie-search" className="block text-sm font-medium text-slate-700">
                Find a movie
              </label>
              <input
                id="show-movie-search"
                type="search"
                maxLength={100}
                placeholder="Type part of the title"
                onChange={(e) => searchMoviesLater(e.target.value.trim())}
                className="mt-1 block w-full rounded-md border border-slate-300 px-3 py-2 text-sm"
              />
            </div>
            <SelectField label="Movie" registration={register('movieId')} error={errors.movieId}>
              <option value="">Choose a movie</option>
              {movies.data?.content.map((m) => (
                <option key={m.id} value={m.id}>
                  {m.title} ({formatDuration(m.durationMinutes)})
                </option>
              ))}
            </SelectField>
          </div>
          {movies.data?.totalElements === 0 && !movieSearch && (
            <p className="text-sm text-slate-600">
              No movies yet.{' '}
              <Link to="/admin/movies/new" className={linkStyle}>
                Add a movie
              </Link>{' '}
              first.
            </p>
          )}
          <div className="grid gap-4 sm:grid-cols-2">
            <SelectField
              label="Theatre"
              registration={register('theatreId', { onChange: () => setValue('screenId', '') })}
              error={errors.theatreId}
            >
              <option value="">Choose a theatre</option>
              {theatres.data?.map((t) => (
                <option key={t.id} value={t.id}>
                  {t.name} ({t.city})
                </option>
              ))}
            </SelectField>
            <SelectField
              label="Screen"
              registration={register('screenId')}
              error={errors.screenId}
              disabled={theatreId === ''}
            >
              <option value="">{theatreId === '' ? 'Choose a theatre first' : 'Choose a screen'}</option>
              {theatre.data?.screens.map((s) => (
                <option key={s.id} value={s.id}>
                  {s.name}
                </option>
              ))}
            </SelectField>
          </div>
          {noLayout && (
            <p role="status" className="rounded-md bg-amber-50 p-3 text-sm text-amber-900">
              {screenName} has no seat layout yet, so no show can be scheduled on it.{' '}
              <Link to={`/admin/theatres/${theatreId}/screens/${screenId}/layout`} className={linkStyle}>
                Build its seat layout
              </Link>
            </p>
          )}
        </>
      )}

      <fieldset disabled={readOnly} className="space-y-4">
        <legend className="text-sm font-semibold">When (IST, the cinema&apos;s time)</legend>
        <div className="grid gap-4 sm:grid-cols-2">
          <FormField label="Date" type="date" registration={register('date')} error={errors.date} />
          <FormField label="Start time" type="time" registration={register('time')} error={errors.time} />
        </div>
        {schedule && (
          <p aria-live="polite" className="text-sm text-slate-600">
            {schedule.end
              ? `Ends at ${formatShowTime(schedule.end)} (IST), ${formatDuration(movie!.durationMinutes)}. `
              : ''}
            Sent to the server as <code className="font-mono">{schedule.start}</code> (UTC).
          </p>
        )}
      </fieldset>

      <fieldset disabled={readOnly} className="space-y-3">
        <legend className="text-sm font-semibold">Prices (₹ per seat)</legend>
        {categories.length === 0 ? (
          <p className="text-sm text-slate-600">
            {fixed ? 'This screen has no seats.' : 'Choose a screen with a seat layout to set its prices.'}
          </p>
        ) : (
          <div className="grid gap-4 sm:grid-cols-3">
            {categories.map((category) => (
              <FormField
                key={category}
                label={CATEGORY_LABEL[category]}
                inputMode="decimal"
                registration={register(`prices.${category}`)}
                error={errors.prices?.[category]}
              />
            ))}
          </div>
        )}
        {categories.length > 0 && (
          <p className="text-xs text-slate-500">
            One price for each seat category in {screenName}&apos;s layout.
          </p>
        )}
      </fieldset>

      {!readOnly && (
        <Button type="submit" loading={isSubmitting} disabled={noLayout}>
          {submitLabel}
        </Button>
      )}
    </form>
  );
}
