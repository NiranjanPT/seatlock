/** The same rules catalog checks on confirm (PosterService): JPEG/PNG/WebP, at most 5 MB. */
export const POSTER_TYPES = ['image/jpeg', 'image/png', 'image/webp'] as const;
export const MAX_POSTER_BYTES = 5 * 1024 * 1024;

/** `6291456` → `6.0 MB` */
export const megabytes = (bytes: number) => `${(bytes / (1024 * 1024)).toFixed(1)} MB`;

/** Client-side check before anything is sent; null when the file is fine. */
export function checkPosterFile(file: File): string | null {
  if (!(POSTER_TYPES as readonly string[]).includes(file.type)) {
    return `Choose a JPEG, PNG or WebP image (this file is ${file.type || 'of an unknown type'}).`;
  }
  if (file.size > MAX_POSTER_BYTES) {
    return `The image is ${megabytes(file.size)}; the limit is 5 MB.`;
  }
  return null;
}
