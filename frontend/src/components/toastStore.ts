import { create } from 'zustand';
import type { ApiProblem } from '../api/problem';

export type ToastKind = 'success' | 'error' | 'info';

export interface Toast {
  id: number;
  kind: ToastKind;
  title: string;
  detail?: string;
  /** Shown on error toasts so a user can quote it; it finds the request in every service's log */
  correlationId?: string;
}

interface ToastState {
  toasts: Toast[];
  push: (toast: Omit<Toast, 'id'>) => number;
  dismiss: (id: number) => void;
}

let nextId = 1;

export const useToastStore = create<ToastState>()((set) => ({
  toasts: [],
  push: (toast) => {
    const id = nextId++;
    // Keep the last 4: a burst of failures should not bury the page
    set((state) => ({ toasts: [...state.toasts, { ...toast, id }].slice(-4) }));
    return id;
  },
  dismiss: (id) => set((state) => ({ toasts: state.toasts.filter((t) => t.id !== id) })),
}));

/** Shorthands for components and mutation handlers. */
export const toast = {
  success: (title: string, detail?: string) =>
    useToastStore.getState().push({ kind: 'success', title, detail }),
  info: (title: string, detail?: string) => useToastStore.getState().push({ kind: 'info', title, detail }),
  problem: (problem: ApiProblem) =>
    useToastStore.getState().push({
      kind: 'error',
      title: problem.title,
      detail: problem.detail,
      correlationId: problem.correlationId,
    }),
};
