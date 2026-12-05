import { useRef, useState, type KeyboardEvent } from 'react';
import type { SeatCategory } from '../../../api/catalogApi';
import { CATEGORY_LABEL, CATEGORY_ORDER, CATEGORY_SWATCH } from '../../show/seatLabels';
import { cellKind, rowLabel, type LayoutDraft } from './layoutModel';

const MOVES: Record<string, [number, number]> = {
  ArrowUp: [-1, 0],
  ArrowDown: [1, 0],
  ArrowLeft: [0, -1],
  ArrowRight: [0, 1],
};

/**
 * The editable grid: one select per row (its category), one toggle per column (aisle), and one toggle per cell (gap).
 *
 * Keyboard: the cells are one Tab stop (roving tabindex); arrow keys move between cells, Enter/Space toggles a gap.
 * Up to 26 × 50 = 1,300 cells, so Tab must not visit each one.
 */
export function LayoutGrid({
  draft,
  onCategory,
  onAisle,
  onGap,
}: {
  draft: LayoutDraft;
  onCategory: (row: number, category: SeatCategory) => void;
  onAisle: (col: number) => void;
  onGap: (row: number, col: number) => void;
}) {
  const [active, setActive] = useState<[number, number]>([1, 1]);
  const gridRef = useRef<HTMLDivElement>(null);
  // Keep the roving position inside the grid after a resize
  const activeRow = Math.min(active[0], draft.rows);
  const activeCol = Math.min(active[1], draft.cols);
  const columns = Array.from({ length: draft.cols }, (_, i) => i + 1);
  const rows = Array.from({ length: draft.rows }, (_, i) => i + 1);

  const onKeyDown = (event: KeyboardEvent<HTMLDivElement>) => {
    const move = MOVES[event.key];
    if (!move) return;
    event.preventDefault();
    const row = Math.min(Math.max(activeRow + move[0], 1), draft.rows);
    const col = Math.min(Math.max(activeCol + move[1], 1), draft.cols);
    setActive([row, col]);
    gridRef.current?.querySelector<HTMLButtonElement>(`[data-cell="${row}:${col}"]`)?.focus();
  };

  return (
    <div className="overflow-x-auto pb-2">
      <div
        className="grid w-max gap-1"
        style={{ gridTemplateColumns: `7.5rem repeat(${draft.cols}, 1.75rem)` }}
      >
        {/* Header row: aisle toggles */}
        <div className="self-end text-xs font-semibold text-slate-600">Aisle?</div>
        {columns.map((col) => {
          const aisle = draft.aisleColumns.has(col);
          return (
            <button
              key={col}
              type="button"
              aria-pressed={aisle}
              aria-label={`Column ${col} is an aisle`}
              onClick={() => onAisle(col)}
              className={`h-7 rounded text-[0.65rem] font-semibold tabular-nums ${
                aisle ? 'bg-slate-700 text-white' : 'bg-slate-100 text-slate-600 hover:bg-slate-200'
              }`}
            >
              {col}
            </button>
          );
        })}
      </div>

      <div
        ref={gridRef}
        role="grid"
        aria-label="Seat grid editor"
        tabIndex={-1}
        onKeyDown={onKeyDown}
        className="mt-1 grid w-max gap-1"
        style={{ gridTemplateColumns: `7.5rem repeat(${draft.cols}, 1.75rem)` }}
      >
        {rows.map((row) => {
          const label = rowLabel(row);
          const category = draft.rowCategories[row - 1] ?? 'SILVER';
          return (
            <div role="row" key={row} className="contents">
              <div role="rowheader" className="flex items-center gap-1">
                <span className="w-4 text-xs font-bold text-slate-600">{label}</span>
                <select
                  aria-label={`Category of row ${label}`}
                  value={category}
                  onChange={(e) => onCategory(row, e.target.value as SeatCategory)}
                  className={`h-7 w-full rounded border border-slate-300 px-1 text-xs ${CATEGORY_SWATCH[category]}`}
                >
                  {CATEGORY_ORDER.map((c) => (
                    <option key={c} value={c}>
                      {CATEGORY_LABEL[c]}
                    </option>
                  ))}
                </select>
              </div>
              {columns.map((col) => {
                const kind = cellKind(draft, row, col);
                if (kind === 'aisle') {
                  return (
                    <div
                      role="gridcell"
                      key={col}
                      aria-label={`Row ${label}, column ${col}: aisle`}
                      className="h-7 rounded bg-slate-200/60"
                    />
                  );
                }
                const isActive = row === activeRow && col === activeCol;
                return (
                  <div role="gridcell" key={col}>
                    <button
                      type="button"
                      data-cell={`${row}:${col}`}
                      tabIndex={isActive ? 0 : -1}
                      aria-pressed={kind === 'gap'}
                      aria-label={`Row ${label}, column ${col}: gap`}
                      onFocus={() => setActive([row, col])}
                      onClick={() => onGap(row, col)}
                      className={`h-7 w-full rounded border text-[0.6rem] ${
                        kind === 'gap'
                          ? 'border-dashed border-slate-300 bg-transparent'
                          : `border-slate-400 ${CATEGORY_SWATCH[category]}`
                      }`}
                    />
                  </div>
                );
              })}
            </div>
          );
        })}
      </div>
    </div>
  );
}
