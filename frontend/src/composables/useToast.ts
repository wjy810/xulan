import { readonly, ref } from 'vue';
import type { BadgeTone } from '@/types/domain';

export interface ToastItem {
  id: number;
  tone: BadgeTone;
  title: string;
  description?: string;
  traceId?: string;
}

const toasts = ref<ToastItem[]>([]);
let seed = 1;

export function pushToast(input: Omit<ToastItem, 'id'>, durationMs = 4200): number {
  const id = seed++;
  toasts.value = [...toasts.value, { ...input, id }];
  if (durationMs > 0) {
    window.setTimeout(() => {
      dismissToast(id);
    }, durationMs);
  }
  return id;
}

export function dismissToast(id: number): void {
  toasts.value = toasts.value.filter((item) => item.id !== id);
}

export function useToast() {
  return {
    toasts: readonly(toasts),
    pushToast,
    dismissToast,
  };
}
