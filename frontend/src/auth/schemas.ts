import { z } from 'zod';

/**
 * Client-side validation mirrors auth-service's Bean Validation (RegisterRequest / LoginRequest), so most mistakes
 * are caught before a request. The server stays the authority: its 400 `errors` map is shown on the same fields.
 */
const utf8Bytes = (value: string) => new TextEncoder().encode(value).length;

// BCrypt only uses the first 72 bytes of a password; the server rejects longer ones
const passwordMaxBytes = (schema: z.ZodString) =>
  schema.refine((value) => utf8Bytes(value) <= 72, 'Password is too long (at most 72 bytes).');

const email = z
  .string()
  .trim()
  .min(1, 'Enter your email address.')
  .max(254, 'Email address is too long.')
  .pipe(z.email('Enter a valid email address.'));

export const loginSchema = z.object({
  email,
  password: passwordMaxBytes(z.string().min(1, 'Enter your password.')),
});

export const registerSchema = z.object({
  name: z.string().trim().min(1, 'Enter your name.').max(100, 'Name is too long (at most 100 characters).'),
  email,
  password: passwordMaxBytes(z.string().min(8, 'Use at least 8 characters.')),
});

export type LoginValues = z.infer<typeof loginSchema>;
export type RegisterValues = z.infer<typeof registerSchema>;
