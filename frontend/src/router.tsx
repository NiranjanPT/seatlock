import type { RouteObject } from 'react-router';
import { RequireAuth, RequireRole } from './auth/guards';
import { Layout } from './components/Layout';
import { FullPageLoader } from './components/ui';
import { CheckoutPage } from './pages/checkout/CheckoutPage';
import { LoginPage } from './pages/LoginPage';
import { MovieDetailsPage } from './pages/movie/MovieDetailsPage';
import { MoviesPage } from './pages/movies/MoviesPage';
import { BookingPage } from './pages/bookings/BookingPage';
import { MyBookingsPage } from './pages/bookings/MyBookingsPage';
import { NotFoundPage } from './pages/NotFoundPage';
import { ProfilePage } from './pages/ProfilePage';
import { RegisterPage } from './pages/RegisterPage';
import { RouteErrorPage } from './pages/RouteErrorPage';
import { ShowPage } from './pages/show/ShowPage';

/**
 * The admin area, split out of the main bundle: each page is its own chunk, fetched the first time an admin opens it
 * (route-level code splitting with React Router's `lazy`). Users never download admin code or the chart library.
 */
const adminRoutes: RouteObject[] = [
  {
    path: 'admin',
    lazy: async () => ({ Component: (await import('./pages/admin/AdminLayout')).AdminLayout }),
    children: [
      {
        index: true,
        lazy: async () => ({ Component: (await import('./pages/admin/AdminHomePage')).AdminHomePage }),
      },
      {
        path: 'theatres',
        lazy: async () => ({ Component: (await import('./pages/admin/theatres/TheatresPage')).TheatresPage }),
      },
      {
        path: 'theatres/new',
        lazy: async () => ({
          Component: (await import('./pages/admin/theatres/TheatreNewPage')).TheatreNewPage,
        }),
      },
      {
        path: 'theatres/:theatreId',
        lazy: async () => ({
          Component: (await import('./pages/admin/theatres/TheatreEditPage')).TheatreEditPage,
        }),
      },
      {
        path: 'theatres/:theatreId/screens/:screenId/layout',
        lazy: async () => ({
          Component: (await import('./pages/admin/layout/LayoutBuilderPage')).LayoutBuilderPage,
        }),
      },
      {
        path: 'movies',
        lazy: async () => ({
          Component: (await import('./pages/admin/movies/MoviesAdminPage')).MoviesAdminPage,
        }),
      },
      {
        path: 'movies/new',
        lazy: async () => ({ Component: (await import('./pages/admin/movies/MovieNewPage')).MovieNewPage }),
      },
      {
        path: 'movies/:movieId',
        lazy: async () => ({ Component: (await import('./pages/admin/movies/MovieEditPage')).MovieEditPage }),
      },
      {
        path: 'shows',
        lazy: async () => ({
          Component: (await import('./pages/admin/shows/ShowsAdminPage')).ShowsAdminPage,
        }),
      },
      {
        path: 'shows/new',
        lazy: async () => ({ Component: (await import('./pages/admin/shows/ShowNewPage')).ShowNewPage }),
      },
      {
        path: 'shows/:showId',
        lazy: async () => ({ Component: (await import('./pages/admin/shows/ShowEditPage')).ShowEditPage }),
      },
      {
        // The only page that imports Recharts: the chart library ships in this chunk alone
        path: 'analytics',
        lazy: async () => ({
          Component: (await import('./pages/admin/analytics/AnalyticsPage')).AnalyticsPage,
        }),
      },
    ],
  },
];

/** All routes, shared by the browser router (main.tsx) and the memory router in tests. */
export const routes: RouteObject[] = [
  {
    element: <Layout />,
    // Shown while the first page's lazy chunk loads on a cold start (e.g. a reload on /admin/movies)
    hydrateFallbackElement: <FullPageLoader />,
    children: [
      {
        // Inside the layout, so a page error keeps the navbar
        errorElement: <RouteErrorPage />,
        children: [
          { index: true, element: <MoviesPage /> },
          { path: 'movies/:movieId', element: <MovieDetailsPage /> },
          // The seat page from P10 on; public, so the show can be seen before logging in
          { path: 'shows/:showId', element: <ShowPage /> },
          { path: 'login', element: <LoginPage /> },
          { path: 'register', element: <RegisterPage /> },
          {
            element: <RequireAuth />,
            children: [
              { path: 'profile', element: <ProfilePage /> },
              { path: 'bookings', element: <MyBookingsPage /> },
              { path: 'bookings/:bookingId', element: <BookingPage /> },
              { path: 'shows/:showId/checkout', element: <CheckoutPage /> },
              { element: <RequireRole role="ADMIN" />, children: adminRoutes },
            ],
          },
          { path: '*', element: <NotFoundPage /> },
        ],
      },
    ],
  },
];
