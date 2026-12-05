import { useQueryClient } from '@tanstack/react-query';
import { useNavigate, useSearchParams } from 'react-router';
import { createShow, type ShowInput } from '../../../api/adminApi';
import { toast } from '../../../components/toastStore';
import { formatShowDateTime } from '../../../lib/format';
import { instantToCinemaLocal } from '../../../lib/zonedTime';
import { AdminPageHeader, Card } from '../adminUi';
import { afterCatalogWrite } from '../invalidate';
import { ShowForm } from './ShowForm';

/** `/admin/shows/new` (step 4 of the first run). `?movieId=` preselects a movie. */
export function ShowNewPage() {
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const [params] = useSearchParams();

  const save = async (input: ShowInput) => {
    const show = await createShow(input);
    toast.success(
      'Show scheduled',
      `${formatShowDateTime(show.startTime)} (IST). It is open for booking now.`,
    );
    await afterCatalogWrite(queryClient, { shows: true });
    await navigate(`/admin/shows?from=${instantToCinemaLocal(show.startTime).date}`, { replace: true });
  };

  return (
    <section className="max-w-3xl">
      <AdminPageHeader title="Schedule a show" back={{ to: '/admin/shows', label: 'Shows' }} />
      <Card>
        <ShowForm
          initial={{
            movieId: params.get('movieId') ?? '',
            theatreId: '',
            screenId: '',
            date: '',
            time: '',
            prices: {},
          }}
          submitLabel="Schedule show"
          onSave={save}
        />
      </Card>
    </section>
  );
}
