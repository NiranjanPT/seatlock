import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Movie } from '../../../api/catalogApi';
import { ADMIN_MOVIE_ID, adminShow, adminShowsHandler } from '../../../test/admin';
import { problem } from '../../../test/booking';
import { movie as movieFixture, movieSummary, noFilters, page } from '../../../test/catalog';
import { renderApp, withSessionCookie } from '../../../test/render';
import { server } from '../../../test/server';

const STORAGE_URL = 'https://storage.test/posters/movies/k.png?X-Amz-Signature=abc';

function theMovie(overrides: Partial<Movie> = {}): Movie {
  return movieFixture({
    id: ADMIN_MOVIE_ID,
    title: 'Orbit Nine',
    language: 'English',
    genres: ['Sci-Fi'],
    durationMinutes: 130,
    rating: 'UA',
    releaseDate: '2026-11-20',
    description: 'Space.',
    posterUrl: null,
    ...overrides,
  });
}

/** The edit page's reads: the movie, whether it has shows, the filter options (genre suggestions). */
function editHandlers(movie: Movie = theMovie(), { hasShows = false } = {}) {
  server.use(
    http.get(`/api/v1/movies/${ADMIN_MOVIE_ID}`, () => HttpResponse.json(movie)),
    adminShowsHandler(hasShows ? [adminShow()] : []),
    http.get('/api/v1/movies/filters', () =>
      HttpResponse.json({ ...noFilters, genres: ['Drama', 'Sci-Fi'] }),
    ),
  );
}

describe('movies list', () => {
  it('lists movies with poster state, and searches by title through the URL (debounced)', async () => {
    withSessionCookie({ role: 'ADMIN' });
    const queries: (string | null)[] = [];
    server.use(
      http.get('/api/v1/movies', ({ request }) => {
        const q = new URL(request.url).searchParams.get('q');
        queries.push(q);
        return HttpResponse.json(
          page(q ? [] : [movieSummary({ id: ADMIN_MOVIE_ID, title: 'Orbit Nine', posterUrl: null })]),
        );
      }),
    );

    const { user, router } = renderApp('/admin/movies');

    const row = await screen.findByRole('row', { name: /Orbit Nine/ });
    expect(within(row).getByRole('link', { name: 'Orbit Nine' })).toHaveAttribute(
      'href',
      `/admin/movies/${ADMIN_MOVIE_ID}`,
    );
    expect(row).toHaveTextContent('No poster');

    await user.type(screen.getByLabelText('Search by title'), 'dune');
    expect(await screen.findByRole('heading', { name: 'No movies match “dune”' })).toBeInTheDocument();
    expect(router.state.location.search).toBe('?q=dune');
    expect(queries).toEqual([null, 'dune']); // one search for the whole word
  });

  it('an empty catalog links to the first movie', async () => {
    withSessionCookie({ role: 'ADMIN' });
    renderApp('/admin/movies');
    expect(await screen.findByRole('link', { name: 'Add the first movie' })).toHaveAttribute(
      'href',
      '/admin/movies/new',
    );
  });

  it('pages through results with ?page= (1-based in the URL, 0-based for the API)', async () => {
    withSessionCookie({ role: 'ADMIN' });
    const pages: (string | null)[] = [];
    server.use(
      http.get('/api/v1/movies', ({ request }) => {
        const p = new URL(request.url).searchParams.get('page');
        pages.push(p);
        return HttpResponse.json(
          page([movieSummary({ title: `On page ${p}` })], { page: Number(p), size: 20, totalElements: 41 }),
        );
      }),
    );

    const { user, router } = renderApp('/admin/movies');

    await screen.findByText('Page 1 of 3');
    await user.click(screen.getByRole('button', { name: 'Next' }));
    expect(await screen.findByText('On page 1')).toBeInTheDocument();
    expect(router.state.location.search).toBe('?page=2');
    expect(pages).toEqual(['0', '1']);
  });

  it('a movie with shows cannot be deleted: the dialog says why', async () => {
    withSessionCookie({ role: 'ADMIN' });
    server.use(
      http.get('/api/v1/movies', () => HttpResponse.json(page([movieSummary({ title: 'Orbit Nine' })]))),
      http.delete('/api/v1/movies/:id', () => problem(409, 'resource-in-use', 'Movie has shows')),
    );

    const { user } = renderApp('/admin/movies');

    await user.click(await screen.findByRole('button', { name: 'Delete Orbit Nine' }));
    const dialog = screen.getByRole('dialog', { name: 'Delete Orbit Nine?' });
    await user.click(within(dialog).getByRole('button', { name: 'Delete movie' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('This movie has shows');
  });
});

describe('creating a movie', () => {
  it('validates like the server: genres, duration range', async () => {
    withSessionCookie({ role: 'ADMIN' });
    let posts = 0;
    server.use(http.post('/api/v1/movies', () => (posts++, HttpResponse.json({}))));

    const { user } = renderApp('/admin/movies/new');

    await user.type(await screen.findByLabelText('Title'), 'Orbit Nine');
    await user.type(screen.getByLabelText('Duration (minutes)'), '601');
    await user.click(screen.getByRole('button', { name: 'Create movie' }));

    expect(await screen.findByText('Add at least one genre.')).toBeInTheDocument();
    expect(screen.getByText('Use 1 to 600 minutes.')).toBeInTheDocument();
    expect(screen.getByText('Enter the language.')).toBeInTheDocument();
    expect(posts).toBe(0);
  });

  it('genres are tags: Enter, comma and leaving the field add one; duplicates are ignored; × removes', async () => {
    withSessionCookie({ role: 'ADMIN' });
    const { user } = renderApp('/admin/movies/new');
    const genres = await screen.findByLabelText('Genres');

    await user.type(genres, 'Sci-Fi{Enter}drama,');
    await user.type(genres, 'sci-fi{Enter}');
    expect(screen.getByText('sci-fi is already in the list.')).toBeInTheDocument();
    await user.type(genres, 'Thriller');
    await user.tab();

    const list = screen.getByRole('list', { name: 'Selected genres' });
    expect(
      within(list)
        .getAllByRole('listitem')
        .map((li) => li.firstChild?.textContent),
    ).toEqual(['Sci-Fi', 'drama', 'Thriller']);
    await user.click(screen.getByRole('button', { name: 'Remove drama' }));
    expect(within(list).getAllByRole('listitem')).toHaveLength(2);
  });

  it('sends the movie (empty optional fields as null) and opens it for the poster', async () => {
    withSessionCookie({ role: 'ADMIN' });
    editHandlers();
    let body: unknown;
    server.use(
      http.post('/api/v1/movies', async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(theMovie(), { status: 201 });
      }),
    );

    const { user, router } = renderApp('/admin/movies/new');

    await user.type(await screen.findByLabelText('Title'), ' Orbit Nine ');
    await user.type(screen.getByLabelText('Language'), 'English');
    await user.type(screen.getByLabelText('Genres'), 'Sci-Fi{Enter}');
    await user.type(screen.getByLabelText('Duration (minutes)'), '130');
    await user.click(screen.getByRole('button', { name: 'Create movie' }));

    expect(await screen.findByRole('region', { name: 'Poster' })).toBeInTheDocument();
    expect(body).toEqual({
      title: 'Orbit Nine',
      description: null,
      language: 'English',
      genres: ['Sci-Fi'],
      durationMinutes: 130,
      rating: null,
      releaseDate: null,
    });
    expect(router.state.location.pathname).toBe(`/admin/movies/${ADMIN_MOVIE_ID}`);
    expect(screen.getByText('Now add its poster.')).toBeInTheDocument();
  });
});

describe('editing a movie', () => {
  it('a movie with shows has its duration locked, with the reason; other fields save', async () => {
    withSessionCookie({ role: 'ADMIN' });
    editHandlers(theMovie(), { hasShows: true });
    let body: { durationMinutes?: number; title?: string } = {};
    server.use(
      http.put(`/api/v1/movies/${ADMIN_MOVIE_ID}`, async ({ request }) => {
        body = (await request.json()) as typeof body;
        return HttpResponse.json(theMovie({ title: body.title }));
      }),
    );

    const { user } = renderApp(`/admin/movies/${ADMIN_MOVIE_ID}`);

    const duration = await screen.findByLabelText('Duration (minutes)');
    expect(duration).toHaveAttribute('readonly');
    expect(duration).toHaveAccessibleDescription(/duration is locked/);
    await user.clear(screen.getByLabelText('Title'));
    await user.type(screen.getByLabelText('Title'), 'Orbit Ten');
    await user.click(screen.getByRole('button', { name: 'Save changes' }));

    expect(await screen.findByText('Movie saved')).toBeInTheDocument();
    expect(body).toMatchObject({ title: 'Orbit Ten', durationMinutes: 130 });
  });

  it('a 409 duration-locked (shows added meanwhile) lands on the duration field and locks it', async () => {
    withSessionCookie({ role: 'ADMIN' });
    editHandlers();
    server.use(
      http.put(`/api/v1/movies/${ADMIN_MOVIE_ID}`, () => problem(409, 'duration-locked', 'Movie has shows')),
    );

    const { user } = renderApp(`/admin/movies/${ADMIN_MOVIE_ID}`);

    const duration = await screen.findByLabelText('Duration (minutes)');
    expect(duration).not.toHaveAttribute('readonly');
    await user.clear(duration);
    await user.type(duration, '140');
    await user.click(screen.getByRole('button', { name: 'Save changes' }));

    await waitFor(() => expect(duration).toHaveAttribute('aria-invalid', 'true'));
    expect(duration).toHaveAccessibleDescription(/duration is locked/);
  });

  it("maps the server's list field errors (genres[0]) onto the genres field", async () => {
    withSessionCookie({ role: 'ADMIN' });
    editHandlers();
    server.use(
      http.put(`/api/v1/movies/${ADMIN_MOVIE_ID}`, () =>
        problem(400, 'validation-failed', 'Invalid', { errors: { 'genres[0]': 'size must be at most 30' } }),
      ),
    );

    const { user } = renderApp(`/admin/movies/${ADMIN_MOVIE_ID}`);
    await user.click(await screen.findByRole('button', { name: 'Save changes' }));

    expect(await screen.findByText('size must be at most 30')).toBeInTheDocument();
  });

  it('an unknown movie is "Movie not found"', async () => {
    withSessionCookie({ role: 'ADMIN' });
    server.use(
      http.get(`/api/v1/movies/${ADMIN_MOVIE_ID}`, () => problem(404, 'not-found', 'Movie not found')),
      adminShowsHandler([]),
    );
    renderApp(`/admin/movies/${ADMIN_MOVIE_ID}`);
    expect(await screen.findByRole('heading', { name: 'Movie not found' })).toBeInTheDocument();
  });
});

describe('poster upload', () => {
  const createObjectURL = vi.fn(() => 'blob:preview-1');
  const revokeObjectURL = vi.fn();

  beforeEach(() => {
    // jsdom has no object URLs
    Object.assign(URL, { createObjectURL, revokeObjectURL });
  });
  afterEach(() => {
    createObjectURL.mockClear();
    revokeObjectURL.mockClear();
  });

  function png(name = 'poster.png', size?: number) {
    const file = new File(['png-bytes'], name, { type: 'image/png' });
    if (size !== undefined) Object.defineProperty(file, 'size', { value: size });
    return file;
  }

  /** What MinIO sends for an allowed origin (MINIO_API_CORS_ALLOW_ORIGIN); jsdom's XHR enforces CORS like a browser. */
  const CORS = {
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Methods': 'PUT',
    'Access-Control-Allow-Headers': 'content-type',
  };

  /** presign → PUT to storage → confirm, recording the order and what each step received. */
  function uploadHandlers({
    put = () => new HttpResponse(null, { status: 200, headers: CORS }),
  }: { put?: () => Response } = {}) {
    const calls: string[] = [];
    const seen: { contentType?: string; putType?: string | null; putAuth?: string | null; key?: string } = {};
    server.use(
      http.post(`/api/v1/movies/${ADMIN_MOVIE_ID}/poster/upload-url`, async ({ request }) => {
        calls.push('presign');
        seen.contentType = ((await request.json()) as { contentType: string }).contentType;
        return HttpResponse.json({
          uploadUrl: STORAGE_URL,
          method: 'PUT',
          headers: { 'Content-Type': 'image/png' },
          key: `movies/${ADMIN_MOVIE_ID}/k.png`,
          expiresAt: '2026-12-05T12:10:00Z',
        });
      }),
      http.options(STORAGE_URL.split('?')[0]!, () => new HttpResponse(null, { status: 204, headers: CORS })),
      http.put(STORAGE_URL.split('?')[0]!, ({ request }) => {
        calls.push('put');
        seen.putType = request.headers.get('content-type');
        seen.putAuth = request.headers.get('authorization');
        return put();
      }),
      http.put(`/api/v1/movies/${ADMIN_MOVIE_ID}/poster`, async ({ request }) => {
        calls.push('confirm');
        seen.key = ((await request.json()) as { key: string }).key;
        return HttpResponse.json(theMovie({ posterUrl: `/api/v1/movies/${ADMIN_MOVIE_ID}/poster?v=k` }));
      }),
    );
    return { calls, seen };
  }

  it('rejects a file of the wrong type before sending anything', async () => {
    withSessionCookie({ role: 'ADMIN' });
    editHandlers();
    const { calls } = uploadHandlers();
    renderApp(`/admin/movies/${ADMIN_MOVIE_ID}`);
    const input = await screen.findByLabelText('Choose an image');

    // fireEvent: user-event would honour `accept` and drop the file before the page sees it
    fireEvent.change(input, {
      target: { files: [new File(['<svg/>'], 'x.svg', { type: 'image/svg+xml' })] },
    });

    expect(screen.getByRole('alert')).toHaveTextContent(
      'Choose a JPEG, PNG or WebP image (this file is image/svg+xml)',
    );
    expect(screen.queryByRole('button', { name: 'Upload poster' })).not.toBeInTheDocument();
    expect(calls).toEqual([]);
  });

  it('rejects a file over 5 MB before sending anything', async () => {
    withSessionCookie({ role: 'ADMIN' });
    editHandlers();
    const { calls } = uploadHandlers();
    const { user } = renderApp(`/admin/movies/${ADMIN_MOVIE_ID}`);
    const input = await screen.findByLabelText('Choose an image');

    await user.upload(input, png('big.png', 6 * 1024 * 1024));
    expect(screen.getByRole('alert')).toHaveTextContent('The image is 6.0 MB; the limit is 5 MB.');
    expect(screen.queryByRole('button', { name: 'Upload poster' })).not.toBeInTheDocument();
    expect(calls).toEqual([]);
  });

  it('previews, then presigns → PUTs straight to storage → confirms, and shows the new poster', async () => {
    withSessionCookie({ role: 'ADMIN' });
    editHandlers();
    const { calls, seen } = uploadHandlers();
    const { user } = renderApp(`/admin/movies/${ADMIN_MOVIE_ID}`);

    await user.upload(await screen.findByLabelText('Choose an image'), png());
    expect(screen.getByRole('img', { name: 'Preview of the new poster for Orbit Nine' })).toHaveAttribute(
      'src',
      'blob:preview-1',
    );
    expect(screen.getByText('poster.png (0.0 MB)')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Upload poster' }));

    expect(await screen.findByText('Orbit Nine now shows the new poster.')).toBeInTheDocument();
    expect(calls).toEqual(['presign', 'put', 'confirm']);
    expect(seen).toEqual({
      contentType: 'image/png',
      putType: 'image/png',
      putAuth: null, // our token never goes to storage
      key: `movies/${ADMIN_MOVIE_ID}/k.png`,
    });
    expect(await screen.findByRole('img', { name: 'Orbit Nine poster' })).toHaveAttribute(
      'src',
      `/api/v1/movies/${ADMIN_MOVIE_ID}/poster?v=k`,
    );
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:preview-1');
  });

  it('storage refusing the PUT (403) explains it and does not confirm', async () => {
    withSessionCookie({ role: 'ADMIN' });
    editHandlers();
    const { calls } = uploadHandlers({ put: () => new HttpResponse(null, { status: 403, headers: CORS }) });
    const { user } = renderApp(`/admin/movies/${ADMIN_MOVIE_ID}`);

    await user.upload(await screen.findByLabelText('Choose an image'), png());
    await user.click(screen.getByRole('button', { name: 'Upload poster' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('The storage service refused the upload');
    expect(calls).toEqual(['presign', 'put']);
    // The file is still chosen, so the admin can simply try again
    expect(screen.getByRole('button', { name: 'Upload poster' })).toBeInTheDocument();
  });

  it('storage unreachable (or CORS refused) says so', async () => {
    withSessionCookie({ role: 'ADMIN' });
    editHandlers();
    uploadHandlers({ put: () => HttpResponse.error() });
    const { user } = renderApp(`/admin/movies/${ADMIN_MOVIE_ID}`);

    await user.upload(await screen.findByLabelText('Choose an image'), png());
    await user.click(screen.getByRole('button', { name: 'Upload poster' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('Could not reach the storage service');
  });

  it("the server's verdict on confirm (invalid-poster) is shown with its Ref", async () => {
    withSessionCookie({ role: 'ADMIN' });
    editHandlers();
    uploadHandlers();
    server.use(
      http.put(`/api/v1/movies/${ADMIN_MOVIE_ID}/poster`, () =>
        problem(400, 'invalid-poster', 'The poster is larger than 5120 KB.', { correlationId: 'ref-77' }),
      ),
    );
    const { user } = renderApp(`/admin/movies/${ADMIN_MOVIE_ID}`);

    await user.upload(await screen.findByLabelText('Choose an image'), png());
    await user.click(screen.getByRole('button', { name: 'Upload poster' }));

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('The poster is larger than 5120 KB.');
    expect(alert).toHaveTextContent('Ref: ref-77');
  });

  it('removes a poster after confirmation', async () => {
    withSessionCookie({ role: 'ADMIN' });
    let current = theMovie({ posterUrl: `/api/v1/movies/${ADMIN_MOVIE_ID}/poster?v=old` });
    editHandlers();
    let deleted = false;
    server.use(
      // The server's state: the refetch after the write must see the poster gone
      http.get(`/api/v1/movies/${ADMIN_MOVIE_ID}`, () => HttpResponse.json(current)),
      http.delete(`/api/v1/movies/${ADMIN_MOVIE_ID}/poster`, () => {
        deleted = true;
        current = { ...current, posterUrl: null };
        return new HttpResponse(null, { status: 204 });
      }),
    );
    const { user } = renderApp(`/admin/movies/${ADMIN_MOVIE_ID}`);

    expect(await screen.findByLabelText('Replace with a new image')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Remove poster' }));
    await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Remove poster' }));

    expect(await screen.findByRole('img', { name: 'Orbit Nine: no poster' })).toBeInTheDocument();
    expect(deleted).toBe(true);
  });
});
