import { api } from './client';

/**
 * catalog-service's public read API. The types mirror the backend records in com.seatlock.catalog.api.dto exactly
 * (Java `UUID`, `Instant` and `LocalDate` arrive as strings; `BigDecimal` prices as JSON numbers).
 */

export type SeatCategory = 'SILVER' | 'GOLD' | 'RECLINER';

/** Prices per seat category; only the categories present in the screen's layout are keys. */
export type Prices = Partial<Record<SeatCategory, number>>;

/** `PageResponse<T>`; `page` is 0-based. */
export interface Page<T> {
  content: T[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

/** `MovieSummaryResponse`: one card in the browse grid. */
export interface MovieSummary {
  id: string;
  title: string;
  language: string;
  genres: string[];
  durationMinutes: number;
  rating: string | null;
  /** `LocalDate`, `YYYY-MM-DD`: a calendar date, no time zone */
  releaseDate: string | null;
  /** Relative `/api/v1/movies/{id}/poster` (a 302 to a presigned URL), or null when there is no poster */
  posterUrl: string | null;
}

/** `MovieResponse` */
export interface Movie extends MovieSummary {
  description: string | null;
}

/** `MovieFiltersResponse`: the filter options, from the data. */
export interface MovieFilters {
  cities: string[];
  genres: string[];
  languages: string[];
}

/** `TheatreResponse` */
export interface Theatre {
  id: string;
  name: string;
  city: string;
  address: string;
}

/** `ShowtimeResponse` */
export interface Showtime {
  id: string;
  screenId: string;
  screenName: string;
  /** `Instant`, ISO-8601 UTC */
  startTime: string;
  endTime: string;
  prices: Prices;
}

/** `MovieShowtimesResponse`: a movie's upcoming shows on one local date, grouped by theatre. */
export interface MovieShowtimes {
  movieId: string;
  date: string;
  theatres: { theatre: Theatre; shows: Showtime[] }[];
}

/** `ScreenResponse` */
export interface Screen {
  id: string;
  name: string;
}

/** `SeatInfo` (common), one seat of `SeatLayoutResponse`; seat id = row label + number (`A7`); `gridRow`/`gridCol` are 1-based drawing positions (aisles and gaps are empty). */
export interface LayoutSeat {
  seatId: string;
  rowLabel: string;
  number: number;
  gridRow: number;
  gridCol: number;
  category: SeatCategory;
}

/** `SeatLayoutResponse` */
export interface SeatLayout {
  rows: number;
  cols: number;
  seatCount: number;
  seats: LayoutSeat[];
}

/** `ShowDetailsResponse` (`GET /shows/{id}`, public): what the seat page (P10) starts from. */
export interface ShowDetails {
  id: string;
  startTime: string;
  endTime: string;
  movie: MovieSummary;
  theatre: Theatre;
  screen: Screen;
  layout: SeatLayout;
  prices: Prices;
}

export interface MovieSearchParams {
  q?: string;
  city?: string;
  genre?: string;
  language?: string;
  /** 0-based, as the API expects */
  page: number;
  size: number;
}

/**
 * Query keys, one factory so every key starts with `['catalog', ...]`: after an admin write (P11)
 * `invalidateQueries({ queryKey: catalogKeys.all })` refreshes everything the catalog serves.
 */
export const catalogKeys = {
  all: ['catalog'] as const,
  filters: () => [...catalogKeys.all, 'filters'] as const,
  movies: (params: MovieSearchParams) => [...catalogKeys.all, 'movies', params] as const,
  movie: (id: string) => [...catalogKeys.all, 'movie', id] as const,
  showtimes: (id: string, date: string, city: string | undefined) =>
    [...catalogKeys.all, 'showtimes', id, { date, city }] as const,
  show: (id: string) => [...catalogKeys.all, 'show', id] as const,
};

/**
 * How long a result counts as fresh (no refetch on mount). The catalog changes rarely (admin writes), so details and
 * filter options stay fresh for minutes; showtimes for less, because shows drop off the list as they start.
 */
export const catalogStaleTime = {
  filters: 5 * 60_000,
  movies: 60_000,
  movie: 5 * 60_000,
  showtimes: 30_000,
  show: 60_000,
} as const;

/** Drops empty filters, so the URL and the Redis cache key on the server stay canonical. */
function compact(params: Record<string, string | number | undefined>) {
  return Object.fromEntries(
    Object.entries(params).filter(([, value]) => value !== undefined && value !== ''),
  );
}

export async function searchMovies(params: MovieSearchParams): Promise<Page<MovieSummary>> {
  const { data } = await api.get<Page<MovieSummary>>('/movies', { params: compact({ ...params }) });
  return data;
}

export async function getMovieFilters(): Promise<MovieFilters> {
  const { data } = await api.get<MovieFilters>('/movies/filters');
  return data;
}

export async function getMovie(id: string): Promise<Movie> {
  const { data } = await api.get<Movie>(`/movies/${encodeURIComponent(id)}`);
  return data;
}

/** `date` is a local date in the cinemas' zone (`YYYY-MM-DD`); only shows that have not started are returned. */
export async function getShowtimes(id: string, date: string, city?: string): Promise<MovieShowtimes> {
  const { data } = await api.get<MovieShowtimes>(`/movies/${encodeURIComponent(id)}/shows`, {
    params: compact({ date, city }),
  });
  return data;
}

export async function getShow(id: string): Promise<ShowDetails> {
  const { data } = await api.get<ShowDetails>(`/shows/${encodeURIComponent(id)}`);
  return data;
}
