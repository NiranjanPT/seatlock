import type { LayoutSeat, SeatCategory } from '../../api/catalogApi';
import type { SeatView } from '../../live/seatState';
import { formatPrice } from '../../lib/format';

export const CATEGORY_ORDER: readonly SeatCategory[] = ['SILVER', 'GOLD', 'RECLINER'];

export const CATEGORY_LABEL: Record<SeatCategory, string> = {
  SILVER: 'Silver',
  GOLD: 'Gold',
  RECLINER: 'Recliner',
};

/**
 * Category = colour **and** border shape, so it does not rely on colour vision alone (WCAG 1.4.1): Silver a thin solid
 * border, Gold a double border, Recliner a wide seat with a rounded back.
 */
export const CATEGORY_STYLE: Record<SeatCategory, string> = {
  SILVER: 'border-2 border-solid border-sky-500 rounded-md',
  GOLD: 'border-4 border-double border-amber-500 rounded-md',
  RECLINER: 'border-2 border-solid border-violet-600 rounded-t-xl rounded-b-sm',
};

/** Swatch colours for the legend and the price list. */
export const CATEGORY_SWATCH: Record<SeatCategory, string> = {
  SILVER: 'bg-sky-100',
  GOLD: 'bg-amber-100',
  RECLINER: 'bg-violet-100',
};

/** Status = fill **and** a symbol or pattern. */
export const VIEW_STYLE: Record<SeatView, string> = {
  available: 'bg-white text-slate-800 hover:bg-slate-100',
  selected: 'bg-brand-600 text-white',
  yours: 'bg-emerald-600 text-white ring-2 ring-emerald-300',
  // Diagonal stripes: "taken for now"
  held: 'text-slate-500 bg-[repeating-linear-gradient(45deg,var(--color-slate-200)_0_3px,var(--color-white)_3px_6px)] cursor-not-allowed',
  booked: 'bg-slate-700 text-slate-300 cursor-not-allowed',
};

/** The symbol shown next to the seat number (decorative; the aria-label says it in words). */
export const VIEW_SYMBOL: Record<SeatView, string> = {
  available: '',
  selected: '✓',
  yours: '★',
  held: '',
  booked: '✕',
};

export const VIEW_LABEL: Record<SeatView, string> = {
  available: 'available',
  selected: 'selected',
  yours: 'held by you',
  held: 'held by someone else',
  booked: 'booked',
};

export const LEGEND: readonly { view: SeatView; label: string }[] = [
  { view: 'available', label: 'Available' },
  { view: 'selected', label: 'Selected' },
  { view: 'yours', label: 'Your hold' },
  { view: 'held', label: 'Held by others' },
  { view: 'booked', label: 'Booked' },
];

/** `A7` / `A7 and A8` / `A7, A8 and A9` */
export function seatList(seatIds: readonly string[]): string {
  if (seatIds.length <= 1) return seatIds.join('');
  return `${seatIds.slice(0, -1).join(', ')} and ${seatIds[seatIds.length - 1]}`;
}

/** `Row A, seat 7, Gold, ₹250.00, available` */
export function seatLabel(
  seat: LayoutSeat,
  price: number | undefined,
  view: SeatView,
  flagged = false,
): string {
  const parts = [`Row ${seat.rowLabel}`, `seat ${seat.number}`, CATEGORY_LABEL[seat.category]];
  if (price !== undefined) parts.push(formatPrice(price));
  parts.push(flagged && view !== 'selected' ? `${VIEW_LABEL[view]}, just taken` : VIEW_LABEL[view]);
  return parts.join(', ');
}
