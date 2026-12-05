import { useQuery } from '@tanstack/react-query';
import axios from 'axios';
import { Link, useParams } from 'react-router';
import { catalogKeys, catalogStaleTime, getShow, type SeatCategory } from '../../api/catalogApi';
import { useAuthStore } from '../../auth/authStore';
import { loginPath } from '../../auth/redirect';
import { QueryError } from '../../components/QueryError';
import { EmptyState, Skeleton } from '../../components/ui';
import { formatPrice, formatShowDateTime } from '../../lib/format';
import { isUuid } from '../../lib/ids';
import { NotFoundPage } from '../NotFoundPage';

const CATEGORY_ORDER: SeatCategory[] = ['SILVER', 'GOLD', 'RECLINER'];
const CATEGORY_LABEL: Record<SeatCategory, string> = { SILVER: 'Silver', GOLD: 'Gold', RECLINER: 'Recliner' };

function ShowNotFound() {
  return (
    <NotFoundPage title="Show not found" message="This show does not exist or is no longer scheduled." />
  );
}

/**
 * `/shows/:showId`, where the showtime buttons lead. For now it shows the show from the public catalog; the seat map
 * (booking-service, needs a token) replaces the placeholder in the next step.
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
        <EmptyState title="Seat selection is coming soon" icon="💺">
          {sessionStatus === 'authenticated' && <p>You will pick your seats here.</p>}
          {sessionStatus === 'anonymous' && (
            <p>
              <Link to={loginPath(`/shows/${showId}`)} className="text-brand-700 font-semibold underline">
                Log in
              </Link>{' '}
              to choose your seats.
            </p>
          )}
        </EmptyState>
      </div>
    </section>
  );
}
