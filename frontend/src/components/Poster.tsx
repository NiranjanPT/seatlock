import { useState } from 'react';

/**
 * A movie poster in a fixed 2:3 box, so the page never shifts while images load. `url` is the API's stable
 * `/api/v1/movies/{id}/poster` (a 302 to a short-lived presigned URL). Lazy by default: only posters near the viewport
 * are requested. With no poster, or when loading fails (404, rate limit, storage down), a placeholder takes its place.
 */
export function Poster({
  url,
  title,
  eager = false,
  className = '',
}: {
  url: string | null;
  title: string;
  /** Load immediately (the details page's hero image), not when scrolled near */
  eager?: boolean;
  className?: string;
}) {
  // Remember *which* URL failed, so a different poster in the same component instance gets its own chance
  const [failedUrl, setFailedUrl] = useState<string | null>(null);
  const showImage = url !== null && url !== failedUrl;

  return (
    <div className={`aspect-2/3 overflow-hidden bg-slate-200 ${className}`}>
      {showImage ? (
        <img
          src={url}
          alt={`${title} poster`}
          loading={eager ? 'eager' : 'lazy'}
          decoding="async"
          width={400}
          height={600}
          onError={() => setFailedUrl(url)}
          className="size-full object-cover"
        />
      ) : (
        <div
          role="img"
          aria-label={`${title}: no poster`}
          className="flex size-full flex-col items-center justify-center bg-linear-to-br from-slate-200 to-slate-300 p-4 text-center text-slate-500"
        >
          <span aria-hidden="true" className="text-4xl">
            🎬
          </span>
          <span aria-hidden="true" className="mt-2 line-clamp-3 text-sm font-semibold">
            {title}
          </span>
        </div>
      )}
    </div>
  );
}
