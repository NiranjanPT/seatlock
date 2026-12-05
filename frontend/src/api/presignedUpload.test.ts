import { afterEach, describe, expect, it, vi } from 'vitest';
import { putToPresignedUrl, UploadError } from './presignedUpload';

/** A scriptable XMLHttpRequest: the test decides when progress, load, error or abort happen. */
class FakeXhr {
  static last: FakeXhr;
  method = '';
  url = '';
  headers: Record<string, string> = {};
  body: unknown;
  status = 0;
  upload: { onprogress: ((e: { lengthComputable: boolean; loaded: number; total: number }) => void) | null } =
    {
      onprogress: null,
    };
  onload: (() => void) | null = null;
  onerror: (() => void) | null = null;
  onabort: (() => void) | null = null;
  aborted = false;

  constructor() {
    FakeXhr.last = this;
  }
  open(method: string, url: string) {
    this.method = method;
    this.url = url;
  }
  setRequestHeader(name: string, value: string) {
    this.headers[name] = value;
  }
  send(body: unknown) {
    this.body = body;
  }
  abort() {
    this.aborted = true;
    this.onabort?.();
  }
  respond(status: number) {
    this.status = status;
    this.onload?.();
  }
}

const upload = {
  uploadUrl: 'https://storage.test/posters/movies/m/k.png?X-Amz-Signature=abc',
  method: 'PUT' as const,
  headers: { 'Content-Type': 'image/png' },
};

afterEach(() => vi.unstubAllGlobals());

describe('putToPresignedUrl', () => {
  it('PUTs the file with only the signed headers and reports progress', async () => {
    vi.stubGlobal('XMLHttpRequest', FakeXhr);
    const file = new Blob(['png'], { type: 'image/png' });
    const progress: number[] = [];

    const done = putToPresignedUrl(upload, file, { onProgress: (p) => progress.push(p) });
    const xhr = FakeXhr.last;
    xhr.upload.onprogress?.({ lengthComputable: true, loaded: 25, total: 100 });
    xhr.upload.onprogress?.({ lengthComputable: false, loaded: 50, total: 0 }); // ignored
    xhr.upload.onprogress?.({ lengthComputable: true, loaded: 60, total: 100 });
    xhr.respond(200);
    await done;

    expect(xhr.method).toBe('PUT');
    expect(xhr.url).toBe(upload.uploadUrl);
    expect(xhr.headers).toEqual({ 'Content-Type': 'image/png' }); // no Authorization, no correlation id
    expect(xhr.body).toBe(file);
    expect(progress).toEqual([25, 60, 100]);
  });

  it('a 403 is "rejected" (expired or mismatched signature), other statuses "http"', async () => {
    vi.stubGlobal('XMLHttpRequest', FakeXhr);
    const rejected = putToPresignedUrl(upload, new Blob());
    FakeXhr.last.respond(403);
    await expect(rejected).rejects.toEqual(new UploadError('rejected', 403));

    const failed = putToPresignedUrl(upload, new Blob());
    FakeXhr.last.respond(500);
    await expect(failed).rejects.toMatchObject({ failure: 'http', status: 500 });
  });

  it('no response at all (storage down, CORS refused) is "network"', async () => {
    vi.stubGlobal('XMLHttpRequest', FakeXhr);
    const failed = putToPresignedUrl(upload, new Blob());
    FakeXhr.last.onerror?.();
    await expect(failed).rejects.toMatchObject({ failure: 'network', status: 0 });
  });

  it('aborting the signal cancels the request', async () => {
    vi.stubGlobal('XMLHttpRequest', FakeXhr);
    const controller = new AbortController();
    const done = putToPresignedUrl(upload, new Blob(), { signal: controller.signal });

    controller.abort();

    await expect(done).rejects.toMatchObject({ failure: 'aborted' });
    expect(FakeXhr.last.aborted).toBe(true);
  });

  it('an already aborted signal sends nothing', async () => {
    vi.stubGlobal('XMLHttpRequest', FakeXhr);
    const controller = new AbortController();
    controller.abort();

    await expect(putToPresignedUrl(upload, new Blob(), { signal: controller.signal })).rejects.toMatchObject({
      failure: 'aborted',
    });
    expect(FakeXhr.last.body).toBeUndefined();
  });
});
