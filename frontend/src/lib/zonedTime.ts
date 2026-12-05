import { CINEMA_TIME_ZONE } from './cinemaTime';

/**
 * Wall-clock time in the cinemas' zone ↔ UTC instants. Admins type a show's date and time as the cinema sees it
 * (IST); the API stores an `Instant` (UTC). The browser's own zone plays no part: an admin in London scheduling
 * "7:00 pm" means 7:00 pm in Pune.
 *
 * The offset is asked from `Intl` for the actual instant, not hard-coded as +05:30: correct for any zone in
 * CINEMA_TIME_ZONE, including ones with daylight saving time.
 */

const wallClock = new Intl.DateTimeFormat('en-CA', {
  timeZone: CINEMA_TIME_ZONE,
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hourCycle: 'h23',
});

function partsAt(epochMs: number): Record<string, number> {
  return Object.fromEntries(
    wallClock
      .formatToParts(new Date(epochMs))
      .filter((part) => part.type !== 'literal')
      .map((part) => [part.type, Number(part.value)]),
  );
}

/** The zone's offset from UTC at that instant, in ms (IST: +19 800 000). */
function offsetAt(epochMs: number): number {
  const { year = 0, month = 1, day = 1, hour = 0, minute = 0, second = 0 } = partsAt(epochMs);
  const wall = Date.UTC(year, month - 1, day, hour, minute, second);
  return wall - (epochMs - (epochMs % 1000));
}

const TIME = /^([01]\d|2[0-3]):([0-5]\d)$/;

/** True for `HH:mm`, 00:00 to 23:59. */
export function isTime(value: string): boolean {
  return TIME.test(value);
}

/**
 * `2026-12-06` + `14:00` in the cinemas' zone → `2026-12-06T08:30:00Z`. Two passes: the offset is looked up at the
 * guessed instant, then again at the corrected one, which settles a DST change between the two.
 */
export function cinemaLocalToInstant(date: string, time: string): string {
  const [year = 0, month = 1, day = 1] = date.split('-').map(Number);
  const [hour = 0, minute = 0] = time.split(':').map(Number);
  const wall = Date.UTC(year, month - 1, day, hour, minute);
  const first = wall - offsetAt(wall);
  const utc = wall - offsetAt(first);
  return new Date(utc).toISOString().replace('.000Z', 'Z');
}

/** `2026-12-06T08:30:00Z` → `{ date: '2026-12-06', time: '14:00' }` in the cinemas' zone. */
export function instantToCinemaLocal(instant: string): { date: string; time: string } {
  const p = partsAt(new Date(instant).getTime());
  const pad = (n: number | undefined) => String(n ?? 0).padStart(2, '0');
  return { date: `${p.year}-${pad(p.month)}-${pad(p.day)}`, time: `${pad(p.hour)}:${pad(p.minute)}` };
}

/** Adds whole days to a `YYYY-MM-DD` date (calendar arithmetic at UTC midnight; no zone can shift it). */
export function addDays(date: string, days: number): string {
  const d = new Date(`${date}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + days);
  return d.toISOString().slice(0, 10);
}
