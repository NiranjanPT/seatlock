import { z } from 'zod';
import type { MovieInput } from '../../../api/adminApi';
import type { Movie } from '../../../api/catalogApi';
import { isIsoDate } from '../../../lib/cinemaTime';

/** Mirrors catalog's `MovieRequest`. Number and date inputs hold strings; {@link toMovieInput} converts them. */
export const MAX_GENRES = 10;
export const MAX_GENRE_LENGTH = 30;
/**
 * The genre text field's maxLength: twice a genre, so a slightly too long genre still reaches the "at most 30
 * characters" message instead of being cut off silently, while a huge paste is refused by the browser.
 */
export const MAX_GENRE_INPUT_LENGTH = 2 * MAX_GENRE_LENGTH;

/**
 * The typed genre without surrounding spaces and trailing commas ("Drama,, " becomes "Drama"). A loop, not
 * `/,+$/`: that regex retries from every comma of a long comma run that is not at the end, which is quadratic
 * (Sonar typescript:S8786, a ReDoS-style finding); this is one pass from the end.
 */
export function genreFromText(text: string): string {
  const trimmed = text.trim();
  let end = trimmed.length;
  while (end > 0 && trimmed[end - 1] === ',') end--;
  return trimmed.slice(0, end).trim();
}

/** Why the duration cannot change once a movie has shows (catalog 409 duration-locked). */
export const DURATION_LOCKED_MESSAGE =
  'This movie has shows (past shows count too), so its duration is locked: each show’s end time and the ' +
  'screen’s no-overlap rule were computed from it.';

export const movieSchema = z.object({
  title: z.string().trim().min(1, 'Enter the title.').max(200, 'Use at most 200 characters.'),
  description: z.string().trim().max(4000, 'Use at most 4,000 characters.'),
  language: z.string().trim().min(1, 'Enter the language.').max(40, 'Use at most 40 characters.'),
  genres: z
    .array(
      z.string().trim().min(1).max(MAX_GENRE_LENGTH, `A genre has at most ${MAX_GENRE_LENGTH} characters.`),
    )
    .min(1, 'Add at least one genre.')
    .max(MAX_GENRES, `Use at most ${MAX_GENRES} genres.`),
  durationMinutes: z
    .string()
    .trim()
    .regex(/^\d+$/, 'Enter the duration in whole minutes.')
    .refine((v) => Number(v) >= 1 && Number(v) <= 600, 'Use 1 to 600 minutes.'),
  rating: z.string().trim().max(10, 'Use at most 10 characters.'),
  releaseDate: z.string().refine((v) => v === '' || isIsoDate(v), 'Enter a valid date.'),
});

export type MovieValues = z.infer<typeof movieSchema>;

export const emptyMovie: MovieValues = {
  title: '',
  description: '',
  language: '',
  genres: [],
  durationMinutes: '',
  rating: '',
  releaseDate: '',
};

export function movieValues(movie: Movie): MovieValues {
  return {
    title: movie.title,
    description: movie.description ?? '',
    language: movie.language,
    genres: movie.genres,
    durationMinutes: String(movie.durationMinutes),
    rating: movie.rating ?? '',
    releaseDate: movie.releaseDate ?? '',
  };
}

/** Empty optional fields go to the API as null (PUT is a full replace: null clears them). */
export function toMovieInput(values: MovieValues): MovieInput {
  return {
    title: values.title.trim(),
    description: values.description.trim() || null,
    language: values.language.trim(),
    genres: values.genres.map((g) => g.trim()),
    durationMinutes: Number(values.durationMinutes),
    rating: values.rating.trim() || null,
    releaseDate: values.releaseDate || null,
  };
}
