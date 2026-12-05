import type { QueryClient } from '@tanstack/react-query';
import { bookingKeys } from '../../api/bookingApi';
import { catalogKeys } from '../../api/catalogApi';

/**
 * After every admin write: mark everything the catalog serves as stale. Active queries (the admin table on screen)
 * refetch now; inactive ones (the public movies page, a show page in the cache) refetch the next time they are shown,
 * so the public pages never show data from before the write. Admin keys live under `catalogKeys.all` too.
 *
 * Show writes also invalidate booking's queries: a deleted or re-timed show changes seat maps and holds.
 *
 * Coarse on purpose: admin writes are rare, and a missed key would show stale data, which is worse than a few
 * refetches. (catalog evicts its own Redis cache after commit, so the refetch sees the new data.)
 */
export async function afterCatalogWrite(queryClient: QueryClient, { shows = false } = {}): Promise<void> {
  const tasks = [queryClient.invalidateQueries({ queryKey: catalogKeys.all })];
  if (shows) tasks.push(queryClient.invalidateQueries({ queryKey: bookingKeys.all }));
  await Promise.all(tasks);
}
