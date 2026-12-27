import { reactive } from 'vue';

export interface ConfirmOptions {
  title: string;
  description: string;
  scopeSummary?: string;
  affectedCount?: number;
  impactNote?: string;
  confirmText?: string;
  cancelText?: string;
  danger?: boolean;
  requireReason?: boolean;
  reasonLabel?: string;
  reasonPlaceholder?: string;
}

export interface ConfirmResult {
  confirmed: boolean;
  reason: string;
}

interface ConfirmState {
  open: boolean;
  options: ConfirmOptions;
  resolver: ((result: ConfirmResult) => void) | null;
}

const state = reactive<ConfirmState>({
  open: false,
  options: {
    title: '',
    description: '',
  },
  resolver: null,
});

export function requestConfirm(options: ConfirmOptions): Promise<ConfirmResult> {
  if (state.resolver) {
    state.resolver({ confirmed: false, reason: '' });
  }
  state.options = {
    confirmText: '确认执行',
    cancelText: '取消',
    danger: false,
    requireReason: false,
    reasonLabel: '操作原因',
    reasonPlaceholder: '请简要说明本次操作的原因，将写入操作审计日志',
    ...options,
  };
  state.open = true;
  return new Promise<ConfirmResult>((resolve) => {
    state.resolver = resolve;
  });
}

export function resolveConfirm(result: ConfirmResult): void {
  const resolver = state.resolver;
  state.open = false;
  state.resolver = null;
  resolver?.(result);
}

export function useConfirmDialogState() {
  return state;
}
