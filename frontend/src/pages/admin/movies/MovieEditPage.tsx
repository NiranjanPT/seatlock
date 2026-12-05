import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useNavigate, useParams } from 'react-router';
import { adminKeys, hasShows, updateMovie, type MovieInput } from '../../../api/adminApi';
import { catalogKeys, getMovie, type Movie } from '../../../api/catalogApi';
import { toProblem } from '../../../api/problem';
import { QueryError } from '../../../components/QueryError';
import { toast } from '../../../components/toastStore';
import { Button, Skeleton } from '../../../components/ui';
import { isUuid } from '../../../lib/ids';
import { NotFoundPage } from '../../NotFoundPage';
import { AdminPageHeader, Card } from '../adminUi';
import { afterCatalogWrite } from '../invalidate';
import { DeleteMovieDialog } from './DeleteMovieDialog';
import { MovieForm } from './MovieForm';
import { movieValues } from './movieSchema';
import { PosterPanel } from './PosterPanel';

/** `/admin/movies/:movieId`: details (duration locked once the movie has shows), poster, delete. */
export function MovieEditPage() {
  const { movieId = '' } = useParams();
  const valid = isUuid(movieId);
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const [deleting, setDeleting] = useState(false);
  const [lockedByServer, setLockedByServer] = useState(false);

  const movie = useQuery({
    queryKey: catalogKeys.movie(movieId),
    queryFn: () => getMovie(movieId),
    enabled: valid,
  });
  const locked = useQuery({
    queryKey: adminKeys.shows({ movieId, size: 1 }),
    queryFn: () => hasShows({ movieId }),
    enabled: valid,
  });

  if (!valid || toProblem(movie.error).status === 404) {
    return <NotFoundPage title="Movie not found" message="It may have been deleted." />;
  }

  const changed = async (updated: Movie) => {
    queryClient.setQueryData(catalogKeys.movie(movieId), updated);
    await afterCatalogWrite(queryClient);
  };

  const save = async (input: MovieInput) => {
    const updated = await updateMovie(movieId, input);
    toast.success('Movie saved');
    await changed(updated);
  };

  const failed = movie.error ?? locked.error;
  return (
    <section className="max-w-3xl space-y-6">
      <AdminPageHeader
        title={movie.data?.title ?? 'Movie'}
        back={{ to: '/admin/movies', label: 'Movies' }}
        actions={
          movie.data && (
            <Button variant="secondary" className="text-red-700" onClick={() => setDeleting(true)}>
              Delete movie
            </Button>
          )
        }
      />
      {failed && (
        <QueryError error={failed} onRetry={() => void Promise.all([movie.refetch(), locked.refetch()])} />
      )}
      {!failed && (movie.isPending || locked.isPending) && <Skeleton className="h-96" />}
      {movie.data && locked.data !== undefined && (
        <>
          <Card title="Details">
            <MovieForm
              key={movie.data.id}
              initial={movieValues(movie.data)}
              durationLocked={locked.data || lockedByServer}
              submitLabel="Save changes"
              onSave={save}
              onDurationLocked={() => setLockedByServer(true)}
            />
          </Card>
          <PosterPanel movie={movie.data} onChange={changed} />
        </>
      )}
      {deleting && movie.data && (
        <DeleteMovieDialog
          movie={movie.data}
          onClose={() => setDeleting(false)}
          onDeleted={() => navigate('/admin/movies', { replace: true })}
        />
      )}
    </section>
  );
}
