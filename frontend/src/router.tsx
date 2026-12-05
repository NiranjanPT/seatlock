import type { RouteObject } from 'react-router';
import { RequireAuth, RequireRole } from './auth/guards';
import { Layout } from './components/Layout';
import { AdminHomePage } from './pages/AdminHomePage';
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

/** All routes, shared by the browser router (main.tsx) and the memory router in tests. */
export const routes: RouteObject[] = [
  {
    element: <Layout />,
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
              {
                element: <RequireRole role="ADMIN" />,
                children: [{ path: 'admin', element: <AdminHomePage /> }],
              },
            ],
          },
          { path: '*', element: <NotFoundPage /> },
        ],
      },
    ],
  },
];
