import { flushPromises, mount } from '@vue/test-utils';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { resolveConfirm, useConfirmDialogState } from '@/composables/useConfirm';
import { resetAuthForTest, setSessionUserForTest } from '@/stores/auth';
import BatchDetailView from '@/views/distribution/BatchDetailView.vue';
import type { BatchDetail, BatchRow } from '@/types/domain';

const SAMPLE_B031: BatchDetail = {
  id: 31,
  code: 'B-031',
  title: 'C200 B型 V3 调试手册换版发放',
  policyId: 1,
  revisionId: 3,
  assetId: 17,
  assetTitle: 'C200 工业相机调试手册',
  revisionNo: 3,
  deviceIds: [2],
  departmentIds: [1],
  includeChildren: true,
  memberIds: [],
  excludeIds: [],
  jobIds: [1],
  regionIds: [],
  required: true,
  allowDownload: false,
  partial: true,
  hours: 48,
  startsAt: null,
  endsAt: null,
  responsibleId: 2,
  creatorId: 2,
  creator: '资料负责人',
  status: 'PARTIAL',
  followup: 'OPEN',
  createdAt: '2026-12-26T08:00:00Z',
  updatedAt: '2026-12-26T09:00:00Z',
  version: 2,
  previewId: 'prev-31',
  canSubmit: false,
  blockers: [],
  approvalId: 101,
  stats: {
    candidates: 12,
    original: 9,
    current: 9,
    ready: 7,
    held: 2,
    kept: 1,
    excluded: 2,
    blocked: 0,
    delivered: 7,
    failed: 0,
    cancelled: 0,
    signed: 5,
    opened: 2,
    overdue: 0,
    recalled: 0,
    toRemind: 2,
    remindNow: 2,
    openedUnsigned: 2,
    coverage: 77.8,
    signRate: 71.4,
    completion: 55.6,
  },
  rows: [
    {
      id: 1001,
      obligationMetrics: ['original', 'ready', 'current', 'delivered', 'signed'],
      memberId: 11,
      employeeNo: 'E001',
      name: '林岚',
      department: '华东售后',
      job: '售后工程师',
      device: 'C200-B',
      language: 'zh',
      result: 'READY',
      reason: '岗位与设备范围匹配，中文阅读件已审核通过',
      source: '部门：华东售后',
      previous: 'V2',
      target: 'V3 (zh)',
      delivery: 'DELIVERED',
      notice: 'SENT',
      access: 'ACTIVE',
      deliveredAt: '2026-12-26T08:10:00Z',
      dueAt: '2026-12-28T08:10:00Z',
      openedAt: '2026-12-26T08:20:00Z',
      signedAt: '2026-12-26T08:25:00Z',
      downloadedAt: null,
      canRemind: false,
      canSupplement: false,
      canRecall: true,
    },
    {
      id: 1008,
      obligationMetrics: ['original', 'current', 'held'],
      memberId: 18,
      employeeNo: 'E008',
      name: '佐藤',
      department: '日本售后',
      job: '售后工程师',
      device: 'C200-B',
      language: 'ja',
      result: 'HELD',
      reason: '日文译本尚未通过校对，暂缓发放',
      source: '部门：日本售后',
      previous: 'V2 (已到期)',
      target: null,
      delivery: 'HELD',
      notice: 'NONE',
      access: 'NONE',
      deliveredAt: null,
      dueAt: null,
      openedAt: null,
      signedAt: null,
      downloadedAt: null,
      translationId: 9,
      canRemind: false,
      canSupplement: false,
      canRecall: false,
    },
  ],
  events: [],
};

describe('BatchDetailView B-031 统计口径与逐人筛选 (BT-06 / BT-26)', () => {
  afterEach(() => {
    resetAuthForTest();
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('Q10 从草稿恢复后台预览，完成后读取同一份快照且没有重复提交', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/distribution/batches/:id/preview', component: BatchDetailView },
        { path: '/distribution/reports', component: { template: '<div />' } },
        { path: '/distribution/batches/:id/edit', component: { template: '<div />' } },
      ],
    });
    await router.push('/distribution/batches/31/preview');
    let ready = false;
    let writes = 0;
    let checks = 0;
    const job = { id: 877, batchId: 31, status: 'RUNNING' };
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        if (init?.method === 'POST') writes++;
        if (url.endsWith('/preview-jobs/877')) {
          checks++;
          ready = true;
          job.status = 'READY';
          return Response.json(job);
        }
        if (url.includes('/api/batches/31'))
          return Response.json({
            ...SAMPLE_B031,
            status: 'DRAFT',
            canManage: true,
            previewJob: job,
            canSubmit: ready,
            previewId: ready ? 77 : null,
            rows: ready ? SAMPLE_B031.rows : [],
          });
        return Response.json([]);
      }),
    );
    const w = mount(BatchDetailView, { global: { plugins: [router] } });
    try {
      await flushPromises();
      expect(w.text()).toContain('预览任务 #877');
      expect(w.text()).not.toContain('林岚');
      await vi.advanceTimersByTimeAsync(3000);
      expect(w.text()).toContain('林岚');
      expect({ checks, writes }).toEqual({ checks: 1, writes: 0 });
    } finally {
      w.unmount();
    }
  });

  it('Q10 进度未变只读令牌，变更才刷新，权限失效清除名单并停止请求', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval', 'setTimeout', 'clearTimeout'] });
    let token = 'first';
    let allowed = true;
    let reads = 0;
    let polls = 0;
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/distribution/batches/:id', component: BatchDetailView },
        { path: '/distribution/reports', component: { template: '<div />' } },
      ],
    });
    await router.push('/distribution/batches/31');
    const request = vi.fn(async (url: string) => {
      if (url.endsWith('/progress')) {
        polls++;
        return allowed
          ? Response.json({ id: 31, token, status: 'RUNNING' })
          : Response.json({ code: 'FORBIDDEN', message: '权限失效' }, { status: 403 });
      }
      if (url.includes('/api/batches/31')) {
        reads++;
        return Response.json({ ...SAMPLE_B031, status: 'RUNNING', progressToken: token });
      }
      return Response.json([]);
    });
    vi.stubGlobal('fetch', request);
    const w = mount(BatchDetailView, { global: { plugins: [router] } });
    try {
      await flushPromises();
      expect(w.text()).toContain('林岚');
      await vi.advanceTimersByTimeAsync(5000);
      expect({ reads, polls }).toEqual({ reads: 1, polls: 1 });
      token = 'next';
      await vi.advanceTimersByTimeAsync(5000);
      expect({ reads, polls }).toEqual({ reads: 2, polls: 2 });
      allowed = false;
      await vi.advanceTimersByTimeAsync(10000);
      expect(w.text()).not.toContain('林岚');
      expect({ reads, polls }).toEqual({ reads: 2, polls: 3 });
    } finally {
      w.unmount();
    }
  });

  it('直接渲染服务端 B-031 指标（77.8% / 71.4% / 55.6%）并支持按缺译暂缓筛选人员', async () => {
    setSessionUserForTest({
      id: 2,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      employeeNo: 'owner',
      name: '资料负责人',
      department: '技术资料部',
      roles: ['OWNER', 'DISTRIBUTOR'],
      permissions: ['assets', 'author', 'distribute', 'track'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-b031',
    });

    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string) => {
        if (input.includes('/api/batches/31')) {
          return Promise.resolve(
            new Response(JSON.stringify(SAMPLE_B031), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        return Promise.resolve(
          new Response(
            JSON.stringify({
              departments: [],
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
      }),
    );

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/distribution/batches', component: { template: '<div />' } },
        { path: '/distribution/batches/:id', component: BatchDetailView },
        { path: '/distribution/reports', component: { template: '<div />' } },
        { path: '/approvals/:id', component: { template: '<div />' } },
        { path: '/translations', component: { template: '<div />' } },
      ],
    });
    await router.push('/distribution/batches/31');
    await router.isReady();

    const wrapper = mount(BatchDetailView, { global: { plugins: [router] } });

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('B-031');
      expect(wrapper.text()).toContain('77.8%');
      expect(wrapper.text()).toContain('71.4%');
      expect(wrapper.text()).toContain('55.6%');
      expect(wrapper.text()).toContain('林岚');
      expect(wrapper.text()).toContain('佐藤');
    });

    // 切换到“缺译暂缓”筛选，只展示佐藤，隐藏林岚
    const heldTab = wrapper.findAll('.filter-chip').find((b) => b.text().includes('缺译暂缓'));
    expect(heldTab).toBeDefined();
    await heldTab!.trigger('click');
    expect(wrapper.text()).toContain('佐藤');
    expect(wrapper.text()).not.toContain('林岚');
  });

  it('B10 当 canDisable=false 时禁用 BAD_FILE，并在撤回预览展示待执行、文件、关联批次与本地副本处置提示', async () => {
    setSessionUserForTest({
      id: 2,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      employeeNo: 'dist',
      name: '分发专员',
      department: '技术资料部',
      roles: ['DISTRIBUTOR'],
      permissions: ['distribute', 'track'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-recall',
    });

    const detailWithPerms: BatchDetail = {
      ...SAMPLE_B031,
      canManage: true,
      canDisable: false,
      canRemind: true,
    };

    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string) => {
        if (input.includes('/recall-preview')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                id: 'rp-99',
                count: 3,
                pending: 1,
                opened: 2,
                downloaded: 1,
                signed: 1,
                retained: 0,
                files: ['manual-v3-en.pdf'],
                batches: ['B-031', 'B-032'],
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/batches/31')) {
          return Promise.resolve(
            new Response(JSON.stringify(detailWithPerms), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        return Promise.resolve(
          new Response(
            JSON.stringify({
              departments: [],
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
      }),
    );

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/distribution/batches', component: { template: '<div />' } },
        { path: '/distribution/batches/:id', component: BatchDetailView },
        { path: '/distribution/reports', component: { template: '<div />' } },
        { path: '/approvals/:id', component: { template: '<div />' } },
        { path: '/translations', component: { template: '<div />' } },
      ],
    });
    await router.push('/distribution/batches/31');
    await router.isReady();

    const wrapper = mount(BatchDetailView, {
      global: {
        plugins: [router],
        stubs: { Teleport: true },
      },
    });

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('林岚');
    });

    // 勾选林岚并打开定向撤回抽屉
    await wrapper.find('input[aria-label="选择 林岚"]').setValue(true);
    const recallBtn = wrapper.findAll('button').find((b) => b.text().includes('定向撤回'));
    expect(recallBtn).toBeDefined();
    await recallBtn!.trigger('click');

    // canDisable=false 时 BAD_FILE 不可选
    const badFileRadio = wrapper.find('input[value="BAD_FILE"]');
    expect(badFileRadio.attributes('disabled')).toBeDefined();

    // 点击预览撤回影响
    const previewBtn = wrapper.findAll('button').find((b) => b.text().includes('预览撤回影响'));
    await previewBtn!.trigger('click');

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('manual-v3-en.pdf');
      expect(wrapper.text()).toContain('B-032');
      expect(wrapper.text()).toContain('本地副本处置提示');
      expect(wrapper.text()).toContain('未发 / 待执行');
    });
    wrapper.unmount();
  });

  it('草稿态仅展示预览 6 项指标与换版影响/阻塞高亮，不显示无意义的 0% 进度或冗余标签', async () => {
    setSessionUserForTest({
      id: 2,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      employeeNo: 'owner',
      name: '资料负责人',
      department: '技术资料部',
      roles: ['OWNER', 'DISTRIBUTOR'],
      permissions: ['distribute', 'track'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-draft',
    });

    const draftDetail: BatchDetail & { canViewApproval?: boolean } = {
      ...SAMPLE_B031,
      status: 'DRAFT',
      canManage: true,
      canDisable: false,
      canRemind: false,
      canSubmit: false,
      canViewApproval: false,
      approvalId: null,
      blockers: ['存在 1 名语言缺失人员尚未核查'],
      stats: {
        ...SAMPLE_B031.stats,
        delivered: 0,
        signed: 0,
        opened: 0,
        toRemind: 0,
        blocked: 1,
        readyReplacing: 1,
        coverage: 0,
        signRate: null,
        completion: 0,
      },
      rows: [
        ...SAMPLE_B031.rows,
        {
          id: 1009,
          obligationMetrics: ['blocked'],
          memberId: 19,
          employeeNo: 'E009',
          name: '李四',
          department: '海外售后',
          job: '售后工程师',
          device: 'C200-B',
          language: null,
          result: 'BLOCK',
          reason: '成员未登记工作语言，无法匹配阅读件',
          source: '部门：海外售后',
          previous: null,
          target: null,
          delivery: 'NONE',
          notice: 'NONE',
          access: 'NONE',
          deliveredAt: null,
          dueAt: null,
          openedAt: null,
          signedAt: null,
          downloadedAt: null,
          canRemind: false,
          canSupplement: false,
          canRecall: false,
        },
      ],
    };

    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string) => {
        if (input.includes('/api/batches/31')) {
          return Promise.resolve(
            new Response(JSON.stringify(draftDetail), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        return Promise.resolve(
          new Response(
            JSON.stringify({
              departments: [],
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
      }),
    );

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/distribution/batches', component: { template: '<div />' } },
        { path: '/distribution/batches/:id', component: BatchDetailView },
        { path: '/distribution/batches/:id/edit', component: { template: '<div />' } },
        { path: '/distribution/reports', component: { template: '<div />' } },
        { path: '/approvals/:id', component: { template: '<div />' } },
        { path: '/translations', component: { template: '<div />' } },
      ],
    });
    await router.push('/distribution/batches/31');
    await router.isReady();

    const wrapper = mount(BatchDetailView, {
      global: { plugins: [router], stubs: { Teleport: true } },
    });

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('候选 / 应发');
      expect(wrapper.text()).toContain('12 / 9');
      expect(wrapper.text()).toContain('含换版替换 1');
      expect(wrapper.text()).toContain('阻塞待核查');
      expect(wrapper.text()).toContain('存在 1 条阻塞待核查项');
    });

    // 草稿态不应展示无意义的执行进度和冗余说明
    expect(wrapper.text()).not.toContain('发放覆盖率');
    expect(wrapper.text()).not.toContain('已发签收率');
    expect(wrapper.text()).not.toContain('分子/分母');
    expect(wrapper.text()).not.toContain('数据来自服务端快照');

    // 点击“仅看阻塞项”过滤到李四
    const onlyBlockBtn = wrapper.findAll('button').find((b) => b.text().includes('仅看阻塞项'));
    await onlyBlockBtn!.trigger('click');
    expect(wrapper.text()).toContain('李四');
    expect(wrapper.text()).not.toContain('林岚');

    await wrapper
      .findAll('button')
      .find((b) => b.text() === '作废草稿')!
      .trigger('click');
    expect(useConfirmDialogState().options.requireReason).toBe(true);
    resolveConfirm({ confirmed: true, reason: '撤销错误计划' });
    await vi.waitFor(() => {
      const call = vi
        .mocked(fetch)
        .mock.calls.find(([path]) => String(path).endsWith('/batches/31/discard'));
      expect(JSON.parse(String(call?.[1]?.body))).toEqual({ version: 2, reason: '撤销错误计划' });
    });

    wrapper.unmount();
  });

  it('严格按 canManage 与 canViewApproval 控制管理与审批入口，查看/催办人不显示管理操作', async () => {
    setSessionUserForTest({
      id: 9,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      employeeNo: 'sup',
      name: '区域主管',
      department: '华东售后',
      roles: ['SUPERVISOR', 'APPROVER'],
      permissions: ['track', 'approve'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-sup',
    });

    const scopedDetail: BatchDetail & { canViewApproval?: boolean } = {
      ...SAMPLE_B031,
      status: 'PARTIAL',
      canManage: false,
      canDisable: false,
      canRemind: true,
      canViewApproval: false,
      approvalId: 101,
    };

    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string) => {
        if (input.includes('/api/batches/31')) {
          return Promise.resolve(
            new Response(JSON.stringify(scopedDetail), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        return Promise.resolve(
          new Response(
            JSON.stringify({
              departments: [],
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
      }),
    );

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/distribution/batches', component: { template: '<div />' } },
        { path: '/distribution/batches/:id', component: BatchDetailView },
        { path: '/distribution/reports', component: { template: '<div />' } },
        { path: '/approvals/:id', component: { template: '<div />' } },
      ],
    });
    await router.push('/distribution/batches/31');
    await router.isReady();

    const wrapper = mount(BatchDetailView, {
      global: { plugins: [router], stubs: { Teleport: true } },
    });

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('催签 (2)');
    });

    // canManage=false：即使角色带 approve，也不显示任何管理/结案/撤回按钮
    expect(wrapper.text()).not.toContain('编辑规则');
    expect(wrapper.text()).not.toContain('正常结案');
    expect(wrapper.text()).not.toContain('定向撤回');
    // canViewApproval=false：即使存在 approvalId 也不显示审批单入口
    expect(wrapper.text()).not.toContain('审批单');

    wrapper.unmount();
  });

  function buildLargeRows(count: number, status: 'DRAFT' | 'PARTIAL' = 'PARTIAL'): BatchRow[] {
    return Array.from({ length: count }, (_, idx) => {
      const seq = idx + 1;
      const isHeld = seq % 10 === 0;
      const isDelivered = status !== 'DRAFT' && !isHeld;
      const canRemind = isDelivered && seq % 2 === 1;
      return {
        id: 2000 + seq,
        obligationMetrics: isHeld ? ['held'] : ['ready'],
        memberId: 5000 + seq,
        employeeNo: `E${String(seq).padStart(4, '0')}`,
        name: `成员${seq}`,
        department: seq % 2 === 0 ? '日本售后' : '华东售后',
        job: '售后工程师',
        device: 'C200-B',
        language: isHeld ? 'ja' : 'zh',
        result: isHeld ? 'HELD' : 'READY',
        reason: isHeld ? '日文译本待校对' : '岗位与设备范围匹配',
        source: '部门：华东售后',
        previous: 'V2',
        target: isHeld ? null : 'V3 (zh)',
        delivery: isDelivered ? 'DELIVERED' : isHeld ? 'HELD' : 'NONE',
        notice: isDelivered ? 'SENT' : 'NONE',
        access: isDelivered ? 'ACTIVE' : 'NONE',
        deliveredAt: isDelivered ? '2026-12-26T08:10:00Z' : null,
        dueAt: isDelivered ? '2026-12-28T08:10:00Z' : null,
        openedAt: null,
        signedAt: null,
        downloadedAt: null,
        canRemind,
        canSupplement: false,
        canRecall: isDelivered,
      };
    });
  }

  it('千人名单默认每页 20 条仅渲染当页，切换筛选回首页，刷新保持合法页码 (B05 / Q10)', async () => {
    setSessionUserForTest({
      id: 2,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      employeeNo: 'owner',
      name: '资料负责人',
      department: '技术资料部',
      roles: ['OWNER', 'DISTRIBUTOR'],
      permissions: ['assets', 'author', 'distribute', 'track'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-q10',
    });

    const rows1000 = buildLargeRows(1000, 'DRAFT');
    const rows25 = buildLargeRows(25, 'DRAFT');
    let fetchCount = 0;

    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string) => {
        if (input.includes('/api/batches/31')) {
          fetchCount += 1;
          const activeRows = fetchCount >= 3 ? rows25 : rows1000;
          const payload: BatchDetail = {
            ...SAMPLE_B031,
            status: 'DRAFT',
            canManage: true,
            canSubmit: true,
            stats: {
              ...SAMPLE_B031.stats,
              candidates: activeRows.length,
              original: activeRows.length,
              current: activeRows.length,
              ready: activeRows.filter((r) => r.result === 'READY').length,
              held: activeRows.filter((r) => r.result === 'HELD').length,
              kept: 0,
              excluded: 0,
              blocked: 0,
            },
            rows: activeRows,
          };
          return Promise.resolve(
            new Response(JSON.stringify(payload), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        return Promise.resolve(
          new Response(
            JSON.stringify({
              departments: [],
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
      }),
    );

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/distribution/batches', component: { template: '<div />' } },
        { path: '/distribution/batches/:id', component: BatchDetailView },
        { path: '/distribution/batches/:id/edit', component: { template: '<div />' } },
        { path: '/distribution/reports', component: { template: '<div />' } },
      ],
    });
    await router.push('/distribution/batches/31');
    await router.isReady();

    const wrapper = mount(BatchDetailView, {
      global: { plugins: [router], stubs: { Teleport: true } },
    });

    // 1) 1000 条名单默认每页 20 条，仅渲染当页 20 行
    await vi.waitFor(() => {
      expect(wrapper.findAll('tbody tr').length).toBe(20);
      expect(wrapper.text()).toContain('共 1000 条 · 第 1 / 50 页');
      expect(wrapper.text()).toContain('成员1');
      expect(wrapper.text()).toContain('成员20');
      expect(wrapper.text()).not.toContain('成员21');
    });

    // 2) 翻页到第 2、第 3 页
    const nextBtn = () => wrapper.find('button[aria-label="下一页"]');
    await nextBtn().trigger('click');
    expect(wrapper.findAll('tbody tr').length).toBe(20);
    expect(wrapper.text()).toContain('第 2 / 50 页');
    expect(wrapper.text()).toContain('成员21');
    expect(wrapper.text()).not.toContain('成员1');

    await nextBtn().trigger('click');
    expect(wrapper.text()).toContain('第 3 / 50 页');
    expect(wrapper.text()).toContain('成员41');

    // 3) 刷新且总页数足够时，保持在第 3 页
    const refreshBtn = wrapper.findAll('button').find((b) => b.text().trim() === '刷新')!;
    await refreshBtn.trigger('click');
    await vi.waitFor(() => {
      expect(fetchCount).toBe(2);
    });
    expect(wrapper.text()).toContain('第 3 / 50 页');
    expect(wrapper.text()).toContain('成员41');

    // 4) 刷新后数据缩减到 25 条（2 页），页码自动夹紧到合法尾页第 2 页
    await refreshBtn.trigger('click');
    await vi.waitFor(() => {
      expect(fetchCount).toBe(3);
      expect(wrapper.text()).toContain('共 25 条 · 第 2 / 2 页');
    });
    expect(wrapper.findAll('tbody tr').length).toBe(5);
    expect(wrapper.text()).toContain('成员21');

    // 5) 切换筛选自动回首页
    const heldTab = wrapper.findAll('.filter-chip').find((b) => b.text().includes('缺译暂缓'))!;
    await heldTab.trigger('click');
    expect(wrapper.text()).toContain('共 2 条 · 第 1 / 1 页');
    expect(wrapper.findAll('tbody tr').length).toBe(2);

    wrapper.unmount();
  });

  it('跨页选择清晰区分本页与全部筛选匹配，未选禁止撤回整批且确认框标明影响范围与人数 (Q10)', async () => {
    setSessionUserForTest({
      id: 2,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      employeeNo: 'owner',
      name: '资料负责人',
      department: '技术资料部',
      roles: ['OWNER', 'DISTRIBUTOR'],
      permissions: ['assets', 'author', 'distribute', 'track'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-select',
    });

    const rows45 = buildLargeRows(45, 'PARTIAL');
    const recallableIds = rows45.filter((r) => r.canRecall).map((r) => r.id);
    const remindableIds = rows45.filter((r) => r.canRemind).map((r) => r.id);
    const recallPreviewBodies: Array<{ rowIds: number[]; type: string }> = [];
    const remindBodies: Array<{ rowIds: number[] }> = [];

    const detail45: BatchDetail = {
      ...SAMPLE_B031,
      status: 'PARTIAL',
      canManage: true,
      canDisable: false,
      canRemind: true,
      stats: {
        ...SAMPLE_B031.stats,
        candidates: 45,
        original: 45,
        current: 45,
        ready: recallableIds.length,
        held: 45 - recallableIds.length,
        delivered: recallableIds.length,
        toRemind: remindableIds.length,
      },
      rows: rows45,
    };

    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string, init?: RequestInit) => {
        if (input.includes('/recall-preview')) {
          recallPreviewBodies.push(JSON.parse(String(init?.body ?? '{}')));
          return Promise.resolve(
            new Response(
              JSON.stringify({
                id: 'rp-45',
                count: recallableIds.length,
                pending: 0,
                opened: 0,
                downloaded: 0,
                signed: 0,
                retained: 0,
                files: ['manual-v3-zh.pdf'],
                batches: ['B-031'],
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/remind')) {
          remindBodies.push(JSON.parse(String(init?.body ?? '{}')));
          return Promise.resolve(
            new Response(JSON.stringify({ count: 10, skipped: 0 }), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        if (input.includes('/api/batches/31')) {
          return Promise.resolve(
            new Response(JSON.stringify(detail45), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        return Promise.resolve(
          new Response(
            JSON.stringify({
              departments: [],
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
      }),
    );

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/distribution/batches', component: { template: '<div />' } },
        { path: '/distribution/batches/:id', component: BatchDetailView },
        { path: '/distribution/reports', component: { template: '<div />' } },
      ],
    });
    await router.push('/distribution/batches/31');
    await router.isReady();

    const wrapper = mount(BatchDetailView, {
      global: { plugins: [router], stubs: { Teleport: true } },
    });

    await vi.waitFor(() => {
      expect(wrapper.findAll('tbody tr').length).toBe(20);
      expect(wrapper.text()).toContain('共 45 条 · 第 1 / 3 页');
    });

    // 1) 未勾选任何明细时，高危“定向撤回”按钮必须禁用，禁止隐式处置整批
    const findRecallBtn = () =>
      wrapper.findAll('button').find((b) => b.text().includes('定向撤回'))!;
    expect(findRecallBtn().attributes('disabled')).toBeDefined();

    // 2) 表头复选框仅勾选本页 20 条，明确展示“本页”范围与筛选总数
    const headerCheck = wrapper.find('input[aria-label="全选本页明细"]');
    await headerCheck.setValue(true);
    expect(wrapper.text()).toContain('已勾选本页：20 条明细（20 人），当前筛选共 45 条');
    expect(wrapper.text()).toContain('选中全部筛选匹配（45 条）');

    // 3) 翻到第 2 页：本页未全选，但保留第 1 页已选 20 条并清晰标注“本页 0/20 条”
    await wrapper.find('button[aria-label="下一页"]').trigger('click');
    expect(
      (wrapper.find('input[aria-label="全选本页明细"]').element as HTMLInputElement).checked,
    ).toBe(false);
    expect(wrapper.text()).toContain('已勾选 20 条明细（20 人；本页 0/20 条，当前筛选共 45 条）');

    // 4) 在仅选本页（第 1 页 20 条）状态下点催签：确认框明确展示范围与实际命中人数/条数
    const confirmState = useConfirmDialogState();
    const remindBtn = wrapper.findAll('button').find((b) => b.text().includes('催签已选'))!;
    await remindBtn.trigger('click');
    expect(confirmState.open).toBe(true);
    expect(confirmState.options.scopeSummary).toContain('已勾选的 20 条明细');
    expect(confirmState.options.scopeSummary).toContain('10 条明细（涉及 10 人）');
    expect(confirmState.options.affectedCount).toBe(10);
    resolveConfirm({ confirmed: false, reason: '' });

    // 5) 点击“选中全部筛选匹配（45 条）”：跨 3 页全选并明确标注“全部筛选匹配”与跨页数
    const selectAllBtn = wrapper
      .findAll('button')
      .find((b) => b.text().includes('选中全部筛选匹配（45 条）'))!;
    await selectAllBtn.trigger('click');
    expect(wrapper.text()).toContain('已勾选全部筛选匹配：共 45 条明细（45 人，跨越 3 页）');
    expect(findRecallBtn().attributes('disabled')).toBeUndefined();
    expect(findRecallBtn().text()).toContain(`定向撤回 (${recallableIds.length})`);

    // 6) 发起定向撤回预览：抽屉明确展示跨页范围与人数，且提交的是跨 3 页全部可撤回 ID
    await findRecallBtn().trigger('click');
    expect(wrapper.text()).toContain('已勾选的全部筛选匹配（45 条明细，跨越 3 页）');
    expect(wrapper.text()).toContain(
      `可撤回 ${recallableIds.length} 条明细（涉及 ${recallableIds.length} 人）`,
    );

    const previewRecallBtn = wrapper
      .findAll('button')
      .find((b) => b.text().includes('预览撤回影响'))!;
    await previewRecallBtn.trigger('click');
    await vi.waitFor(() => {
      expect(recallPreviewBodies.length).toBe(1);
    });
    expect(recallPreviewBodies[0]!.rowIds).toEqual(recallableIds);
    expect(remindBodies.length).toBe(0);

    wrapper.unmount();
  });

  it('B08-04/BT-26 筛选变更先确认清空勾选，按筛选跨页催签、重试及导出均只处理命中的明细', async () => {
    const reads: URLSearchParams[] = [];
    const writes: { path: string; body: unknown }[] = [];
    const rows = buildLargeRows(47).map((row, index): BatchRow => ({
      ...row,
      regionId: index === 0 ? 2 : 1,
      source: index % 2 === 0 ? '通过部门命中' : '单独指定',
      obligationMetrics: ['delivered', 'noticeFailed'],
      personMetrics: ['delivered', 'noticeFailed'],
      canRetry: true,
      canRemind: index !== 2,
      remindSkip: index === 2 ? 'RECENT' : null,
      delivery: 'DELIVERED',
      notice: 'FAILED',
    }));
    const expected = rows.filter((row) => row.regionId === 1 && row.source === '通过部门命中');
    const batch: BatchDetail = {
      ...SAMPLE_B031,
      rows,
      canManage: true,
      canRemind: true,
      filterOptions: {
        departments: [],
        regions: [
          { id: 1, name: '欧洲' },
          { id: 2, name: '日本' },
        ],
        jobs: [],
        devices: [],
        languages: [],
      },
      stats: { ...SAMPLE_B031.stats, noticeFailed: 47 },
      personStats: { ...SAMPLE_B031.stats, noticeFailed: 42 },
      batchTotals: {
        stats: { ...SAMPLE_B031.stats, current: 47 },
        personStats: SAMPLE_B031.stats,
        openIssues: 4,
      },
    };
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        if (init?.method === 'POST') {
          writes.push({ path: url, body: JSON.parse(String(init.body)) });
          return Response.json({ id: 88, count: 1, skipped: 0 });
        }
        if (url.endsWith('/exports')) return Response.json([]);
        if (url === '/api/exports/88')
          return Response.json({
            id: 88,
            selection: writes.at(-1)?.body,
            code: batch.code,
            fields: ['工号'],
            people: expected.length,
            rowCount: expected.length,
          });
        const params = new URL(url, 'http://localhost').searchParams;
        reads.push(params);
        return Response.json({
          ...batch,
          rows: params.get('regionId') === '1' ? rows.filter((row) => row.regionId === 1) : rows,
        });
      }),
    );
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/distribution/batches/:id', component: BatchDetailView },
        { path: '/distribution/reports', component: { template: '<div />' } },
      ],
    });
    await router.push('/distribution/batches/31');
    const wrapper = mount(BatchDetailView, {
      global: { plugins: [router], stubs: { Teleport: true } },
    });
    const click = (text: string) =>
      wrapper
        .findAll('button')
        .find((b) => b.text().startsWith(text))!
        .trigger('click');
    const confirm = useConfirmDialogState();
    try {
      await flushPromises();
      await wrapper.get('[aria-label="全选本页明细"]').setValue(true);
      const region = wrapper.get('select[aria-label="按地区筛选"]');
      await region.setValue('1');
      expect(confirm.options.title).toContain('清空勾选');
      resolveConfirm({ confirmed: false, reason: '' });
      await flushPromises();
      expect(reads).toHaveLength(1);
      expect(wrapper.get('.selection-bar').text()).toContain('20 条明细');
      await region.setValue('1');
      resolveConfirm({ confirmed: true, reason: '' });
      await flushPromises();
      expect(reads.at(-1)?.get('regionId')).toBe('1');
      expect(wrapper.find('.selection-bar').exists()).toBe(false);
      await click('按人数');
      expect(wrapper.text()).toContain('通知失败 (42)');
      await click('通知失败 (42)');
      await wrapper.get('[aria-label="搜索明细"]').setValue(' 通过部门 ');
      expect(wrapper.text()).toContain('共 23 条 · 第 1 / 2 页');
      await click('催签 (22)');
      expect(confirm.options.scopeSummary).toContain('当前筛选全部 23 条明细');
      expect(confirm.options.impactNote).toContain('24 小时内已提醒 1 项');
      resolveConfirm({ confirmed: true, reason: '' });
      await flushPromises();
      expect(writes[0]).toEqual({
        path: '/api/batches/31/remind',
        body: { rowIds: expected.filter((r) => r.canRemind).map((r) => r.id) },
      });
      await click('重试通知 (23)');
      resolveConfirm({ confirmed: true, reason: '' });
      await flushPromises();
      expect(writes[1]).toEqual({
        path: '/api/batches/31/retry',
        body: { type: 'NOTICE', rowIds: expected.map((r) => r.id) },
      });
      expect(reads.at(-1)?.get('regionId')).toBe('1');
      await click('正常结案');
      expect(confirm.options.scopeSummary).toContain('整批应发 47 项');
      expect(confirm.options.scopeSummary).toContain('未结工单 4 条');
      resolveConfirm({ confirmed: false, reason: '' });
      await click('按当前筛选导出 CSV');
      await flushPromises();
      expect(writes[2]).toEqual({
        path: '/api/batches/31/exports',
        body: {
          previewId: 'prev-31',
          filters: { regionId: 1, unit: 'people' },
          metric: 'noticeFailed',
          keyword: '通过部门',
        },
      });
    } finally {
      resolveConfirm({ confirmed: false, reason: '' });
      wrapper.unmount();
    }
  });

  it('B08/BT-19 仅为筛选命中的暂缓项提交补发，审批候选人也限于这些明细', async () => {
    const rows = buildLargeRows(30).map((row) => ({
      ...row,
      canSupplement: row.delivery === 'HELD',
    }));
    const second = rows[19]!;
    const payloads: unknown[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (_url: string, init?: RequestInit) => {
        if (init?.method === 'POST') {
          payloads.push(JSON.parse(String(init.body)));
          return Response.json({ id: 42 });
        }
        return Response.json({
          ...SAMPLE_B031,
          canManage: true,
          rows,
          supplementApprovers: [
            {
              id: 71,
              name: '无范围',
              employeeNo: 'T01',
              department: '资料部',
              rowIds: [rows[9]!.id],
            },
            {
              id: 72,
              name: '合格审批人',
              employeeNo: 'T02',
              department: '资料部',
              rowIds: [second.id],
            },
          ],
        });
      }),
    );
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/distribution/batches/:id', component: BatchDetailView },
        { path: '/distribution/reports', component: { template: '<div />' } },
      ],
    });
    await router.push('/distribution/batches/31');
    const wrapper = mount(BatchDetailView, {
      global: { plugins: [router], stubs: { Teleport: true } },
    });
    try {
      await flushPromises();
      await wrapper.get('[aria-label="搜索明细"]').setValue(second.employeeNo);
      await wrapper
        .findAll('button')
        .find((b) => b.text() === '缺译补发 (1)')!
        .trigger('click');
      expect(wrapper.get('#sup-rev').text()).toContain('合格审批人');
      expect(wrapper.get('#sup-rev').text()).not.toContain('无范围');
      await wrapper
        .findAll('button')
        .find((b) => b.text().startsWith('提交补发审批'))!
        .trigger('click');
      await flushPromises();
      expect(payloads).toEqual([{ reviewerId: 72, rowIds: [second.id] }]);
    } finally {
      wrapper.unmount();
    }
  });
});
