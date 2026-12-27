import { flushPromises, mount } from '@vue/test-utils';
import { defineComponent, h } from 'vue';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { uploadFile } from '@/api/assets';
import { useUploadQueue } from '@/composables/useUploadQueue';
import type { FileRef } from '@/types/domain';

vi.mock('@/api/assets', () => ({ uploadFile: vi.fn() }));
const post = vi.mocked(uploadFile);
const result: FileRef = {
  id: 42,
  name: '说明.pdf',
  size: 4,
  mime: 'application/pdf',
  sha256: 'test',
  previewable: true,
  createdAt: '2026-12-26T02:00:00Z',
};
const sample = (name: string) => new File(['file'], name, { type: 'application/pdf' });

function setup() {
  const refresh = vi.fn(async () => {});
  let queue!: ReturnType<typeof useUploadQueue>;
  const wrapper = mount(
    defineComponent({
      setup() {
        queue = useUploadQueue(refresh, () => ({
          capacity: 100,
          used: 0,
          temporary: 0,
          reserved: 0,
          documentLimit: 5,
        }));
        return () => h('div');
      },
    }),
  );
  return { wrapper, queue, refresh };
}

describe('AT-10/11 上传队列和重试', () => {
  afterEach(() => post.mockReset());
  it('按字节进度停止在途请求，迟到响应不覆盖取消状态，继续处理下一项', async () => {
    let finish!: (value: FileRef) => void;
    post
      .mockImplementationOnce((_file, _requestId, _signal, progress) => {
        progress?.(38);
        return new Promise((resolve) => {
          finish = resolve;
        });
      })
      .mockResolvedValueOnce(result);
    const { queue, wrapper } = setup();
    queue.add([sample('第一份.pdf'), sample('第二份.pdf')]);
    const first = queue.queue.value[0]!;
    expect(first.percent).toBe(38);
    queue.stopTransfer(first);
    expect(post.mock.calls[0]?.[2]?.aborted).toBe(true);
    finish({ ...result, id: 77 });
    await flushPromises();
    expect(first.status).toBe('CANCELLED');
    expect(first.uploadId).toBeUndefined();
    expect(first.file).toBeUndefined();
    expect(queue.queue.value[1]?.uploadId).toBe(42);
    expect(queue.pending.value).toBe(0);
    wrapper.unmount();
  });
  it('混合文件逐项校验，取消排队项不会中断在途文件或发送已取消项', async () => {
    let complete!: (value: FileRef) => void;
    post.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          complete = resolve;
        }),
    );
    const { queue, wrapper, refresh } = setup();
    queue.add([
      sample('说明.pdf'),
      sample('错误.txt'),
      new File(['123456'], '超限.pdf'),
      sample('不发送.pdf'),
    ]);
    expect(queue.pending.value).toBe(2);
    expect(queue.failed.value).toBe(2);
    const first = queue.queue.value[0]!;
    const last = queue.queue.value[3]!;
    queue.cancel(first);
    queue.cancel(last);
    expect(first.status).toBe('SENDING');
    expect(last.status).toBe('CANCELLED');
    expect(last.file).toBeUndefined();
    expect(queue.queue.value[2]?.note).toContain('超过单件上限');
    complete({ ...result, duplicate: true });
    await flushPromises();
    expect(first.status).toBe('READY');
    expect(first.uploadId).toBe(42);
    expect(first.note).toContain('已复用');
    expect(first.file).toBeUndefined();
    expect(post).toHaveBeenCalledTimes(1);
    expect(refresh).toHaveBeenCalledTimes(1);
    queue.clear();
    expect(queue.queue.value).toEqual([]);
    wrapper.unmount();
  });
  it('网络错误重试沿用同一编号，连点不会为同一文件新建上传任务', async () => {
    post
      .mockRejectedValueOnce({ code: 'NETWORK_ERROR', message: '连接中断' })
      .mockResolvedValueOnce({ ...result, differentContent: true });
    const { queue, wrapper } = setup();
    const file = sample('说明.pdf');
    queue.add([file]);
    await flushPromises();
    const item = queue.queue.value[0]!;
    expect(item.status).toBe('ERROR');
    expect(item.note).toBe('连接中断');
    queue.retry(item);
    queue.retry(item);
    await flushPromises();
    expect(post).toHaveBeenCalledTimes(2);
    expect(post.mock.calls[0]?.[1]).toBeTruthy();
    expect(post.mock.calls[0]?.[1]).toBe(post.mock.calls[1]?.[1]);
    expect(item.status).toBe('READY');
    expect(item.note).toContain('原文件保持不变');
    expect(queue.failed.value).toBe(0);
    wrapper.unmount();
  });
  it('权限被收回后终止队列，未发送内容不得被后续登录者继续提交', async () => {
    post.mockRejectedValueOnce({ code: 'ACCESS_DENIED', message: '本次访问被拒绝' });
    const { queue, wrapper } = setup();
    queue.add([sample('说明.pdf'), sample('作业.pdf')]);
    await flushPromises();
    expect(queue.queue.value.map((item) => item.status)).toEqual(['ERROR', 'CANCELLED']);
    expect(queue.queue.value.every((item) => item.file === undefined)).toBe(true);
    expect(post).toHaveBeenCalledTimes(1);
    wrapper.unmount();
    expect(queue.queue.value).toEqual([]);
  });
});
