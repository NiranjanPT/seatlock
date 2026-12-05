import type { FieldValues, Path, UseFormSetError } from 'react-hook-form';
import type { ApiProblem } from '../api/problem';

/**
 * The server's field path as a form path: Spring reports `prices[GOLD]` for a map entry and `genres[2]` for a list
 * item. A map entry becomes `prices.GOLD` (one field per category); a list item becomes the list (`genres`), which is
 * one field in the form.
 */
export function formPath(serverField: string): string {
  return serverField.replace(/\[([A-Za-z_]\w*)\]/g, '.$1').replace(/\[\d+\]$/, '');
}

/**
 * Puts the server's validation errors (ProblemDetail `errors`: field → message) on the matching form fields.
 * Returns true if at least one field got a message; the caller shows anything else (title/detail) as a toast.
 */
export function applyFieldErrors<T extends FieldValues>(
  problem: ApiProblem,
  setError: UseFormSetError<T>,
  fields: readonly Path<T>[],
): boolean {
  let applied = false;
  for (const [serverField, message] of Object.entries(problem.errors ?? {})) {
    const field = formPath(serverField);
    if ((fields as readonly string[]).includes(field)) {
      setError(field as Path<T>, { type: 'server', message });
      applied = true;
    }
  }
  return applied;
}
