import type { SeatLayoutInput } from '../../../api/adminApi';
import type { LayoutSeat, SeatCategory, SeatLayout } from '../../../api/catalogApi';

/**
 * The seat-layout builder's model, pure functions only (no React), so the rules are unit-tested directly.
 *
 * It mirrors catalog's `SeatLayoutBuilder` exactly: the API takes a grid (rows × cols), a category per row, aisle
 * columns (empty in every row) and gap cells (single empty cells); rows are labelled A (front) to Z by grid row, and
 * seat numbers count real seats left to right, skipping aisles and gaps. The live preview is built by the same rules,
 * so what the admin sees is what the server stores.
 */

export const MAX_ROWS = 26;
export const MAX_COLS = 50;
/** `SeatLayoutRequest.gaps` is `@Size(max = 500)`. */
export const MAX_GAPS = 500;

export interface LayoutDraft {
  rows: number;
  cols: number;
  /** One per row, index 0 = row A */
  rowCategories: SeatCategory[];
  aisleColumns: ReadonlySet<number>;
  /** Cell keys `row:col`, 1-based */
  gaps: ReadonlySet<string>;
}

export const cellKey = (row: number, col: number) => `${row}:${col}`;

export function rowLabel(row: number): string {
  return String.fromCharCode('A'.charCodeAt(0) + row - 1);
}

/** A sensible start for a new screen: 6 rows of 10, the back two rows Gold. */
export function newDraft(): LayoutDraft {
  return {
    rows: 6,
    cols: 10,
    rowCategories: ['SILVER', 'SILVER', 'SILVER', 'SILVER', 'GOLD', 'GOLD'],
    aisleColumns: new Set(),
    gaps: new Set(),
  };
}

/**
 * Changes the grid size, keeping what still fits: new rows take the last row's category, and aisles and gaps that
 * fall outside the new grid are dropped (the server would reject them).
 */
export function resize(draft: LayoutDraft, rows: number, cols: number): LayoutDraft {
  const last = draft.rowCategories[draft.rowCategories.length - 1] ?? 'SILVER';
  const rowCategories = Array.from({ length: rows }, (_, i) => draft.rowCategories[i] ?? last);
  const aisleColumns = new Set([...draft.aisleColumns].filter((col) => col <= cols));
  const gaps = new Set(
    [...draft.gaps].filter((key) => {
      const [row = 0, col = 0] = key.split(':').map(Number);
      return row <= rows && col <= cols;
    }),
  );
  return { rows, cols, rowCategories, aisleColumns, gaps };
}

export function setRowCategory(draft: LayoutDraft, row: number, category: SeatCategory): LayoutDraft {
  const rowCategories = [...draft.rowCategories];
  rowCategories[row - 1] = category;
  return { ...draft, rowCategories };
}

function toggled<T>(set: ReadonlySet<T>, value: T): Set<T> {
  const next = new Set(set);
  if (next.has(value)) next.delete(value);
  else next.add(value);
  return next;
}

export function toggleAisle(draft: LayoutDraft, col: number): LayoutDraft {
  return { ...draft, aisleColumns: toggled(draft.aisleColumns, col) };
}

export function toggleGap(draft: LayoutDraft, row: number, col: number): LayoutDraft {
  return { ...draft, gaps: toggled(draft.gaps, cellKey(row, col)) };
}

/** What a cell is: a seat, a gap (one empty cell) or part of an aisle (an empty column). */
export function cellKind(draft: LayoutDraft, row: number, col: number): 'seat' | 'gap' | 'aisle' {
  if (draft.aisleColumns.has(col)) return 'aisle';
  return draft.gaps.has(cellKey(row, col)) ? 'gap' : 'seat';
}

/** The seats the server will create, in the same order and with the same ids (`A1`, `A2`, …). */
export function previewSeats(draft: LayoutDraft): LayoutSeat[] {
  const seats: LayoutSeat[] = [];
  for (let row = 1; row <= draft.rows; row++) {
    const label = rowLabel(row);
    const category = draft.rowCategories[row - 1] ?? 'SILVER';
    let number = 0;
    for (let col = 1; col <= draft.cols; col++) {
      if (cellKind(draft, row, col) !== 'seat') continue;
      number += 1;
      seats.push({
        seatId: `${label}${number}`,
        rowLabel: label,
        number,
        gridRow: row,
        gridCol: col,
        category,
      });
    }
  }
  return seats;
}

/** Seats per category, for the summary line. */
export function countByCategory(seats: readonly LayoutSeat[]): Partial<Record<SeatCategory, number>> {
  const counts: Partial<Record<SeatCategory, number>> = {};
  for (const seat of seats) counts[seat.category] = (counts[seat.category] ?? 0) + 1;
  return counts;
}

/**
 * Rebuilds a draft from a saved layout (the API returns only the seats). A column without a seat in any row becomes
 * an aisle; any other empty cell a gap; a row's category is its first seat's. Building it again gives the same seats.
 */
export function fromLayout(layout: SeatLayout): LayoutDraft {
  const occupied = new Set(layout.seats.map((seat) => cellKey(seat.gridRow, seat.gridCol)));
  const usedColumns = new Set(layout.seats.map((seat) => seat.gridCol));
  const aisleColumns = new Set<number>();
  for (let col = 1; col <= layout.cols; col++) if (!usedColumns.has(col)) aisleColumns.add(col);

  const gaps = new Set<string>();
  const rowCategories: SeatCategory[] = [];
  for (let row = 1; row <= layout.rows; row++) {
    const first = layout.seats.find((seat) => seat.gridRow === row);
    // An empty row has no category of its own; it does not matter which one it keeps
    rowCategories.push(first?.category ?? rowCategories[row - 2] ?? 'SILVER');
    for (let col = 1; col <= layout.cols; col++) {
      if (!aisleColumns.has(col) && !occupied.has(cellKey(row, col))) gaps.add(cellKey(row, col));
    }
  }
  return { rows: layout.rows, cols: layout.cols, rowCategories, aisleColumns, gaps };
}

/** The request body for `PUT …/layout`: aisles and gaps sorted, so the same draft always sends the same JSON. */
export function toRequest(draft: LayoutDraft): SeatLayoutInput {
  return {
    rows: draft.rows,
    cols: draft.cols,
    rowCategories: draft.rowCategories.slice(0, draft.rows),
    aisleColumns: [...draft.aisleColumns].sort((a, b) => a - b),
    gaps: [...draft.gaps]
      .map((key) => {
        const [row = 0, col = 0] = key.split(':').map(Number);
        return { row, col };
      })
      .sort((a, b) => a.row - b.row || a.col - b.col),
  };
}

/** The server's rules, checked before sending: each message is a full sentence for the UI. */
export function validateLayout(draft: LayoutDraft): string[] {
  const problems: string[] = [];
  if (!Number.isInteger(draft.rows) || draft.rows < 1 || draft.rows > MAX_ROWS) {
    problems.push(`Use 1 to ${MAX_ROWS} rows (A to Z).`);
  }
  if (!Number.isInteger(draft.cols) || draft.cols < 1 || draft.cols > MAX_COLS) {
    problems.push(`Use 1 to ${MAX_COLS} columns.`);
  }
  if (draft.gaps.size > MAX_GAPS) {
    problems.push(`Use at most ${MAX_GAPS} gaps; turn whole empty columns into aisles instead.`);
  }
  if (problems.length === 0 && previewSeats(draft).length === 0) {
    problems.push('The layout has no seats: remove some aisles or gaps.');
  }
  return problems;
}
