import { mount } from '@vue/test-utils';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { resetAuthForTest, setSessionUserForTest } from '@/stores/auth';
import { clearGlobalOptions } from '@/stores/options';
import type { BatchDetail, BatchItem } from '@/types/domain';
import ReportsView from '@/views/distribution/ReportsView.vue';

const MOCK_OPTIONS = {
  departments: [
    { id: 10, code: 'EAST', name: '华东售后', active: true },
    { id: 20, code: 'JP', name: '日本售后', active: true },
  ],
  jobs: [{ id: 7, code: 'ENGINEER', name: '售后工程师', active: true }],
  regions: [{ id: 8, code: 'JP', name: '日本', active: true }],
  languages: [
    { id: 1, code: 'zh', name: '简体中文', active: true },
    { id: 2, code: 'ja', name: '日语', active: true },
  ],
  devices: [{ id: 2, code: 'C200-B', name: 'C200 B型', active: true }],
  categories: [],
  roles: [],
  people: [],
};

const MOCK_BATCH_SUMMARY: BatchItem = {
  id: 31,
  code: 'B-031',
  title: '调试手册换版',
  policyId: 1,
  revisionId: 3,
  assetId: 17,
  assetTitle: '工业相机调试手册',
  revisionNo: 3,
  deviceIds: [2],
  departmentIds: [10, 20],
  includeChildren: true,
  memberIds: [],
  excludeIds: [],
  jobIds: [],
  regionIds: [],
  required: true,
  allowDownload: false,
  partial: true,
  hours: 48,
  startsAt: null,
  endsAt: null,
  responsibleId: 2,
  creatorId: 2,
  creator: '负责人',
  status: 'PARTIAL',
  followup: 'OPEN',
  createdAt: '2026-12-26T08:00:00Z',
  updatedAt: '2026-12-26T09:00:00Z',
  version: 2,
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
    overdue: 1,
    recalled: 0,
    toRemind: 2,
    coverage: 77.8,
    signRate: 71.4,
    completion: 55.6,
    requiredSent: 7,
    requiredCurrent: 9,
    active: 7,
    pending: 0,
    unsigned: 2,
    expired: 0,
    replaced: 0,
    noticeFailed: 1,
  },
};

function makeDetail(overrides?: Partial<BatchDetail>): BatchDetail {
  return {
    ...MOCK_BATCH_SUMMARY,
    previewId: 'p-31',
    canSubmit: false,
    canManage: true,
    canDisable: true,
    canRemind: true,
    scoped: false,
    closedAt: null,
    closeReason: null,
    postCloseRecalls: 0,
    openIssues: 1,
    blockers: [],
    events: [],
    personStats: {
      ...MOCK_BATCH_SUMMARY.stats,
      original: 8,
      current: 8,
      delivered: 6,
      signed: 4,
      requiredSent: 6,
      requiredCurrent: 8,
      coverage: 75.0,
      signRate: 66.7,
      completion: 50.0,
    },
    rows: [
      {
        id: 1,
        memberId: 11,
        employeeNo: 'E001',
        name: '林岚',
        department: '华东售后',
        departmentId: 10,
        job: '售后工程师',
        device: 'C200-B',
        deviceId: 2,
        language: 'zh',
        result: 'READY',
        reason: '匹配成功',
        source: '部门：华东售后',
        previous: 'V2',
        target: 'V3 (zh)',
        delivery: 'DELIVERED',
        notice: 'FAILED',
        access: 'ACTIVE',
        deliveredAt: '2026-12-26T08:10:00Z',
        dueAt: '2026-12-28T08:10:00Z',
        openedAt: '2026-12-26T08:20:00Z',
        signedAt: null,
        downloadedAt: null,
        canRemind: true,
        canSupplement: false,
        canRecall: true,
      },
    ],
    ...overrides,
  };
}

describe('ReportsView B12 对账报表与下钻导出 (BT-26 / BT-34)', () => {
  afterEach(() => {
    resetAuthForTest();
    clearGlobalOptions();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('默认以义务口径请求服务端，筛选变更后同步请求参数与导出凭据，分母为 0 显示不适用', async () => {
    setSessionUserForTest({
      id: 2,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      employeeNo: 'owner',
      name: '负责人',
      department: '技术资料部',
      roles: ['OWNER', 'DISTRIBUTOR'],
      permissions: ['distribute', 'track'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-rpt',
    });

    const requestedUrls: string[] = [];
    const exports: unknown[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string, init?: RequestInit) => {
        function ok(data: unknown) {
          return Promise.resolve(
            new Response(JSON.stringify(data), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        if (input === '/api/batches/31/exports') {
          if (init?.method === 'POST') {
            exports.push(JSON.parse(String(init.body)));
            return ok({ id: 112 });
          }
          return ok([]);
        }
        if (input === '/api/exports/112')
          return ok({
            id: 112,
            code: 'B-031',
            batchId: 31,
            rowCount: 2,
            people: 1,
            fields: ['批次号', '工号', '阅读件 SHA-256'],
            createdAt: '2026-12-26T09:00:00Z',
            expiresAt: '2026-12-26T09:15:00Z',
            selection: exports[0],
            scope: '管辖范围内',
          });
        requestedUrls.push(input);
        if (input.includes('/api/options')) {
          return Promise.resolve(
            new Response(JSON.stringify(MOCK_OPTIONS), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        if (input.match(/\/api\/batches(\?|$)/)) {
          return Promise.resolve(
            new Response(
              JSON.stringify({ items: [MOCK_BATCH_SUMMARY], total: 1, page: 1, size: 100 }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/batches/31')) {
          // 模拟按语种 ja 筛选时已发应签为 0，signRate 返回 null
          if (input.includes('language=ja')) {
            const jaDetail = makeDetail({
              stats: {
                ...MOCK_BATCH_SUMMARY.stats,
                delivered: 0,
                signed: 0,
                requiredSent: 0,
                requiredCurrent: 2,
                current: 2,
                coverage: 0,
                signRate: null,
                completion: 0,
              },
              personStats: {
                ...MOCK_BATCH_SUMMARY.stats,
                delivered: 0,
                signed: 0,
                requiredSent: 0,
                requiredCurrent: 2,
                current: 2,
                coverage: 0,
                signRate: null,
                completion: 0,
              },
            });
            return Promise.resolve(
              new Response(JSON.stringify(jaDetail), {
                status: 200,
                headers: { 'content-type': 'application/json' },
              }),
            );
          }
          return Promise.resolve(
            new Response(JSON.stringify(makeDetail()), {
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
        { path: '/distribution/reports', component: ReportsView },
        { path: '/distribution/batches', component: { template: '<div />' } },
        { path: '/distribution/batches/:id', component: { template: '<div />' } },
      ],
    });
    await router.push('/distribution/reports');
    await router.isReady();

    const wrapper = mount(ReportsView, {
      global: { plugins: [router], stubs: { Teleport: true } },
    });

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('77.8%');
      expect(wrapper.text()).toContain('71.4%');
      expect(wrapper.text()).toContain('55.6%');
      expect(wrapper.text()).toContain('已发应签');
      expect(wrapper.text()).toContain('通知失败');
    });

    expect(requestedUrls.some((u) => u.includes('/api/batches/31?unit=obligations'))).toBe(true);

    // 切换部门、设备、语种与去重人数口径
    await wrapper.find('select[aria-label="按部门筛选"]').setValue('20');
    await wrapper.find('select[aria-label="按设备筛选"]').setValue('2');
    await wrapper.find('select[aria-label="按语种筛选"]').setValue('ja');
    const peopleBtn = wrapper.findAll('.unit-btn').find((b) => b.text().includes('按去重人数'));
    await peopleBtn!.trigger('click');

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('不适用');
    });

    await wrapper.find('.export-trigger').trigger('click');
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('1 人 · 2 条明细');
      expect(wrapper.text()).toContain('阅读件 SHA-256');
      expect(wrapper.text()).toContain('管辖范围内');
      expect(wrapper.text()).toContain('清单 #112');
    });
    expect(exports).toEqual([
      expect.objectContaining({
        previewId: 'p-31',
        filters: { departmentId: 20, deviceId: 2, language: 'ja', unit: 'people' },
      }),
    ]);
    wrapper.unmount();
  });

  it('BT-26/27 按快照地区、岗位和跟进状态组合，清单保留检索与下钻，清空后回到完整范围', async () => {
    const reads: URLSearchParams[] = [];
    const writes: unknown[] = [];
    const batch = makeDetail();
    batch.filterOptions = {
      departments: MOCK_OPTIONS.departments,
      devices: MOCK_OPTIONS.devices,
      languages: ['zh'],
      jobs: [{ id: 7, name: '原岗位' }],
      regions: [{ id: 8, name: '原地区' }],
    };
    batch.rows[0]!.obligationMetrics = ['noticeFailed'];
    batch.rows[0]!.exceptions = ['DEVICE', 'UNRESOLVED'];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        if (url.includes('/api/options')) return Response.json(MOCK_OPTIONS);
        if (url.endsWith('/exports')) {
          if (init?.method !== 'POST') return Response.json([]);
          writes.push(JSON.parse(String(init.body)));
          return Response.json({ id: 77 });
        }
        if (url === '/api/exports/77')
          return Response.json({
            id: 77,
            code: batch.code,
            people: 1,
            rowCount: 1,
            selection: writes[0],
            fields: ['地区', '签收状态'],
            filterOptions: batch.filterOptions,
            scope: '管辖范围内',
          });
        if (url.startsWith('/api/batches/31')) {
          reads.push(new URL(url, 'http://localhost').searchParams);
          return Response.json(batch);
        }
        return Response.json({ items: [MOCK_BATCH_SUMMARY], total: 1, page: 1, size: 20 });
      }),
    );
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/distribution/reports', component: ReportsView },
        { path: '/distribution/batches/:id', component: { template: '<div />' } },
      ],
    });
    await router.push('/distribution/reports?batchId=31');
    const wrapper = mount(ReportsView, {
      global: { plugins: [router], stubs: { Teleport: true } },
    });
    try {
      await vi.waitFor(() => expect(wrapper.text()).toContain('原地区'));
      for (const [name, value] of [
        ['地区', '8'],
        ['岗位', '7'],
        ['签收状态', 'OPENED_UNSIGNED'],
        ['通知状态', 'FAILED'],
        ['异常类型', 'DEVICE'],
      ] as const) {
        await wrapper.get(`select[aria-label="按${name}筛选"]`).setValue(value);
      }
      await vi.waitFor(() => expect(wrapper.find('tbody tr').exists()).toBe(true));
      expect(Object.fromEntries(reads.at(-1)!)).toEqual({
        regionId: '8',
        jobId: '7',
        receipt: 'OPENED_UNSIGNED',
        notice: 'FAILED',
        exception: 'DEVICE',
        unit: 'obligations',
      });
      await wrapper.get('[aria-label="下钻统计项"]').setValue('NOTICE_FAILED');
      await wrapper.get('[aria-label="搜索明细"]').setValue(' 部门：华东 ');
      await wrapper.get('.export-trigger').trigger('click');
      await vi.waitFor(() => expect(wrapper.text()).toContain('清单 #77'));
      expect(writes).toEqual([
        {
          previewId: 'p-31',
          metric: 'noticeFailed',
          keyword: '部门：华东',
          filters: {
            regionId: 8,
            jobId: 7,
            receipt: 'OPENED_UNSIGNED',
            notice: 'FAILED',
            exception: 'DEVICE',
            unit: 'obligations',
          },
        },
      ]);
      expect(wrapper.get('.export-summary').text()).toContain('地区 原地区');
      expect(wrapper.get('.export-summary').text()).toContain('岗位 原岗位');
      expect(wrapper.get('.export-summary').text()).toContain('异常类型 设备不符');
      await wrapper
        .findAll('button')
        .find((item) => item.text() === '关闭')!
        .trigger('click');
      await wrapper
        .findAll('button')
        .find((item) => item.text() === '清空筛选')!
        .trigger('click');
      await vi.waitFor(() =>
        expect(Object.fromEntries(reads.at(-1)!)).toEqual({ unit: 'obligations' }),
      );
    } finally {
      wrapper.unmount();
    }
  });
});
