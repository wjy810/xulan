import { mount, flushPromises } from '@vue/test-utils';
import { afterEach, describe, expect, it, vi } from 'vitest';
import FilePreviewPane from './FilePreviewPane.vue';

describe('A05 受控分段视频', () => {
  afterEach(() => vi.unstubAllGlobals());
  it('不将整个视频装进 Blob，首帧成功后才上报打开，媒体错误复核撤权', async () => {
    const src = '/api/inbox/19/content';
    const fetcher = vi.fn(
      async (_src: string, _options: RequestInit) => new Response(null, { status: 409 }),
    );
    vi.stubGlobal('fetch', fetcher);
    const wrapper = mount(FilePreviewPane, {
      props: { src, mime: 'video/mp4', fileName: 'manual.mp4' },
    });
    await flushPromises();
    expect(fetcher).not.toHaveBeenCalled();
    const player = wrapper.get('video');
    expect(player.attributes('src')).toEqual(src);
    expect(wrapper.emitted('loaded')).toBeUndefined();
    await player.trigger('loadeddata');
    await player.trigger('loadeddata');
    expect(wrapper.emitted('loaded')).toHaveLength(1);
    await player.trigger('error');
    await flushPromises();
    expect(fetcher.mock.calls[0]?.[1]?.method).toBe('HEAD');
    expect(wrapper.emitted('denied')).toHaveLength(1);
    expect(wrapper.find('video').exists()).toBe(false);
    wrapper.unmount();
  });
  it('拒绝非本域媒体，关闭后不保留媒体地址', async () => {
    const mock = vi.fn(async () => new Response(null, { status: 403 }));
    vi.stubGlobal('fetch', mock);
    const wrapper = mount(FilePreviewPane, {
      props: { src: 'https://example.invalid/movie.mp4', mime: 'video/mp4' },
    });
    await flushPromises();
    expect(mock).not.toHaveBeenCalled();
    expect(wrapper.find('video').exists()).toBe(false);
    await wrapper.setProps({ src: '/api/files/3/content' });
    expect(wrapper.find('video').exists()).toBe(true);
    await wrapper.setProps({ active: false });
    expect(wrapper.find('video').exists()).toBe(false);
    wrapper.unmount();
  });
});
