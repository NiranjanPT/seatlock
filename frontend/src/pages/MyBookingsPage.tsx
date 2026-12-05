import { Link } from 'react-router';
import { EmptyState, PageHeading } from '../components/ui';

/** Placeholder until P10 (upcoming/past bookings, cancel). */
export function MyBookingsPage() {
  return (
    <section>
      <PageHeading>My bookings</PageHeading>
      <EmptyState title="No bookings yet" icon="🎟️">
        <p>
          <Link to="/" className="text-brand-700 font-semibold underline">
            Find a movie
          </Link>{' '}
          and pick your seats. Your tickets will show up here.
        </p>
      </EmptyState>
    </section>
  );
}
