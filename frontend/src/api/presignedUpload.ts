import type { PosterUpload } from './adminApi';

/** Why a direct upload to object storage failed. */
export type UploadFailure =
  /** No response: storage unreachable, or the browser blocked it (CORS not allowing this origin) */
  | 'network'
  /** 403: the presigned URL expired, or the request did not match its signature */
  | 'rejected'
  /** Any other non-2xx status */
  | 'http'
  /** Cancelled by the user */
  | 'aborted';

export class UploadError extends Error {
  readonly failure: UploadFailure;
  readonly status: number;

  constructor(failure: UploadFailure, status: number) {
    super(`Upload failed: ${failure}${status ? ` (HTTP ${status})` : ''}`);
    this.name = 'UploadError';
    this.failure = failure;
    this.status = status;
  }
}

/**
 * PUTs a file straight to the presigned URL: the bytes go from the browser to S3/MinIO, never through the gateway
 * or catalog (no 5 MB bodies on the API, no service memory spent on images).
 *
 * A plain XMLHttpRequest, on purpose:
 * - not the `api` axios instance, whose interceptors add `Authorization`, `X-Correlation-Id` and `X-Auth-Client`:
 *   storage does not want our token, and headers that were not signed can make the request fail;
 * - XHR reports upload progress (`upload.onprogress`); `fetch` cannot yet.
 *
 * Only the signed headers are sent (`Content-Type`): S3 checks it against the signature, so a file cannot be uploaded
 * under a different type than the one catalog approved.
 */
export function putToPresignedUrl(
  upload: Pick<PosterUpload, 'uploadUrl' | 'method' | 'headers'>,
  file: Blob,
  { onProgress, signal }: { onProgress?: (percent: number) => void; signal?: AbortSignal } = {},
): Promise<void> {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open(upload.method, upload.uploadUrl);
    for (const [name, value] of Object.entries(upload.headers)) xhr.setRequestHeader(name, value);

    xhr.upload.onprogress = (event) => {
      if (event.lengthComputable && event.total > 0)
        onProgress?.(Math.round((event.loaded / event.total) * 100));
    };
    xhr.onload = () => {
      if (xhr.status >= 200 && xhr.status < 300) {
        onProgress?.(100);
        resolve();
      } else {
        reject(new UploadError(xhr.status === 403 ? 'rejected' : 'http', xhr.status));
      }
    };
    xhr.onerror = () => reject(new UploadError('network', 0));
    xhr.onabort = () => reject(new UploadError('aborted', 0));

    if (signal?.aborted) {
      reject(new UploadError('aborted', 0));
      return;
    }
    signal?.addEventListener('abort', () => xhr.abort(), { once: true });
    xhr.send(file);
  });
}
