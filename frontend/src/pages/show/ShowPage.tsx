import { useQuery } from '@tanstack/react-query';
import axios from 'axios';
import { Link, useParams } from 'react-router';
import { catalogKeys, catalogStaleTime, getShow } from '../../api/catalogApi';
import { useAuthStore } from '../../auth/authStore';
import { loginPath } from '../../auth/redirect';
import { QueryError } from '../../components/QueryError';
import { Skeleton } from '../../components/ui';
import { formatPrice, formatShowDateTime } from '../../lib/format';
import { isUuid } from '../../lib/ids';
import { NotFoundPage } from '../NotFoundPage';
import { CATEGORY_LABEL, CATEGORY_ORDER } from './seatLabels';
import { SeatSelection } from './SeatSelection';

function ShowNotFound() {
  return (
    <NotFoundPage title="Show not found" message="This show does not exist or is no longer scheduled." />
  );
}

/**
 * `/shows/:showId`, the seat page. The show itself comes from the public catalog, so anyone can see what and where it
 * is; the live seat map needs a token (booking-service), so anonymous visitors are asked to log in first and open no
 * WebSocket. The URL carries only the show id: shareable, and a reload restores everything (a running hold too).
 */
export function ShowPage() {
  const { showId } = useParams();
  if (!isUuid(showId)) return <ShowNotFound />;
  return <ShowSummary showId={showId} />;
}

function ShowSummary({ showId }: { showId: string }) {
  const sessionStatus = useAuthStore((s) => s.status);
  const show = useQuery({
    queryKey: catalogKeys.show(showId),
    queryFn: () => getShow(showId),
    staleTime: catalogStaleTime.show,
  });

  if (show.isError && axios.isAxiosError(show.error) && show.error.response?.status === 404)
    return <ShowNotFound />;
  if (show.isError) return <QueryError error={show.error} onRetry={() => void show.refetch()} />;
  if (show.isPending) {
    return (
      <div aria-busy="true" aria-label="Loading show" className="space-y-3">
        <Skeleton className="h-8 w-1/2" />
        <Skeleton className="h-4 w-1/3" />
        <Skeleton className="h-40 w-full" />
      </div>
    );
  }

  const { movie, theatre, screen, prices, startTime } = show.data;
  const categories = CATEGORY_ORDER.filter((category) => prices[category] !== undefined);
  return (
    <section>
      <Link
        to={`/movies/${movie.id}`}
        className="text-brand-700 mb-4 inline-block text-sm font-semibold hover:underline"
      >
        ← All showtimes
      </Link>
      <h1 className="text-2xl font-bold tracking-tight sm:text-3xl">{movie.title}</h1>
      <p className="mt-2 text-slate-700">{formatShowDateTime(startTime)}</p>
      <p className="text-sm text-slate-600">
        {theatre.name}, {theatre.city} · {screen.name}
      </p>
      <ul aria-label="Prices" className="mt-4 flex flex-wrap gap-2">
        {categories.map((category) => (
          <li key={category} className="rounded-full bg-slate-100 px-3 py-1 text-sm">
            {CATEGORY_LABEL[category]} {formatPrice(prices[category]!)}
          </li>
        ))}
      </ul>
      <div className="mt-8">
        {sessionStatus === 'authenticated' && <SeatSelection key={showId} show={show.data} />}
        {sessionStatus === 'anonymous' && (
          <div className="rounded-xl border border-dashed border-slate-300 bg-white px-6 py-10 text-center">
            <p className="font-semibold">
              <Link to={loginPath(`/shows/${showId}`)} className="text-brand-700 font-semibold underline">
                Log in to choose your seats
              </Link>
            </p>
            <p className="mt-1 text-sm text-slate-600">You will come straight back to this show.</p>
          </div>
        )}
      </div>
    </section>
  );
}
