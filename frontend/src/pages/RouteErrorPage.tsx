import { isRouteErrorResponse, useRouteError } from 'react-router';
import { SomethingWentWrong } from '../components/ErrorBoundary';
import { NotFoundPage } from './NotFoundPage';

/** The router's errorElement: a 404 response becomes the 404 page, anything else the generic error screen. */
export function RouteErrorPage() {
  const error = useRouteError();
  if (isRouteErrorResponse(error) && error.status === 404) return <NotFoundPage />;
  console.error('Route error', error);
  return <SomethingWentWrong />;
}
