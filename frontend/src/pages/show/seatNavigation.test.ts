import { describe, expect, it } from 'vitest';
import { layoutSeats } from '../../test/booking';
import { buildSeatGrid, moveFocus } from './seatNavigation';

const grid = buildSeatGrid(layoutSeats());

describe('moveFocus', () => {
  it('moves along a row across the aisle and stops at the ends', () => {
    expect(moveFocus(grid, 'A3', 'ArrowRight')).toBe('A4'); // column 3 → 5: the aisle is skipped
    expect(moveFocus(grid, 'A5', 'ArrowRight')).toBe('A5');
    expect(moveFocus(grid, 'A1', 'ArrowLeft')).toBe('A1');
    expect(moveFocus(grid, 'A3', 'Home')).toBe('A1');
    expect(moveFocus(grid, 'A3', 'End')).toBe('A5');
  });

  it('moves to the closest column of the next row that has seats', () => {
    expect(moveFocus(grid, 'A2', 'ArrowDown')).toBe('B2');
    expect(moveFocus(grid, 'B5', 'ArrowDown')).toBe('C2'); // grid row 3 is empty; column 6 → 5
    expect(moveFocus(grid, 'B3', 'ArrowDown')).toBe('C1'); // column 3: 2 and 5 → the closer one
    expect(moveFocus(grid, 'C1', 'ArrowUp')).toBe('B2');
    expect(moveFocus(grid, 'C1', 'ArrowDown')).toBe('C1');
    expect(moveFocus(grid, 'A1', 'ArrowUp')).toBe('A1');
  });

  it('an unknown seat goes to the first seat', () => {
    expect(moveFocus(grid, 'Z9', 'ArrowRight')).toBe('A1');
  });
});
