import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useMemo, useState } from 'react';
import { useParams } from 'react-router';
import { adminKeys, getLayout, getTheatre, hasShows, saveLayout } from '../../../api/adminApi';
import type { SeatLayout } from '../../../api/catalogApi';
import { ProblemType, toProblem } from '../../../api/problem';
import { QueryError } from '../../../components/QueryError';
import { toast } from '../../../components/toastStore';
import { Button, Skeleton } from '../../../components/ui';
import { isUuid } from '../../../lib/ids';
import { NotFoundPage } from '../../NotFoundPage';
import { SeatMap } from '../../show/SeatMap';
import { CATEGORY_LABEL, CATEGORY_ORDER } from '../../show/seatLabels';
import { AdminPageHeader, Card, LockNotice } from '../adminUi';
import { afterCatalogWrite } from '../invalidate';
import { LayoutGrid } from './LayoutGrid';
import {
  MAX_COLS,
  MAX_ROWS,
  countByCategory,
  fromLayout,
  newDraft,
  previewSeats,
  resize,
  setRowCategory,
  toRequest,
  toggleAisle,
  toggleGap,
  validateLayout,
  type LayoutDraft,
} from './layoutModel';

/**
 * A grid dimension. Applied on blur or Enter, not per keystroke: typing "12" over "10" must not shrink the grid to
 * 1 column on the way (which would drop the aisles and gaps beyond it). An invalid value snaps back.
 */
function SizeInput({
  label,
  value,
  max,
  disabled,
  onChange,
}: {
  label: string;
  value: number;
  max: number;
  disabled: boolean;
  onChange: (value: number) => void;
}) {
  const id = `layout-${label.toLowerCase()}`;
  const [text, setText] = useState(String(value));
  const [shown, setShown] = useState(value);
  if (value !== shown) {
    // The draft changed elsewhere (a reload of the saved layout): show the new value
    setShown(value);
    setText(String(value));
  }

  const commit = () => {
    const next = Number(text);
    if (Number.isInteger(next) && next >= 1 && next <= max) {
      if (next !== value) onChange(next);
    } else {
      setText(String(value));
    }
  };

  return (
    <div>
      <label htmlFor={id} className="block text-sm font-medium text-slate-700">
        {label}
      </label>
      <input
        id={id}
        type="number"
        inputMode="numeric"
        min={1}
        max={max}
        value={text}
        disabled={disabled}
        aria-describedby={`${id}-hint`}
        onChange={(e) => setText(e.target.value)}
        onBlur={commit}
        onKeyDown={(e) => {
          if (e.key === 'Enter') {
            e.preventDefault();
            commit();
          }
        }}
        className="mt-1 block w-24 rounded-md border border-slate-300 px-3 py-2 text-sm"
      />
      <p id={`${id}-hint`} className="mt-1 text-xs text-slate-500">
        1 to {max}, applied when you leave the field
      </p>
    </div>
  );
}

function Summary({ draft }: { draft: LayoutDraft }) {
  const seats = previewSeats(draft);
  const counts = countByCategory(seats);
  const parts = CATEGORY_ORDER.filter((c) => counts[c]).map((c) => `${counts[c]} ${CATEGORY_LABEL[c]}`);
  return (
    <p aria-live="polite" className="text-sm font-medium">
      {seats.length} seats{parts.length > 0 && `: ${parts.join(', ')}`}
    </p>
  );
}

function Editor({
  theatreId,
  screenId,
  screenName,
  saved,
  locked: lockedAtLoad,
}: {
  theatreId: string;
  screenId: string;
  screenName: string;
  saved: SeatLayout | null;
  locked: boolean;
}) {
  const queryClient = useQueryClient();
  const [draft, setDraft] = useState<LayoutDraft>(() => (saved ? fromLayout(saved) : newDraft()));
  const [locked, setLocked] = useState(lockedAtLoad);
  const [problems, setProblems] = useState<string[]>([]);
  const [saving, setSaving] = useState(false);
  const preview = useMemo(() => previewSeats(draft), [draft]);

  const update = (next: LayoutDraft) => {
    setDraft(next);
    if (problems.length > 0) setProblems(validateLayout(next));
  };

  const save = async () => {
    const found = validateLayout(draft);
    setProblems(found);
    if (found.length > 0) return;
    setSaving(true);
    try {
      const layout = await saveLayout(theatreId, screenId, toRequest(draft));
      queryClient.setQueryData(adminKeys.layout(theatreId, screenId), layout);
      toast.success('Seat layout saved', `${screenName} has ${layout.seatCount} seats.`);
      await afterCatalogWrite(queryClient);
    } catch (error) {
      const problem = toProblem(error);
      if (problem.type === ProblemType.layoutLocked) {
        setLocked(true);
      } else if (
        problem.type === ProblemType.invalidLayout ||
        problem.type === ProblemType.validationFailed
      ) {
        setProblems([problem.detail, ...Object.values(problem.errors ?? {})]);
      } else {
        toast.problem(problem);
      }
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className="space-y-6">
      {locked && (
        <LockNotice title="This seat layout is locked">
          {screenName} already has shows (past shows count too). Its seats are fixed: booking keeps seats,
          holds and tickets by seat id (A7), so changing them would orphan those. For a different layout, add
          a new screen.
        </LockNotice>
      )}
      {!locked && (
        <Card title="Grid">
          <div className="mb-4 flex flex-wrap items-end gap-6">
            <SizeInput
              label="Rows"
              value={draft.rows}
              max={MAX_ROWS}
              disabled={saving}
              onChange={(rows) => update(resize(draft, rows, draft.cols))}
            />
            <SizeInput
              label="Columns"
              value={draft.cols}
              max={MAX_COLS}
              disabled={saving}
              onChange={(cols) => update(resize(draft, draft.rows, cols))}
            />
            <p className="max-w-md text-sm text-slate-600">
              Rows are lettered from the front (A). Pick a category per row, mark aisle columns, and click a
              cell to make it a gap (no seat). Seats are numbered left to right, skipping aisles and gaps.
            </p>
          </div>
          <LayoutGrid
            draft={draft}
            onCategory={(row, category) => update(setRowCategory(draft, row, category))}
            onAisle={(col) => update(toggleAisle(draft, col))}
            onGap={(row, col) => update(toggleGap(draft, row, col))}
          />
        </Card>
      )}
      <Card title="Preview">
        <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
          <Summary draft={draft} />
          {!locked && (
            <Button onClick={() => void save()} loading={saving}>
              Save layout
            </Button>
          )}
        </div>
        {problems.length > 0 && (
          <div
            role="alert"
            className="mb-4 rounded-md border border-red-200 bg-red-50 p-3 text-sm text-red-800"
          >
            <ul className="list-disc pl-5">
              {problems.map((problem) => (
                <li key={problem}>{problem}</li>
              ))}
            </ul>
          </div>
        )}
        {preview.length > 0 ? (
          <SeatMap
            readOnly
            label={`Preview of ${screenName}`}
            seats={preview}
            cols={draft.cols}
            prices={{}}
          />
        ) : (
          <p className="text-sm text-slate-600">No seats yet.</p>
        )}
      </Card>
    </div>
  );
}

/**
 * `/admin/theatres/:theatreId/screens/:screenId/layout`: the seat-layout builder (step 2 of the first run). Editable
 * until the screen gets its first show; then read-only (catalog answers 409 layout-locked).
 */
export function LayoutBuilderPage() {
  const { theatreId = '', screenId = '' } = useParams();
  const valid = isUuid(theatreId) && isUuid(screenId);

  const theatre = useQuery({
    queryKey: adminKeys.theatre(theatreId),
    queryFn: () => getTheatre(theatreId),
    enabled: valid,
  });
  const layout = useQuery({
    queryKey: adminKeys.layout(theatreId, screenId),
    queryFn: () => getLayout(theatreId, screenId),
    enabled: valid,
  });
  // "Does this screen have shows?" decides whether the layout can change, before the admin tries
  const locked = useQuery({
    queryKey: adminKeys.shows({ screenId, size: 1 }),
    queryFn: () => hasShows({ screenId }),
    enabled: valid,
  });

  const screen = theatre.data?.screens.find((s) => s.id === screenId);
  if (!valid || toProblem(theatre.error).status === 404 || (theatre.data && !screen)) {
    return <NotFoundPage title="Screen not found" message="It may have been deleted." />;
  }

  const failed = theatre.error ?? layout.error ?? locked.error;
  const ready = screen && layout.data !== undefined && locked.data !== undefined;

  return (
    <section>
      <AdminPageHeader
        title={screen ? `Seat layout: ${screen.name}` : 'Seat layout'}
        back={{ to: `/admin/theatres/${theatreId}`, label: theatre.data?.name ?? 'Theatre' }}
      />
      {failed && (
        <QueryError
          error={failed}
          onRetry={() => void Promise.all([theatre.refetch(), layout.refetch(), locked.refetch()])}
        />
      )}
      {!failed && !ready && <Skeleton className="h-64" />}
      {ready && (
        <Editor
          theatreId={theatreId}
          screenId={screenId}
          screenName={screen.name}
          saved={layout.data}
          locked={locked.data}
        />
      )}
    </section>
  );
}
