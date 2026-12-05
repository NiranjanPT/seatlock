import { useEffect, useId, useRef, useState, type ChangeEvent } from 'react';
import { confirmPoster, removePoster, requestPosterUpload } from '../../../api/adminApi';
import type { Movie } from '../../../api/catalogApi';
import { putToPresignedUrl, UploadError } from '../../../api/presignedUpload';
import { ProblemType, toProblem, type ApiProblem } from '../../../api/problem';
import { ConfirmDialog } from '../../../components/ConfirmDialog';
import { Poster } from '../../../components/Poster';
import { toast } from '../../../components/toastStore';
import { Button } from '../../../components/ui';
import { Card } from '../adminUi';
import { POSTER_TYPES, checkPosterFile, megabytes } from './posterFile';

type Step = 'idle' | 'presign' | 'upload' | 'confirm';

const STEP_LABEL: Record<Exclude<Step, 'idle'>, string> = {
  presign: 'Preparing the upload…',
  upload: 'Uploading…',
  confirm: 'Checking the image…',
};

function uploadFailureMessage(error: UploadError): string {
  switch (error.failure) {
    case 'rejected':
      return 'The storage service refused the upload (the upload link may have expired). Try again.';
    case 'network':
      return (
        'Could not reach the storage service. Check your connection; if it keeps happening, the storage CORS ' +
        'settings may not allow this site.'
      );
    default:
      return `The upload failed (HTTP ${error.status}). Try again.`;
  }
}

/**
 * The movie's poster: upload, replace, remove. Three steps, and the image never passes through our services:
 * 1. catalog presigns a PUT for the chosen content type (`POST …/poster/upload-url`);
 * 2. the browser PUTs the file straight to S3/MinIO, with a progress bar and Cancel;
 * 3. catalog checks the object (type, size, that it belongs to this movie) and points the movie at it.
 */
export function PosterPanel({
  movie,
  onChange,
}: {
  movie: Movie;
  onChange: (movie: Movie) => Promise<void>;
}) {
  const inputId = useId();
  const inputRef = useRef<HTMLInputElement>(null);
  const [file, setFile] = useState<File | null>(null);
  const [preview, setPreview] = useState<string | null>(null);
  const previewRef = useRef<string | null>(null);
  const [step, setStep] = useState<Step>('idle');
  const [progress, setProgress] = useState(0);
  const [error, setError] = useState<{ message: string; ref?: string } | null>(null);
  const abortRef = useRef<AbortController | null>(null);
  const [confirmRemove, setConfirmRemove] = useState(false);
  const [removing, setRemoving] = useState(false);

  // Object URLs hold the file in memory until revoked: revoke the old one on change and the last one on unmount
  const showPreview = (url: string | null) => {
    if (previewRef.current) URL.revokeObjectURL(previewRef.current);
    previewRef.current = url;
    setPreview(url);
  };
  useEffect(
    () => () => {
      if (previewRef.current) URL.revokeObjectURL(previewRef.current);
      abortRef.current?.abort();
    },
    [],
  );

  const clearSelection = () => {
    setFile(null);
    showPreview(null);
    if (inputRef.current) inputRef.current.value = '';
  };

  const onPick = (event: ChangeEvent<HTMLInputElement>) => {
    const picked = event.target.files?.[0] ?? null;
    setError(null);
    if (!picked) {
      clearSelection();
      return;
    }
    const problem = checkPosterFile(picked);
    if (problem) {
      clearSelection();
      setError({ message: problem });
      return;
    }
    setFile(picked);
    showPreview(URL.createObjectURL(picked));
  };

  const fail = (problem: ApiProblem) =>
    setError({
      message:
        problem.type === ProblemType.invalidPoster ? problem.detail : `${problem.title}: ${problem.detail}`,
      ref: problem.correlationId,
    });

  const upload = async () => {
    if (!file) return;
    const controller = new AbortController();
    abortRef.current = controller;
    setError(null);
    setProgress(0);
    try {
      setStep('presign');
      let presigned;
      try {
        presigned = await requestPosterUpload(movie.id, file.type);
      } catch (e) {
        fail(toProblem(e));
        return;
      }

      setStep('upload');
      try {
        await putToPresignedUrl(presigned, file, { onProgress: setProgress, signal: controller.signal });
      } catch (e) {
        if (e instanceof UploadError && e.failure === 'aborted') {
          toast.info('Upload cancelled');
        } else {
          setError({ message: e instanceof UploadError ? uploadFailureMessage(e) : String(e) });
        }
        return;
      }

      setStep('confirm');
      try {
        const updated = await confirmPoster(movie.id, presigned.key);
        clearSelection();
        toast.success('Poster uploaded', `${movie.title} now shows the new poster.`);
        await onChange(updated);
      } catch (e) {
        fail(toProblem(e));
      }
    } finally {
      abortRef.current = null;
      setStep('idle');
    }
  };

  const remove = async () => {
    setRemoving(true);
    try {
      await removePoster(movie.id);
      setConfirmRemove(false);
      toast.success('Poster removed');
      await onChange({ ...movie, posterUrl: null });
    } catch (e) {
      setConfirmRemove(false);
      toast.problem(toProblem(e));
    } finally {
      setRemoving(false);
    }
  };

  const busy = step !== 'idle';
  return (
    <Card title="Poster">
      <div className="flex flex-col gap-6 sm:flex-row">
        <div className="w-36 shrink-0">
          <p className="mb-1 text-xs font-medium text-slate-600">
            {preview ? 'New poster' : 'Current poster'}
          </p>
          {preview ? (
            <div className="aspect-2/3 overflow-hidden rounded-md bg-slate-200">
              <img
                src={preview}
                alt={`Preview of the new poster for ${movie.title}`}
                className="size-full object-cover"
              />
            </div>
          ) : (
            <Poster url={movie.posterUrl} title={movie.title} eager className="rounded-md" />
          )}
        </div>
        <div className="min-w-0 flex-1 space-y-3">
          <div>
            <label htmlFor={inputId} className="block text-sm font-medium text-slate-700">
              {movie.posterUrl ? 'Replace with a new image' : 'Choose an image'}
            </label>
            <input
              ref={inputRef}
              id={inputId}
              type="file"
              accept={POSTER_TYPES.join(',')}
              disabled={busy}
              onChange={onPick}
              aria-describedby={`${inputId}-hint`}
              className="file:bg-brand-50 file:text-brand-700 mt-1 block w-full text-sm file:mr-3 file:rounded-md file:border-0 file:px-3 file:py-2 file:font-semibold"
            />
            <p id={`${inputId}-hint`} className="mt-1 text-xs text-slate-500">
              JPEG, PNG or WebP, at most 5 MB. A 2:3 portrait image looks best.
            </p>
          </div>

          {file && (
            <p className="text-sm text-slate-700">
              {file.name} ({megabytes(file.size)})
            </p>
          )}

          {busy && (
            <div aria-live="polite" className="space-y-1">
              <p className="text-sm">{STEP_LABEL[step]}</p>
              {step === 'upload' && (
                <div className="flex items-center gap-2">
                  <progress
                    max={100}
                    value={progress}
                    aria-label="Upload progress"
                    className="accent-brand-600 h-2 flex-1"
                  />
                  <span className="w-10 text-right text-xs tabular-nums">{progress}%</span>
                </div>
              )}
            </div>
          )}

          {error && (
            <div role="alert" className="rounded-md border border-red-200 bg-red-50 p-3 text-sm text-red-800">
              <p>{error.message}</p>
              {error.ref && (
                <p className="mt-1 text-xs">
                  Ref: <code className="font-mono break-all">{error.ref}</code>
                </p>
              )}
            </div>
          )}

          <div className="flex flex-wrap gap-2">
            {file && !busy && (
              <>
                <Button onClick={() => void upload()}>Upload poster</Button>
                <Button variant="secondary" onClick={clearSelection}>
                  Clear
                </Button>
              </>
            )}
            {step === 'upload' && (
              <Button variant="secondary" onClick={() => abortRef.current?.abort()}>
                Cancel upload
              </Button>
            )}
            {movie.posterUrl && !file && !busy && (
              <Button variant="secondary" className="text-red-700" onClick={() => setConfirmRemove(true)}>
                Remove poster
              </Button>
            )}
          </div>
        </div>
      </div>
      {confirmRemove && (
        <ConfirmDialog
          title="Remove the poster?"
          confirmLabel="Remove poster"
          busy={removing}
          onConfirm={() => void remove()}
          onClose={() => setConfirmRemove(false)}
        >
          {movie.title} will show the placeholder until a new poster is uploaded.
        </ConfirmDialog>
      )}
    </Card>
  );
}
