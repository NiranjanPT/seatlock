import { useQueryClient } from '@tanstack/react-query';
import { useNavigate } from 'react-router';
import { createMovie, type MovieInput } from '../../../api/adminApi';
import { catalogKeys } from '../../../api/catalogApi';
import { toast } from '../../../components/toastStore';
import { AdminPageHeader, Card } from '../adminUi';
import { afterCatalogWrite } from '../invalidate';
import { MovieForm } from './MovieForm';

/** `/admin/movies/new`. The poster comes next, on the movie's page (an upload needs the movie's id). */
export function MovieNewPage() {
  const queryClient = useQueryClient();
  const navigate = useNavigate();

  const save = async (input: MovieInput) => {
    const movie = await createMovie(input);
    queryClient.setQueryData(catalogKeys.movie(movie.id), movie);
    toast.success('Movie created', 'Now add its poster.');
    await afterCatalogWrite(queryClient);
    await navigate(`/admin/movies/${movie.id}`, { replace: true });
  };

  return (
    <section className="max-w-3xl">
      <AdminPageHeader title="New movie" back={{ to: '/admin/movies', label: 'Movies' }} />
      <Card>
        <MovieForm submitLabel="Create movie" onSave={save} />
      </Card>
    </section>
  );
}
