import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { adminKeys, getOverview, type AdminOverview } from '../../api/adminApi';
import { QueryError } from '../../components/QueryError';
import { PageHeading, Skeleton } from '../../components/ui';
import { Card, linkStyle } from './adminUi';

interface Step {
  title: string;
  done: boolean;
  to: string;
  action: string;
  /** Extra guidance shown under the step */
  hint?: string;
}

/**
 * The first-run order (CLAUDE.md decision 10): a fresh system holds only the admin, and each step needs the one
 * before it (a screen needs a theatre, a show needs a screen with a layout and a movie). Ticked from real counts.
 */
function firstRunSteps(o: AdminOverview): Step[] {
  return [
    { title: 'Create a theatre', done: o.theatres > 0, to: '/admin/theatres/new', action: 'Add a theatre' },
    {
      title: 'Add a screen and build its seat layout',
      done: o.screensWithLayout > 0,
      to: '/admin/theatres',
      action: 'Open a theatre',
      hint:
        o.screens > 0 && o.screensWithLayout === 0
          ? 'A screen exists but has no seat layout yet: open its theatre and build the layout.'
          : 'Rows, aisles and gaps, with a category (Silver, Gold, Recliner) per row.',
    },
    {
      title: 'Add a movie and upload its poster',
      done: o.moviesWithPoster > 0,
      to: o.movies > 0 ? '/admin/movies' : '/admin/movies/new',
      action: o.movies > 0 ? 'Open a movie' : 'Add a movie',
      hint:
        o.movies > 0 && o.moviesWithPoster === 0
          ? `${o.movies === 1 ? 'Your movie has' : `Your ${o.movies} movies have`} no poster yet: open one to upload it.`
          : undefined,
    },
    {
      title: 'Schedule a show with a price per seat category',
      done: o.shows > 0,
      to: '/admin/shows/new',
      action: 'Schedule a show',
    },
  ];
}

function FirstRunChecklist({ steps }: { steps: Step[] }) {
  const next = steps.findIndex((step) => !step.done);
  return (
    <Card title="Getting started">
      <p className="-mt-2 mb-4 text-sm text-slate-600">
        SeatLock starts empty. Set things up in this order to open the first show for booking:
      </p>
      <ol className="space-y-3">
        {steps.map((step, i) => (
          <li
            key={step.title}
            aria-current={i === next ? 'step' : undefined}
            className={`flex gap-3 rounded-lg border p-3 ${
              i === next ? 'border-brand-500 bg-brand-50' : 'border-slate-200'
            }`}
          >
            <span
              aria-hidden="true"
              className={`flex size-7 shrink-0 items-center justify-center rounded-full text-sm font-bold ${
                step.done ? 'bg-emerald-600 text-white' : 'bg-slate-200 text-slate-700'
              }`}
            >
              {step.done ? '✓' : i + 1}
            </span>
            <div className="min-w-0 flex-1">
              <p className="font-medium">
                {step.title}
                <span className="sr-only">{step.done ? ' (done)' : ' (to do)'}</span>
              </p>
              {step.hint && !step.done && <p className="mt-0.5 text-sm text-slate-600">{step.hint}</p>}
              {!step.done && (
                <Link to={step.to} className={`mt-1 inline-block text-sm ${linkStyle}`}>
                  {step.action}
                </Link>
              )}
            </div>
          </li>
        ))}
      </ol>
    </Card>
  );
}

function Stats({ overview }: { overview: AdminOverview }) {
  const stats = [
    { label: 'Theatres', value: overview.theatres, to: '/admin/theatres' },
    { label: 'Screens with a layout', value: overview.screensWithLayout, to: '/admin/theatres' },
    { label: 'Movies', value: overview.movies, to: '/admin/movies' },
    { label: 'Upcoming shows', value: overview.upcomingShows, to: '/admin/shows' },
  ];
  return (
    <Card title="At a glance">
      <dl className="grid grid-cols-2 gap-4 sm:grid-cols-4">
        {stats.map((stat) => (
          <div key={stat.label} className="rounded-lg bg-slate-50 p-3">
            <dt className="text-xs text-slate-600">{stat.label}</dt>
            <dd className="text-2xl font-bold tabular-nums">
              <Link to={stat.to} className="hover:underline">
                {stat.value}
              </Link>
            </dd>
          </div>
        ))}
      </dl>
      <p className="mt-4 text-sm">
        <Link to="/admin/analytics" className={linkStyle}>
          Revenue and occupancy
        </Link>
      </p>
    </Card>
  );
}

/** Admin home: the first-run checklist until the system is set up, then quick stats. */
export function AdminHomePage() {
  const overview = useQuery({ queryKey: adminKeys.overview(), queryFn: getOverview });

  return (
    <section className="max-w-3xl">
      <PageHeading>Admin</PageHeading>
      {overview.isPending && (
        <div aria-busy="true" aria-label="Loading the overview" className="space-y-3">
          <Skeleton className="h-16" />
          <Skeleton className="h-16" />
        </div>
      )}
      {overview.isError && <QueryError error={overview.error} onRetry={() => void overview.refetch()} />}
      {overview.data &&
        (() => {
          const steps = firstRunSteps(overview.data);
          return steps.every((step) => step.done) ? (
            <Stats overview={overview.data} />
          ) : (
            <FirstRunChecklist steps={steps} />
          );
        })()}
    </section>
  );
}
