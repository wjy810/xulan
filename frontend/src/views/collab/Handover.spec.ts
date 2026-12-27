import { mount, flushPromises } from '@vue/test-utils';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { resetAuthForTest, setSessionUserForTest } from '@/stores/auth';
import ApprovalsView from './ApprovalsView.vue';
import TranslationsView from './TranslationsView.vue';
import ApprovalSnapshotView from '@/components/collab/ApprovalSnapshotView.vue';

const session = {
  id: 1,
  tenantCode: 'T',
  tenantName: '测试',
  employeeNo: '001',
  name: '甲',
  department: '资料部',
  timezone: 'Asia/Tokyo',
  tenantTimezone: 'Asia/Shanghai',
  language: 'zh',
  csrf: 'fixture',
};
const json = (value: unknown) =>
  new Response(JSON.stringify(value), { headers: { 'content-type': 'application/json' } });
const page = (item: unknown) => json({ items: [item], total: 1, page: 1, size: 20 });

describe('审批与翻译交接', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    resetAuthForTest();
  });
  it('BT-32 管理员只能核对审批编号和改派，不展示内容和业务入口', async () => {
    setSessionUserForTest({ ...session, roles: ['ADMIN'], permissions: ['admin'] });
    const item = {
      id: 5,
      type: 'BATCH',
      status: 'PENDING',
      title: '审批单 #5',
      round: 1,
      applicantId: 2,
      reviewerId: 3,
      applicant: '甲',
      reviewer: '离岗人员',
      assignmentOnly: true,
      replacements: [{ id: 4, name: '接替人' }],
    };
    const api = vi.fn(async (url: string, _init?: RequestInit) =>
      url.endsWith('/decision') ? json({ id: 5 }) : url.endsWith('/5') ? json(item) : page(item),
    );
    vi.stubGlobal('fetch', api);
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/approvals/:id?', component: ApprovalsView }],
    });
    await router.push('/approvals/5');
    const wrapper = mount(ApprovalsView, {
      global: { plugins: [router], stubs: { Teleport: true } },
    });
    await flushPromises();
    expect(wrapper.text()).toContain('待改派');
    expect(wrapper.findComponent(ApprovalSnapshotView).exists()).toBe(false);
    expect(wrapper.text()).not.toMatch(/打开分发批次页|批准通过|退回修改/);
    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('改派审批人'))!
      .trigger('click');
    await wrapper.get('#re-rev').setValue('4');
    await wrapper.get('#re-reason').setValue('审核人离职');
    await wrapper.get('.reassign-actions .btn-primary').trigger('click');
    await flushPromises();
    const body = api.mock.calls.find(([url]) => url.endsWith('/decision'))?.[1]?.body;
    expect(JSON.parse(String(body))).toMatchObject({
      action: 'REASSIGN',
      reviewerId: 4,
      previousReviewerId: 3,
      reason: '审核人离职',
    });
    wrapper.unmount();
  });

  it('BT-03 负责人按企业时区改派，保留任务版本与校对人', async () => {
    setSessionUserForTest({ ...session, roles: ['OWNER'], permissions: ['author', 'assets'] });
    const item = {
      id: 7,
      title: '手册',
      assetId: 9,
      language: 'ja',
      revisionNo: 1,
      status: 'OPEN',
      translatorId: 2,
      translator: '原译员',
      proofreaderId: 3,
      proofreader: '校对人',
      dueAt: '2035-02-01T04:00:00Z',
      version: 4,
      canReassign: true,
    };
    const api = vi.fn(async (url: string, _init?: RequestInit) =>
      url.endsWith('/reassign')
        ? json({ id: 7 })
        : url.endsWith('/assets/9')
          ? json({
              assignees: {
                translate: [{ id: 4, name: '新译员' }],
                proofread: [{ id: 3, name: '校对人' }],
              },
            })
          : page(item),
    );
    vi.stubGlobal('fetch', api);
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/translations', component: TranslationsView },
        { path: '/assets/:id', component: { template: '<div/>' } },
      ],
    });
    await router.push('/translations');
    const wrapper = mount(TranslationsView, {
      global: { plugins: [router], stubs: { Teleport: true } },
    });
    await flushPromises();
    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('改派任务'))!
      .trigger('click');
    await flushPromises();
    expect(wrapper.text()).toContain('原译员');
    await wrapper.get('#next-translator').setValue('4');
    await wrapper.get('#handover-due').setValue('2035-02-02T12:00');
    await wrapper.get('#handover-reason').setValue('交接');
    await wrapper.get('#handover-form').trigger('submit');
    await flushPromises();
    expect(wrapper.findAll('[role="alert"]').map((n) => n.text())).toEqual([]);
    const body = api.mock.calls.find(([url]) => url.endsWith('/reassign'))?.[1]?.body;
    expect(JSON.parse(String(body))).toEqual({
      version: 4,
      translatorId: 4,
      proofreaderId: 3,
      dueAt: '2035-02-02T04:00:00.000Z',
      reason: '交接',
    });
    wrapper.unmount();
  });
});
