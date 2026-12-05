import { Component, type ErrorInfo, type ReactNode } from 'react';

interface State {
  error: Error | null;
}

/**
 * Last line of defence for render errors outside the router (the router's own errorElement handles route errors).
 * Shows a recoverable screen instead of a blank page.
 */
export class ErrorBoundary extends Component<{ children: ReactNode }, State> {
  state: State = { error: null };

  static getDerivedStateFromError(error: Error): State {
    return { error };
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    console.error('Unhandled render error', error, info.componentStack);
  }

  render() {
    if (this.state.error) {
      return <SomethingWentWrong />;
    }
    return this.props.children;
  }
}

export function SomethingWentWrong() {
  return (
    <div role="alert" className="mx-auto max-w-lg px-4 py-24 text-center">
      <h1 className="text-2xl font-bold">Something went wrong</h1>
      <p className="mt-2 text-slate-600">An unexpected error occurred. Reloading the page usually helps.</p>
      <button
        type="button"
        onClick={() => window.location.reload()}
        className="bg-brand-600 hover:bg-brand-700 mt-6 rounded-md px-4 py-2 text-sm font-semibold text-white"
      >
        Reload
      </button>
    </div>
  );
}
