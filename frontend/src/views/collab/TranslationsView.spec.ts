import { mount } from '@vue/test-utils';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { resetAuthForTest, setSessionUserForTest } from '@/stores/auth';
import TranslationsView from '@/views/collab/TranslationsView.vue';

describe('TranslationsView B02 翻译直达、草稿接续与源译切换', () => {
  afterEach(() => {
    resetAuthForTest();
    vi.restoreAllMocks();
  });

  it('从 /translations?task=9 直达打开工作台，展示退回理由、暂缓人数、草稿预览并支持保存草稿与上下切换', async () => {
    setSessionUserForTest({
      id: 4,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      tenantTimezone: 'Asia/Shanghai',
      employeeNo: 'tr-jp',
      name: '高桥遥',
      department: '技术资料部',
      roles: ['TRANSLATOR'],
      permissions: ['translate'],
      timezone: 'Asia/Tokyo',
      language: 'ja',
      csrf: 'csrf-tr',
    });

    const draftCalls: Array<{ url: string; body: Record<string, unknown> }> = [];
    const sampleTask = {
      version: 4,
      referenceRevisionNo: 2,
      referenceNumber: 1,
      id: 9,
      assetId: 17,
      title: 'C200 工业相机调试手册',
      revisionId: 3,
      revisionNo: 3,
      language: 'ja',
      status: 'RETURNED',
      translatorId: 4,
      translator: '高桥遥',
      proofreaderId: 5,
      proofreader: '铃木',
      dueAt: '2026-12-30T10:00:00Z',
      reading: null,
      source: {
        id: 501,
        name: 'manual_v3_zh.pdf',
        size: 4096,
        mime: 'application/pdf',
        sha256: 'src-hash',
        previewable: true,
        createdAt: '2026-12-26T08:00:00Z',
      },
      draft: {
        id: 602,
        name: 'manual_v3_ja_draft.pdf',
        size: 4200,
        mime: 'application/pdf',
        sha256: 'draft-hash',
        previewable: true,
        createdAt: '2026-12-26T09:00:00Z',
      },
      draftNote: '已按退回意见修订第 4 节',
      note: '保持专业术语一致',
      lastOpinion: '第 4 节传感器参数单位有误，请修正',
      affected: 2,
      assetStatus: 'ACTIVE',
      number: 1,
    };

    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string, init?: RequestInit) => {
        if (input.includes('/api/translations/9/draft')) {
          draftCalls.push({
            url: input,
            body: JSON.parse(String(init?.body ?? '{}')) as Record<string, unknown>,
          });
          return Promise.resolve(
            new Response(JSON.stringify({ id: 9 }), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        if (input.includes('/api/translations')) {
          return Promise.resolve(
            new Response(JSON.stringify({ items: [sampleTask], total: 1, page: 1, size: 20 }), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        return Promise.resolve(new Response('{}', { status: 200 }));
      }),
    );

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/translations', component: TranslationsView },
        { path: '/assets/:id', component: { template: '<div />' } },
      ],
    });
    await router.push('/translations?task=9');
    await router.isReady();

    const wrapper = mount(TranslationsView, {
      global: {
        plugins: [router],
        stubs: {
          Teleport: true,
          FilePreviewPane: {
            props: ['src', 'fileName'],
            template: '<div class="stub-preview" :data-src="src">{{ fileName }}</div>',
          },
        },
      },
    });

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('第 4 节传感器参数单位有误，请修正');
      expect(wrapper.text()).toContain('2 条分发义务因缺本语种暂缓');
      expect(wrapper.text()).toContain('已接续保存的草稿');
    });

    // 验证草稿文件按 TRANSLATION 用途预览
    const previews = wrapper.findAll('.stub-preview');
    expect(
      previews.some(
        (p) =>
          p.attributes('data-src')?.includes('/api/files/602/content') &&
          p.attributes('data-src')?.includes('purpose=TRANSLATION'),
      ),
    ).toBe(true);

    // 切换为上下对照
    const stackBtn = wrapper.findAll('.switch-btn').find((b) => b.text().includes('上下对照'));
    await stackBtn!.trigger('click');
    expect(wrapper.find('.compare-area.is-stack').exists()).toBe(true);

    // 点击保存草稿，验证仅提交 { fileId, note }
    const saveDraftBtn = wrapper.findAll('button').find((b) => b.text().includes('保存草稿'));
    await saveDraftBtn!.trigger('click');

    await vi.waitFor(() => {
      expect(draftCalls.length).toBe(1);
    });
    expect(Object.keys(draftCalls[0]!.body).sort()).toEqual(['fileId', 'note', 'version']);
    expect(draftCalls[0]!.body.version).toBe(4);
    expect(draftCalls[0]!.body.fileId).toBe(602);
  });
});
