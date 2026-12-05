import { useQuery, useQueryClient } from '@tanstack/react-query';
import axios from 'axios';
import { useMemo, useRef, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { bookingKeys, checkout, getMyHold, type Hold, type PaymentSimulation } from '../../api/bookingApi';
import { catalogKeys, catalogStaleTime, getShow, type ShowDetails } from '../../api/catalogApi';
import { ProblemType, toProblem } from '../../api/problem';
import { QueryError } from '../../components/QueryError';
import { toast, useToastStore } from '../../components/toastStore';
import { Button, EmptyState, PageHeading, Skeleton } from '../../components/ui';
import { checkoutKeyFor, forgetCheckoutKey } from '../../lib/checkoutKeys';
import { formatPrice, formatShowDateTime } from '../../lib/format';
import { isUuid } from '../../lib/ids';
import { NotFoundPage } from '../NotFoundPage';
import { HoldCountdown, SeatLines } from '../show/SeatSelection';

/** Problems after which the hold is gone and the seats are free again: back to the seat map. */
const HOLD_ENDED = new Set<string>([
  ProblemType.holdLost,
  ProblemType.holdExpired,
  ProblemType.holdNotActive,
  ProblemType.checkoutAbandoned,
]);

function errorToast(title: string, detail: string) {
  useToastStore.getState().push({ kind: 'error', title, detail });
}

/**
 * `/shows/:showId/checkout`: the summary of the user's hold and the demo payment. Everything comes from the server
 * (`holds/me`), nothing from router state, so a reload or a second tab shows the same thing.
 */
export function CheckoutPage() {
  const { showId } = useParams();
  if (!isUuid(showId)) return <NotFoundPage title="Show not found" />;
  return <Checkout showId={showId} />;
}

function Checkout({ showId }: { showId: string }) {
  const show = useQuery({
    queryKey: catalogKeys.show(showId),
    queryFn: () => getShow(showId),
    staleTime: catalogStaleTime.show,
  });
  const hold = useQuery({ queryKey: bookingKeys.myHold(showId), queryFn: () => getMyHold(showId) });

  if (show.isError && axios.isAxiosError(show.error) && show.error.response?.status === 404) {
    return <NotFoundPage title="Show not found" />;
  }
  const failed = show.isError ? show : hold.isError ? hold : null;
  if (failed) return <QueryError error={failed.error} onRetry={() => void failed.refetch()} />;
  if (show.isPending || hold.isPending || !show.data) {
    return (
      <div aria-busy="true" aria-label="Loading checkout" className="space-y-3">
        <Skeleton className="h-8 w-1/2" />
        <Skeleton className="h-48 w-full" />
      </div>
    );
  }
  if (!hold.data) {
    return (
      <EmptyState title="No seats on hold" icon="💺">
        <p>
          Your hold may have expired or been released.{' '}
          <Link to={`/shows/${showId}`} className="text-brand-700 font-semibold underline">
            Choose seats
          </Link>
        </p>
      </EmptyState>
    );
  }
  return <CheckoutForm showId={showId} hold={hold.data} show={show.data} />;
}

function CheckoutForm({ showId, hold, show }: { showId: string; hold: Hold; show: ShowDetails }) {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [paying, setPaying] = useState<PaymentSimulation | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const [expired, setExpired] = useState(false);
  // Synchronous guard: state updates are asynchronous, so two quick clicks could both pass a `paying` check
  const inFlight = useRef(false);
  const layoutById = useMemo(
    () => new Map(show.layout.seats.map((seat) => [seat.seatId, seat] as const)),
    [show.layout.seats],
  );
  const seatPage = `/shows/${showId}`;

  const holdGone = () => {
    queryClient.setQueryData<Hold | null>(bookingKeys.myHold(showId), null);
    void navigate(seatPage);
  };

  const pay = async (simulate: PaymentSimulation) => {
    if (inFlight.current) return;
    inFlight.current = true;
    setPaying(simulate);
    setMessage(null);
    // The same key for a retry of this attempt (double click, network error, reload): the server replays
    const key = checkoutKeyFor(hold.holdId, simulate);
    try {
      const { booking, replayed } = await checkout(hold.holdId, simulate, key);
      queryClient.setQueryData(bookingKeys.booking(booking.bookingId), booking);
      queryClient.setQueryData<Hold | null>(bookingKeys.myHold(showId), null);
      void queryClient.invalidateQueries({ queryKey: bookingKeys.allMine() });
      if (replayed) toast.info('Already paid', 'This payment went through earlier; here is your booking.');
      void navigate(`/bookings/${booking.bookingId}`, { replace: true });
    } catch (error) {
      const problem = toProblem(error);
      if (problem.type === ProblemType.paymentDeclined) {
        errorToast('Payment declined', 'Your seats were released. Choose seats again to try once more.');
        holdGone();
      } else if (problem.type === ProblemType.paymentError) {
        errorToast(
          'Payment provider error',
          'Your seats were released and any amount taken will be refunded. Please try again.',
        );
        holdGone();
      } else if (problem.type !== undefined && HOLD_ENDED.has(problem.type)) {
        errorToast('Your hold ended', 'The seats were released. Choose seats again to continue.');
        holdGone();
      } else if (problem.type === ProblemType.holdConverted) {
        toast.info('Already booked', 'These seats are already booked. Find the ticket in My bookings.');
        queryClient.setQueryData<Hold | null>(bookingKeys.myHold(showId), null);
        void navigate('/bookings');
      } else if (problem.type === ProblemType.checkoutInProgress) {
        setMessage(
          'Your payment is still being processed. Press the same button again in a moment to see the result; you will not be charged twice.',
        );
      } else if (problem.status === 429) {
        setMessage(
          `Too many attempts. Please try again in ${problem.retryAfterSeconds ?? 'a few'} seconds; you will not be charged twice.`,
        );
      } else if (problem.status === 0) {
        setMessage(
          'The connection was lost before we heard back. Press the same button again: if the payment went through, you will see your booking, without a second charge.',
        );
      } else {
        if (problem.type === ProblemType.idempotencyKeyReused) forgetCheckoutKey(hold.holdId);
        toast.problem(problem);
      }
    } finally {
      inFlight.current = false;
      setPaying(null);
    }
  };

  const busy = paying !== null;
  return (
    <section className="mx-auto max-w-2xl">
      <Link to={seatPage} className="text-brand-700 mb-4 inline-block text-sm font-semibold hover:underline">
        ← Back to seats
      </Link>
      <PageHeading>Checkout</PageHeading>
      <div className="grid gap-6 sm:grid-cols-[1fr_12rem]">
        <section
          aria-labelledby="summary-heading"
          className="rounded-xl border border-slate-200 bg-white p-4"
        >
          <h2 id="summary-heading" className="text-lg font-semibold">
            {show.movie.title}
          </h2>
          <p className="text-sm text-slate-700">{formatShowDateTime(show.startTime)}</p>
          <p className="text-sm text-slate-600">
            {show.theatre.name}, {show.theatre.city} · {show.screen.name}
          </p>
          <SeatLines seatIds={hold.seatIds} layoutById={layoutById} prices={show.prices} />
          <p className="mt-3 flex justify-between border-t border-slate-200 pt-3 text-lg font-bold">
            <span>Total</span>
            <span>{formatPrice(hold.amount)}</span>
          </p>
        </section>
        <div className="rounded-xl border border-slate-200 bg-white p-4">
          {expired ? (
            <p role="alert" className="text-sm text-red-800">
              Your hold expired.{' '}
              <Link to={seatPage} className="font-semibold underline">
                Choose seats again
              </Link>
            </p>
          ) : (
            <HoldCountdown expiresAt={hold.expiresAt} onExpire={() => setExpired(true)} />
          )}
        </div>
      </div>

      <section
        aria-labelledby="payment-heading"
        aria-busy={busy}
        className="mt-6 rounded-xl border-2 border-dashed border-amber-400 bg-amber-50 p-4"
      >
        <h2 id="payment-heading" className="font-semibold">
          Demo payment
        </h2>
        <p className="mt-1 text-sm text-amber-900">
          No real money moves. Choose the outcome the mock payment provider should return, to see both ends of
          the booking saga.
        </p>
        <div className="mt-4 flex flex-col gap-2 sm:flex-row">
          <Button
            disabled={busy || expired}
            loading={paying === 'SUCCESS'}
            onClick={() => void pay('SUCCESS')}
          >
            Pay {formatPrice(hold.amount)} (simulate success)
          </Button>
          <Button
            variant="secondary"
            disabled={busy || expired}
            loading={paying === 'FAILURE'}
            onClick={() => void pay('FAILURE')}
          >
            Decline (simulate failure)
          </Button>
        </div>
        {message && (
          <p role="alert" className="mt-3 text-sm text-amber-950">
            {message}
          </p>
        )}
      </section>
    </section>
  );
}
