import { useQuery } from '@tanstack/react-query';
import { useState, type FormEvent } from 'react';
import { useSearchParams } from 'react-router';
import {
  OCCUPANCY_LIMIT,
  analyticsKeys,
  getDailyRevenue,
  getMovieRevenue,
  getOccupancy,
  type DateRange,
} from '../../../api/adminApi';
import { QueryError } from '../../../components/QueryError';
import { Button, EmptyState, Skeleton } from '../../../components/ui';
import { todayInCinema } from '../../../lib/cinemaTime';
import { useServerNow } from '../../../lib/useServerTime';
import { AdminPageHeader, Card } from '../adminUi';
import { PRESETS, lastDays, rangeFrom, rangeLabel, rangeProblem } from './analyticsRange';
import { OccupancyTable } from './OccupancyTable';
import { DailyRevenueChart, MovieRevenueChart } from './RevenueCharts';

const input = 'mt-1 block rounded-md border border-slate-300 bg-white px-3 py-2 text-sm';

/** Presets and a custom from/to (IST, inclusive); the range lives in the URL, so a view can be shared. */
function RangePicker({
  range,
  today,
  onChange,
}: {
  range: DateRange;
  today: string;
  onChange: (r: DateRange) => void;
}) {
  const [draft, setDraft] = useState(range);
  const [shown, setShown] = useState(range);
  const [error, setError] = useState<string | null>(null);
  if (range.from !== shown.from || range.to !== shown.to) {
    setShown(range);
    setDraft(range);
  }

  const apply = (event: FormEvent) => {
    event.preventDefault();
    const problem = rangeProblem(draft);
    setError(problem);
    if (!problem) onChange(draft);
  };

  return (
    <div className="mb-6 flex flex-wrap items-end gap-4">
      <div role="group" aria-label="Quick ranges" className="flex gap-2">
        {PRESETS.map((preset) => {
          const value = lastDays(preset.days, today);
          const active = value.from === range.from && value.to === range.to;
          return (
            <Button
              key={preset.days}
              variant={active ? 'primary' : 'secondary'}
              aria-pressed={active}
              onClick={() => {
                setError(null);
                onChange(value);
              }}
            >
              {preset.label}
            </Button>
          );
        })}
      </div>
      <form noValidate onSubmit={apply} aria-label="Custom range" className="flex flex-wrap items-end gap-3">
        <div>
          <label htmlFor="analytics-from" className="block text-sm font-medium text-slate-700">
            From
          </label>
          <input
            id="analytics-from"
            type="date"
            value={draft.from}
            onChange={(e) => setDraft({ ...draft, from: e.target.value })}
            className={input}
          />
        </div>
        <div>
          <label htmlFor="analytics-to" className="block text-sm font-medium text-slate-700">
            To
          </label>
          <input
            id="analytics-to"
            type="date"
            value={draft.to}
            onChange={(e) => setDraft({ ...draft, to: e.target.value })}
            className={input}
          />
        </div>
        <Button type="submit" variant="secondary">
          Apply
        </Button>
        {error && (
          <p role="alert" className="w-full text-sm text-red-700">
            {error}
          </p>
        )}
      </form>
    </div>
  );
}

/**
 * `/admin/analytics`: revenue per day and per movie (confirmed bookings, by the day they were confirmed) and
 * occupancy per show (shows starting in the range), for a period of IST dates. The only page that loads Recharts.
 */
export function AnalyticsPage() {
  const now = useServerNow(60_000);
  const today = todayInCinema(new Date(now));
  const [params, setParams] = useSearchParams();
  const range = rangeFrom(params, today);
  const label = rangeLabel(range);

  const daily = useQuery({ queryKey: analyticsKeys.daily(range), queryFn: () => getDailyRevenue(range) });
  const movies = useQuery({ queryKey: analyticsKeys.movies(range), queryFn: () => getMovieRevenue(range) });
  const occupancy = useQuery({
    queryKey: analyticsKeys.occupancy(range),
    queryFn: () => getOccupancy(range),
  });

  const noRevenue =
    daily.data !== undefined &&
    movies.data !== undefined &&
    movies.data.length === 0 &&
    daily.data.every((d) => d.revenue === 0);

  return (
    <section className="space-y-6">
      <AdminPageHeader title="Analytics">
        Dates are the cinemas&apos; days (IST), both ends included. Revenue counts confirmed bookings on the
        day they were paid; occupancy covers shows starting in the range.
      </AdminPageHeader>
      <RangePicker
        range={range}
        today={today}
        onChange={(next) => setParams({ from: next.from, to: next.to }, { replace: true })}
      />

      <Card>
        <h2 className="sr-only">Revenue for {label}</h2>
        {(daily.isPending || movies.isPending) && <Skeleton className="h-64" />}
        {daily.isError && <QueryError error={daily.error} onRetry={() => void daily.refetch()} />}
        {movies.isError && <QueryError error={movies.error} onRetry={() => void movies.refetch()} />}
        {noRevenue && (
          <EmptyState title="No confirmed bookings in this range" icon="📉">
            <p>Revenue appears here once tickets are paid for ({label}).</p>
          </EmptyState>
        )}
        {!noRevenue && daily.data && movies.data && (
          <div className="grid gap-8 lg:grid-cols-2">
            <DailyRevenueChart days={daily.data} />
            <MovieRevenueChart movies={movies.data} />
          </div>
        )}
      </Card>

      <section aria-labelledby="occupancy-title">
        <h2 id="occupancy-title" className="mb-1 font-semibold">
          Occupancy for {label}
        </h2>
        <p className="mb-3 text-sm text-slate-600">
          Shows starting in the range that have seat activity (someone opened the seat map), latest first; up
          to {OCCUPANCY_LIMIT}.
        </p>
        {occupancy.isPending && <Skeleton className="h-32" />}
        {occupancy.isError && <QueryError error={occupancy.error} onRetry={() => void occupancy.refetch()} />}
        {occupancy.data?.length === 0 && (
          <EmptyState title="No shows with seat activity in this range" icon="🎟️" />
        )}
        {occupancy.data && occupancy.data.length > 0 && (
          <OccupancyTable shows={occupancy.data} caption={`Occupancy for ${label}`} />
        )}
      </section>
    </section>
  );
}
