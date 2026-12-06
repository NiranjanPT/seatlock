import { describe, expect, it } from 'vitest';
import { z } from 'zod';
// The entry module's source as text (Vite's ?raw): read, never executed
import mainSource from '../main.tsx?raw';
import './zodConfig';

describe('zod config', () => {
  it('runs without new Function, so a strict CSP (no unsafe-eval) reports no violation', () => {
    expect(z.config().jitless).toBe(true);
  });

  it('is the first import of main.tsx, so it runs before any module that defines or parses a schema', () => {
    // ES modules are evaluated in import order: a schema module imported earlier could parse before jitless is set,
    // and Zod's eval probe would run (and be reported by the CSP) once.
    const imports = mainSource
      .split('\n')
      .map((line) => line.trim())
      .filter((line) => line.startsWith('import '));
    expect(imports[0]).toBe("import './lib/zodConfig';");
  });
});
