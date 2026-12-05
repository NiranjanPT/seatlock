import { zodResolver } from '@hookform/resolvers/zod';
import { useMutation, useQueries, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useForm } from 'react-hook-form';
import { Link } from 'react-router';
import {
  adminKeys,
  createScreen,
  deleteScreen,
  getLayout,
  renameScreen,
  type TheatreDetails,
} from '../../../api/adminApi';
import { ProblemType, toProblem } from '../../../api/problem';
import { ConfirmDialog } from '../../../components/ConfirmDialog';
import { FormField } from '../../../components/FormField';
import { applyFieldErrors } from '../../../components/forms';
import { toast } from '../../../components/toastStore';
import { Button } from '../../../components/ui';
import { Card, TableFrame, linkStyle, td, th } from '../adminUi';
import { afterCatalogWrite } from '../invalidate';
import { screenSchema, type ScreenValues } from './theatreSchema';

type Screen = TheatreDetails['screens'][number];

/** One name field: adding a screen, or renaming one in place. 409 duplicate-screen lands on the field. */
function ScreenNameForm({
  label,
  initial = '',
  submitLabel,
  onSave,
  onCancel,
}: {
  label: string;
  initial?: string;
  submitLabel: string;
  onSave: (name: string) => Promise<unknown>;
  onCancel?: () => void;
}) {
  const {
    register,
    handleSubmit,
    setError,
    reset,
    formState: { errors, isSubmitting },
  } = useForm<ScreenValues>({ resolver: zodResolver(screenSchema), defaultValues: { name: initial } });

  const onSubmit = async ({ name }: ScreenValues) => {
    try {
      await onSave(name);
      reset({ name: '' });
    } catch (error) {
      const problem = toProblem(error);
      if (problem.type === ProblemType.duplicateScreen) {
        setError('name', { type: 'server', message: 'This theatre already has a screen with that name.' });
      } else if (!applyFieldErrors(problem, setError, ['name'])) {
        toast.problem(problem);
      }
    }
  };

  return (
    <form
      noValidate
      onSubmit={(e) => void handleSubmit(onSubmit)(e)}
      className="flex flex-wrap items-start gap-2"
    >
      <div className="min-w-48 flex-1">
        <FormField label={label} registration={register('name')} error={errors.name} autoComplete="off" />
      </div>
      <div className="flex gap-2 sm:mt-6">
        <Button type="submit" loading={isSubmitting}>
          {submitLabel}
        </Button>
        {onCancel && (
          <Button type="button" variant="secondary" onClick={onCancel}>
            Cancel
          </Button>
        )}
      </div>
    </form>
  );
}

/** The theatre's screens: add, rename, delete, and each one's seat layout (step 2 of the first run). */
export function ScreensPanel({ theatre }: { theatre: TheatreDetails }) {
  const queryClient = useQueryClient();
  const [renaming, setRenaming] = useState<string | null>(null);
  const [toDelete, setToDelete] = useState<Screen | null>(null);
  const [deleteError, setDeleteError] = useState<string | null>(null);

  // One small request per screen: a theatre has a handful of screens
  const layouts = useQueries({
    queries: theatre.screens.map((screen) => ({
      queryKey: adminKeys.layout(theatre.id, screen.id),
      queryFn: () => getLayout(theatre.id, screen.id),
    })),
  });

  const remove = useMutation({
    mutationFn: (screen: Screen) => deleteScreen(theatre.id, screen.id),
    onSuccess: async (_, screen) => {
      setToDelete(null);
      toast.success('Screen deleted', `${screen.name} is gone.`);
      await afterCatalogWrite(queryClient);
    },
    onError: (error) => {
      const problem = toProblem(error);
      if (problem.type === ProblemType.resourceInUse) {
        setDeleteError('This screen has shows (past ones count too), so it can no longer be deleted.');
      } else {
        setToDelete(null);
        toast.problem(problem);
      }
    },
  });

  const add = async (name: string) => {
    const screen = await createScreen(theatre.id, name);
    toast.success('Screen added', `Next: build the seat layout of ${screen.name}.`);
    await afterCatalogWrite(queryClient);
  };

  const rename = async (screenId: string, name: string) => {
    await renameScreen(theatre.id, screenId, name);
    setRenaming(null);
    toast.success('Screen renamed');
    await afterCatalogWrite(queryClient);
  };

  return (
    <Card title="Screens">
      {theatre.screens.length === 0 ? (
        <p className="mb-4 text-sm text-slate-600">
          No screens yet. Add one, then build its seat layout: shows can only be scheduled on a screen with a
          layout.
        </p>
      ) : (
        <div className="mb-6">
          <TableFrame caption={`Screens of ${theatre.name}`}>
            <thead>
              <tr>
                <th scope="col" className={th}>
                  Screen
                </th>
                <th scope="col" className={th}>
                  Seat layout
                </th>
                <th scope="col" className={th}>
                  <span className="sr-only">Actions</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {theatre.screens.map((screen, i) => {
                const layout = layouts[i];
                const layoutPath = `/admin/theatres/${theatre.id}/screens/${screen.id}/layout`;
                return (
                  <tr key={screen.id}>
                    <th scope="row" className={`${td} font-medium`}>
                      {renaming === screen.id ? (
                        <ScreenNameForm
                          label={`New name for ${screen.name}`}
                          initial={screen.name}
                          submitLabel="Save"
                          onSave={(name) => rename(screen.id, name)}
                          onCancel={() => setRenaming(null)}
                        />
                      ) : (
                        screen.name
                      )}
                    </th>
                    <td className={td}>
                      {layout?.isPending && <span className="text-slate-500">Loading…</span>}
                      {layout?.data === null && (
                        <Link
                          to={layoutPath}
                          className={linkStyle}
                          aria-label={`Build the seat layout of ${screen.name}`}
                        >
                          No layout yet: build it
                        </Link>
                      )}
                      {layout?.data && (
                        <Link
                          to={layoutPath}
                          className={linkStyle}
                          aria-label={`Seat layout of ${screen.name}`}
                        >
                          {layout.data.seatCount} seats
                        </Link>
                      )}
                      {layout?.isError && <span className="text-red-700">Could not load</span>}
                    </td>
                    <td className={`${td} text-right whitespace-nowrap`}>
                      {renaming !== screen.id && (
                        <>
                          <Button
                            variant="ghost"
                            aria-label={`Rename ${screen.name}`}
                            onClick={() => setRenaming(screen.id)}
                          >
                            Rename
                          </Button>
                          <Button
                            variant="ghost"
                            className="text-red-700"
                            aria-label={`Delete ${screen.name}`}
                            onClick={() => {
                              setDeleteError(null);
                              setToDelete(screen);
                            }}
                          >
                            Delete
                          </Button>
                        </>
                      )}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </TableFrame>
        </div>
      )}
      <ScreenNameForm label="New screen name" submitLabel="Add screen" onSave={add} />
      {toDelete && (
        <ConfirmDialog
          title={`Delete ${toDelete.name}?`}
          confirmLabel="Delete screen"
          busy={remove.isPending}
          error={deleteError}
          onConfirm={() => remove.mutate(toDelete)}
          onClose={() => setToDelete(null)}
        >
          The screen and its seat layout are removed. A screen that has had shows cannot be deleted.
        </ConfirmDialog>
      )}
    </Card>
  );
}
