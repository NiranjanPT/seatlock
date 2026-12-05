import { QueryClientProvider, type QueryClient } from '@tanstack/react-query';
import { useEffect, useState, type ReactNode } from 'react';
import { useAuthStore } from './auth/authStore';
import { bootstrapSession, listenForLogoutInOtherTabs } from './auth/session';
import { ErrorBoundary } from './components/ErrorBoundary';
import { Toaster } from './components/Toaster';
import { createQueryClient } from './queryClient';

/**
 * App-wide session wiring, once per page load:
 * - restore the session from the refresh cookie (the access token was only in memory);
 * - follow logouts from other tabs;
 * - drop every cached query when the session ends, so the next user never sees the previous user's data.
 */
function SessionLifecycle({ queryClient }: { queryClient: QueryClient }) {
  useEffect(() => {
    void bootstrapSession();
    const stopListening = listenForLogoutInOtherTabs();
    const unsubscribe = useAuthStore.subscribe((state, previous) => {
      if (previous.status === 'authenticated' && state.status !== 'authenticated') {
        queryClient.clear();
      }
    });
    return () => {
      stopListening();
      unsubscribe();
    };
  }, [queryClient]);
  return null;
}

/** Providers around the router. `children` is the router (browser router in main.tsx, memory router in tests). */
export function AppProviders({ children, queryClient }: { children: ReactNode; queryClient?: QueryClient }) {
  const [client] = useState(() => queryClient ?? createQueryClient());
  return (
    <ErrorBoundary>
      <QueryClientProvider client={client}>
        <SessionLifecycle queryClient={client} />
        {children}
        <Toaster />
      </QueryClientProvider>
    </ErrorBoundary>
  );
}
