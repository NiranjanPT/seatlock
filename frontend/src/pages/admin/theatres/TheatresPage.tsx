import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { adminKeys, listTheatres } from '../../../api/adminApi';
import { QueryError } from '../../../components/QueryError';
import { EmptyState, Skeleton } from '../../../components/ui';
import { AdminPageHeader, TableFrame, linkStyle, td, th } from '../adminUi';

const buttonLink =
  'bg-brand-600 hover:bg-brand-700 inline-flex items-center rounded-md px-4 py-2 text-sm font-semibold text-white';

/** `/admin/theatres`: every theatre, sorted by city then name (as the API returns them). */
export function TheatresPage() {
  const theatres = useQuery({ queryKey: adminKeys.theatres(), queryFn: listTheatres });

  return (
    <section>
      <AdminPageHeader
        title="Theatres"
        actions={
          <Link to="/admin/theatres/new" className={buttonLink}>
            Add a theatre
          </Link>
        }
      >
        Open a theatre to manage its screens and their seat layouts.
      </AdminPageHeader>
      {theatres.isPending && (
        <div aria-busy="true" aria-label="Loading theatres" className="space-y-2">
          <Skeleton className="h-10" />
          <Skeleton className="h-10" />
        </div>
      )}
      {theatres.isError && <QueryError error={theatres.error} onRetry={() => void theatres.refetch()} />}
      {theatres.data?.length === 0 && (
        <EmptyState title="No theatres yet" icon="🏛️">
          <p>
            Start here: every screen, layout and show belongs to a theatre.{' '}
            <Link to="/admin/theatres/new" className={linkStyle}>
              Add the first theatre
            </Link>
          </p>
        </EmptyState>
      )}
      {theatres.data && theatres.data.length > 0 && (
        <TableFrame caption="Theatres">
          <thead>
            <tr>
              <th scope="col" className={th}>
                Name
              </th>
              <th scope="col" className={th}>
                City
              </th>
              <th scope="col" className={th}>
                Address
              </th>
            </tr>
          </thead>
          <tbody>
            {theatres.data.map((theatre) => (
              <tr key={theatre.id}>
                <th scope="row" className={`${td} font-medium`}>
                  <Link to={`/admin/theatres/${theatre.id}`} className={linkStyle}>
                    {theatre.name}
                  </Link>
                </th>
                <td className={td}>{theatre.city}</td>
                <td className={`${td} text-slate-600`}>{theatre.address}</td>
              </tr>
            ))}
          </tbody>
        </TableFrame>
      )}
    </section>
  );
}
