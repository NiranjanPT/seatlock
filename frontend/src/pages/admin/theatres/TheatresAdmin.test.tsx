import { screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import type { TheatreDetails } from '../../../api/adminApi';
import { SCREEN_ID, THEATRE_ID } from '../../../test/admin';
import { problem } from '../../../test/booking';
import { page } from '../../../test/catalog';
import { renderApp, withSessionCookie } from '../../../test/render';
import { server } from '../../../test/server';

const SCREEN_2 = '0193dddd-0000-7000-8000-0000000000a2';

function theatreDetails(overrides: Partial<TheatreDetails> = {}): TheatreDetails {
  return {
    id: THEATRE_ID,
    name: 'Riverside Cinemas',
    city: 'Pune',
    address: '1 River Rd',
    screens: [
      { id: SCREEN_ID, name: 'Audi 1' },
      { id: SCREEN_2, name: 'Audi 2' },
    ],
    ...overrides,
  };
}

/** The theatre page's reads: details, and a layout for Audi 1 only. Counts detail requests. */
function theatreHandlers(details: TheatreDetails = theatreDetails()) {
  const counts = { details: 0 };
  server.use(
    http.get(`/api/v1/theatres/${THEATRE_ID}`, () => {
      counts.details += 1;
      return HttpResponse.json(details);
    }),
    http.get(`/api/v1/theatres/${THEATRE_ID}/screens/${SCREEN_ID}/layout`, () =>
      HttpResponse.json({ rows: 2, cols: 3, seatCount: 6, seats: [] }),
    ),
    http.get(`/api/v1/theatres/${THEATRE_ID}/screens/${SCREEN_2}/layout`, () =>
      problem(404, 'not-found', 'Seat layout of screen not found'),
    ),
  );
  return counts;
}

describe('theatres list', () => {
  it('an empty system says where to start', async () => {
    withSessionCookie({ role: 'ADMIN' });
    server.use(http.get('/api/v1/theatres', () => HttpResponse.json([])));

    renderApp('/admin/theatres');

    expect(await screen.findByRole('heading', { name: 'No theatres yet' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Add the first theatre' })).toHaveAttribute(
      'href',
      '/admin/theatres/new',
    );
  });

  it('lists theatres with a link to each', async () => {
    withSessionCookie({ role: 'ADMIN' });
    server.use(
      http.get('/api/v1/theatres', () => HttpResponse.json([theatreDetails({ screens: undefined })])),
    );

    renderApp('/admin/theatres');

    const table = await screen.findByRole('table', { name: 'Theatres' });
    const row = within(table).getByRole('row', { name: /Riverside Cinemas/ });
    expect(within(row).getByRole('link', { name: 'Riverside Cinemas' })).toHaveAttribute(
      'href',
      `/admin/theatres/${THEATRE_ID}`,
    );
    expect(row).toHaveTextContent('Pune');
  });
});

describe('creating a theatre', () => {
  it('validates on the client before sending anything', async () => {
    withSessionCookie({ role: 'ADMIN' });
    let posts = 0;
    server.use(http.post('/api/v1/theatres', () => (posts++, HttpResponse.json({}))));

    const { user } = renderApp('/admin/theatres/new');

    await user.click(await screen.findByRole('button', { name: 'Create theatre' }));
    expect(await screen.findByText('Enter the theatre name.')).toBeInTheDocument();
    expect(screen.getByText('Enter the city.')).toBeInTheDocument();
    expect(screen.getByLabelText('Address')).toHaveAttribute('aria-invalid', 'true');
    expect(posts).toBe(0);
  });

  it('creates it and opens its page for the next step', async () => {
    withSessionCookie({ role: 'ADMIN' });
    let body: unknown;
    theatreHandlers(theatreDetails({ screens: [] }));
    server.use(
      http.post('/api/v1/theatres', async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ id: THEATRE_ID, ...(body as object) }, { status: 201 });
      }),
    );

    const { user, router } = renderApp('/admin/theatres/new');

    await user.type(await screen.findByLabelText('Name'), '  Riverside Cinemas ');
    await user.type(screen.getByLabelText('City'), 'Pune');
    await user.type(screen.getByLabelText('Address'), '1 River Rd');
    await user.click(screen.getByRole('button', { name: 'Create theatre' }));

    expect(await screen.findByRole('heading', { name: 'Riverside Cinemas' })).toBeInTheDocument();
    expect(body).toEqual({ name: 'Riverside Cinemas', city: 'Pune', address: '1 River Rd' });
    expect(router.state.location.pathname).toBe(`/admin/theatres/${THEATRE_ID}`);
    expect(screen.getByRole('status')).toHaveTextContent('Next: add a screen');
  });

  it("puts the server's field errors on the fields", async () => {
    withSessionCookie({ role: 'ADMIN' });
    server.use(
      http.post('/api/v1/theatres', () =>
        problem(400, 'validation-failed', 'One or more fields are invalid.', {
          errors: { city: 'is too long' },
        }),
      ),
    );

    const { user } = renderApp('/admin/theatres/new');

    await user.type(await screen.findByLabelText('Name'), 'X');
    await user.type(screen.getByLabelText('City'), 'Y');
    await user.type(screen.getByLabelText('Address'), 'Z');
    await user.click(screen.getByRole('button', { name: 'Create theatre' }));

    expect(await screen.findByText('is too long')).toBeInTheDocument();
    expect(screen.getByLabelText('City')).toHaveAttribute('aria-invalid', 'true');
  });

  it('after a write, the public movies page refetches instead of showing its cached result', async () => {
    withSessionCookie({ role: 'ADMIN' });
    let movieRequests = 0;
    theatreHandlers(theatreDetails({ screens: [] }));
    server.use(
      http.get('/api/v1/movies', () => (movieRequests++, HttpResponse.json(page([])))),
      http.post('/api/v1/theatres', () =>
        HttpResponse.json({ id: THEATRE_ID, name: 'R', city: 'Pune', address: 'A' }, { status: 201 }),
      ),
    );

    const { user, router } = renderApp('/');
    await screen.findByRole('heading', { name: 'No movies yet' });
    expect(movieRequests).toBe(1);

    await router.navigate('/admin/theatres/new');
    await user.type(await screen.findByLabelText('Name'), 'R');
    await user.type(screen.getByLabelText('City'), 'Pune');
    await user.type(screen.getByLabelText('Address'), 'A');
    await user.click(screen.getByRole('button', { name: 'Create theatre' }));
    await screen.findByRole('heading', { name: 'Riverside Cinemas' });

    // Without the invalidation the movies result (staleTime 60 s) would be shown from the cache, no request
    await router.navigate('/');
    await waitFor(() => expect(movieRequests).toBe(2));
  });
});

describe('editing a theatre', () => {
  it('saves changes', async () => {
    withSessionCookie({ role: 'ADMIN' });
    theatreHandlers();
    let body: unknown;
    server.use(
      http.put(`/api/v1/theatres/${THEATRE_ID}`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ id: THEATRE_ID, ...(body as object) });
      }),
    );

    const { user } = renderApp(`/admin/theatres/${THEATRE_ID}`);

    const name = await screen.findByLabelText('Name');
    expect(name).toHaveValue('Riverside Cinemas');
    await user.clear(screen.getByLabelText('City'));
    await user.type(screen.getByLabelText('City'), 'Mumbai');
    await user.click(screen.getByRole('button', { name: 'Save changes' }));

    expect(await screen.findByText('Theatre saved')).toBeInTheDocument();
    expect(body).toEqual({ name: 'Riverside Cinemas', city: 'Mumbai', address: '1 River Rd' });
  });

  it('refuses to delete a theatre with screens, inside the dialog', async () => {
    withSessionCookie({ role: 'ADMIN' });
    theatreHandlers();
    server.use(
      http.delete(`/api/v1/theatres/${THEATRE_ID}`, () =>
        problem(409, 'resource-in-use', 'Theatre has screens; delete them first.'),
      ),
    );

    const { user } = renderApp(`/admin/theatres/${THEATRE_ID}`);

    await user.click(await screen.findByRole('button', { name: 'Delete theatre' }));
    const dialog = screen.getByRole('dialog', { name: 'Delete Riverside Cinemas?' });
    await user.click(within(dialog).getByRole('button', { name: 'Delete theatre' }));

    expect(await within(dialog).findByRole('alert')).toHaveTextContent('Delete its screens first');
  });

  it('deletes an empty theatre and returns to the list', async () => {
    withSessionCookie({ role: 'ADMIN' });
    theatreHandlers(theatreDetails({ screens: [] }));
    server.use(
      http.delete(`/api/v1/theatres/${THEATRE_ID}`, () => new HttpResponse(null, { status: 204 })),
      http.get('/api/v1/theatres', () => HttpResponse.json([])),
    );

    const { user, router } = renderApp(`/admin/theatres/${THEATRE_ID}`);

    await user.click(await screen.findByRole('button', { name: 'Delete theatre' }));
    await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete theatre' }));

    expect(await screen.findByRole('heading', { name: 'No theatres yet' })).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/admin/theatres');
  });

  it('an unknown or malformed id is "Theatre not found"', async () => {
    withSessionCookie({ role: 'ADMIN' });
    server.use(
      http.get(`/api/v1/theatres/${THEATRE_ID}`, () => problem(404, 'not-found', 'Theatre not found')),
    );

    renderApp(`/admin/theatres/${THEATRE_ID}`);
    expect(await screen.findByRole('heading', { name: 'Theatre not found' })).toBeInTheDocument();
  });
});

describe('screens', () => {
  it("lists screens with their layout's state and a link to the builder", async () => {
    withSessionCookie({ role: 'ADMIN' });
    theatreHandlers();

    renderApp(`/admin/theatres/${THEATRE_ID}`);

    expect(await screen.findByRole('link', { name: 'Seat layout of Audi 1' })).toHaveTextContent('6 seats');
    expect(await screen.findByRole('link', { name: 'Build the seat layout of Audi 2' })).toHaveAttribute(
      'href',
      `/admin/theatres/${THEATRE_ID}/screens/${SCREEN_2}/layout`,
    );
  });

  it('adds a screen and refreshes the list; a duplicate name is a field error', async () => {
    withSessionCookie({ role: 'ADMIN' });
    const counts = theatreHandlers();
    let attempt = 0;
    server.use(
      http.post(`/api/v1/theatres/${THEATRE_ID}/screens`, async ({ request }) => {
        attempt += 1;
        const { name } = (await request.json()) as { name: string };
        return attempt === 1
          ? problem(409, 'duplicate-screen', 'exists')
          : HttpResponse.json({ id: 'new', name }, { status: 201 });
      }),
    );

    const { user } = renderApp(`/admin/theatres/${THEATRE_ID}`);

    await user.type(await screen.findByLabelText('New screen name'), 'audi 1');
    await user.click(screen.getByRole('button', { name: 'Add screen' }));
    expect(await screen.findByText('This theatre already has a screen with that name.')).toBeInTheDocument();

    await user.clear(screen.getByLabelText('New screen name'));
    await user.type(screen.getByLabelText('New screen name'), 'Audi 3');
    await user.click(screen.getByRole('button', { name: 'Add screen' }));
    expect(await screen.findByText('Next: build the seat layout of Audi 3.')).toBeInTheDocument();
    await waitFor(() => expect(counts.details).toBe(2)); // invalidated, so refetched
    expect(screen.getByLabelText('New screen name')).toHaveValue('');
  });

  it('renames a screen in place', async () => {
    withSessionCookie({ role: 'ADMIN' });
    theatreHandlers();
    let body: unknown;
    server.use(
      http.put(`/api/v1/theatres/${THEATRE_ID}/screens/${SCREEN_ID}`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ id: SCREEN_ID, name: 'IMAX' });
      }),
    );

    const { user } = renderApp(`/admin/theatres/${THEATRE_ID}`);

    await user.click(await screen.findByRole('button', { name: 'Rename Audi 1' }));
    const field = screen.getByLabelText('New name for Audi 1');
    await user.clear(field);
    await user.type(field, 'IMAX');
    await user.click(screen.getByRole('button', { name: 'Save' }));

    expect(await screen.findByText('Screen renamed')).toBeInTheDocument();
    expect(body).toEqual({ name: 'IMAX' });
    expect(screen.queryByLabelText('New name for Audi 1')).not.toBeInTheDocument();
  });

  it('a screen with shows cannot be deleted: the dialog says why', async () => {
    withSessionCookie({ role: 'ADMIN' });
    theatreHandlers();
    server.use(
      http.delete(`/api/v1/theatres/${THEATRE_ID}/screens/${SCREEN_ID}`, () =>
        problem(409, 'resource-in-use', 'Screen has shows'),
      ),
    );

    const { user } = renderApp(`/admin/theatres/${THEATRE_ID}`);

    await user.click(await screen.findByRole('button', { name: 'Delete Audi 1' }));
    const dialog = screen.getByRole('dialog', { name: 'Delete Audi 1?' });
    await user.click(within(dialog).getByRole('button', { name: 'Delete screen' }));

    expect(await within(dialog).findByRole('alert')).toHaveTextContent('This screen has shows');
  });
});
