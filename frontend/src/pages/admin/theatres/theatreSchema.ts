import { z } from 'zod';

/** Mirrors catalog's `TheatreRequest` and `ScreenRequest` limits, so most mistakes are caught before a request. */
export const theatreSchema = z.object({
  name: z.string().trim().min(1, 'Enter the theatre name.').max(120, 'Use at most 120 characters.'),
  city: z.string().trim().min(1, 'Enter the city.').max(80, 'Use at most 80 characters.'),
  address: z.string().trim().min(1, 'Enter the address.').max(300, 'Use at most 300 characters.'),
});

export type TheatreValues = z.infer<typeof theatreSchema>;

export const screenSchema = z.object({
  name: z.string().trim().min(1, 'Enter the screen name.').max(60, 'Use at most 60 characters.'),
});

export type ScreenValues = z.infer<typeof screenSchema>;
