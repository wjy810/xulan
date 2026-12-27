import { mount } from '@vue/test-utils';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import * as confirmMod from '@/composables/useConfirm';
import { resetAuthForTest, setSessionUserForTest } from '@/stores/auth';
import RecallsView from '@/views/distribution/RecallsView.vue';

function makeRouter() {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/distribution/recalls', component: RecallsView },
      { path: '/distribution/recalls/:id', component: RecallsView },
      { path: '/distribution/batches/:id', component: { template: '<div />' } },
    ],
  });
}

describe('RecallsView 撤回与处置记录（列表、详情、重试通知、工单处置与权限隐藏）', () => {
  afterEach(() => {
    resetAuthForTest();
    vi.restoreAllMocks();
  });

  it('列表支持 ?batchId 过滤与接口失败重试，点击进入详情后校验权限隐藏、重试通知与工单处置', async () => {
    setSessionUserForTest({
      id: 2,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      tenantTimezone: 'Asia/Shanghai',
      employeeNo: 'dist',
      name: '分发专员',
      department: '技术资料部',
      roles: ['DISTRIBUTOR'],
      permissions: ['distribute', 'track'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-rec',
    });

    vi.spyOn(confirmMod, 'requestConfirm').mockResolvedValue({
      confirmed: true,
      reason: '已电话通知员工删除本地副本并登记确认',
    });

    let listAttempt = 0;
    const requestedUrls: string[] = [];
    const postCalls: Array<{ url: string; body: Record<string, unknown> }> = [];

    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string, init?: RequestInit) => {
        requestedUrls.push(input);
        if (init?.method === 'POST') {
          postCalls.push({
            url: input,
            body: JSON.parse(String(init.body ?? '{}')) as Record<string, unknown>,
          });
        }
        if (input.includes('/api/recalls/5/lines/101/retry')) {
          return Promise.resolve(
            new Response(JSON.stringify({ id: 101 }), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        if (input.includes('/api/issues/70/resolve')) {
          return Promise.resolve(
            new Response(JSON.stringify({ id: 70 }), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        if (input.includes('/api/recalls/5')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                id: 5,
                type: 'BAD_FILE',
                assetId: 17,
                assetTitle: 'C200 工业相机调试手册',
                actor: '资料负责人',
                reason: '第 12 页接线图有误',
                executedAt: '2026-12-26T10:00:00Z',
                count: 2,
                downloaded: 1,
                noticeFailed: 1,
                openIssues: 1,
                scoped: false,
                lines: {
                  page: 1,
                  size: 20,
                  total: 2,
                  items: [
                    {
                      id: 101,
                      batchId: 31,
                      batchCode: 'B-031',
                      employeeNo: 'E001',
                      name: '林岚',
                      device: 'C200-B',
                      revisionNo: 3,
                      language: 'zh',
                      fileName: 'C200_V3_zh.pdf',
                      access: 'REVOKED',
                      notice: 'FAILED',
                      downloaded: true,
                      signedAt: '2026-12-26T08:30:00Z',
                      responsible: '区域主管',
                      canRetry: true,
                      canViewBatch: true,
                      issues: [
                        {
                          id: 70,
                          version: 3,
                          type: 'LOCAL_COPY',
                          status: 'OPEN',
                          resolution: null,
                          canResolve: true,
                        },
                      ],
                    },
                    {
                      id: 102,
                      batchId: 32,
                      batchCode: 'B-032',
                      employeeNo: 'E002',
                      name: '周明',
                      device: 'C200-B',
                      revisionNo: 3,
                      language: 'en',
                      fileName: 'C200_V3_en.pdf',
                      access: 'REVOKED',
                      notice: 'SENT',
                      downloaded: true,
                      signedAt: null,
                      responsible: '海外主管',
                      canRetry: false,
                      canViewBatch: false,
                      issues: [
                        {
                          id: 71,
                          type: 'LOCAL_COPY',
                          status: 'RESOLVED',
                          resolution: '已当面核验副本销毁',
                          canResolve: false,
                        },
                        {
                          id: 72,
                          type: 'LOCAL_COPY',
                          status: 'OPEN',
                          resolution: null,
                          canResolve: false,
                        },
                      ],
                    },
                  ],
                },
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/recalls')) {
          listAttempt++;
          if (listAttempt === 1) {
            return Promise.resolve(
              new Response(
                JSON.stringify({ code: 'INTERNAL_ERROR', message: '服务暂不可用', traceId: 't-1' }),
                { status: 500, headers: { 'content-type': 'application/json' } },
              ),
            );
          }
          return Promise.resolve(
            new Response(
              JSON.stringify({
                page: 1,
                size: 20,
                total: 1,
                items: [
                  {
                    id: 5,
                    type: 'BAD_FILE',
                    assetId: 17,
                    assetTitle: 'C200 工业相机调试手册',
                    actor: '资料负责人',
                    reason: '第 12 页接线图有误',
                    executedAt: '2026-12-26T10:00:00Z',
                    count: 2,
                    downloaded: 1,
                    noticeFailed: 1,
                    openIssues: 1,
                    scoped: false,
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
    await router.push('/distribution/recalls?batchId=31');
    await router.isReady();

    const wrapper = mount(RecallsView, { global: { plugins: [router] } });

    // 首次请求失败，显示错误横幅并重试成功
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('服务暂不可用');
    });
    expect(requestedUrls.some((u) => u.includes('/api/recalls') && u.includes('batchId=31'))).toBe(
      true,
    );

    const retryBannerBtn = wrapper.findAll('button').find((b) => b.text().includes('重试'));
    await retryBannerBtn!.trigger('click');

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('C200 工业相机调试手册');
      expect(wrapper.text()).toContain('错误文件停用');
      expect(wrapper.text()).toContain('待处置');
    });

    // 进入详情页
    const viewBtn = wrapper.findAll('button').find((b) => b.text().includes('查看处置'));
    await viewBtn!.trigger('click');

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('系统无法远程删除个人设备上的文件');
      expect(wrapper.text()).toContain('林岚');
      expect(wrapper.text()).toContain('周明');
      expect(wrapper.text()).toContain('已当面核验副本销毁');
    });

    const rows = wrapper.findAll('tbody tr');
    expect(rows.length).toBe(2);

    // 第一行：有权查看批次、重试通知与解决工单
    expect(rows[0]!.find('a').attributes('href')).toBe('/distribution/batches/31');
    expect(rows[0]!.text()).toContain('重试通知');
    expect(rows[0]!.text()).toContain('填写处置');

    // 第二行：无权查看批次、无权重试、无权解决（按钮隐藏）
    expect(rows[1]!.find('a').exists()).toBe(false);
    expect(rows[1]!.text()).not.toContain('重试通知');
    expect(rows[1]!.text()).not.toContain('填写处置');

    // 触发第一行重试通知与填写处置
    await rows[0]!
      .findAll('button')
      .find((b) => b.text().includes('重试通知'))!
      .trigger('click');
    await vi.waitFor(() => {
      expect(postCalls.some((c) => c.url.endsWith('/api/recalls/5/lines/101/retry'))).toBe(true);
    });

    await rows[0]!
      .findAll('button')
      .find((b) => b.text().includes('填写处置'))!
      .trigger('click');
    await vi.waitFor(() => {
      const resolveCall = postCalls.find((c) => c.url.endsWith('/api/issues/70/resolve'));
      expect(resolveCall).toBeDefined();
      expect(resolveCall!.body).toEqual({
        version: 3,
        reason: '已电话通知员工删除本地副本并登记确认',
      });
    });

    wrapper.unmount();
  });
});
