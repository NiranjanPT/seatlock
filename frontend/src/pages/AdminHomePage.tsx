import { PageHeading } from '../components/ui';

const FIRST_RUN_STEPS = [
  'Create a theatre',
  'Add a screen and build its seat layout (SILVER, GOLD, RECLINER)',
  'Add a movie and upload its poster',
  'Schedule a show with a price per seat category',
];

/** Placeholder until P11 (the admin pages). A fresh system is empty: this is the order to fill it in. */
export function AdminHomePage() {
  return (
    <section className="max-w-2xl">
      <PageHeading>Admin</PageHeading>
      <div className="rounded-xl border border-slate-200 bg-white p-6 shadow-sm">
        <h2 className="font-semibold">Getting started</h2>
        <p className="mt-1 text-sm text-slate-600">
          SeatLock starts empty. Set things up in this order to open the first show for booking:
        </p>
        <ol className="mt-4 list-decimal space-y-2 pl-5 text-sm">
          {FIRST_RUN_STEPS.map((step) => (
            <li key={step}>{step}</li>
          ))}
        </ol>
        <p className="mt-4 text-xs text-slate-500">
          The admin screens for these steps are coming next. Until then, use the &quot;Admin setup&quot;
          requests in docs/api.http.
        </p>
      </div>
    </section>
  );
}
