import axios from 'axios';

/** Problem types (RFC 7807 `type`) the UI reacts to specifically. The backend defines them in common/ProblemTypes. */
export const ProblemType = {
  validationFailed: 'urn:seatlock:problem:validation-failed',
  emailAlreadyRegistered: 'urn:seatlock:problem:email-already-registered',
  invalidCredentials: 'urn:seatlock:problem:invalid-credentials',
  invalidRefreshToken: 'urn:seatlock:problem:invalid-refresh-token',
} as const;

export const CORRELATION_HEADER = 'X-Correlation-Id';

/** Any failed API call, normalised for the UI. */
export interface ApiProblem {
  /** HTTP status; 0 when no response arrived (network error, server down) */
  status: number;
  title: string;
  detail: string;
  type?: string;
  /** Field name → message, from the backend's validation errors */
  errors?: Record<string, string>;
  /** The request's correlation id: quote it in bug reports, it finds the request in every service's log */
  correlationId?: string;
}

function asRecord(value: unknown): Record<string, unknown> | undefined {
  return typeof value === 'object' && value !== null ? (value as Record<string, unknown>) : undefined;
}

function asString(value: unknown): string | undefined {
  return typeof value === 'string' && value.length > 0 ? value : undefined;
}

function asErrors(value: unknown): Record<string, string> | undefined {
  const record = asRecord(value);
  if (!record) return undefined;
  const errors = Object.fromEntries(
    Object.entries(record).filter((entry): entry is [string, string] => typeof entry[1] === 'string'),
  );
  return Object.keys(errors).length > 0 ? errors : undefined;
}

/**
 * Turns anything thrown by an API call into an {@link ApiProblem}. The correlation id comes from the body (the
 * gateway's own errors carry it), else the response header (every service echoes it), else the id this request sent.
 */
export function toProblem(error: unknown): ApiProblem {
  if (!axios.isAxiosError(error)) {
    return {
      status: 0,
      title: 'Something went wrong',
      detail: error instanceof Error ? error.message : 'An unexpected error occurred.',
    };
  }
  const sentId = asString(error.config?.headers?.get?.(CORRELATION_HEADER));
  const response = error.response;
  if (!response) {
    return {
      status: 0,
      title: "Can't reach the server",
      detail: 'Check your connection and try again.',
      correlationId: sentId,
    };
  }
  const body = asRecord(response.data);
  const headerId = asString((response.headers as Record<string, unknown>)[CORRELATION_HEADER.toLowerCase()]);
  return {
    status: response.status,
    title: asString(body?.title) ?? response.statusText ?? 'Request failed',
    detail: asString(body?.detail) ?? `The server answered ${response.status}.`,
    type: asString(body?.type),
    errors: asErrors(body?.errors),
    correlationId: asString(body?.correlationId) ?? headerId ?? sentId,
  };
}
