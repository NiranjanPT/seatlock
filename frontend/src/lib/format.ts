import type { Prices } from '../api/catalogApi';
import { CINEMA_TIME_ZONE } from './cinemaTime';

/** Display formats. Every formatter is created once: Intl constructors are comparatively expensive. */

const inr = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' });

/** `₹1,50,000.00`: Indian digit grouping (lakh, crore), two decimals as the API stores them. */
export function formatPrice(amount: number): string {
  return inr.format(amount);
}

/** The cheapest category price, for "from ₹…"; undefined if the show has no prices. */
export function lowestPrice(prices: Prices): number | undefined {
  const values = Object.values(prices).filter((value): value is number => typeof value === 'number');
  return values.length > 0 ? Math.min(...values) : undefined;
}

const showTime = new Intl.DateTimeFormat('en-IN', {
  timeZone: CINEMA_TIME_ZONE,
  hour: 'numeric',
  minute: '2-digit',
  hour12: true,
});

/** An `Instant` as the cinema's wall-clock time, e.g. `7:30 pm`, in IST whatever the browser's zone. */
export function formatShowTime(instant: string): string {
  return showTime.format(new Date(instant));
}

const showDateTime = new Intl.DateTimeFormat('en-IN', {
  timeZone: CINEMA_TIME_ZONE,
  weekday: 'short',
  day: 'numeric',
  month: 'short',
  hour: 'numeric',
  minute: '2-digit',
  hour12: true,
});

/** `Mon, 8 Dec, 7:30 pm` in IST. */
export function formatShowDateTime(instant: string): string {
  return showDateTime.format(new Date(instant));
}

// A `LocalDate` has no zone. Read it as UTC midnight and format in UTC, so no browser zone moves it by a day.
const dayLabel = new Intl.DateTimeFormat('en-IN', {
  timeZone: 'UTC',
  weekday: 'short',
  day: 'numeric',
  month: 'short',
});
const longDate = new Intl.DateTimeFormat('en-IN', { timeZone: 'UTC', dateStyle: 'long' });

/** A `YYYY-MM-DD` calendar date as `Mon 8 Dec` (date strip, empty states). */
export function formatDayLabel(isoDate: string): string {
  return dayLabel.format(new Date(`${isoDate}T00:00:00Z`)).replace(',', '');
}

/** A release date (`LocalDate`) as `5 December 2026`. */
export function formatReleaseDate(isoDate: string): string {
  return longDate.format(new Date(`${isoDate}T00:00:00Z`));
}

/** `166` → `2h 46m`; `45` → `45m`; `120` → `2h`. */
export function formatDuration(minutes: number): string {
  const hours = Math.floor(minutes / 60);
  const rest = minutes % 60;
  if (hours === 0) return `${rest}m`;
  return rest === 0 ? `${hours}h` : `${hours}h ${rest}m`;
}
