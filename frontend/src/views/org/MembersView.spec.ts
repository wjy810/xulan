import { mount } from '@vue/test-utils';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { resetAuthForTest, setSessionUserForTest } from '@/stores/auth';
import { clearGlobalOptions } from '@/stores/options';
import MembersView from '@/views/org/MembersView.vue';

const MOCK_MEMBERS = {
  items: [
    {
      id: 11,
      employeeNo: 'E001',
      name: '林岚',
      departmentId: 12,
      department: '售后技术部',
      jobId: 21,
      job: '售后工程师',
      regionId: 31,
      region: '中国',
      language: 'zh',
      managerId: 2,
      manager: '陈远',
      deviceIds: [52],
      devices: ['C200 B 型'],
      roles: ['EMPLOYEE'],
      status: 'ACTIVE',
      employed: true,
      ownedAssets: 0,
      version: 1,
    },
    {
      id: 1,
      employeeNo: 'admin',
      name: '系统管理员',
      departmentId: 12,
      department: '售后技术部',
      jobId: 21,
      job: '企业管理员',
      regionId: 31,
      region: '中国',
      language: 'zh',
      managerId: null,
      manager: null,
      deviceIds: [],
      devices: [],
      roles: ['ADMIN', 'EMPLOYEE'],
      status: 'ACTIVE',
      employed: true,
      ownedAssets: 0,
      version: 1,
    },
    {
      id: 15,
      employeeNo: 'E015',
      name: '离职作者',
      departmentId: 12,
      department: '售后技术部',
      jobId: 21,
      job: '资料工程师',
      regionId: 31,
      region: '中国',
      language: 'zh',
      managerId: 2,
      manager: '陈远',
      deviceIds: [],
      devices: [],
      roles: [],
      status: 'DISABLED',
      employed: false,
      ownedAssets: 2,
      version: 3,
    },
  ],
  total: 3,
  page: 1,
  size: 20,
};

const MOCK_OPTIONS = {
  departments: [{ id: 12, code: 'SERVICE', name: '售后技术部', parentId: 10, active: true }],
  jobs: [{ id: 21, code: 'ENGINEER', name: '售后工程师', parentId: null, active: true }],
  regions: [{ id: 31, code: 'CN', name: '中国', parentId: null, active: true }],
  languages: [{ id: 41, code: 'zh', name: '简体中文', parentId: null, active: true }],
  devices: [{ id: 52, code: 'C200-B', name: 'C200 B 型', parentId: null, active: true }],
  categories: [],
  roles: [{ id: 1, code: 'EMPLOYEE', name: '员工', active: true }],
  people: [
    {
      id: 22,
      employeeNo: 'E022',
      name: '接替负责人',
      department: '售后技术部',
      roles: ['OWNER'],
    },
    {
      id: 23,
      employeeNo: 'E023',
      name: '普通同事',
      department: '售后技术部',
      roles: ['EMPLOYEE'],
    },
  ],
};

function makeRouter() {
  return createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/org/members', component: MembersView }],
  });
}

describe('MembersView 权限边界、?status=PENDING 与离职后续移交 (AT-04 / AT-07 / AT-18)', () => {
  afterEach(() => {
    resetAuthForTest();
    clearGlobalOptions();
    vi.restoreAllMocks();
  });

  it('局部 org 隐藏角色按钮且不对 ADMIN 账号展示激活码/停用/离职，admin 全部可见', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string) => {
        if (input.includes('/api/members')) {
          return Promise.resolve(
            new Response(JSON.stringify(MOCK_MEMBERS), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        return Promise.resolve(
          new Response(JSON.stringify(MOCK_OPTIONS), {
            status: 200,
            headers: { 'content-type': 'application/json' },
          }),
        );
      }),
    );

    const router = makeRouter();
    await router.push('/org/members');
    await router.isReady();

    setSessionUserForTest({
      id: 5,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      employeeNo: 'region',
      name: '顾平',
      department: '运营管理部',
      roles: ['ORG', 'SUPERVISOR'],
      permissions: ['org', 'track'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'c-org',
    });

    const orgWrapper = mount(MembersView, { global: { plugins: [router] } });
    await vi.waitFor(() => {
      expect(orgWrapper.text()).toContain('系统管理员');
    });

    const rows = orgWrapper.findAll('tbody tr');
    expect(orgWrapper.findAll('button').some((b) => b.text() === '角色')).toBe(false);
    // 第二行是 ADMIN 账号：非 admin 不可见激活码/停用/离职
    expect(rows[1]!.text()).not.toContain('激活码');
    expect(rows[1]!.text()).not.toContain('停用');
    expect(rows[1]!.text()).not.toContain('离职');
    orgWrapper.unmount();

    setSessionUserForTest({
      id: 1,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      employeeNo: 'admin',
      name: '系统管理员',
      department: '海岚设备',
      roles: ['ADMIN', 'EMPLOYEE'],
      permissions: ['admin', 'org', 'audit'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'c-admin',
    });

    const adminWrapper = mount(MembersView, { global: { plugins: [router] } });
    await vi.waitFor(() => {
      expect(adminWrapper.text()).toContain('林岚');
    });
    expect(adminWrapper.findAll('button').some((b) => b.text() === '角色')).toBe(true);
    adminWrapper.unmount();
  });

  it('AT-04 保留逐条授权的精确期限，变更后必须重新核对影响', async () => {
    const grants = [
      { code: 'ORG', scopeId: 12, expiresAt: '2030-04-05T07:20:43.002Z' },
      { code: 'EMPLOYEE', scopeId: 0, expiresAt: null },
    ];
    const calls: unknown[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string, init?: RequestInit) => {
        if (input.includes('/members/11/roles')) {
          if (init?.method === 'POST') {
            calls.push(JSON.parse(String(init.body)));
            if (input.endsWith('/preview'))
              return Response.json({
                duplicates: 0,
                addedMembers: 0,
                removedMembers: 2,
                departments: [],
                added: [],
                removed: [grants[1]],
                impactHash: 'first',
              });
            return Response.json({ id: 11 });
          }
          return Response.json({ grants, baseline: 'before' });
        }
        if (input.includes('/api/members')) return Response.json(MOCK_MEMBERS);
        return Response.json({
          ...MOCK_OPTIONS,
          roles: [...MOCK_OPTIONS.roles, { id: 2, code: 'ORG', name: '组织', active: true }],
        });
      }),
    );
    setSessionUserForTest({
      id: 1,
      tenantCode: 'A',
      tenantName: '甲',
      employeeNo: '1',
      name: '管理员',
      department: '总部',
      roles: ['ADMIN'],
      permissions: ['admin', 'org'],
      timezone: 'UTC',
      tenantTimezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf',
    });
    const router = makeRouter();
    await router.push('/org/members');
    const w = mount(MembersView, { global: { plugins: [router], stubs: { teleport: true } } });
    try {
      await vi.waitFor(() => expect(w.text()).toContain('林岚'));
      const click = async (label: string) =>
        w
          .findAll('button')
          .find((x) => x.text() === label)!
          .trigger('click');
      await click('角色');
      await vi.waitFor(() => expect(w.findAll('.grant-row')).toHaveLength(2));
      expect(w.get<HTMLInputElement>('.grant-row input').element.value).toBe('2030-04-05T15:20');
      await w.findAll('.grant-row')[1]!.get('button').trigger('click');
      await w.get('#role-reason').setValue('移除普通角色');
      await click('预览影响');
      await vi.waitFor(() => expect(w.text()).toContain('确认授权'));
      await w.get('.grant-row .scope').setValue('0');
      expect(w.text()).not.toContain('确认授权');
      await w.get('.grant-row .scope').setValue('12');
      await click('预览影响');
      await vi.waitFor(() => expect(w.text()).toContain('确认授权'));
      await click('确认授权');
      await vi.waitFor(() => expect(calls).toHaveLength(3));
      expect(calls[2]).toEqual({
        baseline: 'before',
        grants: [grants[0]],
        reason: '移除普通角色',
        impactHash: 'first',
      });
    } finally {
      w.unmount();
    }
  });

  it('支持 ?status=PENDING 自动筛选，并支持为已离职有资产者办理后续资产移交', async () => {
    const requestedUrls: string[] = [];
    const handoverPayloads: Array<Record<string, unknown>> = [];

    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string, init?: RequestInit) => {
        requestedUrls.push(input);
        if (input.includes('/api/members/15/impact')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                assets: 2,
                tasks: 0,
                grants: 0,
                shares: 0,
                assetList: [
                  {
                    id: 101,
                    code: 'DOC-1',
                    title: '调试手册A',
                    departmentId: 12,
                    department: '售后技术部',
                  },
                  {
                    id: 102,
                    code: 'DOC-2',
                    title: '调试手册B',
                    departmentId: 12,
                    department: '售后技术部',
                  },
                ],
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/members/15/handover') && init?.method === 'POST') {
          handoverPayloads.push(JSON.parse(String(init.body ?? '{}')) as Record<string, unknown>);
          return Promise.resolve(
            new Response(JSON.stringify({ id: 15, count: 2, successorId: 22 }), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        if (input.includes('/api/members')) {
          return Promise.resolve(
            new Response(JSON.stringify(MOCK_MEMBERS), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        return Promise.resolve(
          new Response(JSON.stringify(MOCK_OPTIONS), {
            status: 200,
            headers: { 'content-type': 'application/json' },
          }),
        );
      }),
    );

    setSessionUserForTest({
      id: 1,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      employeeNo: 'admin',
      name: '系统管理员',
      department: '海岚设备',
      roles: ['ADMIN', 'EMPLOYEE'],
      permissions: ['admin', 'org', 'audit'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'c-admin',
    });

    const router = makeRouter();
    await router.push('/org/members?status=PENDING');
    await router.isReady();

    const wrapper = mount(MembersView, {
      global: { plugins: [router], stubs: { Teleport: true } },
    });

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('待移交资产 2 项');
    });

    // 验证 URL ?status=PENDING 已透传给后端且下拉框已选中 PENDING
    expect(
      requestedUrls.some((u) => u.includes('/api/members') && u.includes('status=PENDING')),
    ).toBe(true);
    expect(
      (wrapper.find('select[aria-label="按账号状态筛选"]').element as HTMLSelectElement).value,
    ).toBe('PENDING');

    // 点击离职作者的“移交资产”按钮，验证只列 OWNER 候选人并提交 /handover
    const handoverBtn = wrapper.findAll('button').find((b) => b.text().includes('移交资产'));
    expect(handoverBtn).toBeDefined();
    await handoverBtn!.trigger('click');

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('DOC-1');
      expect(wrapper.text()).toContain('调试手册A');
    });

    const succOptions = wrapper.findAll('#ho-succ option').map((o) => o.text());
    expect(succOptions.some((t) => t.includes('接替负责人'))).toBe(true);
    expect(succOptions.some((t) => t.includes('普通同事'))).toBe(false);

    await wrapper.find('#ho-succ').setValue('22');
    await wrapper.find('#ho-reason').setValue('离职后统一交接部门负责人');
    const confirmBtn = wrapper
      .findAll('button')
      .find((b) => b.text().includes('确认移交全部活跃资产'));
    await confirmBtn!.trigger('click');

    await vi.waitFor(() => {
      expect(handoverPayloads.length).toBe(1);
    });
    expect(handoverPayloads[0]).toEqual({
      successorId: 22,
      reason: '离职后统一交接部门负责人',
    });

    wrapper.unmount();
  });
});
