import { useQueries } from '@tanstack/react-query';
import { Link } from 'react-router';
import type { ShowOccupancy } from '../../../api/adminApi';
import { catalogKeys, catalogStaleTime, getShow } from '../../../api/catalogApi';
import { toProblem } from '../../../api/problem';
import { formatShowDateTime } from '../../../lib/format';
import { TableFrame, linkStyle, td, th } from '../adminUi';

/**
 * Occupancy per show (booked seats as a share of all seats), latest start first. booking normally knows each show's
 * title and time (its show snapshots); for rows where it does not (seat data from before the snapshots existed), they
 * are looked up in the catalog, or the show is marked deleted.
 */
export function OccupancyTable({ shows, caption }: { shows: ShowOccupancy[]; caption: string }) {
  const unnamed = shows.filter((s) => s.movieTitle === null || s.showStartTime === null);
  const lookups = useQueries({
    queries: unnamed.map((s) => ({
      queryKey: catalogKeys.show(s.showId),
      queryFn: () => getShow(s.showId),
      staleTime: catalogStaleTime.show,
      retry: false,
      meta: { silent: true },
    })),
  });
  const found = new Map(unnamed.map((s, i) => [s.showId, lookups[i]]));

  return (
    <TableFrame caption={caption}>
      <thead>
        <tr>
          <th scope="col" className={th}>
            Show
          </th>
          <th scope="col" className={`${th} text-right`}>
            Booked
          </th>
          <th scope="col" className={`${th} text-right`}>
            Held
          </th>
          <th scope="col" className={`${th} w-48`}>
            Occupancy
          </th>
        </tr>
      </thead>
      <tbody>
        {shows.map((s) => {
          const lookup = found.get(s.showId);
          const title = s.movieTitle ?? lookup?.data?.movie.title;
          const start = s.showStartTime ?? lookup?.data?.startTime;
          const deleted = lookup !== undefined && toProblem(lookup.error).status === 404;
          return (
            <tr key={s.showId}>
              <th scope="row" className={`${td} font-normal`}>
                {deleted ? (
                  <span className="text-slate-500">Deleted show</span>
                ) : (
                  <Link to={`/admin/shows/${s.showId}`} className={linkStyle}>
                    {title ?? 'Loading…'}
                  </Link>
                )}
                {start && (
                  <span className="block text-xs text-slate-500">{formatShowDateTime(start)} (IST)</span>
                )}
              </th>
              <td className={`${td} text-right tabular-nums`}>
                {s.bookedSeats} / {s.totalSeats}
              </td>
              <td className={`${td} text-right tabular-nums`}>{s.heldSeats}</td>
              <td className={td}>
                <div className="flex items-center gap-2">
                  <div aria-hidden="true" className="h-2 flex-1 overflow-hidden rounded-full bg-slate-100">
                    <div
                      className="bg-brand-600 h-full rounded-full"
                      style={{ width: `${s.occupancyPercent}%` }}
                    />
                  </div>
                  <span className="w-14 text-right tabular-nums">{s.occupancyPercent.toFixed(1)} %</span>
                </div>
              </td>
            </tr>
          );
        })}
      </tbody>
    </TableFrame>
  );
}
