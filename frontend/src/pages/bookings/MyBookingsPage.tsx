import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useSearchParams } from 'react-router';
import { bookingKeys, cancelBooking, getMyBookings, type Booking } from '../../api/bookingApi';
import { ProblemType, toProblem } from '../../api/problem';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { QueryError } from '../../components/QueryError';
import { toast } from '../../components/toastStore';
import { Button, EmptyState, PageHeading, Skeleton } from '../../components/ui';
import { formatPrice, formatShowDateTime } from '../../lib/format';
import { useNow } from '../../lib/useNow';
import { StatusBadge } from './StatusBadge';

/** `?page=` is 1-based for people; anything else counts as page 1. */
function pageFrom(params: URLSearchParams): number {
  const page = Number(params.get('page'));
  return Number.isInteger(page) && page >= 1 && page <= 10_000 ? page : 1;
}

/**
 * `/bookings`: the user's bookings, newest first, one page at a time. A confirmed booking for a show that has not
 * started can be cancelled; the server decides the cut-off (2 h before the show by default) and says so if it is too
 * late.
 */
export function MyBookingsPage() {
  const [params, setParams] = useSearchParams();
  const page = pageFrom(params);
  const queryClient = useQueryClient();
  const now = useNow();
  const bookings = useQuery({
    queryKey: bookingKeys.myBookings(page - 1),
    queryFn: () => getMyBookings(page - 1),
    placeholderData: keepPreviousData,
  });

  const [toCancel, setToCancel] = useState<Booking | null>(null);
  const [cancelError, setCancelError] = useState<string | null>(null);
  const cancel = useMutation({
    mutationFn: (booking: Booking) => cancelBooking(booking.bookingId),
    onSuccess: (cancelled) => {
      queryClient.setQueryData(bookingKeys.booking(cancelled.bookingId), cancelled);
      void queryClient.invalidateQueries({ queryKey: bookingKeys.allMine() });
      setToCancel(null);
      toast.success('Booking cancelled', 'Your seats went back on sale and the amount will be refunded.');
    },
    onError: (error) => {
      const problem = toProblem(error);
      if (
        problem.type === ProblemType.cancellationClosed ||
        problem.type === ProblemType.bookingNotCancellable
      ) {
        // The server's detail states the rule, e.g. "cancellation closes 120 minutes before the show starts"
        setCancelError(problem.detail);
        void queryClient.invalidateQueries({ queryKey: bookingKeys.allMine() });
      } else {
        setToCancel(null);
        toast.problem(problem);
      }
    },
  });

  const goTo = (target: number) => setParams(target > 1 ? { page: String(target) } : {});
  const closeDialog = () => {
    setToCancel(null);
    setCancelError(null);
  };

  return (
    <section>
      <PageHeading>My bookings</PageHeading>
      {bookings.isError && <QueryError error={bookings.error} onRetry={() => void bookings.refetch()} />}
      {bookings.isPending && (
        <div aria-busy="true" aria-label="Loading bookings" className="space-y-3">
          <Skeleton className="h-24 w-full" />
          <Skeleton className="h-24 w-full" />
        </div>
      )}
      {bookings.data && bookings.data.content.length === 0 && page === 1 && (
        <EmptyState title="No bookings yet" icon="🎟️">
          <p>
            <Link to="/" className="text-brand-700 font-semibold underline">
              Find a movie
            </Link>{' '}
            and pick your seats. Your tickets will show up here.
          </p>
        </EmptyState>
      )}
      {bookings.data && bookings.data.content.length === 0 && page > 1 && (
        <EmptyState title="No bookings on this page">
          <button type="button" className="text-brand-700 font-semibold underline" onClick={() => goTo(1)}>
            Go to page 1
          </button>
        </EmptyState>
      )}
      {bookings.data && bookings.data.content.length > 0 && (
        <>
          <ul aria-label="Bookings" className="space-y-3">
            {bookings.data.content.map((booking) => {
              const past = Date.parse(booking.showStartTime) <= now;
              // Two bookings for the same movie must not get identical names for screen readers
              const which = `${booking.movieTitle}, ${formatShowDateTime(booking.showStartTime)}`;
              return (
                <li key={booking.bookingId}>
                  <article
                    aria-labelledby={`booking-${booking.bookingId}`}
                    className="flex flex-col gap-3 rounded-xl border border-slate-200 bg-white p-4 sm:flex-row sm:items-center sm:justify-between"
                  >
                    <div>
                      <div className="flex flex-wrap items-center gap-2">
                        <h2 id={`booking-${booking.bookingId}`} className="font-semibold">
                          {booking.movieTitle}
                        </h2>
                        <StatusBadge status={booking.status} />
                        {past && (
                          <span className="rounded-full border border-slate-300 px-2 py-0.5 text-xs text-slate-600">
                            Past
                          </span>
                        )}
                      </div>
                      <p className="text-sm text-slate-700">{formatShowDateTime(booking.showStartTime)}</p>
                      <p className="text-sm text-slate-600">
                        {booking.theatreName}, {booking.city} · Seats {booking.seatIds.join(', ')} ·{' '}
                        {formatPrice(booking.amount)}
                      </p>
                    </div>
                    <div className="flex gap-2">
                      <Link
                        to={`/bookings/${booking.bookingId}`}
                        aria-label={`${booking.status === 'CONFIRMED' ? 'View ticket' : 'View details'}: ${which}`}
                        className="rounded-md border border-slate-300 px-3 py-2 text-sm font-semibold hover:bg-slate-50"
                      >
                        {booking.status === 'CONFIRMED' ? 'View ticket' : 'View details'}
                      </Link>
                      {booking.status === 'CONFIRMED' && !past && (
                        <Button
                          variant="ghost"
                          aria-label={`Cancel booking: ${which}`}
                          onClick={() => {
                            setCancelError(null);
                            setToCancel(booking);
                          }}
                        >
                          Cancel
                        </Button>
                      )}
                    </div>
                  </article>
                </li>
              );
            })}
          </ul>
          {bookings.data.totalPages > 1 && (
            <nav aria-label="Pagination" className="mt-6 flex items-center justify-between text-sm">
              <Button variant="secondary" disabled={page <= 1} onClick={() => goTo(page - 1)}>
                Previous
              </Button>
              <span>
                Page {page} of {bookings.data.totalPages}
              </span>
              <Button
                variant="secondary"
                disabled={page >= bookings.data.totalPages}
                onClick={() => goTo(page + 1)}
              >
                Next
              </Button>
            </nav>
          )}
        </>
      )}
      {toCancel && (
        <ConfirmDialog
          title="Cancel this booking?"
          confirmLabel="Cancel booking"
          busy={cancel.isPending}
          error={cancelError}
          onConfirm={() => cancel.mutate(toCancel)}
          onClose={closeDialog}
        >
          <p>
            {toCancel.movieTitle}, {formatShowDateTime(toCancel.showStartTime)}, seats{' '}
            {toCancel.seatIds.join(', ')}. The seats go back on sale and {formatPrice(toCancel.amount)} is
            refunded.
          </p>
        </ConfirmDialog>
      )}
    </section>
  );
}
