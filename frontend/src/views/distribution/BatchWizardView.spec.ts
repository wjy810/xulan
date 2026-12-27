import { mount } from '@vue/test-utils';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter, RouterView } from 'vue-router';
import { resetAuthForTest, setSessionUserForTest } from '@/stores/auth';
import { clearGlobalOptions } from '@/stores/options';
import BatchWizardView from '@/views/distribution/BatchWizardView.vue';

describe('BatchWizardView B04 复制历史批次、策略限制与企业时区排期', () => {
  afterEach(() => {
    resetAuthForTest();
    clearGlobalOptions();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('copyFrom 不继承人员名单、排除名单与日期，锁定策略上限，并按企业时区提交干净 Rules 字段', async () => {
    setSessionUserForTest({
      id: 2,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      tenantTimezone: 'Asia/Tokyo',
      employeeNo: 'dist',
      name: '分发专员',
      department: '技术资料部',
      roles: ['DISTRIBUTOR'],
      permissions: ['distribute', 'track', 'assets'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-wiz',
    });

    const savePayloads: Array<Record<string, unknown>> = [];

    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string, init?: RequestInit) => {
        if (input.includes('/api/options')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                departments: [
                  { id: 10, code: 'EAST', name: '华东售后', active: true },
                  { id: 20, code: 'WEST', name: '华西售后', active: true },
                ],
                jobs: [
                  { id: 1, code: 'FSE', name: '售后工程师', active: true },
                  { id: 2, code: 'QA', name: '质量工程师', active: true },
                ],
                regions: [],
                languages: [{ id: 1, code: 'zh', name: '简体中文', active: true }],
                devices: [{ id: 2, code: 'C200-B', name: 'C200 B型', active: true }],
                categories: [],
                roles: [],
                people: [
                  {
                    id: 2,
                    employeeNo: 'dist',
                    name: '分发专员',
                    department: '技术资料部',
                    roles: ['DISTRIBUTOR'],
                  },
                  {
                    id: 11,
                    employeeNo: 'E001',
                    name: '林岚',
                    department: '华东售后',
                    roles: ['EMPLOYEE'],
                  },
                ],
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/policies')) {
          return Promise.resolve(
            new Response(
              JSON.stringify([
                {
                  id: 5,
                  name: '售后必读策略',
                  version: 2,
                  active: true,
                  required: true,
                  allowDownload: false,
                  partial: false,
                  hours: 48,
                  departmentId: 10,
                  jobId: 1,
                  description: '仅华东售后工程师，必读禁止下载且整批就绪',
                },
              ]),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.match(/\/api\/assets(\?|$)/)) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                items: [
                  {
                    id: 17,
                    code: 'DOC-C200',
                    title: '调试手册',
                    type: 'MANUAL',
                    categoryId: null,
                    category: null,
                    ownerId: 2,
                    owner: '负责人',
                    departmentId: 10,
                    department: '华东售后',
                    level: 'RESTRICTED',
                    tags: [],
                    summary: null,
                    status: 'ACTIVE',
                    version: 1,
                    updatedAt: '2026-12-26T08:00:00Z',
                    revisionNo: 3,
                    revisionStatus: 'APPROVED',
                    devices: ['C200-B'],
                    canEdit: true,
                  },
                ],
                total: 1,
                page: 1,
                size: 100,
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/assets/17')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                id: 17,
                code: 'DOC-C200',
                title: '调试手册',
                type: 'MANUAL',
                categoryId: null,
                category: null,
                ownerId: 2,
                owner: '负责人',
                departmentId: 10,
                department: '华东售后',
                level: 'RESTRICTED',
                tags: [],
                summary: null,
                status: 'ACTIVE',
                version: 1,
                updatedAt: '2026-12-26T08:00:00Z',
                revisionNo: 3,
                revisionStatus: 'APPROVED',
                devices: ['C200-B'],
                canEdit: true,
                canShare: true,
                canSubmit: true,
                canDistribute: true,
                revisions: [
                  {
                    id: 3,
                    assetId: 17,
                    number: 3,
                    status: 'APPROVED',
                    language: 'zh',
                    deviceIds: [2],
                    devices: ['C200-B'],
                    general: false,
                    changeNote: 'V3',
                    parentId: null,
                    startsAt: null,
                    endsAt: null,
                    source: null,
                    reading: null,
                    translations: [],
                    version: 1,
                    createdAt: '2026-12-26T08:00:00Z',
                  },
                ],
                comments: [],
                shares: [],
                events: [],
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/batches/31')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                id: 31,
                code: 'B-031',
                title: '历史批次',
                policyId: 5,
                revisionId: 3,
                assetId: 17,
                assetTitle: '调试手册',
                revisionNo: 3,
                deviceIds: [2],
                departmentIds: [10],
                includeChildren: true,
                memberIds: [11],
                excludeIds: [11],
                jobIds: [1],
                regionIds: [],
                required: true,
                allowDownload: false,
                partial: false,
                hours: 48,
                startsAt: '2026-12-26T08:00:00Z',
                endsAt: '2027-01-26T08:00:00Z',
                responsibleId: 2,
                creatorId: 2,
                creator: '分发专员',
                status: 'DELIVERED',
                followup: 'OPEN',
                approvalId: 101,
                createdAt: '2026-12-26T08:00:00Z',
                updatedAt: '2026-12-26T08:00:00Z',
                version: 5,
                previewId: 99,
                canSubmit: false,
                blockers: [],
                stats: {
                  candidates: 1,
                  original: 1,
                  current: 1,
                  ready: 1,
                  held: 0,
                  kept: 0,
                  excluded: 0,
                  blocked: 0,
                  delivered: 1,
                  failed: 0,
                  cancelled: 0,
                  signed: 1,
                  opened: 0,
                  overdue: 0,
                  recalled: 0,
                  toRemind: 0,
                  coverage: 100,
                  signRate: 100,
                  completion: 100,
                },
                rows: [],
                events: [],
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.match(/\/api\/batches(\?|$)/) && (!init?.method || init.method === 'GET')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                items: [
                  {
                    id: 31,
                    code: 'B-031',
                    title: '历史批次',
                    assetId: 17,
                    assetTitle: '调试手册',
                    status: 'DELIVERED',
                  },
                ],
                total: 1,
                page: 1,
                size: 100,
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.endsWith('/api/batches') && init?.method === 'POST') {
          savePayloads.push(JSON.parse(String(init.body ?? '{}')) as Record<string, unknown>);
          return Promise.resolve(
            new Response(JSON.stringify({ id: 42 }), {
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
        { path: '/distribution/batches', component: { template: '<div />' } },
        { path: '/distribution/batches/new', component: BatchWizardView },
        { path: '/distribution/batches/:id/edit', component: BatchWizardView },
      ],
    });
    await router.push('/distribution/batches/new?copyFrom=31');
    await router.isReady();

    const wrapper = mount(RouterView, { global: { plugins: [router] } });

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('已从历史批次 B-031 复制规则骨架');
    });

    // 切到第 3 步检查企业时区标识与策略锁定
    const step3Btn = wrapper.findAll('.step-btn').find((b) => b.text().includes('3. 交付与排期'));
    await step3Btn!.trigger('click');

    expect(wrapper.text()).toContain('排期录入时区：Asia/Tokyo');
    // 策略禁止下载、禁止部分先发、锁定必读
    const checkboxes = wrapper.findAll('section input[type="checkbox"]');
    expect(checkboxes[0]!.attributes('disabled')).toBeDefined();
    expect(checkboxes[1]!.attributes('disabled')).toBeDefined();
    expect(checkboxes[2]!.attributes('disabled')).toBeDefined();

    // 录入将来时间 2099-05-01T09:00 (按 Asia/Tokyo +09:00 => 2099-05-01T00:00:00.000Z)
    await wrapper.find('#w-start').setValue('2099-05-01T09:00');

    // 点击保存草稿
    const saveBtn = wrapper.findAll('button').find((b) => b.text().includes('保存草稿'));
    await saveBtn!.trigger('click');

    await vi.waitFor(() => {
      expect(savePayloads.length).toBe(1);
    });

    const body = savePayloads[0]!;
    // 不继承人员名单、排除名单与旧版本
    expect(body.memberIds).toEqual([]);
    expect(body.excludeIds).toEqual([]);
    expect(body.version).toBeNull();
    // 自动关联原已送审批次
    expect(body.relatedId).toBe(31);
    // 按企业时区 Asia/Tokyo (+09:00) 解析，非浏览器时区
    expect(body.startsAt).toBe('2099-05-01T00:00:00.000Z');
    expect(body.endsAt).toBeNull();
    // 严格只包含后端 Rules 契约字段
    expect(Object.keys(body).sort()).toEqual([
      'allowDownload',
      'departmentIds',
      'deviceIds',
      'endsAt',
      'excludeIds',
      'hours',
      'includeChildren',
      'jobIds',
      'memberIds',
      'partial',
      'policyId',
      'regionIds',
      'relatedId',
      'repeat',
      'repeatReason',
      'required',
      'responsibleId',
      'revisionId',
      'startsAt',
      'title',
      'version',
    ]);

    wrapper.unmount();
  });

  function setupCommonMocks(overrides?: {
    onPostBatch?: (url: string, body: Record<string, unknown>) => Response;
    onPreview?: (url: string) => Response;
  }) {
    setSessionUserForTest({
      id: 2,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      tenantTimezone: 'Asia/Shanghai',
      employeeNo: 'dist',
      name: '分发专员',
      department: '技术资料部',
      roles: ['DISTRIBUTOR'],
      permissions: ['distribute', 'track', 'assets'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-wiz-2',
    });

    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string, init?: RequestInit) => {
        if (input.includes('/api/options')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                departments: [{ id: 10, code: 'EAST', name: '华东售后', active: true }],
                jobs: [{ id: 1, code: 'FSE', name: '售后工程师', active: true }],
                regions: [],
                languages: [{ id: 1, code: 'zh', name: '简体中文', active: true }],
                devices: [{ id: 2, code: 'C200-B', name: 'C200 B型', active: true }],
                categories: [],
                roles: [],
                people: [
                  {
                    id: 2,
                    employeeNo: 'dist',
                    name: '分发专员',
                    department: '技术资料部',
                    roles: ['DISTRIBUTOR'],
                  },
                ],
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/policies')) {
          return Promise.resolve(
            new Response(
              JSON.stringify([
                {
                  id: 5,
                  name: '售后必读策略',
                  version: 1,
                  active: true,
                  required: true,
                  allowDownload: false,
                  partial: true,
                  hours: 48,
                  departmentId: 10,
                  jobId: null,
                  description: null,
                },
              ]),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.match(/\/api\/assets(\?|$)/)) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                items: [
                  {
                    id: 17,
                    code: 'DOC-C200',
                    title: '调试手册',
                    type: 'MANUAL',
                    categoryId: null,
                    category: null,
                    ownerId: 2,
                    owner: '负责人',
                    departmentId: 10,
                    department: '华东售后',
                    level: 'RESTRICTED',
                    tags: [],
                    summary: null,
                    status: 'ACTIVE',
                    version: 1,
                    updatedAt: '2026-12-26T08:00:00Z',
                    revisionNo: 3,
                    revisionStatus: 'APPROVED',
                    devices: ['C200-B'],
                    canEdit: true,
                  },
                ],
                total: 1,
                page: 1,
                size: 100,
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/assets/17')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                id: 17,
                code: 'DOC-C200',
                title: '调试手册',
                type: 'MANUAL',
                categoryId: null,
                category: null,
                ownerId: 2,
                owner: '负责人',
                departmentId: 10,
                department: '华东售后',
                level: 'RESTRICTED',
                tags: [],
                summary: null,
                status: 'ACTIVE',
                version: 1,
                updatedAt: '2026-12-26T08:00:00Z',
                revisionNo: 3,
                revisionStatus: 'APPROVED',
                devices: ['C200-B'],
                canEdit: true,
                canShare: true,
                canSubmit: true,
                canDistribute: true,
                revisions: [
                  {
                    id: 3,
                    assetId: 17,
                    number: 3,
                    status: 'APPROVED',
                    language: 'zh',
                    deviceIds: [2],
                    devices: ['C200-B'],
                    general: false,
                    changeNote: 'V3',
                    parentId: null,
                    startsAt: null,
                    endsAt: null,
                    source: null,
                    reading: null,
                    translations: [],
                    version: 1,
                    createdAt: '2026-12-26T08:00:00Z',
                  },
                ],
                comments: [],
                shares: [],
                events: [],
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/preview') && init?.method === 'POST') {
          return Promise.resolve(
            overrides?.onPreview
              ? overrides.onPreview(input)
              : new Response(JSON.stringify({ id: 99 }), {
                  status: 200,
                  headers: { 'content-type': 'application/json' },
                }),
          );
        }
        if (input.includes('/api/batches') && init?.method === 'POST') {
          const body = JSON.parse(String(init.body ?? '{}')) as Record<string, unknown>;
          return Promise.resolve(
            overrides?.onPostBatch
              ? overrides.onPostBatch(input, body)
              : new Response(JSON.stringify({ id: 42, version: 1 }), {
                  status: 200,
                  headers: { 'content-type': 'application/json' },
                }),
          );
        }
        if (input.match(/\/api\/batches(\?|$)/)) {
          return Promise.resolve(
            new Response(JSON.stringify({ items: [], total: 0, page: 1, size: 100 }), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        return Promise.resolve(new Response('{}', { status: 200 }));
      }),
    );

    return createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/distribution/batches', component: { template: '<div>batches-list</div>' } },
        { path: '/distribution/batches/new', component: BatchWizardView },
        { path: '/distribution/batches/:id/edit', component: BatchWizardView },
        {
          path: '/distribution/batches/:id/preview',
          component: { template: '<div>preview-page</div>' },
        },
      ],
    });
  }

  it('清空接收人范围、失效早于生效与期限不足时精准定位字段并保留输入，禁止空范围发全员 (BT-05)', async () => {
    const postCalls: string[] = [];
    const router = setupCommonMocks({
      onPostBatch: (url) => {
        postCalls.push(url);
        return new Response(JSON.stringify({ id: 42, version: 1 }), {
          status: 200,
          headers: { 'content-type': 'application/json' },
        });
      },
    });
    await router.push('/distribution/batches/new?policyId=5&assetId=17');
    await router.isReady();

    const wrapper = mount(RouterView, { global: { plugins: [router] } });

    await vi.waitFor(() => {
      expect(wrapper.find('#w-title').exists()).toBe(true);
      expect(wrapper.find('#w-policy').text()).toContain('售后必读策略');
    });

    await wrapper.find('#w-title').setValue('保留的批次标题');

    // 进入第 2 步，取消勾选策略默认带入的“华东售后”部门（清空全部接收人范围）
    await wrapper
      .findAll('.step-btn')
      .find((b) => b.text().includes('2. 接收对象'))!
      .trigger('click');

    const deptCheckbox = wrapper.find('#w-departments .pick-pill input[type="checkbox"]');
    await deptCheckbox.setValue(false);

    // 点击保存草稿：阻止提交，定位在 Step 2 #err-recipients，且不发 POST
    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('保存草稿'))!
      .trigger('click');

    await vi.waitFor(() => {
      expect(wrapper.find('#err-recipients').exists()).toBe(true);
      expect(wrapper.find('#err-recipients').text()).toContain('空接收范围不会触发全员分发');
    });
    expect(postCalls.length).toBe(0);

    // 重新勾选部门并进入第 3 步测试时间与期限校验
    await deptCheckbox.setValue(true);
    await wrapper
      .findAll('.step-btn')
      .find((b) => b.text().includes('3. 交付与排期'))!
      .trigger('click');

    // 1) 失效早于生效
    await wrapper.find('#w-start').setValue('2099-05-10T09:00');
    await wrapper.find('#w-end').setValue('2099-05-09T09:00');
    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('保存草稿'))!
      .trigger('click');

    await vi.waitFor(() => {
      expect(wrapper.find('#err-endsAt').text()).toContain('授权截止时刻必须晚于计划生效时刻');
    });
    expect((wrapper.find('#w-end').element as HTMLInputElement).value).toBe('2099-05-09T09:00');
    expect(postCalls.length).toBe(0);

    // 2) 有效窗口仅 11 小时，不足 48 小时签收期限
    await wrapper.find('#w-end').setValue('2099-05-10T20:00');
    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('保存草稿'))!
      .trigger('click');

    await vi.waitFor(() => {
      expect(wrapper.find('#err-hours').text()).toContain('不足完整签收期限（48 小时）');
    });
    expect(postCalls.length).toBe(0);

    // 切回第 1 步确认原始输入完好保留
    await wrapper
      .findAll('.step-btn')
      .find((b) => b.text().includes('1. 策略与资料'))!
      .trigger('click');
    expect((wrapper.find('#w-title').element as HTMLInputElement).value).toBe('保留的批次标题');

    wrapper.unmount();
  });

  it('草稿保存成功但预览失败后，重试复用原草稿 id 与 version 且绝不创建第二份草稿', async () => {
    const saveRequests: Array<{ url: string; body: Record<string, unknown> }> = [];
    const previewRequests: string[] = [];
    let previewAttempt = 0;

    const router = setupCommonMocks({
      onPostBatch: (url, body) => {
        saveRequests.push({ url, body });
        const nextVer = saveRequests.length;
        return new Response(JSON.stringify({ id: 42, version: nextVer }), {
          status: 200,
          headers: { 'content-type': 'application/json' },
        });
      },
      onPreview: (url) => {
        previewRequests.push(url);
        previewAttempt++;
        if (previewAttempt <= 2) {
          return new Response(
            JSON.stringify({ code: 'INTERNAL_ERROR', message: '预览计算超时', traceId: 'tr-500' }),
            { status: 500, headers: { 'content-type': 'application/json' } },
          );
        }
        return new Response(JSON.stringify({ id: 888 }), {
          status: 200,
          headers: { 'content-type': 'application/json' },
        });
      },
    });

    await router.push('/distribution/batches/new?policyId=5&assetId=17');
    await router.isReady();

    const wrapper = mount(RouterView, { global: { plugins: [router] } });

    await vi.waitFor(() => {
      expect(wrapper.find('#w-title').exists()).toBe(true);
      expect(wrapper.find('#w-policy').text()).toContain('售后必读策略');
    });
    await wrapper.find('#w-title').setValue('首发草稿');

    // 首次点击“保存并生成影响预览”：POST /api/batches 成功(id=42, version=1)，但 preview 失败
    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('保存并生成影响预览'))!
      .trigger('click');

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('草稿 #42 已保存，但生成影响预览失败');
      expect(wrapper.text()).toContain('预览计算超时');
    });
    expect(saveRequests.length).toBe(1);
    expect(saveRequests[0]!.url).toMatch(/\/api\/batches$/);
    expect(previewRequests).toEqual(['/api/batches/42/preview']);
    expect(router.currentRoute.value.path).toBe('/distribution/batches/42/edit');

    // 不改动表单直接重试预览：直接复用草稿 #42 重试预览，不重复发保存请求
    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('重试生成影响预览'))!
      .trigger('click');

    await vi.waitFor(() => {
      expect(previewRequests.length).toBe(2);
    });
    expect(saveRequests.length).toBe(1);

    // 用户修改标题后再次点击保存并预览：必须走 POST /api/batches/42 且带 version=1，绝不新建第二份
    await wrapper.find('#w-title').setValue('修正后的同一草稿');
    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('保存并生成影响预览'))!
      .trigger('click');

    await vi.waitFor(() => {
      expect(router.currentRoute.value.path).toBe('/distribution/batches/42/preview');
    });
    expect(saveRequests.length).toBe(2);
    expect(saveRequests[1]!.url).toMatch(/\/api\/batches\/42$/);
    expect(saveRequests[1]!.body.version).toBe(1);
    expect(previewRequests).toEqual([
      '/api/batches/42/preview',
      '/api/batches/42/preview',
      '/api/batches/42/preview',
    ]);

    wrapper.unmount();
  });

  it('有未保存修改时离开向导触发确认提醒，取消保留输入，保存后离开不再提醒 (Q07)', async () => {
    const confirmSpy = vi.fn().mockReturnValue(false);
    vi.stubGlobal('confirm', confirmSpy);
    const router = setupCommonMocks();

    await router.push('/distribution/batches/new?policyId=5&assetId=17');
    await router.isReady();

    const wrapper = mount(RouterView, { global: { plugins: [router] } });

    await vi.waitFor(() => {
      expect(wrapper.find('#w-title').exists()).toBe(true);
      expect(wrapper.find('#w-policy').text()).toContain('售后必读策略');
    });
    await wrapper.find('#w-title').setValue('未保存的草稿输入');

    // 尝试离开：触发确认弹窗，用户选择取消 -> 停留在向导页并保留输入
    await router.push('/distribution/batches');
    expect(confirmSpy).toHaveBeenCalledTimes(1);
    expect(router.currentRoute.value.path).toBe('/distribution/batches/new');
    expect((wrapper.find('#w-title').element as HTMLInputElement).value).toBe('未保存的草稿输入');

    // 保存草稿后再离开：不应再触发未保存提醒
    confirmSpy.mockClear();
    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('保存草稿'))!
      .trigger('click');
    await vi.waitFor(() => {
      expect(router.currentRoute.value.path).toBe('/distribution/batches/42/edit');
    });

    await router.push('/distribution/batches');
    expect(confirmSpy).not.toHaveBeenCalled();
    expect(router.currentRoute.value.path).toBe('/distribution/batches');

    wrapper.unmount();
  });

  it('万资产远程检索与分页展示结果范围，保留非首页已选资产并筛选具备 track 的异常责任人', async () => {
    setSessionUserForTest({
      id: 2,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      tenantTimezone: 'Asia/Shanghai',
      employeeNo: 'dist',
      name: '分发专员',
      department: '技术资料部',
      roles: ['DISTRIBUTOR'],
      permissions: ['distribute', 'track', 'assets'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-10k',
    });

    const assetRequests: string[] = [];

    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string) => {
        if (input.includes('/api/options')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                departments: [{ id: 10, code: 'EAST', name: '华东售后', active: true }],
                jobs: [{ id: 1, code: 'FSE', name: '售后工程师', active: true }],
                regions: [],
                languages: [{ id: 1, code: 'zh', name: '简体中文', active: true }],
                devices: [{ id: 2, code: 'C200-B', name: 'C200 B型', active: true }],
                categories: [],
                roles: [],
                people: [
                  {
                    id: 2,
                    employeeNo: 'dist',
                    name: '分发专员',
                    department: '技术资料部',
                    roles: ['DISTRIBUTOR'],
                  },
                  {
                    id: 3,
                    employeeNo: 'sup1',
                    name: '华东主管',
                    department: '华东售后',
                    roles: ['SUPERVISOR'],
                  },
                  {
                    id: 4,
                    employeeNo: 'app1',
                    name: '售后审批人',
                    department: '售后中心',
                    roles: ['APPROVER'],
                  },
                  {
                    id: 11,
                    employeeNo: 'E001',
                    name: '普通员工林岚',
                    department: '华东售后',
                    roles: ['EMPLOYEE'],
                  },
                  {
                    id: 12,
                    employeeNo: 'own1',
                    name: '纯资料负责人',
                    department: '技术资料部',
                    roles: ['OWNER'],
                  },
                ],
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/policies')) {
          return Promise.resolve(
            new Response(
              JSON.stringify([
                {
                  id: 5,
                  name: '售后必读策略',
                  version: 1,
                  active: true,
                  required: true,
                  allowDownload: false,
                  partial: true,
                  hours: 48,
                  departmentId: 10,
                  jobId: null,
                  description: null,
                },
              ]),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/assets/9999')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                id: 9999,
                code: 'DOC-9999',
                title: '高压柜维护手册',
                type: 'MANUAL',
                categoryId: null,
                category: null,
                ownerId: 2,
                owner: '负责人',
                departmentId: 10,
                department: '华东售后',
                level: 'RESTRICTED',
                tags: ['高压'],
                summary: null,
                status: 'ACTIVE',
                version: 1,
                updatedAt: '2026-12-26T08:00:00Z',
                revisionNo: 1,
                revisionStatus: 'APPROVED',
                devices: ['C200-B'],
                canEdit: true,
                canShare: true,
                canSubmit: true,
                canDistribute: true,
                revisions: [
                  {
                    id: 991,
                    assetId: 9999,
                    number: 1,
                    status: 'APPROVED',
                    language: 'zh',
                    deviceIds: [2],
                    devices: ['C200-B'],
                    general: false,
                    changeNote: '唯一审定版',
                    parentId: null,
                    startsAt: null,
                    endsAt: null,
                    source: null,
                    reading: null,
                    translations: [],
                    version: 1,
                    createdAt: '2026-12-26T08:00:00Z',
                  },
                ],
                comments: [],
                shares: [],
                events: [],
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.match(/\/api\/assets(\?|$)/)) {
          assetRequests.push(input);
          const url = new URL(input, 'http://127.0.0.1');
          const q = url.searchParams.get('q') ?? '';
          const p = Number(url.searchParams.get('page') ?? '1');
          const size = Number(url.searchParams.get('size') ?? '20');
          if (q === 'C900') {
            const total = 35;
            const count = p === 1 ? 20 : 15;
            const startIdx = (p - 1) * size + 1;
            const items = Array.from({ length: count }, (_, i) => ({
              id: 8000 + startIdx + i,
              code: `C900-${startIdx + i}`,
              title: `C900 专题资料 ${startIdx + i}`,
              type: 'MANUAL',
              categoryId: null,
              category: null,
              ownerId: 2,
              owner: '负责人',
              departmentId: 10,
              department: '华东售后',
              level: 'RESTRICTED',
              tags: ['C900'],
              summary: null,
              status: 'ACTIVE',
              version: 1,
              updatedAt: '2026-12-26T08:00:00Z',
              revisionNo: 1,
              revisionStatus: 'APPROVED',
              devices: ['C200-B'],
              canEdit: true,
            }));
            return Promise.resolve(
              new Response(JSON.stringify({ items, total, page: p, size }), {
                status: 200,
                headers: { 'content-type': 'application/json' },
              }),
            );
          }
          const items = Array.from({ length: 20 }, (_, i) => ({
            id: i + 1,
            code: `DOC-${String(i + 1).padStart(4, '0')}`,
            title: `资产资料 ${i + 1}`,
            type: 'MANUAL',
            categoryId: null,
            category: null,
            ownerId: 2,
            owner: '负责人',
            departmentId: 10,
            department: '华东售后',
            level: 'RESTRICTED',
            tags: [],
            summary: null,
            status: 'ACTIVE',
            version: 1,
            updatedAt: '2026-12-26T08:00:00Z',
            revisionNo: 1,
            revisionStatus: 'APPROVED',
            devices: ['C200-B'],
            canEdit: true,
          }));
          return Promise.resolve(
            new Response(JSON.stringify({ items, total: 10000, page: p, size }), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        if (input.match(/\/api\/batches(\?|$)/)) {
          return Promise.resolve(
            new Response(JSON.stringify({ items: [], total: 0, page: 1, size: 100 }), {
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
        { path: '/distribution/batches', component: { template: '<div />' } },
        { path: '/distribution/batches/new', component: BatchWizardView },
        { path: '/distribution/batches/:id/edit', component: BatchWizardView },
      ],
    });
    await router.push('/distribution/batches/new?policyId=5&assetId=9999');
    await router.isReady();

    const wrapper = mount(RouterView, { global: { plugins: [router] } });

    await vi.waitFor(() => {
      expect(wrapper.find('#w-asset').exists()).toBe(true);
      expect(wrapper.text()).toContain('全部资产共 10000 项 · 当前第 1–20 项（第 1 / 500 页）');
    });

    // 仅请求分页 size=20，不拉全量 10000 条
    expect(assetRequests[0]).toContain('page=1');
    expect(assetRequests[0]).toContain('size=20');
    // 不在首页的直达已选资产 #9999 仍保留在 #w-asset 并选中，且唯一审定修订直接预选
    expect((wrapper.find('#w-asset').element as HTMLSelectElement).value).toBe('9999');
    expect(wrapper.find('#w-asset').text()).toContain('DOC-9999 · 高压柜维护手册（当前已选）');
    expect((wrapper.find('#w-rev').element as HTMLSelectElement).value).toBe('991');

    // 通过表单提交（键盘回车语义）远程检索并翻页
    await wrapper.find('#w-asset-search').setValue('C900');
    await wrapper.find('form.asset-search-bar').trigger('submit');

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('检索“C900”共 35 项 · 当前第 1–20 项（第 1 / 2 页）');
    });
    expect(wrapper.find('#w-asset').text()).toContain('C900-1 · C900 专题资料 1');
    expect(wrapper.find('#w-asset').text()).toContain('DOC-9999 · 高压柜维护手册（当前已选）');

    await wrapper.find('button[aria-label="资产下一页"]').trigger('click');
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('检索“C900”共 35 项 · 当前第 21–35 项（第 2 / 2 页）');
    });
    expect(wrapper.find('#w-asset').text()).toContain('C900-21 · C900 专题资料 21');

    // 第 3 步核对异常责任人候选：排除普通员工与纯 OWNER，保留具备 track 的角色
    await wrapper.find('#w-title').setValue('万资产检索测试批次');
    await wrapper
      .findAll('.step-btn')
      .find((b) => b.text().includes('3. 交付与排期'))!
      .trigger('click');

    const respText = wrapper.find('#w-resp').text();
    expect(respText).toContain('分发专员');
    expect(respText).toContain('华东主管');
    expect(respText).toContain('售后审批人');
    expect(respText).not.toContain('普通员工林岚');
    expect(respText).not.toContain('纯资料负责人');

    wrapper.unmount();
  });

  it('多条已审修订禁止擅自选最新，支持可验证 query.revisionId，且切换失败与迟到响应不残留错误修订/设备', async () => {
    setSessionUserForTest({
      id: 2,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      tenantTimezone: 'Asia/Shanghai',
      employeeNo: 'dist',
      name: '分发专员',
      department: '技术资料部',
      roles: ['DISTRIBUTOR'],
      permissions: ['distribute', 'track', 'assets'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-rev',
    });

    let resolveLateAssetB: ((resp: Response) => void) | null = null;
    const postCalls: string[] = [];

    const multiRevAsset17 = {
      id: 17,
      code: 'DOC-17',
      title: '多版本调试手册',
      type: 'MANUAL',
      categoryId: null,
      category: null,
      ownerId: 2,
      owner: '负责人',
      departmentId: 10,
      department: '华东售后',
      level: 'RESTRICTED',
      tags: [],
      summary: null,
      status: 'ACTIVE',
      version: 1,
      updatedAt: '2026-12-26T08:00:00Z',
      revisionNo: 3,
      revisionStatus: 'APPROVED',
      devices: ['C200-A', 'C200-B'],
      canEdit: true,
      canShare: true,
      canSubmit: true,
      canDistribute: true,
      revisions: [
        {
          id: 203,
          assetId: 17,
          number: 3,
          status: 'APPROVED',
          language: 'zh',
          deviceIds: [2],
          devices: ['C200-B'],
          general: false,
          changeNote: 'V3',
          parentId: 202,
          startsAt: null,
          endsAt: null,
          source: null,
          reading: null,
          translations: [],
          version: 1,
          createdAt: '2026-12-26T08:00:00Z',
        },
        {
          id: 202,
          assetId: 17,
          number: 2,
          status: 'APPROVED',
          language: 'zh',
          deviceIds: [1],
          devices: ['C200-A'],
          general: false,
          changeNote: 'V2',
          parentId: null,
          startsAt: null,
          endsAt: null,
          source: null,
          reading: null,
          translations: [],
          version: 1,
          createdAt: '2026-12-20T08:00:00Z',
        },
      ],
      comments: [],
      shares: [],
      events: [],
    };

    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string, init?: RequestInit) => {
        if (input.includes('/api/options')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                departments: [{ id: 10, code: 'EAST', name: '华东售后', active: true }],
                jobs: [],
                regions: [],
                languages: [{ id: 1, code: 'zh', name: '简体中文', active: true }],
                devices: [
                  { id: 1, code: 'C200-A', name: 'C200 A型', active: true },
                  { id: 2, code: 'C200-B', name: 'C200 B型', active: true },
                ],
                categories: [],
                roles: [],
                people: [
                  {
                    id: 2,
                    employeeNo: 'dist',
                    name: '分发专员',
                    department: '技术资料部',
                    roles: ['DISTRIBUTOR'],
                  },
                ],
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/policies')) {
          return Promise.resolve(
            new Response(
              JSON.stringify([
                {
                  id: 5,
                  name: '售后必读策略',
                  version: 1,
                  active: true,
                  required: true,
                  allowDownload: false,
                  partial: true,
                  hours: 48,
                  departmentId: 10,
                  jobId: null,
                  description: null,
                },
              ]),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/assets/17')) {
          return Promise.resolve(
            new Response(JSON.stringify(multiRevAsset17), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        if (input.includes('/api/assets/18')) {
          // 刻意延迟返回，模拟不响应 abort 的旧请求迟到场景
          return new Promise<Response>((resolve) => {
            resolveLateAssetB = resolve;
          });
        }
        if (input.includes('/api/assets/19')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                code: 'INTERNAL_ERROR',
                message: '资产详情读取异常',
                traceId: 'tr-19',
              }),
              { status: 500, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.match(/\/api\/assets(\?|$)/)) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                items: [
                  {
                    id: 17,
                    code: 'DOC-17',
                    title: '多版本调试手册',
                    type: 'MANUAL',
                    categoryId: null,
                    category: null,
                    ownerId: 2,
                    owner: '负责人',
                    departmentId: 10,
                    department: '华东售后',
                    level: 'RESTRICTED',
                    tags: [],
                    summary: null,
                    status: 'ACTIVE',
                    version: 1,
                    updatedAt: '2026-12-26T08:00:00Z',
                    revisionNo: 3,
                    revisionStatus: 'APPROVED',
                    devices: ['C200-A', 'C200-B'],
                    canEdit: true,
                  },
                  {
                    id: 18,
                    code: 'DOC-18',
                    title: '慢响应资产B',
                    type: 'MANUAL',
                    categoryId: null,
                    category: null,
                    ownerId: 2,
                    owner: '负责人',
                    departmentId: 10,
                    department: '华东售后',
                    level: 'RESTRICTED',
                    tags: [],
                    summary: null,
                    status: 'ACTIVE',
                    version: 1,
                    updatedAt: '2026-12-26T08:00:00Z',
                    revisionNo: 1,
                    revisionStatus: 'APPROVED',
                    devices: ['C200-B'],
                    canEdit: true,
                  },
                  {
                    id: 19,
                    code: 'DOC-19',
                    title: '失败资产C',
                    type: 'MANUAL',
                    categoryId: null,
                    category: null,
                    ownerId: 2,
                    owner: '负责人',
                    departmentId: 10,
                    department: '华东售后',
                    level: 'RESTRICTED',
                    tags: [],
                    summary: null,
                    status: 'ACTIVE',
                    version: 1,
                    updatedAt: '2026-12-26T08:00:00Z',
                    revisionNo: 1,
                    revisionStatus: 'APPROVED',
                    devices: ['C200-A'],
                    canEdit: true,
                  },
                ],
                total: 3,
                page: 1,
                size: 20,
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.match(/\/api\/batches(\?|$)/) && init?.method === 'POST') {
          postCalls.push(input);
          return Promise.resolve(
            new Response(JSON.stringify({ id: 55, version: 1 }), { status: 200 }),
          );
        }
        if (input.match(/\/api\/batches(\?|$)/)) {
          return Promise.resolve(
            new Response(JSON.stringify({ items: [], total: 0, page: 1, size: 100 }), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        return Promise.resolve(new Response('{}', { status: 200 }));
      }),
    );

    // 1) 无 query.revisionId 时，多条已审修订绝不擅自选最新 V3
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/distribution/batches', component: { template: '<div />' } },
        { path: '/distribution/batches/new', component: BatchWizardView },
        { path: '/distribution/batches/:id/edit', component: BatchWizardView },
      ],
    });
    await router.push('/distribution/batches/new?policyId=5&assetId=17');
    await router.isReady();

    const wrapper = mount(RouterView, { global: { plugins: [router] } });

    await vi.waitFor(() => {
      expect(wrapper.find('#w-rev').exists()).toBe(true);
      expect(wrapper.text()).toContain('不自动默认最新版');
    });
    expect((wrapper.find('#w-rev').element as HTMLSelectElement).value).toBe('0');
    expect(wrapper.find('#w-devices').exists()).toBe(false);

    // 未选择修订直接保存被拦截在 #err-revisionId
    await wrapper.find('#w-title').setValue('多版本拦截校验');
    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('保存草稿'))!
      .trigger('click');
    await vi.waitFor(() => {
      expect(wrapper.find('#err-revisionId').exists()).toBe(true);
    });
    expect(postCalls.length).toBe(0);

    // 手动选 V2 (id=202) -> 加载设备 C200-A
    await wrapper.find('#w-rev').setValue('202');
    expect(wrapper.find('#w-devices').text()).toContain('C200 A型');

    // 2) 先切换到慢资产 B (18)，紧接着切换到失败资产 C (19)
    await wrapper.find('#w-asset').setValue('18');
    await wrapper.find('#w-asset').setValue('19');

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('修订加载失败：资产详情读取异常');
    });
    // 失败后旧修订与设备已被彻底清空
    expect((wrapper.find('#w-rev').element as HTMLSelectElement).value).toBe('0');
    expect(wrapper.find('#w-devices').exists()).toBe(false);

    // 资产 B 的旧响应此时迟到返回 -> 必须被丢弃，不得覆盖当前资产 C 的状态
    resolveLateAssetB!(
      new Response(
        JSON.stringify({
          ...multiRevAsset17,
          id: 18,
          code: 'DOC-18',
          title: '慢响应资产B',
          revisions: [
            {
              ...multiRevAsset17.revisions[0]!,
              id: 888,
              assetId: 18,
              number: 1,
              deviceIds: [2],
              devices: ['C200-B'],
            },
          ],
        }),
        { status: 200, headers: { 'content-type': 'application/json' } },
      ),
    );
    await new Promise((r) => setTimeout(r, 10));
    expect((wrapper.find('#w-rev').element as HTMLSelectElement).value).toBe('0');
    expect(wrapper.find('#w-devices').exists()).toBe(false);

    // 3) 切回资产 17 选中 V2，再主动清空资产为 0 -> revisionId 与 deviceIds 立即清空
    await wrapper.find('#w-asset').setValue('17');
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('不自动默认最新版');
    });
    await wrapper.find('#w-rev').setValue('202');
    expect(wrapper.find('#w-devices').exists()).toBe(true);
    await wrapper.find('#w-asset').setValue('0');
    expect((wrapper.find('#w-rev').element as HTMLSelectElement).value).toBe('0');
    expect(wrapper.find('#w-devices').exists()).toBe(false);

    wrapper.unmount();

    // 4) 携带可验证的 query.revisionId=202 直达 -> 精确预选 V2 而非 V3
    const router2 = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/distribution/batches', component: { template: '<div />' } },
        { path: '/distribution/batches/new', component: BatchWizardView },
      ],
    });
    await router2.push('/distribution/batches/new?policyId=5&assetId=17&revisionId=202');
    await router2.isReady();

    const wrapper2 = mount(RouterView, { global: { plugins: [router2] } });
    await vi.waitFor(() => {
      expect((wrapper2.find('#w-rev').element as HTMLSelectElement).value).toBe('202');
      expect(wrapper2.find('#w-devices').text()).toContain('C200 A型');
    });

    wrapper2.unmount();
  });
});
