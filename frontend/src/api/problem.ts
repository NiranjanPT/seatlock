import axios from 'axios';

/** Problem types (RFC 7807 `type`) the UI reacts to specifically. The backend defines them in common/ProblemTypes. */
export const ProblemType = {
  validationFailed: 'urn:seatlock:problem:validation-failed',
  emailAlreadyRegistered: 'urn:seatlock:problem:email-already-registered',
  invalidCredentials: 'urn:seatlock:problem:invalid-credentials',
  invalidRefreshToken: 'urn:seatlock:problem:invalid-refresh-token',
  // booking-service (holds, checkout, cancel)
  seatsUnavailable: 'urn:seatlock:problem:seats-unavailable',
  activeHoldExists: 'urn:seatlock:problem:active-hold-exists',
  showStarted: 'urn:seatlock:problem:show-started',
  paymentDeclined: 'urn:seatlock:problem:payment-declined',
  paymentError: 'urn:seatlock:problem:payment-error',
  holdLost: 'urn:seatlock:problem:hold-lost',
  holdExpired: 'urn:seatlock:problem:hold-expired',
  holdNotActive: 'urn:seatlock:problem:hold-not-active',
  holdConverted: 'urn:seatlock:problem:hold-converted',
  checkoutAbandoned: 'urn:seatlock:problem:checkout-abandoned',
  checkoutInProgress: 'urn:seatlock:problem:checkout-in-progress',
  idempotencyKeyReused: 'urn:seatlock:problem:idempotency-key-reused',
  cancellationClosed: 'urn:seatlock:problem:cancellation-closed',
  bookingNotCancellable: 'urn:seatlock:problem:booking-not-cancellable',
  // catalog-service admin writes
  notFound: 'urn:seatlock:problem:not-found',
  resourceInUse: 'urn:seatlock:problem:resource-in-use',
  duplicateScreen: 'urn:seatlock:problem:duplicate-screen',
  layoutLocked: 'urn:seatlock:problem:layout-locked',
  invalidLayout: 'urn:seatlock:problem:invalid-layout',
  durationLocked: 'urn:seatlock:problem:duration-locked',
  invalidPoster: 'urn:seatlock:problem:invalid-poster',
  showOverlap: 'urn:seatlock:problem:show-overlap',
  showLocked: 'urn:seatlock:problem:show-locked',
  missingPrices: 'urn:seatlock:problem:missing-prices',
  screenWithoutLayout: 'urn:seatlock:problem:screen-without-layout',
  concurrentUpdate: 'urn:seatlock:problem:concurrent-update',
} as const;

/** 409 show-overlap: the show that is in the way (absent when only the database constraint caught the overlap). */
export interface ConflictingShow {
  id: string;
  movieTitle: string;
  startTime: string;
  endTime: string;
}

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
  /** 429 / 503: seconds from the `Retry-After` header */
  retryAfterSeconds?: number;
  /** 409 seats-unavailable: the seats that are taken */
  seatIds?: string[];
  /** Checkout failures: the booking that was created and failed */
  bookingId?: string;
  /** 409 show-overlap */
  conflictingShow?: ConflictingShow;
}

function asRecord(value: unknown): Record<string, unknown> | undefined {
  return typeof value === 'object' && value !== null ? (value as Record<string, unknown>) : undefined;
}

function asString(value: unknown): string | undefined {
  return typeof value === 'string' && value.length > 0 ? value : undefined;
}

function asStringArray(value: unknown): string[] | undefined {
  return Array.isArray(value) && value.every((item) => typeof item === 'string') ? value : undefined;
}

/** `Retry-After` in seconds (the gateway sends seconds, never an HTTP date). */
function asSeconds(value: unknown): number | undefined {
  const seconds = typeof value === 'string' ? Number(value) : Number.NaN;
  return Number.isFinite(seconds) && seconds >= 0 ? Math.ceil(seconds) : undefined;
}

function asConflictingShow(value: unknown): ConflictingShow | undefined {
  const record = asRecord(value);
  const id = asString(record?.id);
  const movieTitle = asString(record?.movieTitle);
  const startTime = asString(record?.startTime);
  const endTime = asString(record?.endTime);
  return id && movieTitle && startTime && endTime ? { id, movieTitle, startTime, endTime } : undefined;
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
  const headers = response.headers as Record<string, unknown>;
  const headerId = asString(headers[CORRELATION_HEADER.toLowerCase()]);
  return {
    status: response.status,
    title: asString(body?.title) ?? response.statusText ?? 'Request failed',
    detail: asString(body?.detail) ?? `The server answered ${response.status}.`,
    type: asString(body?.type),
    errors: asErrors(body?.errors),
    correlationId: asString(body?.correlationId) ?? headerId ?? sentId,
    retryAfterSeconds: asSeconds(headers['retry-after']),
    seatIds: asStringArray(body?.seatIds),
    bookingId: asString(body?.bookingId),
    conflictingShow: asConflictingShow(body?.conflictingShow),
  };
}
