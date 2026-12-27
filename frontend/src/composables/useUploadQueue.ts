import { computed, onBeforeUnmount, reactive, ref } from 'vue';
import { uploadFile } from '@/api/assets';
import { generateRequestId } from '@/api/client';
import { formatErrorMessage } from '@/utils/errors';
import { fileIssue, uploadResult } from '@/utils/upload';
import type { StorageSummary } from '@/types/domain';

export interface Selection {
  requestId: string;
  name: string;
  size: number;
  percent: number;
  file?: File;
  status: 'QUEUED' | 'SENDING' | 'READY' | 'ERROR' | 'CANCELLED';
  note: string;
  uploadId?: number;
}

export function useUploadQueue(refresh: () => Promise<void>, limits: () => StorageSummary | null) {
  const queue = ref<Selection[]>([]);
  const busy = ref(false);
  const pending = computed(
    () => queue.value.filter((r) => r.status === 'SENDING' || r.status === 'QUEUED').length,
  );
  const failed = computed(() => queue.value.filter((r) => r.status === 'ERROR').length);
  let disposed = false;
  let transfer: AbortController | undefined;

  function add(files: FileList | File[]) {
    if (!files.length) return;
    for (const file of Array.from(files)) {
      const note = fileIssue(file, false, limits());
      queue.value.push(
        reactive<Selection>({
          requestId: generateRequestId(),
          name: file.name,
          size: file.size,
          percent: 0,
          file: note ? undefined : file,
          status: note ? 'ERROR' : 'QUEUED',
          note,
        }),
      );
    }
    void drain();
  }
  async function drain() {
    if (busy.value || disposed) return;
    busy.value = true;
    try {
      while (!disposed) {
        const work = queue.value.find((w) => w.status === 'QUEUED');
        if (!work?.file) break;
        work.status = 'SENDING';
        work.percent = 0;
        transfer = new AbortController();
        const { signal } = transfer;
        try {
          const result = await uploadFile(work.file, work.requestId, signal, (value) => {
            if (!signal.aborted) work.percent = value;
          });
          if (signal.aborted || disposed) continue;
          work.status = 'READY';
          work.percent = 100;
          work.uploadId = result.id;
          work.note = uploadResult(result);
          work.file = undefined;
        } catch (error) {
          if (signal.aborted || disposed) continue;
          const info = formatErrorMessage(error);
          work.status = 'ERROR';
          work.note = info.message;
          if (
            !info.guidance.retryable &&
            !['NETWORK_ERROR', 'QUOTA_EXCEEDED', 'FILE_UNAVAILABLE'].includes(info.code)
          )
            work.file = undefined;
          if (['LOGIN_REQUIRED', 'ACCESS_DENIED', 'UNAUTHORIZED'].includes(info.code)) {
            for (const row of queue.value) {
              cancel(row);
              row.file = undefined;
            }
            break;
          }
        } finally {
          transfer = undefined;
        }
      }
    } finally {
      busy.value = false;
      if (!disposed) await refresh();
    }
  }
  function cancel(row: Selection) {
    if (row.status !== 'QUEUED') return;
    row.status = 'CANCELLED';
    row.file = undefined;
    row.note = '未发送文件';
  }
  function stopTransfer(row: Selection) {
    if (row.status !== 'SENDING' || row.percent >= 100 || !transfer) return;
    transfer.abort();
    row.status = 'CANCELLED';
    row.note = '已停止传输。若文件已送达，可在上传记录中清理暂存。';
    row.file = undefined;
  }
  function retry(row: Selection) {
    if (!row.file || row.status !== 'ERROR') return;
    row.note = '';
    row.status = 'QUEUED';
    void drain();
  }
  function clear() {
    queue.value = queue.value.filter((item) => ['QUEUED', 'SENDING'].includes(item.status));
  }
  onBeforeUnmount(() => {
    disposed = true;
    transfer?.abort();
    queue.value = [];
  });
  return { queue, pending, failed, busy, add, cancel, stopTransfer, retry, clear };
}
