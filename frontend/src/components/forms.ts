import type { FieldValues, Path, UseFormSetError } from 'react-hook-form';
import type { ApiProblem } from '../api/problem';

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
  for (const [field, message] of Object.entries(problem.errors ?? {})) {
    if ((fields as readonly string[]).includes(field)) {
      setError(field as Path<T>, { type: 'server', message });
      applied = true;
    }
  }
  return applied;
}
