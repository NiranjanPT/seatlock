import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useNavigate, useParams } from 'react-router';
import {
  adminKeys,
  deleteTheatre,
  getTheatre,
  updateTheatre,
  type TheatreInput,
} from '../../../api/adminApi';
import { ProblemType, toProblem } from '../../../api/problem';
import { ConfirmDialog } from '../../../components/ConfirmDialog';
import { QueryError } from '../../../components/QueryError';
import { toast } from '../../../components/toastStore';
import { Button, Skeleton } from '../../../components/ui';
import { isUuid } from '../../../lib/ids';
import { NotFoundPage } from '../../NotFoundPage';
import { AdminPageHeader, Card } from '../adminUi';
import { afterCatalogWrite } from '../invalidate';
import { ScreensPanel } from './ScreensPanel';
import { TheatreForm } from './TheatreForm';

/** `/admin/theatres/:theatreId`: edit or delete the theatre, and manage its screens. */
export function TheatreEditPage() {
  const { theatreId = '' } = useParams();
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const [confirming, setConfirming] = useState(false);
  const [deleteError, setDeleteError] = useState<string | null>(null);
  const valid = isUuid(theatreId);

  const theatre = useQuery({
    queryKey: adminKeys.theatre(theatreId),
    queryFn: () => getTheatre(theatreId),
    enabled: valid,
  });

  const remove = useMutation({
    mutationFn: () => deleteTheatre(theatreId),
    onSuccess: async () => {
      queryClient.removeQueries({ queryKey: adminKeys.theatre(theatreId) });
      toast.success('Theatre deleted');
      await afterCatalogWrite(queryClient);
      await navigate('/admin/theatres', { replace: true });
    },
    onError: (error) => {
      const problem = toProblem(error);
      if (problem.type === ProblemType.resourceInUse) {
        setDeleteError('This theatre still has screens. Delete its screens first.');
      } else {
        setConfirming(false);
        toast.problem(problem);
      }
    },
  });

  if (!valid || toProblem(theatre.error).status === 404) {
    return <NotFoundPage title="Theatre not found" message="It may have been deleted." />;
  }

  const save = async (values: TheatreInput) => {
    const saved = await updateTheatre(theatreId, values);
    queryClient.setQueryData(adminKeys.theatre(theatreId), { ...theatre.data!, ...saved });
    toast.success('Theatre saved');
    await afterCatalogWrite(queryClient);
  };

  return (
    <section className="max-w-3xl space-y-6">
      <AdminPageHeader
        title={theatre.data?.name ?? 'Theatre'}
        back={{ to: '/admin/theatres', label: 'Theatres' }}
        actions={
          theatre.data && (
            <Button
              variant="secondary"
              className="text-red-700"
              onClick={() => {
                setDeleteError(null);
                setConfirming(true);
              }}
            >
              Delete theatre
            </Button>
          )
        }
      />
      {theatre.isPending && <Skeleton className="h-48" />}
      {theatre.isError && <QueryError error={theatre.error} onRetry={() => void theatre.refetch()} />}
      {theatre.data && (
        <>
          <Card title="Details">
            <TheatreForm
              key={theatre.data.id}
              initial={{ name: theatre.data.name, city: theatre.data.city, address: theatre.data.address }}
              submitLabel="Save changes"
              onSave={save}
            />
          </Card>
          <ScreensPanel theatre={theatre.data} />
        </>
      )}
      {confirming && theatre.data && (
        <ConfirmDialog
          title={`Delete ${theatre.data.name}?`}
          confirmLabel="Delete theatre"
          busy={remove.isPending}
          error={deleteError}
          onConfirm={() => remove.mutate()}
          onClose={() => setConfirming(false)}
        >
          Only a theatre without screens can be deleted.
        </ConfirmDialog>
      )}
    </section>
  );
}
