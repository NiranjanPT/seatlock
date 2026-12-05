import { screen, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import { overview, overviewHandler, setUpOverview } from '../../test/admin';
import { renderApp, withoutSessionCookie, withSessionCookie } from '../../test/render';
import { server } from '../../test/server';

function stepItems() {
  return within(screen.getByRole('region', { name: 'Getting started' })).getAllByRole('listitem');
}

describe('admin area: guard and lazy loading', () => {
  it('a USER gets "Access denied" for any admin page', async () => {
    withSessionCookie({ role: 'USER' });
    renderApp('/admin');
    expect(await screen.findByRole('heading', { name: 'Access denied' })).toBeInTheDocument();
  });

  it('an anonymous visitor is sent to log in, with the admin page as `next`', async () => {
    withoutSessionCookie();
    const { router } = renderApp('/admin');
    expect(await screen.findByRole('heading', { name: 'Log in' })).toBeInTheDocument();
    expect(new URLSearchParams(router.state.location.search).get('next')).toBe('/admin');
  });

  it('loads the admin chunk on demand and shows the admin section bar', async () => {
    withSessionCookie({ role: 'ADMIN', name: 'Admin' });
    server.use(overviewHandler());

    renderApp('/admin');

    expect(await screen.findByRole('heading', { name: 'Admin' })).toBeInTheDocument();
    const nav = screen.getByRole('navigation', { name: 'Admin' });
    expect(within(nav).getByRole('link', { name: 'Overview' })).toHaveAttribute('aria-current', 'page');
  });
});

describe('admin home', () => {
  it('an empty system shows the four first-run steps, none done, the first one next', async () => {
    withSessionCookie({ role: 'ADMIN' });
    server.use(overviewHandler(overview()));

    renderApp('/admin');

    expect(await screen.findByRole('region', { name: 'Getting started' })).toBeInTheDocument();
    const steps = stepItems();
    expect(steps).toHaveLength(4);
    expect(steps[0]).toHaveTextContent('Create a theatre (to do)');
    expect(steps[0]).toHaveAttribute('aria-current', 'step');
    expect(within(steps[0]!).getByRole('link', { name: 'Add a theatre' })).toHaveAttribute(
      'href',
      '/admin/theatres/new',
    );
    expect(within(steps[3]!).getByRole('link', { name: 'Schedule a show' })).toHaveAttribute(
      'href',
      '/admin/shows/new',
    );
  });

  it('ticks each step from the real counts and points at the next one', async () => {
    withSessionCookie({ role: 'ADMIN' });
    // A theatre with a screen that has no layout yet, and a movie without a poster
    server.use(overviewHandler(overview({ theatres: 1, screens: 1, movies: 1 })));

    renderApp('/admin');

    await screen.findByRole('region', { name: 'Getting started' });
    const steps = stepItems();
    expect(steps[0]).toHaveTextContent('(done)');
    expect(within(steps[0]!).queryByRole('link')).not.toBeInTheDocument();
    expect(steps[1]).toHaveAttribute('aria-current', 'step');
    expect(steps[1]).toHaveTextContent('A screen exists but has no seat layout yet');
    expect(steps[2]).toHaveTextContent('Your movie has no poster yet');
    expect(within(steps[2]!).getByRole('link', { name: 'Open a movie' })).toHaveAttribute(
      'href',
      '/admin/movies',
    );
    expect(steps[3]).toHaveTextContent('(to do)');
  });

  it('a set-up system shows quick stats instead of the checklist', async () => {
    withSessionCookie({ role: 'ADMIN' });
    server.use(overviewHandler(setUpOverview));

    renderApp('/admin');

    const stats = await screen.findByRole('region', { name: 'At a glance' });
    expect(screen.queryByRole('region', { name: 'Getting started' })).not.toBeInTheDocument();
    expect(within(stats).getByRole('link', { name: '9' })).toHaveAttribute('href', '/admin/shows');
    expect(within(stats).getByText('Upcoming shows')).toBeInTheDocument();
  });

  it('a failed overview shows the error with its Ref and a retry', async () => {
    withSessionCookie({ role: 'ADMIN' });
    let failing = true;
    server.use(
      http.get('/api/v1/admin/overview', () =>
        failing
          ? HttpResponse.json(
              { title: 'Service unavailable', detail: 'Try later.', correlationId: 'ref-123' },
              { status: 503 },
            )
          : HttpResponse.json(overview()),
      ),
    );

    const { user } = renderApp('/admin');

    const error = await screen.findByText('Try later.', { selector: 'section p' });
    expect(error.closest('[role="alert"]')).toHaveTextContent('Ref: ref-123');
    failing = false;
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByRole('region', { name: 'Getting started' })).toBeInTheDocument();
  });
});
