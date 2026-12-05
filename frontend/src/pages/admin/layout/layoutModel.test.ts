import { describe, expect, it } from 'vitest';
import {
  MAX_GAPS,
  cellKey,
  countByCategory,
  fromLayout,
  newDraft,
  previewSeats,
  resize,
  setRowCategory,
  toRequest,
  toggleAisle,
  toggleGap,
  validateLayout,
  type LayoutDraft,
} from './layoutModel';

function draft(overrides: Partial<LayoutDraft> = {}): LayoutDraft {
  return {
    rows: 2,
    cols: 5,
    rowCategories: ['GOLD', 'RECLINER'],
    aisleColumns: new Set(),
    gaps: new Set(),
    ...overrides,
  };
}

describe('previewSeats: the same seats as catalog SeatLayoutBuilder', () => {
  it('matches the backend fixture: 2 × 5, aisle at column 3, gap at B5 (TheatreShowApiIT)', () => {
    const seats = previewSeats(draft({ aisleColumns: new Set([3]), gaps: new Set([cellKey(2, 5)]) }));

    expect(seats.map((s) => s.seatId)).toEqual(['A1', 'A2', 'A3', 'A4', 'B1', 'B2', 'B3']);
    expect(seats[2]).toMatchObject({ seatId: 'A3', gridRow: 1, gridCol: 4 }); // right of the aisle
    expect(seats[4]).toMatchObject({ seatId: 'B1', category: 'RECLINER' });
  });

  it('an all-gap row keeps its letter: the next row is still C', () => {
    const seats = previewSeats(
      draft({ rows: 3, cols: 2, rowCategories: ['SILVER', 'SILVER', 'GOLD'], gaps: new Set(['2:1', '2:2']) }),
    );
    expect(seats.map((s) => s.seatId)).toEqual(['A1', 'A2', 'C1', 'C2']);
    expect(countByCategory(seats)).toEqual({ SILVER: 2, GOLD: 2 });
  });
});

describe('editing', () => {
  it('toggles aisles and gaps on and off', () => {
    let d = toggleAisle(draft(), 3);
    expect(d.aisleColumns.has(3)).toBe(true);
    d = toggleAisle(d, 3);
    expect(d.aisleColumns.size).toBe(0);
    d = toggleGap(toggleGap(d, 1, 2), 2, 4);
    expect([...d.gaps]).toEqual(['1:2', '2:4']);
    expect(toggleGap(d, 1, 2).gaps.has('1:2')).toBe(false);
  });

  it('sets a row category', () => {
    expect(setRowCategory(draft(), 2, 'SILVER').rowCategories).toEqual(['GOLD', 'SILVER']);
  });

  it('resizing keeps what fits; new rows copy the last category', () => {
    const d = draft({ aisleColumns: new Set([2, 5]), gaps: new Set(['1:1', '2:4', '2:1']) });

    const smaller = resize(d, 1, 4);
    expect(smaller.rowCategories).toEqual(['GOLD']);
    expect([...smaller.aisleColumns]).toEqual([2]);
    expect([...smaller.gaps]).toEqual(['1:1']);

    expect(resize(d, 4, 5).rowCategories).toEqual(['GOLD', 'RECLINER', 'RECLINER', 'RECLINER']);
  });
});

describe('fromLayout ↔ toRequest', () => {
  it('rebuilding a saved layout gives the same seats (round trip)', () => {
    const original = draft({ rows: 4, cols: 6, rowCategories: ['SILVER', 'SILVER', 'GOLD', 'RECLINER'] });
    const edited = toggleGap(toggleGap(toggleAisle(original, 4), 1, 1), 4, 6);
    const empty = toggleGap(toggleGap(toggleGap(toggleGap(toggleGap(edited, 2, 1), 2, 2), 2, 3), 2, 5), 2, 6);
    const seats = previewSeats(empty);

    const rebuilt = fromLayout({ rows: 4, cols: 6, seatCount: seats.length, seats });

    expect(previewSeats(rebuilt)).toEqual(seats);
    expect([...rebuilt.aisleColumns]).toEqual([4]);
    expect(rebuilt.rowCategories).toEqual(['SILVER', 'SILVER', 'GOLD', 'RECLINER']);
  });

  it('sends sorted aisles and gaps, one category per row', () => {
    const d = toggleGap(toggleGap(toggleAisle(toggleAisle(draft(), 4), 2), 2, 3), 1, 5);
    expect(toRequest(d)).toEqual({
      rows: 2,
      cols: 5,
      rowCategories: ['GOLD', 'RECLINER'],
      aisleColumns: [2, 4],
      gaps: [
        { row: 1, col: 5 },
        { row: 2, col: 3 },
      ],
    });
  });
});

describe('validateLayout mirrors the server', () => {
  it('a new draft is valid', () => {
    expect(validateLayout(newDraft())).toEqual([]);
  });

  it('rejects sizes out of range, too many gaps and a layout without seats', () => {
    expect(validateLayout(draft({ rows: 27 }))).toEqual(['Use 1 to 26 rows (A to Z).']);
    expect(validateLayout(draft({ cols: 0 }))).toEqual(['Use 1 to 50 columns.']);
    const manyGaps = new Set(
      Array.from({ length: MAX_GAPS + 1 }, (_, i) => cellKey(1 + (i % 26), 1 + (i % 50))),
    );
    expect(validateLayout(draft({ rows: 26, cols: 50, gaps: manyGaps, rowCategories: [] }))).toContain(
      'Use at most 500 gaps; turn whole empty columns into aisles instead.',
    );
    expect(validateLayout(draft({ aisleColumns: new Set([1, 2, 3, 4, 5]) }))).toEqual([
      'The layout has no seats: remove some aisles or gaps.',
    ]);
  });
});
