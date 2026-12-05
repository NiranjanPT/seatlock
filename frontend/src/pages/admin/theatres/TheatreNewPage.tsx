import { useQueryClient } from '@tanstack/react-query';
import { useNavigate } from 'react-router';
import { createTheatre, type TheatreInput } from '../../../api/adminApi';
import { toast } from '../../../components/toastStore';
import { AdminPageHeader, Card } from '../adminUi';
import { afterCatalogWrite } from '../invalidate';
import { TheatreForm } from './TheatreForm';

/** `/admin/theatres/new`: step 1 of the first run. Afterwards the theatre page offers step 2 (screens). */
export function TheatreNewPage() {
  const queryClient = useQueryClient();
  const navigate = useNavigate();

  const save = async (values: TheatreInput) => {
    const theatre = await createTheatre(values);
    await afterCatalogWrite(queryClient);
    toast.success('Theatre created', 'Next: add a screen and build its seat layout.');
    await navigate(`/admin/theatres/${theatre.id}`, { replace: true });
  };

  return (
    <section className="max-w-2xl">
      <AdminPageHeader title="New theatre" back={{ to: '/admin/theatres', label: 'Theatres' }} />
      <Card>
        <TheatreForm submitLabel="Create theatre" onSave={save} />
      </Card>
    </section>
  );
}
