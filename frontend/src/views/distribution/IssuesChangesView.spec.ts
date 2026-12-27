import { mount } from '@vue/test-utils';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { resetAuthForTest, setSessionUserForTest } from '@/stores/auth';
import { clearGlobalOptions } from '@/stores/options';
import * as confirm from '@/composables/useConfirm';
import IssuesChangesView from '@/views/distribution/IssuesChangesView.vue';

describe('IssuesChangesView B08 异常处置原因与 B11 按区处理', () => {
  afterEach(() => {
    resetAuthForTest();
    clearGlobalOptions();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it('BT-17 从待办定位工单，按企业时区提交版本化转交，支持逾期筛选', async () => {
    setSessionUserForTest({
      id: 3,
      tenantCode: 'HAILAN',
      tenantName: '海岚',
      employeeNo: 'sup',
      name: '主管',
      department: '售后',
      roles: ['SUPERVISOR'],
      permissions: ['track'],
      timezone: 'UTC',
      tenantTimezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-sup',
    });
    const reads: string[] = [];
    const writes: unknown[] = [];
    vi.spyOn(confirm, 'requestConfirm').mockResolvedValue({ confirmed: true, reason: '请复核' });
    const item = {
      id: 7,
      version: 5,
      status: 'PROCESSING',
      member: '张三',
      type: 'DEVICE',
      title: '设备问题',
      detail: '补充信息',
      assignee: '主管',
      assigneeId: 3,
      canResolve: true,
      overdue: true,
      createdAt: '2026-06-01T12:00:00Z',
    };
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        const json = (data: unknown) =>
          new Response(JSON.stringify(data), { headers: { 'content-type': 'application/json' } });
        if (url.includes('/issues/7/handling'))
          return json({
            ...item,
            canTransfer: true,
            candidates: [{ id: 9, name: '负责人', employeeNo: 'A009' }],
            events: [],
          });
        if (url.includes('/issues/7/transfer')) {
          writes.push(JSON.parse(String(init?.body)));
          return json({ id: 7, version: 6, status: 'PROCESSING' });
        }
        if (url.includes('/api/issues')) {
          reads.push(url);
          return json({ items: [item], page: 1, size: 20, total: 1 });
        }
        if (url.includes('/api/options'))
          return json({ departments: [], regions: [{ id: 4, name: '华南' }], people: [] });
        return json({ items: [], page: 1, size: 20, total: 0 });
      }),
    );
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/distribution/issues', component: IssuesChangesView },
        { path: '/distribution/recalls', component: { template: '<div />' } },
        { path: '/distribution/expiring', component: { template: '<div />' } },
      ],
    });
    await router.push('/distribution/issues?issue=7');
    const wrapper = mount(IssuesChangesView, {
      global: { plugins: [router], stubs: { teleport: true } },
    });
    try {
      await vi.waitFor(() => expect(wrapper.text()).toContain('补充信息'));
      expect(reads[0]).toContain('issueId=7');
      await wrapper.get('[aria-label="仅看处理逾期"]').setValue(true);
      await wrapper.get('[aria-label="按区域筛选"]').setValue('4');
      await wrapper.get('form.filter-toolbar').trigger('submit');
      await vi.waitFor(() =>
        expect(reads.some((u) => u.includes('overdue=true') && u.includes('regionId=4'))).toBe(
          true,
        ),
      );
      await wrapper.get('[aria-label="查看和处理工单 7"]').trigger('click');
      await vi.waitFor(() => expect(wrapper.text()).toContain('A009'));
      await wrapper.get('[aria-label="转交给"]').setValue('9');
      await wrapper.get('[aria-label="处理期限"]').setValue('2030-06-20T09:30');
      await wrapper.get('[aria-label="确认转交"]').trigger('click');
      await vi.waitFor(() =>
        expect(writes).toEqual([
          { version: 5, reason: '请复核', assigneeId: 9, dueAt: '2030-06-20T01:30:00.000Z' },
        ]),
      );
    } finally {
      wrapper.unmount();
    }
  });
  it('在 /distribution/issues 展示已解决异常的处置原因与处理人，并支持 /distribution/changes 按区筛选', async () => {
    setSessionUserForTest({
      id: 3,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      employeeNo: 'sup',
      name: '区域主管',
      department: '华东售后',
      roles: ['SUPERVISOR'],
      permissions: ['track'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-sup',
    });

    const changeRequests: string[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string) => {
        if (input.includes('/api/options')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                departments: [
                  { id: 10, code: 'EAST', name: '华东售后', active: true },
                  { id: 20, code: 'NORTH', name: '华北售后', active: true },
                ],
                jobs: [],
                regions: [],
                languages: [],
                devices: [],
                categories: [],
                roles: [],
                people: [],
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/issues')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                items: [
                  {
                    id: 7,
                    type: 'DEVICE',
                    title: '设备型号与实际工位不符',
                    detail: '当前仅负责 C200-A，却收到 C200-B 手册',
                    status: 'RESOLVED',
                    resolution: '已更正人员设备档案并撤回错误授权',
                    resolvedBy: '资料负责人',
                    resolvedAt: '2026-12-26T10:30:00Z',
                    batchId: 31,
                    member: '林岚',
                    department: '华东售后',
                    createdAt: '2026-12-26T09:00:00Z',
                  },
                ],
                total: 1,
                page: 1,
                size: 20,
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/changes')) {
          changeRequests.push(input);
          return Promise.resolve(
            new Response(
              JSON.stringify({
                items: [
                  {
                    id: 12,
                    name: '陈新',
                    employeeNo: 'E012',
                    department: '华东售后',
                    departmentId: 10,
                    reason: '新入职华东售后工程师，需核对适用资料',
                    resolution: null,
                    resolvedAt: null,
                    createdAt: '2026-12-26T11:00:00Z',
                    status: 'OPEN',
                  },
                ],
                total: 1,
                page: 1,
                size: 20,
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
        {
          path: '/distribution/issues',
          component: IssuesChangesView,
          props: { defaultTab: 'issues' },
        },
        {
          path: '/distribution/changes',
          component: IssuesChangesView,
          props: { defaultTab: 'changes' },
        },
        { path: '/distribution/recalls', component: { template: '<div />' } },
        { path: '/distribution/expiring', component: { template: '<div />' } },
        { path: '/distribution/batches/:id', component: { template: '<div />' } },
        { path: '/distribution/batches/new', component: { template: '<div />' } },
      ],
    });
    await router.push('/distribution/issues');
    await router.isReady();

    const wrapper = mount(IssuesChangesView, {
      props: { defaultTab: 'issues' },
      global: { plugins: [router] },
    });

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('已更正人员设备档案并撤回错误授权');
      expect(wrapper.text()).toContain('处理人：资料负责人');
    });

    // 切换到人员变动复核 Tab 并点击“华东售后”按区筛选
    const changesTab = wrapper.findAll('.tab-btn').find((b) => b.text().includes('人员变动复核'));
    await changesTab!.trigger('click');

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('陈新');
      expect(wrapper.text()).toContain('按区处理');
    });

    const eastChip = wrapper.findAll('.region-chip').find((b) => b.text().includes('华东售后'));
    expect(eastChip).toBeDefined();
    await eastChip!.trigger('click');

    await vi.waitFor(() => {
      expect(changeRequests.some((u) => u.includes('departmentId=10'))).toBe(true);
    });
  });
});
