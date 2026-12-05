/**
 * Dates as the cinemas see them. "Shows on 8 Dec" means 8 Dec in India, whatever the browser's own time zone: a
 * 00:30 IST show is on the 8th even though it is still the 7th in UTC (and in a visitor's London browser).
 *
 * Must match catalog-service's `seatlock.catalog.time-zone` (CATALOG_TIME_ZONE, default Asia/Kolkata), which turns
 * `?date=` into a UTC window. India has no daylight saving time, but nothing here relies on that.
 */
export const CINEMA_TIME_ZONE = 'Asia/Kolkata';

// en-CA formats dates as YYYY-MM-DD, the ISO form the API takes
const isoDateInCinema = new Intl.DateTimeFormat('en-CA', {
  timeZone: CINEMA_TIME_ZONE,
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
});

const ISO_DATE = /^\d{4}-\d{2}-\d{2}$/;

/** True for a real calendar date in `YYYY-MM-DD` form (rejects 2026-02-30). */
export function isIsoDate(value: string | null | undefined): value is string {
  if (!value || !ISO_DATE.test(value)) return false;
  const date = new Date(`${value}T00:00:00Z`);
  return !Number.isNaN(date.getTime()) && date.toISOString().startsWith(value);
}

/** Today's date in the cinemas' zone, `YYYY-MM-DD`. */
export function todayInCinema(now: Date = new Date()): string {
  return isoDateInCinema.format(now);
}

/**
 * `count` consecutive dates starting at `start` (`YYYY-MM-DD`). Calendar arithmetic on a date at UTC midnight: no
 * local time zone and no DST transition can shift a day.
 */
export function nextDays(start: string, count: number): string[] {
  const first = new Date(`${start}T00:00:00Z`);
  return Array.from({ length: count }, (_, i) => {
    const day = new Date(first);
    day.setUTCDate(first.getUTCDate() + i);
    return day.toISOString().slice(0, 10);
  });
}
