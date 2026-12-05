import type { LayoutSeat } from '../../api/catalogApi';

/**
 * Arrow-key movement on the seat map (pure, unit-tested). The layout is a sparse grid: aisles and gaps are empty
 * cells and whole grid rows can be empty, so "one to the left" means the nearest *seat* to the left, and "one row
 * down" means the next row that has seats, at the seat whose column is closest.
 */
export interface SeatGrid {
  /** Rows that have seats, front first; each sorted left to right */
  rows: LayoutSeat[][];
  /** seatId → [row index in `rows`, index in that row] */
  position: Map<string, [number, number]>;
}

export function buildSeatGrid(seats: readonly LayoutSeat[]): SeatGrid {
  const byRow = new Map<number, LayoutSeat[]>();
  for (const seat of seats) {
    const row = byRow.get(seat.gridRow) ?? [];
    row.push(seat);
    byRow.set(seat.gridRow, row);
  }
  const rows = [...byRow.entries()]
    .sort(([a], [b]) => a - b)
    .map(([, row]) => row.sort((a, b) => a.gridCol - b.gridCol));
  const position = new Map<string, [number, number]>();
  rows.forEach((row, r) => row.forEach((seat, c) => position.set(seat.seatId, [r, c])));
  return { rows, position };
}

export type NavigationKey = 'ArrowLeft' | 'ArrowRight' | 'ArrowUp' | 'ArrowDown' | 'Home' | 'End';

export const NAVIGATION_KEYS: ReadonlySet<string> = new Set<NavigationKey>([
  'ArrowLeft',
  'ArrowRight',
  'ArrowUp',
  'ArrowDown',
  'Home',
  'End',
]);

/** The seat the focus moves to, or the same seat at an edge (focus never leaves the map by arrow keys). */
export function moveFocus(grid: SeatGrid, seatId: string, key: NavigationKey): string {
  const at = grid.position.get(seatId);
  if (!at) return grid.rows[0]?.[0]?.seatId ?? seatId;
  const [r, c] = at;
  const row = grid.rows[r]!;
  switch (key) {
    case 'ArrowLeft':
      return row[Math.max(0, c - 1)]!.seatId;
    case 'ArrowRight':
      return row[Math.min(row.length - 1, c + 1)]!.seatId;
    case 'Home':
      return row[0]!.seatId;
    case 'End':
      return row[row.length - 1]!.seatId;
    case 'ArrowUp':
    case 'ArrowDown': {
      const target = grid.rows[key === 'ArrowUp' ? r - 1 : r + 1];
      if (!target) return seatId;
      const col = row[c]!.gridCol;
      // Closest column; on a tie the left one, so moving down and up again returns to where you were
      let best = target[0]!;
      for (const seat of target) {
        if (Math.abs(seat.gridCol - col) < Math.abs(best.gridCol - col)) best = seat;
      }
      return best.seatId;
    }
  }
}
