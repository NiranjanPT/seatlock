import { screen, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import type { SeatLayout } from '../../../api/catalogApi';
import { SCREEN_ID, THEATRE_ID, adminShow, adminShowsHandler } from '../../../test/admin';
import { layoutSeats, problem } from '../../../test/booking';
import { renderApp, withSessionCookie } from '../../../test/render';
import { server } from '../../../test/server';

const PATH = `/admin/theatres/${THEATRE_ID}/screens/${SCREEN_ID}/layout`;

function builderHandlers({
  layout = null,
  locked = false,
}: { layout?: SeatLayout | null; locked?: boolean } = {}) {
  server.use(
    http.get(`/api/v1/theatres/${THEATRE_ID}`, () =>
      HttpResponse.json({
        id: THEATRE_ID,
        name: 'Riverside Cinemas',
        city: 'Pune',
        address: '1 River Rd',
        screens: [{ id: SCREEN_ID, name: 'Audi 1' }],
      }),
    ),
    http.get(`/api/v1/theatres/${THEATRE_ID}/screens/${SCREEN_ID}/layout`, () =>
      layout ? HttpResponse.json(layout) : problem(404, 'not-found', 'No layout'),
    ),
    adminShowsHandler(locked ? [adminShow()] : []),
  );
}

const summary = () => screen.getByText(/^\d+ seats/);
const preview = () => screen.getByRole('grid', { name: 'Preview of Audi 1' });

describe('seat layout builder', () => {
  it('starts a new screen from a 6 × 10 draft with a live preview', async () => {
    withSessionCookie({ role: 'ADMIN' });
    builderHandlers();

    renderApp(PATH);

    expect(await screen.findByRole('heading', { name: 'Seat layout: Audi 1' })).toBeInTheDocument();
    expect(summary()).toHaveTextContent('60 seats: 40 Silver, 20 Gold');
    expect(preview()).toHaveAttribute('aria-readonly', 'true');
    expect(within(preview()).getByRole('gridcell', { name: 'Row F, seat 10, Gold' })).toBeInTheDocument();
    // The preview is a picture of the layout: nothing in it can be pressed
    expect(within(preview()).queryAllByRole('button')).toHaveLength(0);
  });

  it('aisles, gaps and row categories change the seats, numbered like the server does', async () => {
    withSessionCookie({ role: 'ADMIN' });
    builderHandlers();
    const { user } = renderApp(PATH);
    await screen.findByRole('heading', { name: 'Seat layout: Audi 1' });

    await user.click(screen.getByRole('button', { name: 'Column 5 is an aisle' }));
    expect(screen.getByRole('button', { name: 'Column 5 is an aisle' })).toHaveAttribute(
      'aria-pressed',
      'true',
    );
    expect(summary()).toHaveTextContent('54 seats');
    // Seat 5 of row A now sits right of the aisle, in column 6
    const a5 = within(preview()).getByRole('gridcell', { name: 'Row A, seat 5, Silver' });
    expect(a5).toHaveStyle({ gridColumn: '7' }); // + the row-label column

    await user.click(screen.getByRole('button', { name: 'Row A, column 1: gap' }));
    expect(screen.getByRole('button', { name: 'Row A, column 1: gap' })).toHaveAttribute(
      'aria-pressed',
      'true',
    );
    expect(summary()).toHaveTextContent('53 seats');
    expect(
      within(preview()).queryByRole('gridcell', { name: 'Row A, seat 9, Silver' }),
    ).not.toBeInTheDocument();

    await user.selectOptions(screen.getByRole('combobox', { name: 'Category of row A' }), 'RECLINER');
    expect(summary()).toHaveTextContent('53 seats: 27 Silver, 18 Gold, 8 Recliner');
  });

  it('applies a new size when the field is left, not on every keystroke', async () => {
    withSessionCookie({ role: 'ADMIN' });
    builderHandlers();
    const { user } = renderApp(PATH);
    await screen.findByRole('heading', { name: 'Seat layout: Audi 1' });
    await user.click(screen.getByRole('button', { name: 'Column 9 is an aisle' }));

    const cols = screen.getByLabelText('Columns');
    await user.clear(cols);
    await user.type(cols, '12');
    // Passing through "1" did not shrink the grid (the aisle at 9 is still there)
    expect(summary()).toHaveTextContent('54 seats');
    await user.tab();
    expect(summary()).toHaveTextContent('66 seats');
    expect(screen.getByRole('button', { name: 'Column 9 is an aisle' })).toHaveAttribute(
      'aria-pressed',
      'true',
    );

    await user.clear(screen.getByLabelText('Rows'));
    await user.type(screen.getByLabelText('Rows'), '30{Enter}');
    expect(screen.getByLabelText('Rows')).toHaveValue(6); // out of range: snaps back
  });

  it('keyboard: one Tab stop for the cells, arrows move, Space toggles a gap', async () => {
    withSessionCookie({ role: 'ADMIN' });
    builderHandlers();
    const { user } = renderApp(PATH);
    await screen.findByRole('heading', { name: 'Seat layout: Audi 1' });

    const first = screen.getByRole('button', { name: 'Row A, column 1: gap' });
    expect(first).toHaveAttribute('tabindex', '0');
    expect(screen.getByRole('button', { name: 'Row A, column 2: gap' })).toHaveAttribute('tabindex', '-1');
    first.focus();
    await user.keyboard('{ArrowRight}{ArrowDown} ');
    const b2 = screen.getByRole('button', { name: 'Row B, column 2: gap' });
    expect(b2).toHaveFocus();
    expect(b2).toHaveAttribute('aria-pressed', 'true');
  });

  it('saves the layout as the API expects and says how many seats it has', async () => {
    withSessionCookie({ role: 'ADMIN' });
    builderHandlers();
    let body: unknown;
    server.use(
      http.put(`/api/v1/theatres/${THEATRE_ID}/screens/${SCREEN_ID}/layout`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ rows: 2, cols: 3, seatCount: 5, seats: [] });
      }),
    );
    const { user } = renderApp(PATH);
    await screen.findByRole('heading', { name: 'Seat layout: Audi 1' });

    await user.clear(screen.getByLabelText('Rows'));
    await user.type(screen.getByLabelText('Rows'), '2{Enter}');
    await user.clear(screen.getByLabelText('Columns'));
    await user.type(screen.getByLabelText('Columns'), '3{Enter}');
    await user.click(screen.getByRole('button', { name: 'Row B, column 3: gap' }));
    await user.selectOptions(screen.getByRole('combobox', { name: 'Category of row B' }), 'GOLD');
    await user.click(screen.getByRole('button', { name: 'Save layout' }));

    expect(await screen.findByText('Audi 1 has 5 seats.')).toBeInTheDocument();
    expect(body).toEqual({
      rows: 2,
      cols: 3,
      rowCategories: ['SILVER', 'GOLD'],
      aisleColumns: [],
      gaps: [{ row: 2, col: 3 }],
    });
  });

  it('refuses a layout without seats before sending it', async () => {
    withSessionCookie({ role: 'ADMIN' });
    builderHandlers();
    let puts = 0;
    server.use(
      http.put(
        `/api/v1/theatres/${THEATRE_ID}/screens/${SCREEN_ID}/layout`,
        () => (puts++, HttpResponse.json({})),
      ),
    );
    const { user } = renderApp(PATH);
    await screen.findByRole('heading', { name: 'Seat layout: Audi 1' });

    await user.clear(screen.getByLabelText('Columns'));
    await user.type(screen.getByLabelText('Columns'), '1{Enter}');
    await user.click(screen.getByRole('button', { name: 'Column 1 is an aisle' }));
    await user.click(screen.getByRole('button', { name: 'Save layout' }));

    expect(screen.getByRole('alert')).toHaveTextContent('The layout has no seats');
    expect(puts).toBe(0);
  });

  it("shows the server's reason for an invalid layout", async () => {
    withSessionCookie({ role: 'ADMIN' });
    builderHandlers();
    server.use(
      http.put(`/api/v1/theatres/${THEATRE_ID}/screens/${SCREEN_ID}/layout`, () =>
        problem(400, 'invalid-layout', 'aisle column 60 is outside 1..10'),
      ),
    );
    const { user } = renderApp(PATH);
    await user.click(await screen.findByRole('button', { name: 'Save layout' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('aisle column 60 is outside 1..10');
  });

  it('loads a saved layout back into the editor: aisles, gaps and categories', async () => {
    withSessionCookie({ role: 'ADMIN' });
    const seats = layoutSeats(); // 4 × 6, aisle at column 4, grid row 3 empty, row C two recliners
    builderHandlers({ layout: { rows: 4, cols: 6, seatCount: seats.length, seats } });

    renderApp(PATH);

    expect(await screen.findByText(/^12 seats/)).toHaveTextContent('12 seats: 5 Silver, 5 Gold, 2 Recliner');
    expect(screen.getByRole('button', { name: 'Column 4 is an aisle' })).toHaveAttribute(
      'aria-pressed',
      'true',
    );
    expect(screen.getByRole('button', { name: 'Row C, column 1: gap' })).toHaveAttribute(
      'aria-pressed',
      'true',
    );
    expect(screen.getByRole('combobox', { name: 'Category of row B' })).toHaveValue('GOLD');
    // catalog letters rows by grid row, so the recliners in grid row 4 are row D (the P10 fixture calls them C)
    expect(within(preview()).getByRole('gridcell', { name: 'Row D, seat 2, Recliner' })).toBeInTheDocument();
  });

  it('a screen with shows is read-only and says why', async () => {
    withSessionCookie({ role: 'ADMIN' });
    const seats = layoutSeats();
    builderHandlers({ layout: { rows: 4, cols: 6, seatCount: seats.length, seats }, locked: true });

    renderApp(PATH);

    const note = await screen.findByRole('note');
    expect(note).toHaveTextContent('This seat layout is locked');
    expect(note).toHaveTextContent('Audi 1 already has shows');
    expect(screen.queryByRole('button', { name: 'Save layout' })).not.toBeInTheDocument();
    expect(screen.queryByRole('grid', { name: 'Seat grid editor' })).not.toBeInTheDocument();
    expect(preview()).toBeInTheDocument();
  });

  it('turns read-only when the server says the layout just got locked (409)', async () => {
    withSessionCookie({ role: 'ADMIN' });
    builderHandlers();
    server.use(
      http.put(`/api/v1/theatres/${THEATRE_ID}/screens/${SCREEN_ID}/layout`, () =>
        problem(409, 'layout-locked', 'Screen already has shows'),
      ),
    );
    const { user } = renderApp(PATH);

    await user.click(await screen.findByRole('button', { name: 'Save layout' }));

    expect(await screen.findByRole('note')).toHaveTextContent('This seat layout is locked');
    expect(screen.queryByRole('button', { name: 'Save layout' })).not.toBeInTheDocument();
  });

  it('an unknown screen is "Screen not found"', async () => {
    withSessionCookie({ role: 'ADMIN' });
    builderHandlers();
    renderApp(`/admin/theatres/${THEATRE_ID}/screens/0193dddd-0000-7000-8000-0000000000ff/layout`);
    expect(await screen.findByRole('heading', { name: 'Screen not found' })).toBeInTheDocument();
  });
});
