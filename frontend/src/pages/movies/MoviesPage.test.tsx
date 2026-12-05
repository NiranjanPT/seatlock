import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import type { MovieFilters, MovieSummary, Page } from '../../api/catalogApi';
import { movieSummary, page } from '../../test/catalog';
import { renderApp, withoutSessionCookie, withSessionCookie } from '../../test/render';
import { server } from '../../test/server';

const FILTERS: MovieFilters = {
  cities: ['Mumbai', 'Pune'],
  genres: ['Drama', 'Sci-Fi'],
  languages: ['English', 'Hindi'],
};

/** Serves the catalog and records every search request's query parameters. */
function catalog(search: (params: URLSearchParams) => Page<MovieSummary>, filters: MovieFilters = FILTERS) {
  const requests: URLSearchParams[] = [];
  server.use(
    http.get('/api/v1/movies/filters', () => HttpResponse.json(filters)),
    http.get('/api/v1/movies', ({ request }) => {
      const params = new URL(request.url).searchParams;
      requests.push(params);
      return HttpResponse.json(search(params));
    }),
  );
  return requests;
}

/** 30 movies over two pages of 24. */
function thirtyMovies(params: URLSearchParams) {
  const pageNumber = Number(params.get('page'));
  const count = pageNumber === 0 ? 24 : 6;
  const content = Array.from({ length: count }, () => movieSummary());
  return page(content, { page: pageNumber, totalElements: 30 });
}

const location = (router: ReturnType<typeof renderApp>['router']) => router.state.location.search;

describe('filters ↔ URL', () => {
  it('the URL drives the request and the controls', async () => {
    withoutSessionCookie();
    const requests = catalog(thirtyMovies);

    renderApp('/?genre=Drama&city=Pune&page=2');

    expect(await screen.findByText('Page 2 of 2')).toBeInTheDocument();
    const sent = requests.at(-1)!;
    expect(Object.fromEntries(sent)).toEqual({ city: 'Pune', genre: 'Drama', page: '1', size: '24' });
    await waitFor(() => expect(screen.getByLabelText('City')).toHaveValue('Pune'));
    expect(screen.getByLabelText('Genre')).toHaveValue('Drama');
    expect(screen.getByLabelText('Language')).toHaveValue('');
  });

  it('a filter change updates the URL and starts again at page 1', async () => {
    withoutSessionCookie();
    const requests = catalog(thirtyMovies);
    const { router, user } = renderApp('/?genre=Drama&page=2');
    await screen.findByText('Page 2 of 2');

    await user.selectOptions(screen.getByLabelText('City'), 'Mumbai');

    expect(location(router)).toBe('?city=Mumbai&genre=Drama');
    await waitFor(() => expect(requests.at(-1)?.get('city')).toBe('Mumbai'));
    expect(requests.at(-1)?.get('page')).toBe('0');
  });

  it('a value in another case from a shared link still selects the option', async () => {
    withoutSessionCookie();
    catalog(thirtyMovies);

    renderApp('/?city=pune');

    await waitFor(() => expect(screen.getByLabelText('City')).toHaveValue('Pune'));
  });

  it('Back and Forward restore the earlier filters, search box included', async () => {
    withoutSessionCookie();
    catalog(thirtyMovies);
    const { router, user } = renderApp('/');
    await screen.findByText('30 movies');

    await user.selectOptions(screen.getByLabelText('Genre'), 'Drama'); // push
    await user.type(screen.getByLabelText('Search'), 'dune'); // debounced, replaces the entry
    await waitFor(() => expect(location(router)).toBe('?q=dune&genre=Drama'));
    await user.selectOptions(screen.getByLabelText('City'), 'Pune'); // push
    expect(location(router)).toBe('?q=dune&city=Pune&genre=Drama');

    await act(() => router.navigate(-1));
    expect(location(router)).toBe('?q=dune&genre=Drama');
    expect(screen.getByLabelText('City')).toHaveValue('');
    expect(screen.getByLabelText('Search')).toHaveValue('dune');

    await act(() => router.navigate(-1));
    expect(location(router)).toBe('');
    expect(screen.getByLabelText('Genre')).toHaveValue('');
    expect(screen.getByLabelText('Search')).toHaveValue('');

    await act(() => router.navigate(1));
    expect(screen.getByLabelText('Search')).toHaveValue('dune');
    expect(screen.getByLabelText('Genre')).toHaveValue('Drama');
  });
});

describe('search', () => {
  it('is debounced: typing a word sends one request, for the whole word', async () => {
    withoutSessionCookie();
    const requests = catalog(thirtyMovies);
    const { router, user } = renderApp('/');
    await screen.findByText('30 movies');

    await user.type(screen.getByLabelText('Search'), 'dune');
    // Typing took a few milliseconds, well under the 300 ms debounce: nothing sent yet
    expect(requests.filter((params) => params.has('q'))).toHaveLength(0);

    await waitFor(() => expect(location(router)).toBe('?q=dune'));
    await waitFor(() => expect(requests.filter((params) => params.has('q'))).toHaveLength(1));
    expect(requests.find((params) => params.has('q'))?.get('q')).toBe('dune');
  });

  it('Enter searches at once', async () => {
    withoutSessionCookie();
    catalog(thirtyMovies);
    const { router, user } = renderApp('/');
    await screen.findByText('30 movies');

    await user.type(screen.getByLabelText('Search'), 'dune{Enter}');

    expect(location(router)).toBe('?q=dune');
  });
});

describe('pagination', () => {
  it('Next and Previous are links that move through the pages', async () => {
    withoutSessionCookie();
    const requests = catalog(thirtyMovies);
    const { router, user } = renderApp('/');

    expect(await screen.findByText('Page 1 of 2')).toBeInTheDocument();
    expect(within(screen.getByRole('list', { name: 'Movies' })).getAllByRole('listitem')).toHaveLength(24);
    const pagination = screen.getByRole('navigation', { name: 'Pagination' });
    expect(within(pagination).queryByRole('link', { name: 'Previous' })).not.toBeInTheDocument();

    await user.click(within(pagination).getByRole('link', { name: 'Next' }));

    expect(location(router)).toBe('?page=2');
    expect(await screen.findByText('Page 2 of 2')).toBeInTheDocument();
    await waitFor(() => expect(screen.getByRole('list', { name: 'Movies' }).children).toHaveLength(6));
    expect(requests.at(-1)?.get('page')).toBe('1');

    await user.click(screen.getByRole('link', { name: 'Previous' }));
    expect(location(router)).toBe('');
  });

  it('a page past the last offers page 1', async () => {
    withoutSessionCookie();
    catalog(() => page([], { page: 4, totalElements: 3 }));

    renderApp('/?page=5&genre=Drama');

    expect(await screen.findByText(/past the last one/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Go to page 1' })).toHaveAttribute('href', '/?genre=Drama');
  });
});

describe('empty states', () => {
  it('a new system: "No movies yet" without an admin link for users', async () => {
    withSessionCookie({ role: 'USER' });

    renderApp('/');

    expect(await screen.findByRole('heading', { name: 'No movies yet' })).toBeInTheDocument();
    expect(screen.getByText(/Check back soon/)).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'admin area' })).not.toBeInTheDocument();
  });

  it('a new system: admins get a link to the admin area', async () => {
    withSessionCookie({ role: 'ADMIN', name: 'Admin' });

    renderApp('/');

    expect(await screen.findByRole('link', { name: 'admin area' })).toHaveAttribute('href', '/admin');
  });

  it('no results for the filters offers a reset back to all movies', async () => {
    withoutSessionCookie();
    catalog((params) => (params.has('genre') ? page([]) : thirtyMovies(params)));
    const { router, user } = renderApp('/?genre=Drama&language=Hindi');

    expect(await screen.findByRole('heading', { name: 'No movies match these filters' })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'No movies yet' })).not.toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Show all movies' }));

    expect(location(router)).toBe('');
    expect(await screen.findByText('30 movies')).toBeInTheDocument();
  });

  it('Reset filters is disabled without filters', async () => {
    withoutSessionCookie();
    catalog(thirtyMovies);

    renderApp('/');

    await screen.findByText('30 movies');
    expect(screen.getByRole('button', { name: 'Reset filters' })).toBeDisabled();
  });
});

describe('movie cards', () => {
  it('show the details and link to the movie, carrying the city', async () => {
    withoutSessionCookie();
    const dune = movieSummary({
      title: 'Dune: Part Two',
      genres: ['Sci-Fi', 'Adventure'],
      language: 'English',
      durationMinutes: 166,
      rating: 'UA',
    });
    catalog(() => page([dune]));

    renderApp('/?city=Pune');

    const link = await screen.findByRole('link', { name: 'Dune: Part Two' });
    expect(link).toHaveAttribute('href', `/movies/${dune.id}?city=Pune`);
    const card = link.closest('li')!;
    expect(within(card).getByText('Sci-Fi, Adventure')).toBeInTheDocument();
    expect(within(card).getByText('2h 46m')).toBeInTheDocument();
    expect(card).toHaveTextContent('Rated UA');
    const poster = within(card).getByRole('img', { name: 'Dune: Part Two poster' });
    expect(poster).toHaveAttribute('src', `/api/v1/movies/${dune.id}/poster`);
    expect(poster).toHaveAttribute('loading', 'lazy');
  });

  it('a poster that fails to load, or none at all, becomes a placeholder', async () => {
    withoutSessionCookie();
    catalog(() =>
      page([movieSummary({ title: 'Broken' }), movieSummary({ title: 'Plain', posterUrl: null })]),
    );
    renderApp('/');

    fireEvent.error(await screen.findByRole('img', { name: 'Broken poster' }));

    expect(screen.getByRole('img', { name: 'Broken: no poster' })).toBeInTheDocument();
    expect(screen.queryByRole('img', { name: 'Broken poster' })).not.toBeInTheDocument();
    expect(screen.getByRole('img', { name: 'Plain: no poster' })).toBeInTheDocument();
  });
});

describe('errors', () => {
  it('a server error shows a toast with the Ref and an inline error with retry', async () => {
    withoutSessionCookie();
    let fail = true;
    server.use(
      http.get('/api/v1/movies', () =>
        fail
          ? HttpResponse.json(
              { title: 'Internal error', status: 500, detail: 'Something broke.', correlationId: 'corr-500' },
              { status: 500 },
            )
          : HttpResponse.json(page([movieSummary({ title: 'Back again' })])),
      ),
    );
    const { user } = renderApp('/');

    // The toast (it has the Copy button) and the inline error both quote the Ref
    const toast = (await screen.findByRole('button', { name: 'Copy' })).closest('[role="alert"]')!;
    expect(toast).toHaveTextContent('Internal error');
    expect(toast).toHaveTextContent('Ref: corr-500');
    const inline = screen.getAllByRole('alert').find((alert) => alert !== toast)!;
    expect(inline).toHaveTextContent('Ref: corr-500');

    fail = false;
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByRole('link', { name: 'Back again' })).toBeInTheDocument();
  });
});
