/**
 * Where to go after login: the `next` query parameter, but only if it is a path on this site. Otherwise a link like
 * /login?next=https://evil.example (or //evil.example, a protocol-relative URL) would turn our login page into an
 * open redirect: a phishing page that starts on our domain.
 */
export function safeNext(next: string | null | undefined, fallback = '/'): string {
  if (!next || !next.startsWith('/') || next.startsWith('//') || next.startsWith('/\\')) {
    return fallback;
  }
  return next;
}

/** /login?next=<current location>, for redirects to the login page. */
export function loginPath(currentPath: string): string {
  return `/login?next=${encodeURIComponent(currentPath)}`;
}
