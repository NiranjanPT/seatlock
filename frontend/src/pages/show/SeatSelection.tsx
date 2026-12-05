import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Link } from 'react-router';
import { bookingKeys, createHold, getMyHold, releaseHold, type Hold } from '../../api/bookingApi';
import type { LayoutSeat, Prices, ShowDetails } from '../../api/catalogApi';
import { ProblemType, toProblem } from '../../api/problem';
import { QueryError } from '../../components/QueryError';
import { toast } from '../../components/toastStore';
import { Button, Skeleton } from '../../components/ui';
import { isSelectable, seatViewOf, type LiveSeatsState, type SeatView } from '../../live/seatState';
import { useLiveSeats, type ConnectionStatus } from '../../live/useLiveSeats';
import { formatPrice } from '../../lib/format';
import { serverNow } from '../../lib/serverClock';
import { formatCountdown, useCountdown, useServerNow } from '../../lib/useServerTime';
import {
  CATEGORY_LABEL,
  CATEGORY_ORDER,
  CATEGORY_STYLE,
  CATEGORY_SWATCH,
  LEGEND,
  seatList,
  VIEW_STYLE,
  VIEW_SYMBOL,
} from './seatLabels';
import { SeatMap } from './SeatMap';

/**
 * How often HELD seats are re-checked against their heldUntil (an expired hold's seat is offered again). Every second,
 * like the countdown: with 5 s the holder's own map lagged up to 5 s behind "Your hold expired" (found in the P10
 * manual check). Cheap, because only seats whose view changes re-render (memoized).
 */
const EXPIRY_RECHECK_MS = 1_000;

/**
 * The signed-in part of the seat page: the live map, the selection, and the user's hold with its countdown. One
 * active hold per user and show (server rule): while it exists the selection is locked, and a reload restores it from
 * `GET holds/me`.
 */
export function SeatSelection({ show }: { show: ShowDetails }) {
  const showId = show.id;
  const queryClient = useQueryClient();
  const holdKey = bookingKeys.myHold(showId);
  const myHoldQuery = useQuery({ queryKey: holdKey, queryFn: () => getMyHold(showId) });
  const myHold = myHoldQuery.data ?? null;

  const [selected, setSelected] = useState<string[]>([]);
  const [notice, setNotice] = useState<string | null>(null);
  const [alert, setAlert] = useState<string | null>(null);
  const [flagged, setFlagged] = useState<string[]>([]);

  // Read by callbacks that live events invoke between renders
  const selectedRef = useRef(selected);
  const myHoldRef = useRef(myHold);
  /** Seats of our own POST holds in flight: our HELD update can arrive before the HTTP response */
  const pendingRef = useRef<readonly string[]>([]);
  useEffect(() => {
    selectedRef.current = selected;
    myHoldRef.current = myHold;
  });

  /** A seat the user had selected was held or booked by someone else: drop it and say so. */
  const dropTakenSeats = useCallback((state: LiveSeatsState) => {
    const context = { selected: new Set<string>(), myHold: myHoldRef.current, now: serverNow() };
    const taken = selectedRef.current.filter(
      (id) => !pendingRef.current.includes(id) && !isSelectable(id, state.seats[id], context),
    );
    if (taken.length === 0) return;
    setSelected((current) => current.filter((id) => !taken.includes(id)));
    setNotice(
      `${seatList(taken)} ${taken.length === 1 ? 'was' : 'were'} just taken by someone else and removed from your selection.`,
    );
  }, []);

  const live = useLiveSeats(showId, { enabled: true, onChange: dropTakenSeats });
  const now = useServerNow(EXPIRY_RECHECK_MS);

  const layoutById = useMemo(
    () => new Map(show.layout.seats.map((seat) => [seat.seatId, seat] as const)),
    [show.layout.seats],
  );
  const layoutOrder = useCallback(
    (ids: readonly string[]) => show.layout.seats.map((seat) => seat.seatId).filter((id) => ids.includes(id)),
    [show.layout.seats],
  );

  const views = useMemo(() => {
    const context = { selected: new Set(selected), myHold, now };
    const result: Record<string, SeatView> = {};
    for (const seat of show.layout.seats) {
      result[seat.seatId] = seatViewOf(seat.seatId, live.state.seats[seat.seatId], context);
    }
    return result;
  }, [show.layout.seats, live.state.seats, selected, myHold, now]);

  const maxSeats = live.state.maxSeatsPerHold;

  const holdMutation = useMutation({
    mutationFn: (seatIds: string[]) => createHold(showId, seatIds),
    onMutate: (seatIds) => {
      pendingRef.current = seatIds;
      setAlert(null);
      setNotice(null);
      setFlagged([]);
    },
    onSuccess: (hold) => {
      queryClient.setQueryData<Hold | null>(holdKey, hold);
      setSelected([]);
    },
    onError: (error) => {
      const problem = toProblem(error);
      if (problem.type === ProblemType.seatsUnavailable) {
        const taken = problem.seatIds ?? [];
        setFlagged(taken);
        setSelected((current) => current.filter((id) => !taken.includes(id)));
        setAlert(
          `Sorry, ${seatList(taken) || 'some of those seats'} ${taken.length === 1 ? 'was' : 'were'} just taken. Please pick other seats.`,
        );
        live.refresh();
      } else if (problem.type === ProblemType.activeHoldExists) {
        setAlert('You already hold seats for this show. Here they are.');
        void queryClient.invalidateQueries({ queryKey: holdKey });
      } else if (problem.type === ProblemType.showStarted) {
        setAlert('This show has already started, so seats can no longer be booked.');
      } else if (problem.status === 429) {
        setAlert(`Too many attempts. Please try again in ${problem.retryAfterSeconds ?? 'a few'} seconds.`);
      } else if (problem.status === 400) {
        setAlert(problem.errors?.seatIds ?? problem.detail);
      } else {
        toast.problem(problem);
      }
    },
    onSettled: () => {
      pendingRef.current = [];
    },
  });

  const releaseMutation = useMutation({
    mutationFn: (holdId: string) => releaseHold(showId, holdId),
    onSuccess: () => {
      queryClient.setQueryData<Hold | null>(holdKey, null);
      setAlert(null);
      setNotice('Your seats were released.');
    },
    onError: (error) => {
      const problem = toProblem(error);
      if (problem.type === ProblemType.holdConverted) {
        setAlert('These seats are already booked: see My bookings.');
        queryClient.setQueryData<Hold | null>(holdKey, null);
      } else {
        toast.problem(problem);
      }
    },
  });

  const onExpire = () => {
    queryClient.setQueryData<Hold | null>(holdKey, null);
    setNotice(null);
    setAlert('Your hold expired and the seats were released. You can choose seats again.');
    live.refresh();
  };

  // A stable onToggle for the memoized seats; the logic reads the latest render's values
  const toggleRef = useRef<(seatId: string) => void>(() => {});
  useEffect(() => {
    toggleRef.current = (seatId) => {
      if (myHold) {
        setNotice('You are holding seats for this show. Release them to choose different seats.');
        return;
      }
      if (holdMutation.isPending) return;
      const view = views[seatId];
      if (view === 'selected') {
        setSelected((current) => current.filter((id) => id !== seatId));
      } else if (view === 'available') {
        if (maxSeats !== null && selected.length >= maxSeats) {
          setNotice(`You can hold up to ${maxSeats} seats at a time.`);
          return;
        }
        setNotice(null);
        setSelected((current) => [...current, seatId]);
      }
    };
  });
  const onToggle = useCallback((seatId: string) => toggleRef.current(seatId), []);

  if (myHoldQuery.isError) {
    return <QueryError error={myHoldQuery.error} onRetry={() => void myHoldQuery.refetch()} />;
  }
  if (!live.state.loaded) {
    if (live.loadError) return <QueryError error={live.loadError} onRetry={live.refresh} />;
    return (
      <div aria-busy="true" aria-label="Loading seats" className="space-y-2">
        <Skeleton className="mx-auto h-4 w-1/2" />
        <Skeleton className="h-64 w-full" />
      </div>
    );
  }

  const orderedSelection = layoutOrder(selected);
  const total = orderedSelection.reduce((sum, id) => sum + priceOf(layoutById.get(id), show.prices), 0);

  return (
    <div className="grid gap-8 lg:grid-cols-[1fr_20rem]">
      <div className="min-w-0 rounded-xl border border-slate-200 bg-white p-4">
        <div className="mb-4 flex flex-wrap items-center justify-between gap-2">
          <h2 className="text-lg font-semibold">Choose your seats</h2>
          <ConnectionBadge status={live.connection} />
        </div>
        <SeatMap
          seats={show.layout.seats}
          cols={show.layout.cols}
          prices={show.prices}
          views={views}
          flagged={new Set(flagged)}
          onToggle={onToggle}
        />
        <Legend prices={show.prices} seats={show.layout.seats} />
      </div>

      <aside className="space-y-4" aria-label="Your seats">
        <p role="status" className="min-h-5 text-sm text-slate-700">
          {notice}
        </p>
        {alert && (
          <p role="alert" className="rounded-md bg-amber-50 p-3 text-sm text-amber-900">
            {alert}
          </p>
        )}
        {myHold ? (
          <HoldPanel
            hold={myHold}
            showId={showId}
            layoutById={layoutById}
            prices={show.prices}
            onExpire={onExpire}
            releasing={releaseMutation.isPending}
            onRelease={() => releaseMutation.mutate(myHold.holdId)}
          />
        ) : (
          <section className="rounded-xl border border-slate-200 bg-white p-4">
            <h2 className="font-semibold">Your selection</h2>
            {orderedSelection.length === 0 ? (
              <p className="mt-2 text-sm text-slate-600">
                Pick seats on the map
                {maxSeats !== null && ` (up to ${maxSeats})`}.
              </p>
            ) : (
              <SeatLines seatIds={orderedSelection} layoutById={layoutById} prices={show.prices} />
            )}
            <p className="mt-3 flex justify-between border-t border-slate-200 pt-3 font-semibold">
              <span>Total</span>
              <span data-testid="selection-total">{formatPrice(total)}</span>
            </p>
            <Button
              className="mt-4 w-full"
              disabled={orderedSelection.length === 0}
              loading={holdMutation.isPending}
              onClick={() => holdMutation.mutate(orderedSelection)}
            >
              {orderedSelection.length > 0
                ? `Hold ${orderedSelection.length} ${orderedSelection.length === 1 ? 'seat' : 'seats'}`
                : 'Hold seats'}
            </Button>
          </section>
        )}
      </aside>
    </div>
  );
}

function priceOf(seat: LayoutSeat | undefined, prices: Prices): number {
  return seat ? (prices[seat.category] ?? 0) : 0;
}

export function SeatLines({
  seatIds,
  layoutById,
  prices,
}: {
  seatIds: readonly string[];
  layoutById: ReadonlyMap<string, LayoutSeat>;
  prices: Prices;
}) {
  return (
    <ul className="mt-2 space-y-1 text-sm">
      {seatIds.map((id) => {
        const seat = layoutById.get(id);
        return (
          <li key={id} className="flex justify-between">
            <span>
              {id}
              {seat && <span className="text-slate-500"> · {CATEGORY_LABEL[seat.category]}</span>}
            </span>
            <span>{formatPrice(priceOf(seat, prices))}</span>
          </li>
        );
      })}
    </ul>
  );
}

/** Spoken only when the wording changes (minute marks, then 30 and 10 s), not every second. */
function countdownAnnouncement(seconds: number): string {
  if (seconds <= 0) return 'Your hold has expired.';
  if (seconds <= 10) return 'Less than 10 seconds left on your hold.';
  if (seconds <= 30) return 'Less than 30 seconds left on your hold.';
  const minutes = Math.ceil(seconds / 60);
  return `${minutes} ${minutes === 1 ? 'minute' : 'minutes'} left on your hold.`;
}

export function HoldCountdown({ expiresAt, onExpire }: { expiresAt: string; onExpire: () => void }) {
  const seconds = useCountdown(expiresAt, onExpire) ?? 0;
  return (
    <div>
      <p className="text-sm text-slate-600">Seats held for</p>
      <p
        role="timer"
        aria-label={`Time left: ${formatCountdown(seconds)}`}
        className={`text-3xl font-bold tabular-nums ${seconds <= 60 ? 'text-red-700' : 'text-slate-900'}`}
      >
        {formatCountdown(seconds)}
      </p>
      <p aria-live="polite" className="sr-only">
        {countdownAnnouncement(seconds)}
      </p>
    </div>
  );
}

function HoldPanel({
  hold,
  showId,
  layoutById,
  prices,
  onExpire,
  onRelease,
  releasing,
}: {
  hold: Hold;
  showId: string;
  layoutById: ReadonlyMap<string, LayoutSeat>;
  prices: Prices;
  onExpire: () => void;
  onRelease: () => void;
  releasing: boolean;
}) {
  return (
    <section className="rounded-xl border-2 border-emerald-600 bg-white p-4">
      <h2 className="font-semibold">Your hold</h2>
      <div className="mt-2">
        <HoldCountdown expiresAt={hold.expiresAt} onExpire={onExpire} />
      </div>
      <SeatLines seatIds={hold.seatIds} layoutById={layoutById} prices={prices} />
      <p className="mt-3 flex justify-between border-t border-slate-200 pt-3 font-semibold">
        <span>Total</span>
        <span>{formatPrice(hold.amount)}</span>
      </p>
      <Link
        to={`/shows/${showId}/checkout`}
        className="bg-brand-600 hover:bg-brand-700 mt-4 block rounded-md px-4 py-2 text-center text-sm font-semibold text-white"
      >
        Continue to checkout
      </Link>
      <Button variant="secondary" className="mt-2 w-full" loading={releasing} onClick={onRelease}>
        Release seats
      </Button>
    </section>
  );
}

const CONNECTION_TEXT: Record<ConnectionStatus, string> = {
  connecting: 'Connecting…',
  live: 'Live',
  reconnecting: 'Reconnecting…',
};

function ConnectionBadge({ status }: { status: ConnectionStatus }) {
  return (
    <span
      role="status"
      aria-label={`Seat updates: ${CONNECTION_TEXT[status]}`}
      className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-0.5 text-xs font-semibold ${status === 'live' ? 'bg-emerald-50 text-emerald-800' : 'bg-amber-50 text-amber-900'}`}
    >
      <span
        aria-hidden="true"
        className={`size-2 rounded-full ${status === 'live' ? 'bg-emerald-500' : 'animate-pulse bg-amber-500'}`}
      />
      {CONNECTION_TEXT[status]}
      {status !== 'live' && <span className="font-normal"> · seats may be out of date</span>}
    </span>
  );
}

function Legend({ prices, seats }: { prices: Prices; seats: readonly LayoutSeat[] }) {
  const present = CATEGORY_ORDER.filter((category) => seats.some((seat) => seat.category === category));
  return (
    <div className="mt-6 space-y-3 border-t border-slate-200 pt-4 text-sm">
      <ul aria-label="Seat status legend" className="flex flex-wrap gap-x-4 gap-y-2">
        {LEGEND.map(({ view, label }) => (
          <li key={view} className="flex items-center gap-1.5">
            <span
              aria-hidden="true"
              className={`flex size-5 items-center justify-center rounded border border-slate-400 text-[10px] ${VIEW_STYLE[view]}`}
            >
              {VIEW_SYMBOL[view]}
            </span>
            {label}
          </li>
        ))}
      </ul>
      <ul aria-label="Seat categories" className="flex flex-wrap gap-x-4 gap-y-2">
        {present.map((category) => (
          <li key={category} className="flex items-center gap-1.5">
            <span
              aria-hidden="true"
              className={`size-5 ${CATEGORY_SWATCH[category]} ${CATEGORY_STYLE[category]}`}
            />
            {CATEGORY_LABEL[category]}
            {prices[category] !== undefined && ` ${formatPrice(prices[category])}`}
          </li>
        ))}
      </ul>
    </div>
  );
}
