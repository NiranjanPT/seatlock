import { memo, useCallback, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import type { LayoutSeat, Prices, SeatCategory } from '../../api/catalogApi';
import type { SeatView } from '../../live/seatState';
import { CATEGORY_LABEL, CATEGORY_STYLE, seatLabel, VIEW_STYLE, VIEW_SYMBOL } from './seatLabels';
import { NAVIGATION_KEYS, buildSeatGrid, moveFocus, type NavigationKey } from './seatNavigation';

interface SeatProps {
  seatId: string;
  number: number;
  category: SeatCategory;
  label: string;
  view: SeatView;
  /** Just refused by the server (409 seats-unavailable): drawn with a red ring */
  flagged: boolean;
  /** Roving tabindex: exactly one seat is in the Tab order */
  focusable: boolean;
  gridRow: number;
  gridColumn: number;
  onToggle: (seatId: string) => void;
  onFocusSeat: (seatId: string) => void;
}

/**
 * One seat. Memoized with primitive props and stable callbacks: a live update for two seats re-renders those two
 * buttons, not the few hundred others.
 */
const Seat = memo(function Seat({
  seatId,
  number,
  category,
  label,
  view,
  flagged,
  focusable,
  gridRow,
  gridColumn,
  onToggle,
  onFocusSeat,
}: SeatProps) {
  const pickable = view === 'available' || view === 'selected';
  return (
    <div role="gridcell" style={{ gridRow, gridColumn }} className="flex justify-center">
      <button
        type="button"
        data-seat-id={seatId}
        tabIndex={focusable ? 0 : -1}
        aria-label={label}
        aria-pressed={pickable ? view === 'selected' : undefined}
        // Not `disabled`: keyboard and screen-reader users can still reach a taken seat and hear its state
        aria-disabled={pickable ? undefined : true}
        onClick={() => onToggle(seatId)}
        onFocus={() => onFocusSeat(seatId)}
        className={`flex h-8 w-full min-w-7 items-center justify-center gap-0.5 text-xs font-semibold tabular-nums transition-colors ${CATEGORY_STYLE[category]} ${VIEW_STYLE[view]} ${flagged ? 'ring-2 ring-red-500 ring-offset-1' : ''}`}
      >
        <span aria-hidden="true">{VIEW_SYMBOL[view]}</span>
        <span aria-hidden="true">{number}</span>
      </button>
    </div>
  );
});

/** A seat in the read-only preview: a labelled cell, not a button (nothing to pick). */
const StaticSeat = memo(function StaticSeat({ seat, label }: { seat: LayoutSeat; label: string }) {
  return (
    <div
      role="gridcell"
      aria-label={label}
      style={{ gridRow: seat.gridRow, gridColumn: seat.gridCol + 1 }}
      className="flex justify-center"
    >
      <span
        aria-hidden="true"
        className={`flex h-8 w-full min-w-7 items-center justify-center bg-white text-xs font-semibold tabular-nums ${CATEGORY_STYLE[seat.category]}`}
      >
        {seat.number}
      </span>
    </div>
  );
});

const NO_VIEWS: Readonly<Record<string, SeatView>> = {};
const NO_FLAGS: ReadonlySet<string> = new Set();
const ignore = () => {};

export interface SeatMapProps {
  seats: readonly LayoutSeat[];
  cols: number;
  prices: Prices;
  views?: Readonly<Record<string, SeatView>>;
  flagged?: ReadonlySet<string>;
  onToggle?: (seatId: string) => void;
  /**
   * Draw the layout only (the admin's seat-layout preview): seats are labelled cells, not buttons, with no state and
   * no keyboard navigation, and the grid says `aria-readonly`.
   */
  readOnly?: boolean;
  /** The grid's accessible name */
  label?: string;
}

/**
 * The seat grid, drawn from the catalog layout: each seat at its 1-based `gridRow`/`gridCol`, so aisles and gaps stay
 * empty cells. Column 1 and the last column hold the row letters.
 *
 * Accessibility: an ARIA grid (rows → row header + cells, each cell a button). One button is focusable at a time
 * (roving tabindex), so Tab enters and leaves the map in one step instead of hundreds; arrow keys move between seats
 * (skipping gaps), Home/End jump to the row's ends, Enter/Space (native button) toggles.
 */
export function SeatMap({
  seats,
  cols,
  prices,
  views = NO_VIEWS,
  flagged = NO_FLAGS,
  onToggle = ignore,
  readOnly = false,
  label = 'Seat map',
}: SeatMapProps) {
  const grid = useMemo(() => buildSeatGrid(seats), [seats]);
  const [focusedId, setFocusedId] = useState<string | null>(null);
  const containerRef = useRef<HTMLDivElement>(null);
  const activeId = focusedId !== null && grid.position.has(focusedId) ? focusedId : grid.rows[0]?.[0]?.seatId;

  const onFocusSeat = useCallback((seatId: string) => setFocusedId(seatId), []);

  const onKeyDown = (event: KeyboardEvent<HTMLDivElement>) => {
    if (!NAVIGATION_KEYS.has(event.key)) return;
    const from = (event.target as HTMLElement).dataset.seatId;
    if (!from) return;
    event.preventDefault(); // arrows would scroll the page
    const to = moveFocus(grid, from, event.key as NavigationKey);
    setFocusedId(to);
    containerRef.current?.querySelector<HTMLButtonElement>(`[data-seat-id="${to}"]`)?.focus();
  };

  const lastColumn = cols + 2;
  return (
    <div className="overflow-x-auto pb-2">
      <div aria-hidden="true" className="mx-auto mb-6 w-3/4 max-w-md">
        <div className="h-1.5 rounded-full bg-slate-400" />
        <p className="mt-1 text-center text-xs tracking-widest text-slate-500 uppercase">Screen this way</p>
      </div>
      <div
        ref={containerRef}
        role="grid"
        aria-label={label}
        aria-readonly={readOnly || undefined}
        tabIndex={-1}
        onKeyDown={readOnly ? undefined : onKeyDown}
        className="mx-auto grid w-max gap-x-1 gap-y-1.5"
        style={{ gridTemplateColumns: `1.5rem repeat(${cols}, minmax(1.75rem, 2.25rem)) 1.5rem` }}
      >
        {grid.rows.map((row) => {
          const first = row[0]!;
          return (
            <div role="row" key={first.gridRow} className="contents">
              <div
                role="rowheader"
                style={{ gridRow: first.gridRow, gridColumn: 1 }}
                className="self-center text-center text-xs font-semibold text-slate-500"
              >
                {first.rowLabel}
              </div>
              {row.map((seat) => {
                if (readOnly) {
                  return (
                    <StaticSeat
                      key={seat.seatId}
                      seat={seat}
                      label={`Row ${seat.rowLabel}, seat ${seat.number}, ${CATEGORY_LABEL[seat.category]}`}
                    />
                  );
                }
                const view = views[seat.seatId] ?? 'available';
                const isFlagged = flagged.has(seat.seatId);
                return (
                  <Seat
                    key={seat.seatId}
                    seatId={seat.seatId}
                    number={seat.number}
                    category={seat.category}
                    label={seatLabel(seat, prices[seat.category], view, isFlagged)}
                    view={view}
                    flagged={isFlagged}
                    focusable={seat.seatId === activeId}
                    gridRow={seat.gridRow}
                    gridColumn={seat.gridCol + 1}
                    onToggle={onToggle}
                    onFocusSeat={onFocusSeat}
                  />
                );
              })}
              <div
                aria-hidden="true"
                style={{ gridRow: first.gridRow, gridColumn: lastColumn }}
                className="self-center text-center text-xs font-semibold text-slate-400"
              >
                {first.rowLabel}
              </div>
            </div>
          );
        })}
      </div>
    </div>
  );
}
