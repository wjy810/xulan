import { mount } from '@vue/test-utils';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { resetAuthForTest, setSessionUserForTest } from '@/stores/auth';
import { clearGlobalOptions } from '@/stores/options';
import InboxListView from '@/views/workspace/InboxListView.vue';
import InboxReadView from '@/views/workspace/InboxReadView.vue';

describe('B07 我的资料缺口提示与阅读签收控制 (BT-16 / BT-17 / BT-18)', () => {
  afterEach(() => {
    resetAuthForTest();
    clearGlobalOptions();
    vi.restoreAllMocks();
  });

  it('InboxListView 在我的资料模式请求 tab=active 并展示服务端缺口清单', async () => {
    setSessionUserForTest({
      id: 18,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      employeeNo: 'E008',
      name: '佐藤',
      department: '日本售后',
      roles: ['EMPLOYEE'],
      permissions: [],
      timezone: 'Asia/Tokyo',
      language: 'ja',
      csrf: 'csrf-jp',
    });

    const calledUrls: string[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string) => {
        calledUrls.push(input);
        if (input.includes('/api/options')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                departments: [],
                jobs: [],
                regions: [],
                languages: [{ id: 2, code: 'ja', name: '日语', active: true }],
                devices: [{ id: 2, code: 'C200-B', name: 'C200 B型', active: true }],
                categories: [],
                roles: [],
                people: [],
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/inbox')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                items: [],
                total: 0,
                page: 1,
                size: 20,
                gaps: [
                  {
                    id: 901,
                    batchId: 31,
                    code: 'DOC-C200',
                    title: '调试手册',
                    device: 'C200-B',
                    language: 'ja',
                    revisionNo: 3,
                    contact: '资料负责人 (owner)',
                    reason: '目标语种译本尚未通过校对，当前暂缓发放',
                  },
                ],
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        return Promise.resolve(new Response('{}', { status: 200 }));
      }),
    );

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/my/assets', component: InboxListView, props: { mode: 'my-assets' } },
        { path: '/inbox/:id/read', component: { template: '<div />' } },
      ],
    });
    await router.push('/my/assets');
    await router.isReady();

    const wrapper = mount(InboxListView, {
      props: { mode: 'my-assets' },
      global: { plugins: [router] },
    });

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('暂无适用语种版本（1 项待校对补发）');
      expect(wrapper.text()).toContain('DOC-C200');
      expect(wrapper.text()).toContain('资料负责人 (owner)');
      expect(wrapper.text()).toContain('目标语种译本尚未通过校对');
    });

    expect(calledUrls.some((u) => u.includes('/api/inbox') && u.includes('tab=active'))).toBe(true);
  });

  it('InboxReadView 在正文展示成功前禁用签收，下载独立走 ?download=true 且不触发 /open', async () => {
    setSessionUserForTest({
      id: 11,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      employeeNo: 'E001',
      name: '林岚',
      department: '华东售后',
      roles: ['EMPLOYEE'],
      permissions: [],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-e001',
    });

    const openCalls: string[] = [];
    let submitted = false;
    const downloads: string[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string) => {
        if (input.includes('/api/inbox/55/issue')) {
          submitted = true;
          return Promise.resolve(Response.json({ id: 75, status: 'PROCESSING' }));
        }
        if (input.includes('/api/inbox/55/open')) {
          openCalls.push(input);
          return Promise.resolve(
            new Response(JSON.stringify({ id: 55 }), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        if (input.includes('/api/inbox/55/content?download=true')) {
          downloads.push(input);
          return Promise.resolve(
            Response.json(
              downloads.length === 1
                ? { code: 'FILE_UNAVAILABLE', message: '文件暂不可用' }
                : { code: 'GRANT_EXPIRED', message: '入口已撤销' },
              { status: downloads.length === 1 ? 503 : 409 },
            ),
          );
        }
        if (input.includes('/api/inbox/55')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                id: 55,
                issues: submitted
                  ? [{ id: 75, type: 'DEVICE', status: 'PROCESSING', assignee: '谢主管' }]
                  : [],
                batchId: 31,
                batchCode: 'B-031',
                assetId: 17,
                code: 'DOC-C200',
                title: '调试手册',
                device: 'C200-B',
                language: 'zh',
                revisionNo: 3,
                translationNo: null,
                changeNote: '更新校准流程',
                required: true,
                allowDownload: true,
                access: 'ACTIVE',
                deliveredAt: '2026-12-26T08:10:00Z',
                dueAt: '2026-12-28T08:10:00Z',
                openedAt: null,
                signedAt: null,
                reading: {
                  id: 300,
                  name: 'manual-v3.pdf',
                  size: 102400,
                  mime: 'application/pdf',
                  sha256: 'abc123',
                  previewable: true,
                  createdAt: '2026-12-26T07:00:00Z',
                },
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        return Promise.resolve(new Response('{}', { status: 200 }));
      }),
    );

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/inbox/:id/read', component: InboxReadView }],
    });
    await router.push('/inbox/55/read');
    await router.isReady();

    const wrapper = mount(InboxReadView, {
      global: {
        plugins: [router],
        stubs: {
          teleport: true,
          FilePreviewPane: {
            name: 'FilePreviewPane',
            props: ['url', 'mime', 'fileName', 'active'],
            emits: ['loaded', 'error', 'denied'],
            template:
              '<div class="mock-preview"><button class="emit-loaded" @click="$emit(\'loaded\')">loaded</button><button class="emit-denied" @click="$emit(\'denied\')">denied</button></div>',
          },
        },
      },
    });

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('调试手册');
    });

    // 正文尚未触发 loaded：未调 /open，确认收到禁用
    expect(openCalls.length).toBe(0);
    const signBtn = wrapper.findAll('button').find((b) => b.text().includes('确认收到'));
    expect(signBtn).toBeDefined();
    expect(signBtn!.attributes('disabled')).toBeDefined();

    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('资料有误'))!
      .trigger('click');
    await wrapper.get('#iss-detail').setValue('请复核适用设备');
    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('提交异议'))!
      .trigger('click');
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('异议 #75');
      expect(wrapper.text()).toContain('谢主管');
      expect(wrapper.text()).toContain('处理中');
    });
    expect(openCalls).toHaveLength(0);
    expect(signBtn!.attributes('disabled')).toBeDefined();

    // 下载失败不得跳页，不会触发 /open。撤权时立即清除受控内容。
    const dlLink = wrapper.findAll('button').find((b) => b.text().includes('下载阅读件'))!;
    await dlLink.trigger('click');
    await vi.waitFor(() => expect(downloads).toHaveLength(1));
    expect(router.currentRoute.value.path).toEqual('/inbox/55/read');
    expect(openCalls.length).toBe(0);

    // 预览展示成功后触发 /open 并解锁“确认收到”
    await wrapper.find('.emit-loaded').trigger('click');
    await vi.waitFor(() => {
      expect(openCalls.length).toBe(1);
      expect(signBtn!.attributes('disabled')).toBeUndefined();
    });
    await dlLink.trigger('click');
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('需要重新核实阅读权限');
      expect(wrapper.find('.mock-preview').exists()).toBe(false);
      expect(wrapper.text()).not.toContain('下载阅读件');
      expect(downloads).toHaveLength(2);
      expect(wrapper.text()).not.toContain('确认收到');
    });
    expect(openCalls).toHaveLength(1);
    wrapper.unmount();
  });
});
