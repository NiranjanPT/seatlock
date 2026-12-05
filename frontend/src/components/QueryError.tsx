import { toProblem } from '../api/problem';
import { Button } from './ui';

/** Inline error state for a failed query: what went wrong, the Ref to quote, and a retry. */
export function QueryError({ error, onRetry }: { error: unknown; onRetry?: () => void }) {
  const problem = toProblem(error);
  return (
    <div role="alert" className="rounded-xl border border-red-200 bg-red-50 p-6 text-sm text-red-800">
      <p className="font-semibold">{problem.title}</p>
      <p>{problem.detail}</p>
      {problem.correlationId && (
        <p className="mt-2 text-xs">
          Ref: <code className="font-mono break-all">{problem.correlationId}</code>
        </p>
      )}
      {onRetry && (
        <Button variant="secondary" className="mt-4" onClick={onRetry}>
          Try again
        </Button>
      )}
    </div>
  );
}
