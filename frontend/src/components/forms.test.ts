import { describe, expect, it } from 'vitest';
import { formPath } from './forms';

describe('formPath', () => {
  it('maps Spring field paths to form paths', () => {
    expect(formPath('title')).toBe('title');
    expect(formPath('prices[GOLD]')).toBe('prices.GOLD');
    expect(formPath('genres[2]')).toBe('genres');
    expect(formPath('gaps[0].row')).toBe('gaps[0].row'); // not a form field: left alone, so it is not applied
  });
});
