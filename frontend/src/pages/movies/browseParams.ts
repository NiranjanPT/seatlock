/**
 * The movies page keeps its whole state in the URL (`/?q=dune&city=Pune&genre=Drama&page=2`): a link can be shared,
 * a reload keeps the filters, and Back/Forward step through them. These pure functions are the only place that knows
 * the format.
 */

/** Movies per page. ≤ 50 (the API's limit); 24 fills 1, 2, 3 and 4 columns evenly and keeps a page's poster requests
 * below the gateway's burst capacity (40 per client), even before lazy loading. */
export const PAGE_SIZE = 24;

/** The API rejects longer text filters (400), so the UI never sends one. */
export const MAX_FILTER_LENGTH = 100;

/** The highest page the API accepts (`@Max(10_000)` on the 0-based page). */
const MAX_PAGE = 10_001;

export interface BrowseFilters {
  q: string;
  city: string;
  genre: string;
  language: string;
}

export interface BrowseState extends BrowseFilters {
  /** 1-based, as people count pages; the API's page is this minus 1 */
  page: number;
}

export const NO_FILTERS: BrowseFilters = { q: '', city: '', genre: '', language: '' };

const FILTER_KEYS = ['q', 'city', 'genre', 'language'] as const;

function text(params: URLSearchParams, key: string): string {
  return (params.get(key) ?? '').trim().slice(0, MAX_FILTER_LENGTH);
}

/** Reads the URL. Anything malformed falls back to the default rather than failing: URLs get hand-edited. */
export function parseBrowseParams(params: URLSearchParams): BrowseState {
  const rawPage = params.get('page') ?? '';
  const page = /^\d{1,6}$/.test(rawPage) ? Number(rawPage) : 1;
  return {
    q: text(params, 'q'),
    city: text(params, 'city'),
    genre: text(params, 'genre'),
    language: text(params, 'language'),
    page: page >= 1 && page <= MAX_PAGE ? page : 1,
  };
}

/** Writes the URL: empty filters and page 1 are left out, so every state has exactly one (short) URL. */
export function toSearchParams(state: Partial<BrowseState>): URLSearchParams {
  const params = new URLSearchParams();
  for (const key of FILTER_KEYS) {
    const value = state[key]?.trim();
    if (value) params.set(key, value);
  }
  if (state.page && state.page > 1) params.set('page', String(state.page));
  return params;
}

export function hasActiveFilters(state: BrowseFilters): boolean {
  return FILTER_KEYS.some((key) => state[key] !== '');
}
