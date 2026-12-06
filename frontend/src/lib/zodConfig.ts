import { z } from 'zod';

/**
 * Zod 4 can compile object schemas into faster code with `new Function`. To find out whether that is allowed it
 * tries `new Function('')` once and catches the error. Under our strict Content-Security-Policy (no 'unsafe-eval',
 * nginx) the attempt fails as it should, but the browser still reports it as a CSP violation, on every page load.
 * `jitless` skips the probe and the compiler: our forms are small, so the interpreted path costs nothing noticeable.
 *
 * Imported first in main.tsx, before any schema parses.
 */
z.config({ jitless: true });
