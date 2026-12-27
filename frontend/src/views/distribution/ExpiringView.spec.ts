import { mount } from '@vue/test-utils';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { resetAuthForTest, setSessionUserForTest } from '@/stores/auth';
import ExpiringView from '@/views/distribution/ExpiringView.vue';

function makeRouter() {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/distribution/expiring', component: ExpiringView },
      { path: '/distribution/batches/:id', component: { template: '<div />' } },
      { path: '/distribution/batches/new', component: { template: '<div />' } },
      { path: '/assets/:id', component: { template: '<div />' } },
    ],
  });
}

describe('ExpiringView 到期与换版提醒（时间窗口、权限按钮隐藏与失败重试）', () => {
  afterEach(() => {
    resetAuthForTest();
    vi.restoreAllMocks();
  });

  it('支持 7/30/90 天与已过期筛选，严格按权限隐藏无权按钮且不提供直接延长原授权', async () => {
    setSessionUserForTest({
      id: 3,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      tenantTimezone: 'Asia/Shanghai',
      employeeNo: 'sup',
      name: '区域主管',
      department: '华东售后',
      roles: ['SUPERVISOR'],
      permissions: ['track'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-exp',
    });

    const requestedUrls: string[] = [];
    let attempt = 0;

    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string) => {
        requestedUrls.push(input);
        if (input.includes('/api/expiring')) {
          attempt++;
          if (attempt === 1) {
            return Promise.resolve(
              new Response(
                JSON.stringify({ code: 'INTERNAL_ERROR', message: '查询超时', traceId: 'e-1' }),
                { status: 500, headers: { 'content-type': 'application/json' } },
              ),
            );
          }
          return Promise.resolve(
            new Response(
              JSON.stringify({
                page: 1,
                size: 20,
                total: 2,
                items: [
                  {
                    id: 1,
                    batchCode: 'B-031',
                    batchId: 31,
                    assetId: 17,
                    assetTitle: 'C200 工业相机调试手册',
                    revisionNo: 2,
                    revisionId: 2,
                    device: 'C200-A',
                    language: 'zh',
                    endsAt: '2027-01-10T00:00:00Z',
                    revisionEndsAt: '2027-01-15T00:00:00Z',
                    people: 8,
                    unsigned: 1,
                    successorNo: 3,
                    canManage: true,
                    canViewAsset: true,
                    canViewBatch: true,
                  },
                  {
                    id: 2,
                    batchCode: 'B-020',
                    batchId: 20,
                    assetId: 18,
                    assetTitle: '安全作业规范',
                    revisionNo: 1,
                    revisionId: 1,
                    device: '通用资料',
                    language: 'en',
                    endsAt: '2026-12-20T00:00:00Z',
                    revisionEndsAt: null,
                    people: 5,
                    unsigned: 0,
                    successorNo: null,
                    canManage: false,
                    canViewAsset: false,
                    canViewBatch: false,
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

    const router = makeRouter();
    await router.push('/distribution/expiring');
    await router.isReady();

    const wrapper = mount(ExpiringView, { global: { plugins: [router] } });

    // 首次失败显示错误并支持重试
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('查询超时');
    });
    expect(requestedUrls.some((u) => u.includes('status=UPCOMING') && u.includes('days=30'))).toBe(
      true,
    );

    const retryBtn = wrapper.findAll('button').find((b) => b.text().includes('重试'));
    await retryBtn!.trigger('click');

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('C200 工业相机调试手册');
      expect(wrapper.text()).toContain('已有替代版 V3');
      expect(wrapper.text()).toContain('尚无替代版本');
      expect(wrapper.text()).toContain('不能无审批直接延长原授权');
    });

    const rows = wrapper.findAll('tbody tr');
    expect(rows.length).toBe(2);

    // 第一行全权限展示全部合法后续动作，且绝无延长授权按钮
    expect(rows[0]!.text()).toContain('查看影响');
    expect(rows[0]!.text()).toContain('换版 / 归档');
    expect(rows[0]!.text()).toContain('新建关联批次');
    expect(rows[0]!.text()).not.toContain('延长');

    // 第二行无任何操作权限：隐藏全部跳转按钮，仅显示“仅查看”
    expect(rows[1]!.text()).not.toContain('查看影响');
    expect(rows[1]!.text()).not.toContain('换版 / 归档');
    expect(rows[1]!.text()).not.toContain('新建关联批次');
    expect(rows[1]!.text()).toContain('仅查看');

    // 切换 7 天内到期 & 已过期
    await wrapper
      .findAll('.pill-btn')
      .find((b) => b.text().includes('7 天内'))!
      .trigger('click');
    await vi.waitFor(() => {
      expect(requestedUrls.some((u) => u.includes('status=UPCOMING') && u.includes('days=7'))).toBe(
        true,
      );
    });

    await wrapper
      .findAll('.pill-btn')
      .find((b) => b.text().includes('已过期'))!
      .trigger('click');
    await vi.waitFor(() => {
      expect(requestedUrls.some((u) => u.includes('status=EXPIRED') && !u.includes('days='))).toBe(
        true,
      );
    });

    wrapper.unmount();
  });
});
