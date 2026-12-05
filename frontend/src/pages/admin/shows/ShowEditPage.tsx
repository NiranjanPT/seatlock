import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useNavigate, useParams } from 'react-router';
import { deleteShow, updateShow, type ShowInput } from '../../../api/adminApi';
import { catalogKeys, getShow } from '../../../api/catalogApi';
import { ProblemType, toProblem } from '../../../api/problem';
import { ConfirmDialog } from '../../../components/ConfirmDialog';
import { QueryError } from '../../../components/QueryError';
import { toast } from '../../../components/toastStore';
import { Button, Skeleton } from '../../../components/ui';
import { formatShowDateTime } from '../../../lib/format';
import { isUuid } from '../../../lib/ids';
import { useServerNow } from '../../../lib/useServerTime';
import { NotFoundPage } from '../../NotFoundPage';
import { CATEGORY_ORDER } from '../../show/seatLabels';
import { AdminPageHeader, Card, LockNotice } from '../adminUi';
import { afterCatalogWrite } from '../invalidate';
import { ShowForm } from './ShowForm';
import { priceValues, scheduleValues } from './showSchema';

/**
 * `/admin/shows/:showId`: change the start time and prices of an upcoming show, or delete it. The movie and screen
 * are fixed (show-locked); a show that has started is read-only (show-started), on the server's clock.
 */
export function ShowEditPage() {
  const { showId = '' } = useParams();
  const valid = isUuid(showId);
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const now = useServerNow(15_000);
  const [deleting, setDeleting] = useState(false);
  const [deleteError, setDeleteError] = useState<string | null>(null);

  const show = useQuery({
    queryKey: catalogKeys.show(showId),
    queryFn: () => getShow(showId),
    enabled: valid,
  });

  const remove = useMutation({
    mutationFn: () => deleteShow(showId),
    onSuccess: async () => {
      queryClient.removeQueries({ queryKey: catalogKeys.show(showId) });
      toast.success('Show deleted');
      setDeleting(false);
      await afterCatalogWrite(queryClient, { shows: true });
      await navigate('/admin/shows', { replace: true });
    },
    onError: (error) => {
      const problem = toProblem(error);
      if (problem.type === ProblemType.showStarted) {
        setDeleteError('This show has started, so it can no longer be deleted.');
      } else {
        setDeleting(false);
        toast.problem(problem);
      }
    },
  });

  if (!valid || toProblem(show.error).status === 404) {
    return <NotFoundPage title="Show not found" message="It may have been deleted." />;
  }

  const data = show.data;
  const started = data !== undefined && Date.parse(data.startTime) <= now;

  const save = async (input: ShowInput) => {
    await updateShow(showId, input);
    toast.success('Show saved', `${formatShowDateTime(input.startTime)} (IST).`);
    await afterCatalogWrite(queryClient, { shows: true });
  };

  return (
    <section className="max-w-3xl space-y-6">
      <AdminPageHeader
        title={data ? `${data.movie.title}, ${formatShowDateTime(data.startTime)}` : 'Show'}
        back={{ to: '/admin/shows', label: 'Shows' }}
        actions={
          data &&
          !started && (
            <Button
              variant="secondary"
              className="text-red-700"
              onClick={() => {
                setDeleteError(null);
                setDeleting(true);
              }}
            >
              Delete show
            </Button>
          )
        }
      />
      {show.isPending && <Skeleton className="h-80" />}
      {show.isError && <QueryError error={show.error} onRetry={() => void show.refetch()} />}
      {data && (
        <>
          {started && (
            <LockNotice title="This show has started">
              A show that has started is history: its tickets were sold and used, and analytics report on it.
              It can no longer be changed or deleted.
            </LockNotice>
          )}
          <Card>
            <ShowForm
              key={`${data.id}-${data.startTime}`}
              fixed={{
                movie: data.movie,
                theatre: data.theatre,
                screen: data.screen,
                categories: CATEGORY_ORDER.filter((c) =>
                  data.layout.seats.some((seat) => seat.category === c),
                ),
              }}
              initial={{
                movieId: data.movie.id,
                theatreId: data.theatre.id,
                screenId: data.screen.id,
                ...scheduleValues(data.startTime),
                prices: priceValues(data.prices),
              }}
              readOnly={started}
              submitLabel="Save changes"
              onSave={save}
            />
          </Card>
        </>
      )}
      {deleting && data && (
        <ConfirmDialog
          title="Delete this show?"
          confirmLabel="Delete show"
          busy={remove.isPending}
          error={deleteError}
          onConfirm={() => remove.mutate()}
          onClose={() => setDeleting(false)}
        >
          {data.movie.title} at {data.theatre.name}, {data.screen.name}, {formatShowDateTime(data.startTime)}{' '}
          (IST). It disappears from the public pages.
        </ConfirmDialog>
      )}
    </section>
  );
}
