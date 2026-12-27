import { mount } from '@vue/test-utils';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { resetAuthForTest, setSessionUserForTest } from '@/stores/auth';
import WorkFilesView from '@/views/assets/WorkFilesView.vue';

describe('WorkFilesView 个人文件夹树与引用过滤 (A09-01 / A09-04 / AT-21)', () => {
  afterEach(() => {
    resetAuthForTest();
    vi.restoreAllMocks();
  });

  it('加载个人目录树并在点击文件夹时携带 folderId 查询资产', async () => {
    setSessionUserForTest({
      id: 2,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      employeeNo: 'owner',
      name: '许知夏',
      department: '技术资料组',
      roles: ['OWNER'],
      permissions: ['assets', 'author'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'c-owner',
    });

    const requestedUrls: string[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string) => {
        requestedUrls.push(input);
        if (input.startsWith('/api/folders')) {
          return Promise.resolve(
            new Response(
              JSON.stringify([
                { id: 10, name: 'C200 换版资料', parentId: 0 },
                { id: 11, name: 'B 型待审', parentId: 10 },
              ]),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        return Promise.resolve(
          new Response(
            JSON.stringify({
              items: [
                {
                  id: 17,
                  code: 'A-017',
                  title: 'C200 工业相机调试手册',
                  type: 'MANUAL',
                  categoryId: 1,
                  category: '技术手册',
                  ownerId: 2,
                  owner: '许知夏',
                  departmentId: 11,
                  department: '技术资料组',
                  level: 'RESTRICTED',
                  tags: [],
                  summary: '',
                  status: 'ACTIVE',
                  version: 1,
                  updatedAt: '2026-12-26T08:00:00Z',
                  revisionNo: 3,
                  revisionStatus: 'FROZEN',
                  devices: ['C200 B 型'],
                  canEdit: true,
                },
              ],
              total: 1,
              page: 1,
              size: 20,
            }),
            { status: 200, headers: { 'content-type': 'application/json' } },
          ),
        );
      }),
    );

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/work/files', component: WorkFilesView },
        { path: '/assets/:id', component: { template: '<div />' } },
      ],
    });
    await router.push('/work/files');
    await router.isReady();

    const wrapper = mount(WorkFilesView, { global: { plugins: [router] } });

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('C200 换版资料');
      expect(wrapper.text()).toContain('B 型待审');
    });

    const childBtn = wrapper.findAll('.tree-row').find((b) => b.text().includes('B 型待审'));
    expect(childBtn).toBeDefined();
    await childBtn!.trigger('click');

    await vi.waitFor(() => {
      expect(
        requestedUrls.some((u) => u.includes('/api/assets') && u.includes('folderId=11')),
      ).toBe(true);
    });
    expect(wrapper.text()).toContain('C200 换版资料 / B 型待审');
  });
});
