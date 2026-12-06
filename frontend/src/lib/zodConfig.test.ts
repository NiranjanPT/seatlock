import { describe, expect, it } from 'vitest';
import { z } from 'zod';
import './zodConfig';

describe('zod config', () => {
  it('runs without new Function, so a strict CSP (no unsafe-eval) reports no violation', () => {
    expect(z.config().jitless).toBe(true);
  });
});
