import type { BookingStatus } from '../../api/bookingApi';
import { STATUS_BADGE } from './bookingLabels';

export function StatusBadge({ status }: { status: BookingStatus }) {
  const { label, className } = STATUS_BADGE[status];
  return (
    <span className={`inline-block rounded-full px-2.5 py-0.5 text-xs font-semibold ${className}`}>
      {label}
    </span>
  );
}
