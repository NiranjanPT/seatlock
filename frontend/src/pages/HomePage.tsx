import { Link } from 'react-router';
import { useAuthStore } from '../auth/authStore';
import { EmptyState, PageHeading } from '../components/ui';

/** Placeholder until P9 (browse, filters, posters). The system starts empty, so this is what a new install shows. */
export function HomePage() {
  const isAdmin = useAuthStore((s) => s.user?.role === 'ADMIN');
  return (
    <section>
      <PageHeading>Now showing</PageHeading>
      <EmptyState title="No movies yet">
        {isAdmin ? (
          <p>
            Add a theatre, a screen, a movie and a show in the{' '}
            <Link to="/admin" className="text-brand-700 font-semibold underline">
              admin area
            </Link>{' '}
            to open bookings.
          </p>
        ) : (
          <p>Movies appear here as soon as they are scheduled. Check back soon.</p>
        )}
      </EmptyState>
    </section>
  );
}
