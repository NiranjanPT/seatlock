import { describe, expect, it } from 'vitest';
import { hasActiveFilters, NO_FILTERS, parseBrowseParams, toSearchParams } from './browseParams';

const parse = (query: string) => parseBrowseParams(new URLSearchParams(query));

describe('parseBrowseParams', () => {
  it('reads every filter and the 1-based page', () => {
    expect(parse('q=dune&city=Pune&genre=Sci-Fi&language=English&page=3')).toEqual({
      q: 'dune',
      city: 'Pune',
      genre: 'Sci-Fi',
      language: 'English',
      page: 3,
    });
  });

  it('defaults to no filters and page 1', () => {
    expect(parse('')).toEqual({ ...NO_FILTERS, page: 1 });
  });

  it.each(['0', '-1', 'abc', '2.5', '', '99999999'])('treats page=%s as page 1', (page) => {
    expect(parse(`page=${page}`).page).toBe(1);
  });

  it('trims text and caps it at the API limit', () => {
    expect(parse(`q=${encodeURIComponent('  dune  ')}`).q).toBe('dune');
    expect(parse(`q=${'x'.repeat(150)}`).q).toHaveLength(100);
  });
});

describe('toSearchParams', () => {
  it('leaves out empty filters and page 1', () => {
    expect(toSearchParams({ ...NO_FILTERS, city: 'Pune', page: 1 }).toString()).toBe('city=Pune');
    expect(toSearchParams({ ...NO_FILTERS, page: 1 }).toString()).toBe('');
  });

  it('round-trips with parseBrowseParams', () => {
    const state = { q: 'the dark', city: 'Navi Mumbai', genre: 'Sci-Fi', language: 'Hindi', page: 2 };
    expect(parseBrowseParams(toSearchParams(state))).toEqual(state);
  });
});

describe('hasActiveFilters', () => {
  it('is true when any filter is set', () => {
    expect(hasActiveFilters(NO_FILTERS)).toBe(false);
    expect(hasActiveFilters({ ...NO_FILTERS, language: 'Tamil' })).toBe(true);
  });
});
