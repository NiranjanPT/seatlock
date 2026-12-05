import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { deleteMovie } from '../../../api/adminApi';
import { catalogKeys } from '../../../api/catalogApi';
import { ProblemType, toProblem } from '../../../api/problem';
import { ConfirmDialog } from '../../../components/ConfirmDialog';
import { toast } from '../../../components/toastStore';
import { afterCatalogWrite } from '../invalidate';

/** "Delete this movie?" with the reason inside the dialog when the server refuses (the movie has shows). */
export function DeleteMovieDialog({
  movie,
  onClose,
  onDeleted,
}: {
  movie: { id: string; title: string };
  onClose: () => void;
  onDeleted?: () => Promise<void> | void;
}) {
  const queryClient = useQueryClient();
  const [error, setError] = useState<string | null>(null);
  const remove = useMutation({
    mutationFn: () => deleteMovie(movie.id),
    onSuccess: async () => {
      queryClient.removeQueries({ queryKey: catalogKeys.movie(movie.id) });
      toast.success('Movie deleted', `${movie.title} and its poster are gone.`);
      onClose();
      await afterCatalogWrite(queryClient);
      await onDeleted?.();
    },
    onError: (e) => {
      const problem = toProblem(e);
      if (problem.type === ProblemType.resourceInUse) {
        setError('This movie has shows (past ones count too), so it can no longer be deleted.');
      } else {
        onClose();
        toast.problem(problem);
      }
    },
  });

  return (
    <ConfirmDialog
      title={`Delete ${movie.title}?`}
      confirmLabel="Delete movie"
      busy={remove.isPending}
      error={error}
      onConfirm={() => remove.mutate()}
      onClose={onClose}
    >
      The movie and its poster are removed. A movie that has had shows cannot be deleted.
    </ConfirmDialog>
  );
}
