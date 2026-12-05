import { z } from 'zod';
import type { ShowInput } from '../../../api/adminApi';
import type { Prices, SeatCategory } from '../../../api/catalogApi';
import type { ConflictingShow } from '../../../api/problem';
import { isIsoDate } from '../../../lib/cinemaTime';
import { formatDayLabel, formatShowTime } from '../../../lib/format';
import { cinemaLocalToInstant, instantToCinemaLocal, isTime } from '../../../lib/zonedTime';

/** `ShowRequest.prices`: `@DecimalMin("0.00") @Digits(integer = 8, fraction = 2)`. */
const PRICE = /^\d{1,8}(\.\d{1,2})?$/;

/**
 * The show form's values. Date and time are what the admin types, in IST; {@link toShowInput} turns them into the
 * UTC instant the API takes. `categories` are exactly the seat categories in the screen's layout: catalog wants a
 * price for each (400 missing-prices), so the form asks for those and no others.
 */
export function showSchema(
  categories: readonly SeatCategory[],
  nowMs: number,
): z.ZodType<ShowValues, ShowValues> {
  const prices = Object.fromEntries(
    categories.map((category) => [
      category,
      z
        .string()
        .trim()
        .min(1, 'Enter a price.')
        .regex(PRICE, 'Use rupees with at most two decimals, e.g. 250 or 199.50.'),
    ]),
  );
  return z
    .object({
      movieId: z.string().min(1, 'Choose a movie.'),
      theatreId: z.string().min(1, 'Choose a theatre.'),
      screenId: z.string().min(1, 'Choose a screen.'),
      date: z.string().refine(isIsoDate, 'Enter a valid date.'),
      time: z.string().refine(isTime, 'Enter a time, e.g. 19:30.'),
      prices: z.object(prices),
    })
    .refine(
      (v) =>
        !isIsoDate(v.date) || !isTime(v.time) || Date.parse(cinemaLocalToInstant(v.date, v.time)) > nowMs,
      {
        message: 'The show must start in the future.',
        path: ['time'],
      },
    );
}

export interface ShowValues {
  movieId: string;
  theatreId: string;
  screenId: string;
  /** IST `YYYY-MM-DD` */
  date: string;
  /** IST `HH:mm` */
  time: string;
  prices: Partial<Record<SeatCategory, string>>;
}

export function toShowInput(values: ShowValues, categories: readonly SeatCategory[]): ShowInput {
  const prices: Prices = {};
  for (const category of categories) prices[category] = Number(values.prices[category]);
  return {
    movieId: values.movieId,
    screenId: values.screenId,
    startTime: cinemaLocalToInstant(values.date, values.time),
    prices,
  };
}

/** Prices as the form shows them: `250` → `"250.00"`. */
export function priceValues(prices: Prices): Partial<Record<SeatCategory, string>> {
  return Object.fromEntries(Object.entries(prices).map(([c, p]) => [c, p.toFixed(2)]));
}

export function scheduleValues(startTime: string): { date: string; time: string } {
  return instantToCinemaLocal(startTime);
}

/** "Audi 1 already has Orbit Nine on Sun 6 Dec, 2:00 pm – 4:10 pm (IST)." */
export function overlapMessage(screenName: string, clash: ConflictingShow | undefined): string {
  if (!clash) return `${screenName} already has a show during that time. Pick another time.`;
  const day = formatDayLabel(instantToCinemaLocal(clash.startTime).date);
  return (
    `${screenName} already has ${clash.movieTitle} on ${day}, ` +
    `${formatShowTime(clash.startTime)} – ${formatShowTime(clash.endTime)} (IST). Pick a time outside it.`
  );
}
