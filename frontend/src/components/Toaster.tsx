import { useEffect, useState } from 'react';
import { useToastStore, type Toast } from './toastStore';

const DISMISS_AFTER_MS: Record<Toast['kind'], number> = { success: 4000, info: 5000, error: 10000 };

const STYLES: Record<Toast['kind'], string> = {
  success: 'border-emerald-200 bg-emerald-50 text-emerald-900',
  info: 'border-slate-200 bg-white text-slate-900',
  error: 'border-red-200 bg-red-50 text-red-900',
};

function ToastItem({ toast }: { toast: Toast }) {
  const dismiss = useToastStore((s) => s.dismiss);
  const [copied, setCopied] = useState(false);

  useEffect(() => {
    const timer = setTimeout(() => dismiss(toast.id), DISMISS_AFTER_MS[toast.kind]);
    return () => clearTimeout(timer);
  }, [dismiss, toast.id, toast.kind]);

  const copy = async (id: string) => {
    await navigator.clipboard?.writeText(id);
    setCopied(true);
  };

  return (
    <li
      role={toast.kind === 'error' ? 'alert' : 'status'}
      className={`pointer-events-auto w-full rounded-lg border p-4 shadow-lg ${STYLES[toast.kind]}`}
    >
      <div className="flex items-start gap-3">
        <div className="min-w-0 flex-1">
          <p className="font-semibold">{toast.title}</p>
          {toast.detail && <p className="mt-1 text-sm">{toast.detail}</p>}
          {toast.correlationId && (
            <p className="mt-2 flex flex-wrap items-center gap-2 text-xs opacity-80">
              <span>
                Ref: <code className="font-mono break-all">{toast.correlationId}</code>
              </span>
              <button
                type="button"
                className="rounded underline hover:no-underline"
                onClick={() => void copy(toast.correlationId!)}
              >
                {copied ? 'Copied' : 'Copy'}
              </button>
            </p>
          )}
        </div>
        <button
          type="button"
          aria-label="Dismiss notification"
          className="rounded p-1 leading-none opacity-70 hover:opacity-100"
          onClick={() => dismiss(toast.id)}
        >
          ✕
        </button>
      </div>
    </li>
  );
}

/** Bottom-right stack. Errors are role=alert (announced immediately), the rest role=status (politely). */
export function Toaster() {
  const toasts = useToastStore((s) => s.toasts);
  return (
    <ol
      aria-label="Notifications"
      className="pointer-events-none fixed inset-x-4 bottom-4 z-50 flex flex-col gap-2 sm:inset-x-auto sm:right-4 sm:w-96"
    >
      {toasts.map((t) => (
        <ToastItem key={t.id} toast={t} />
      ))}
    </ol>
  );
}
