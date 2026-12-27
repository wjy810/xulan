import { onBeforeUnmount, ref } from 'vue';
import type { AsyncPhase } from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';

export interface AsyncErrorInfo {
  code: string;
  message: string;
  traceId?: string;
  requestId?: string;
  title: string;
  actionHint: string;
  retryable: boolean;
}

/**
 * 统一管理异步请求状态，区分未加载(idle)、加载中(loading)、合法空态(empty)、就绪(ready)与失败(error)。
 * 内部通过请求序号和 AbortController 自动丢弃切换筛选/对象后的迟到结果。
 */
export function useAsyncState<T>(isEmptyFn?: (value: T) => boolean) {
  const phase = ref<AsyncPhase>('idle');
  const data = ref<T | null>(null);
  const error = ref<AsyncErrorInfo | null>(null);

  let activeToken = 0;
  let controller: AbortController | null = null;

  function abort(): void {
    if (controller) {
      controller.abort();
      controller = null;
    }
  }

  async function execute(runner: (signal: AbortSignal) => Promise<T>): Promise<T | null> {
    abort();
    const token = ++activeToken;
    controller = new AbortController();
    phase.value = 'loading';
    error.value = null;

    try {
      const result = await runner(controller.signal);
      if (token !== activeToken) {
        return null;
      }
      data.value = result;
      const empty = isEmptyFn ? isEmptyFn(result) : Array.isArray(result) && result.length === 0;
      phase.value = empty ? 'empty' : 'ready';
      return result;
    } catch (err) {
      if (err instanceof DOMException && err.name === 'AbortError') {
        return null;
      }
      if (token !== activeToken) {
        return null;
      }
      if (
        err instanceof Error &&
        'status' in err &&
        [401, 403, 404, 410].includes(Number(err.status))
      )
        data.value = null;
      const formatted = formatErrorMessage(err);
      error.value = {
        code: formatted.code,
        message: formatted.message,
        traceId: formatted.traceId,
        requestId: formatted.requestId,
        title: formatted.guidance.title,
        actionHint: formatted.guidance.actionHint,
        retryable: formatted.guidance.retryable,
      };
      phase.value = 'error';
      return null;
    }
  }

  function reset(): void {
    abort();
    activeToken++;
    phase.value = 'idle';
    data.value = null;
    error.value = null;
  }

  onBeforeUnmount(reset);

  return {
    phase,
    data,
    error,
    execute,
    abort,
    reset,
  };
}
