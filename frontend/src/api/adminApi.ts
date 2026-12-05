import axios from 'axios';
import { api } from './client';
import { bookingKeys } from './bookingApi';
import {
  catalogKeys,
  type Movie,
  type Page,
  type Prices,
  type SeatCategory,
  type SeatLayout,
  type Theatre,
} from './catalogApi';

/**
 * The admin side of the API (ADMIN token): catalog writes and admin reads, and booking's analytics. Types mirror the
 * backend records exactly: catalog `com.seatlock.catalog.api.dto`, booking `com.seatlock.booking.api.dto`.
 */

// ---------------------------------------------------------------- types

/** `AdminOverviewResponse`: counts for the first-run checklist and the quick stats. */
export interface AdminOverview {
  theatres: number;
  screens: number;
  screensWithLayout: number;
  movies: number;
  moviesWithPoster: number;
  shows: number;
  upcomingShows: number;
}

/** `AdminShowResponse`: one row of the admin show list (past shows included). */
export interface AdminShow {
  id: string;
  movieId: string;
  movieTitle: string;
  theatreId: string;
  theatreName: string;
  city: string;
  screenId: string;
  screenName: string;
  startTime: string;
  endTime: string;
  prices: Prices;
}

export interface AdminShowsParams {
  movieId?: string;
  theatreId?: string;
  screenId?: string;
  /** Inclusive local dates (IST), `YYYY-MM-DD` */
  from?: string;
  to?: string;
  /** 0-based */
  page?: number;
  size?: number;
}

/** `TheatreRequest` */
export interface TheatreInput {
  name: string;
  city: string;
  address: string;
}

/** `TheatreDetailsResponse` */
export interface TheatreDetails extends Theatre {
  screens: { id: string; name: string }[];
}

/** `SeatLayoutRequest`: categories per row (the API has no per-seat category), aisle columns, gap cells (1-based). */
export interface SeatLayoutInput {
  rows: number;
  cols: number;
  rowCategories: SeatCategory[];
  aisleColumns: number[];
  gaps: { row: number; col: number }[];
}

/** `MovieRequest` */
export interface MovieInput {
  title: string;
  description: string | null;
  language: string;
  genres: string[];
  durationMinutes: number;
  rating: string | null;
  /** `LocalDate`, `YYYY-MM-DD` */
  releaseDate: string | null;
}

/** `PosterUploadResponse`: where and how the browser uploads the file itself. */
export interface PosterUpload {
  uploadUrl: string;
  method: 'PUT';
  /** Exactly the headers that were signed (Content-Type); the PUT must send these and nothing else */
  headers: Record<string, string>;
  key: string;
  expiresAt: string;
}

/** `ShowRequest`: `startTime` is a UTC instant; prices for every category of the screen's layout. */
export interface ShowInput {
  movieId: string;
  screenId: string;
  startTime: string;
  prices: Prices;
}

/** `ShowResponse` */
export interface ShowSummary {
  id: string;
  movieId: string;
  screenId: string;
  startTime: string;
  endTime: string;
  prices: Prices;
}

/** booking `DailyRevenue`: every day of the period, zeros included. */
export interface DailyRevenue {
  date: string;
  bookings: number;
  seats: number;
  revenue: number;
}

/** booking `MovieRevenue`, highest revenue first. */
export interface MovieRevenue {
  movieId: string;
  movieTitle: string;
  bookings: number;
  seats: number;
  revenue: number;
}

/** booking `ShowOccupancy`; title and time are null for shows booking has no snapshot of (before V4). */
export interface ShowOccupancy {
  showId: string;
  movieTitle: string | null;
  showStartTime: string | null;
  totalSeats: number;
  bookedSeats: number;
  heldSeats: number;
  occupancyPercent: number;
}

/** An inclusive period of IST dates, `YYYY-MM-DD`. */
export interface DateRange {
  from: string;
  to: string;
}

// ---------------------------------------------------------------- query keys

/**
 * Admin reads live under `catalogKeys.all`, so one `invalidateQueries(catalogKeys.all)` after any catalog write
 * refreshes the admin tables and the public pages alike. Analytics live under `bookingKeys.all`.
 */
export const adminKeys = {
  all: [...catalogKeys.all, 'admin'] as const,
  overview: () => [...adminKeys.all, 'overview'] as const,
  theatres: () => [...adminKeys.all, 'theatres'] as const,
  theatre: (id: string) => [...adminKeys.all, 'theatre', id] as const,
  layout: (theatreId: string, screenId: string) => [...adminKeys.all, 'layout', theatreId, screenId] as const,
  shows: (params: AdminShowsParams) => [...adminKeys.all, 'shows', params] as const,
  movies: (q: string, page: number) => [...adminKeys.all, 'movies', { q, page }] as const,
  movieOptions: (q: string) => [...adminKeys.all, 'movie-options', q] as const,
};

export const analyticsKeys = {
  all: [...bookingKeys.all, 'analytics'] as const,
  daily: (range: DateRange) => [...analyticsKeys.all, 'daily', range] as const,
  movies: (range: DateRange) => [...analyticsKeys.all, 'movies', range] as const,
  occupancy: (range: DateRange) => [...analyticsKeys.all, 'occupancy', range] as const,
};

const id = (value: string) => encodeURIComponent(value);

function compact(params: Record<string, string | number | undefined>) {
  return Object.fromEntries(
    Object.entries(params).filter(([, value]) => value !== undefined && value !== ''),
  );
}

// ---------------------------------------------------------------- admin reads

export async function getOverview(): Promise<AdminOverview> {
  const { data } = await api.get<AdminOverview>('/admin/overview');
  return data;
}

export async function listAdminShows(params: AdminShowsParams): Promise<Page<AdminShow>> {
  const { data } = await api.get<Page<AdminShow>>('/admin/shows', { params: compact({ ...params }) });
  return data;
}

/** Does anything list a show for this movie or screen (past ones included)? That locks its duration or layout. */
export async function hasShows(filter: { movieId: string } | { screenId: string }): Promise<boolean> {
  const page = await listAdminShows({ ...filter, size: 1 });
  return page.totalElements > 0;
}

// ---------------------------------------------------------------- theatres and screens

export async function listTheatres(): Promise<Theatre[]> {
  const { data } = await api.get<Theatre[]>('/theatres');
  return data;
}

export async function getTheatre(theatreId: string): Promise<TheatreDetails> {
  const { data } = await api.get<TheatreDetails>(`/theatres/${id(theatreId)}`);
  return data;
}

export async function createTheatre(input: TheatreInput): Promise<Theatre> {
  const { data } = await api.post<Theatre>('/theatres', input);
  return data;
}

export async function updateTheatre(theatreId: string, input: TheatreInput): Promise<Theatre> {
  const { data } = await api.put<Theatre>(`/theatres/${id(theatreId)}`, input);
  return data;
}

export async function deleteTheatre(theatreId: string): Promise<void> {
  await api.delete(`/theatres/${id(theatreId)}`);
}

export async function createScreen(theatreId: string, name: string): Promise<{ id: string; name: string }> {
  const { data } = await api.post<{ id: string; name: string }>(`/theatres/${id(theatreId)}/screens`, {
    name,
  });
  return data;
}

export async function renameScreen(theatreId: string, screenId: string, name: string) {
  const { data } = await api.put<{ id: string; name: string }>(
    `/theatres/${id(theatreId)}/screens/${id(screenId)}`,
    { name },
  );
  return data;
}

export async function deleteScreen(theatreId: string, screenId: string): Promise<void> {
  await api.delete(`/theatres/${id(theatreId)}/screens/${id(screenId)}`);
}

/** The screen's layout, or null when it has none yet (catalog answers 404). */
export async function getLayout(theatreId: string, screenId: string): Promise<SeatLayout | null> {
  try {
    const { data } = await api.get<SeatLayout>(`/theatres/${id(theatreId)}/screens/${id(screenId)}/layout`);
    return data;
  } catch (error) {
    if (isNotFound(error)) return null;
    throw error;
  }
}

export async function saveLayout(
  theatreId: string,
  screenId: string,
  input: SeatLayoutInput,
): Promise<SeatLayout> {
  const { data } = await api.put<SeatLayout>(
    `/theatres/${id(theatreId)}/screens/${id(screenId)}/layout`,
    input,
  );
  return data;
}

// ---------------------------------------------------------------- movies and posters

export async function createMovie(input: MovieInput): Promise<Movie> {
  const { data } = await api.post<Movie>('/movies', input);
  return data;
}

export async function updateMovie(movieId: string, input: MovieInput): Promise<Movie> {
  const { data } = await api.put<Movie>(`/movies/${id(movieId)}`, input);
  return data;
}

export async function deleteMovie(movieId: string): Promise<void> {
  await api.delete(`/movies/${id(movieId)}`);
}

/** Step 1 of a poster upload: a presigned URL for exactly this content type. */
export async function requestPosterUpload(movieId: string, contentType: string): Promise<PosterUpload> {
  const { data } = await api.post<PosterUpload>(`/movies/${id(movieId)}/poster/upload-url`, { contentType });
  return data;
}

/** Step 3: catalog checks the uploaded object (type, size, owner) and points the movie at it. */
export async function confirmPoster(movieId: string, key: string): Promise<Movie> {
  const { data } = await api.put<Movie>(`/movies/${id(movieId)}/poster`, { key });
  return data;
}

export async function removePoster(movieId: string): Promise<void> {
  await api.delete(`/movies/${id(movieId)}/poster`);
}

// ---------------------------------------------------------------- shows

export async function createShow(input: ShowInput): Promise<ShowSummary> {
  const { data } = await api.post<ShowSummary>('/shows', input);
  return data;
}

export async function updateShow(showId: string, input: ShowInput): Promise<ShowSummary> {
  const { data } = await api.put<ShowSummary>(`/shows/${id(showId)}`, input);
  return data;
}

export async function deleteShow(showId: string): Promise<void> {
  await api.delete(`/shows/${id(showId)}`);
}

// ---------------------------------------------------------------- analytics (booking-service)

export async function getDailyRevenue(range: DateRange): Promise<DailyRevenue[]> {
  const { data } = await api.get<DailyRevenue[]>('/analytics/revenue/daily', { params: range });
  return data;
}

export async function getMovieRevenue(range: DateRange): Promise<MovieRevenue[]> {
  const { data } = await api.get<MovieRevenue[]>('/analytics/revenue/movies', { params: range });
  return data;
}

/** The most shows the API returns in one list. */
export const OCCUPANCY_LIMIT = 200;

export async function getOccupancy(range: DateRange): Promise<ShowOccupancy[]> {
  const { data } = await api.get<ShowOccupancy[]>('/analytics/occupancy', {
    params: { ...range, limit: OCCUPANCY_LIMIT },
  });
  return data;
}

function isNotFound(error: unknown): boolean {
  return axios.isAxiosError(error) && error.response?.status === 404;
}
