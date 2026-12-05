import { useQuery } from '@tanstack/react-query';
import { fetchMe } from '../api/authApi';
import { toProblem } from '../api/problem';
import { PageHeading, Skeleton } from '../components/ui';

const dateFormat = new Intl.DateTimeFormat(undefined, { dateStyle: 'long' });

export function ProfilePage() {
  const me = useQuery({ queryKey: ['me'], queryFn: fetchMe });

  return (
    <section className="max-w-xl">
      <PageHeading>Your profile</PageHeading>
      <div className="rounded-xl border border-slate-200 bg-white p-6 shadow-sm">
        {me.isPending && (
          <div className="space-y-4" aria-busy="true" aria-label="Loading profile">
            <Skeleton className="h-5 w-1/2" />
            <Skeleton className="h-5 w-2/3" />
            <Skeleton className="h-5 w-1/3" />
          </div>
        )}
        {me.isError && <ProfileError error={me.error} />}
        {me.data && (
          <dl className="grid grid-cols-[auto_1fr] gap-x-6 gap-y-3 text-sm">
            <dt className="font-medium text-slate-500">Name</dt>
            <dd>{me.data.name}</dd>
            <dt className="font-medium text-slate-500">Email</dt>
            <dd className="break-all">{me.data.email}</dd>
            <dt className="font-medium text-slate-500">Role</dt>
            <dd>{me.data.role === 'ADMIN' ? 'Administrator' : 'User'}</dd>
            <dt className="font-medium text-slate-500">Member since</dt>
            <dd>{dateFormat.format(new Date(me.data.createdAt))}</dd>
          </dl>
        )}
      </div>
    </section>
  );
}

function ProfileError({ error }: { error: unknown }) {
  const problem = toProblem(error);
  return (
    <div role="alert" className="text-sm text-red-800">
      <p className="font-semibold">{problem.title}</p>
      <p>{problem.detail}</p>
      {problem.correlationId && <p className="mt-2 text-xs">Ref: {problem.correlationId}</p>}
    </div>
  );
}
