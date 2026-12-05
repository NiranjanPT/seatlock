import type { BookingStatus, FailureReason, RefundStatus } from '../../api/bookingApi';

/** Badge text and colours: the text carries the meaning, the colour only repeats it. */
export const STATUS_BADGE: Record<BookingStatus, { label: string; className: string }> = {
  CONFIRMED: { label: 'Confirmed', className: 'bg-emerald-100 text-emerald-900' },
  CANCELLED: { label: 'Cancelled', className: 'bg-slate-200 text-slate-800' },
  FAILED: { label: 'Failed', className: 'bg-red-100 text-red-900' },
  PENDING_PAYMENT: { label: 'Pending', className: 'bg-amber-100 text-amber-900' },
};

export const FAILURE_TEXT: Record<FailureReason, string> = {
  PAYMENT_DECLINED: 'The payment was declined. Nothing was charged and the seats were released.',
  PAYMENT_ERROR: 'The payment provider had an error. The seats were released.',
  HOLD_LOST: 'Your hold ended before the payment completed. The seats were released.',
  ABANDONED: 'The checkout did not complete. The seats were released.',
};

export const REFUND_TEXT: Record<RefundStatus, string | null> = {
  NONE: null,
  PENDING: 'A refund is on its way.',
  REFUNDED: 'The amount has been refunded.',
};

/** What the QR code encodes: the ticket code to check at the door, and the booking it belongs to. */
export function ticketQrValue(ticketCode: string, bookingId: string): string {
  return `seatlock:ticket:${ticketCode}:${bookingId}`;
}
