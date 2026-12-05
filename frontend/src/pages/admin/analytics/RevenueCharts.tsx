import { useEffect, useRef, useState, type ReactNode } from 'react';
import { Bar, BarChart, CartesianGrid, Tooltip, XAxis, YAxis, type TooltipContentProps } from 'recharts';
import type { NameType, ValueType } from 'recharts/types/component/DefaultTooltipContent';
import type { DailyRevenue, MovieRevenue } from '../../../api/adminApi';
import { formatDayLabel, formatPrice } from '../../../lib/format';
import { th, td } from '../adminUi';
import { formatCompactPrice } from './analyticsRange';

/**
 * Chart styling (one measure per chart, one series, so one hue and no legend: the caption names it):
 * the brand colour (validated: 3:1+ against white, inside the lightness band), thin bars with 4 px rounded ends on
 * the data side, a recessive horizontal grid, small slate axis text. Values in text, never in the series colour.
 */
const BAR = 'var(--color-brand-600)';
const GRID = 'var(--color-slate-200)';
const AXIS_TEXT = { fontSize: 12, fill: 'var(--color-slate-600)' };
const CHART_HEIGHT = 260;

/** The container's width, so the chart fills it; jsdom (tests) and the first paint fall back to 640 px. */
function useWidth() {
  const ref = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(640);
  useEffect(() => {
    const element = ref.current;
    if (!element || typeof ResizeObserver === 'undefined') return;
    const observer = new ResizeObserver(([entry]) => {
      if (entry && entry.contentRect.width > 0) setWidth(Math.floor(entry.contentRect.width));
    });
    observer.observe(element);
    return () => observer.disconnect();
  }, []);
  return [ref, width] as const;
}

/**
 * A chart as an accessible figure: caption (what it shows), a one-line summary for everyone, the chart, and the same
 * numbers as a real table behind a disclosure (screen readers, exact values, copy-paste).
 */
function ChartFigure({
  id,
  title,
  summary,
  chart,
  table,
}: {
  id: string;
  title: string;
  summary: string;
  chart: (width: number) => ReactNode;
  table: ReactNode;
}) {
  const [ref, width] = useWidth();
  return (
    <figure aria-labelledby={`${id}-title`} aria-describedby={`${id}-summary`} className="m-0">
      <figcaption>
        <h2 id={`${id}-title`} className="font-semibold">
          {title}
        </h2>
        <p id={`${id}-summary`} className="mt-0.5 text-sm text-slate-600">
          {summary}
        </p>
      </figcaption>
      <div ref={ref} className="mt-3 w-full">
        {chart(width)}
      </div>
      <details className="mt-2 text-sm">
        <summary className="cursor-pointer text-slate-700 hover:text-slate-900">Show data table</summary>
        <div className="mt-2 max-h-80 overflow-auto rounded-lg border border-slate-200">{table}</div>
      </details>
    </figure>
  );
}

function TooltipBox({ children }: { children: ReactNode }) {
  return (
    <div className="rounded-md border border-slate-200 bg-white px-3 py-2 text-xs text-slate-800 shadow-md">
      {children}
    </div>
  );
}

function DailyTooltip({ active, payload }: TooltipContentProps<ValueType, NameType>) {
  const day = active ? (payload[0]?.payload as DailyRevenue | undefined) : undefined;
  if (!day) return null;
  return (
    <TooltipBox>
      <p className="font-semibold">{formatDayLabel(day.date)}</p>
      <p>{formatPrice(day.revenue)}</p>
      <p className="text-slate-600">
        {day.bookings} bookings, {day.seats} seats
      </p>
    </TooltipBox>
  );
}

export function DailyRevenueChart({ days }: { days: DailyRevenue[] }) {
  const total = days.reduce((sum, d) => sum + d.revenue, 0);
  const bookings = days.reduce((sum, d) => sum + d.bookings, 0);
  const best = days.reduce<DailyRevenue | null>(
    (top, d) => (!top || d.revenue > top.revenue ? d : top),
    null,
  );
  const summary =
    `${formatPrice(total)} from ${bookings} confirmed bookings over ${days.length} days` +
    (best && best.revenue > 0
      ? `; best day ${formatDayLabel(best.date)} with ${formatPrice(best.revenue)}.`
      : '.');

  return (
    <ChartFigure
      id="daily-revenue"
      title="Revenue per day"
      summary={summary}
      chart={(width) => (
        <BarChart
          width={width}
          height={CHART_HEIGHT}
          data={days}
          margin={{ top: 8, right: 8, bottom: 0, left: 8 }}
          title="Revenue per day"
          desc={summary}
        >
          <CartesianGrid vertical={false} stroke={GRID} />
          <XAxis
            dataKey="date"
            tickFormatter={(date: string) => formatDayLabel(date).replace(/^\w+ /, '')}
            tick={AXIS_TEXT}
            tickLine={false}
            axisLine={{ stroke: GRID }}
            minTickGap={16}
          />
          <YAxis
            tickFormatter={formatCompactPrice}
            tick={AXIS_TEXT}
            tickLine={false}
            axisLine={false}
            width={56}
          />
          <Tooltip content={DailyTooltip} cursor={{ fill: 'var(--color-slate-100)' }} />
          <Bar dataKey="revenue" name="Revenue" fill={BAR} radius={[4, 4, 0, 0]} maxBarSize={28} />
        </BarChart>
      )}
      table={
        <table className="w-full text-left text-sm">
          <caption className="sr-only">Revenue per day</caption>
          <thead>
            <tr>
              <th scope="col" className={th}>
                Day
              </th>
              <th scope="col" className={`${th} text-right`}>
                Bookings
              </th>
              <th scope="col" className={`${th} text-right`}>
                Seats
              </th>
              <th scope="col" className={`${th} text-right`}>
                Revenue
              </th>
            </tr>
          </thead>
          <tbody>
            {days.map((d) => (
              <tr key={d.date}>
                <th scope="row" className={`${td} font-normal`}>
                  {formatDayLabel(d.date)}
                </th>
                <td className={`${td} text-right tabular-nums`}>{d.bookings}</td>
                <td className={`${td} text-right tabular-nums`}>{d.seats}</td>
                <td className={`${td} text-right tabular-nums`}>{formatPrice(d.revenue)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      }
    />
  );
}

/** Movies shown as bars; the rest are in the table (a long tail of thin bars says nothing). */
const TOP_MOVIES = 10;

function MovieTooltip({ active, payload }: TooltipContentProps<ValueType, NameType>) {
  const movie = active ? (payload[0]?.payload as MovieRevenue | undefined) : undefined;
  if (!movie) return null;
  return (
    <TooltipBox>
      <p className="font-semibold">{movie.movieTitle}</p>
      <p>{formatPrice(movie.revenue)}</p>
      <p className="text-slate-600">
        {movie.bookings} bookings, {movie.seats} seats
      </p>
    </TooltipBox>
  );
}

export function MovieRevenueChart({ movies }: { movies: MovieRevenue[] }) {
  const top = movies.slice(0, TOP_MOVIES);
  const leader = movies[0];
  const summary =
    `${movies.length} ${movies.length === 1 ? 'movie' : 'movies'} earned revenue` +
    (leader ? `; ${leader.movieTitle} leads with ${formatPrice(leader.revenue)}.` : '.') +
    (movies.length > TOP_MOVIES ? ` The chart shows the top ${TOP_MOVIES}; the table lists all.` : '');

  return (
    <ChartFigure
      id="movie-revenue"
      title="Revenue per movie"
      summary={summary}
      chart={(width) => (
        <BarChart
          layout="vertical"
          width={width}
          height={Math.max(120, top.length * 36 + 40)}
          data={top}
          margin={{ top: 4, right: 16, bottom: 0, left: 8 }}
          title="Revenue per movie"
          desc={summary}
        >
          <CartesianGrid horizontal={false} stroke={GRID} />
          <XAxis
            type="number"
            tickFormatter={formatCompactPrice}
            tick={AXIS_TEXT}
            tickLine={false}
            axisLine={false}
          />
          <YAxis
            type="category"
            dataKey="movieTitle"
            tick={AXIS_TEXT}
            tickLine={false}
            axisLine={{ stroke: GRID }}
            width={Math.min(160, Math.round(width * 0.35))}
          />
          <Tooltip content={MovieTooltip} cursor={{ fill: 'var(--color-slate-100)' }} />
          <Bar dataKey="revenue" name="Revenue" fill={BAR} radius={[0, 4, 4, 0]} maxBarSize={22} />
        </BarChart>
      )}
      table={
        <table className="w-full text-left text-sm">
          <caption className="sr-only">Revenue per movie</caption>
          <thead>
            <tr>
              <th scope="col" className={th}>
                Movie
              </th>
              <th scope="col" className={`${th} text-right`}>
                Bookings
              </th>
              <th scope="col" className={`${th} text-right`}>
                Seats
              </th>
              <th scope="col" className={`${th} text-right`}>
                Revenue
              </th>
            </tr>
          </thead>
          <tbody>
            {movies.map((m) => (
              <tr key={m.movieId}>
                <th scope="row" className={`${td} font-normal`}>
                  {m.movieTitle}
                </th>
                <td className={`${td} text-right tabular-nums`}>{m.bookings}</td>
                <td className={`${td} text-right tabular-nums`}>{m.seats}</td>
                <td className={`${td} text-right tabular-nums`}>{formatPrice(m.revenue)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      }
    />
  );
}
