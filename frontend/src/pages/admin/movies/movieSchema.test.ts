import { describe, expect, it } from 'vitest';
import { genreFromText } from './movieSchema';

describe('genreFromText', () => {
  it('drops surrounding spaces and trailing commas', () => {
    expect(genreFromText('  Drama,, ')).toBe('Drama');
    expect(genreFromText('Sci-Fi')).toBe('Sci-Fi');
    expect(genreFromText(',,,')).toBe('');
    expect(genreFromText('')).toBe('');
  });

  it('keeps commas that are not at the end', () => {
    expect(genreFromText('Drama,Comedy,')).toBe('Drama,Comedy');
  });

  it('is linear: a long run of commas that is not at the end returns at once', () => {
    // With /,+$/ this input takes quadratic time (the engine retries from every comma)
    const text = `${','.repeat(100_000)}a`;
    const start = performance.now();
    expect(genreFromText(text)).toBe(text);
    expect(performance.now() - start).toBeLessThan(500);
  });
});
