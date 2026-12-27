import { mount } from '@vue/test-utils';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter, RouterView } from 'vue-router';
import type { ExtendedAssetDetail } from '@/api/assets';
import { resetAuthForTest, setSessionUserForTest } from '@/stores/auth';
import { clearGlobalOptions } from '@/stores/options';
import AssetDetailView from '@/views/assets/AssetDetailView.vue';

function makeAssetDetail(overrides?: Partial<ExtendedAssetDetail>): ExtendedAssetDetail {
  return {
    id: 17,
    code: 'DOC-C200',
    title: 'C200 工业相机调试手册',
    type: 'MANUAL',
    categoryId: 1,
    category: '现场调试',
    ownerId: 2,
    owner: '资料负责人',
    departmentId: 10,
    department: '技术资料部',
    level: 'RESTRICTED',
    tags: ['C200'],
    summary: '调试手册主档',
    status: 'ACTIVE',
    version: 3,
    updatedAt: '2026-12-26T08:00:00Z',
    revisionNo: 3,
    revisionStatus: 'APPROVED',
    devices: ['C200-A', 'C200-B'],
    canEdit: true,
    canManage: true,
    canComment: true,
    canDownload: true,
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
        deviceIds: [1, 2],
        devices: ['C200-A', 'C200-B'],
        activeDevices: [{ id: 2, name: 'C200-B' }],
        retiredDevices: [{ id: 1, name: 'C200-A' }],
        disabled: false,
        canReview: false,
        general: false,
        changeNote: '更新传感器校准步骤',
        parentId: 2,
        startsAt: null,
        endsAt: null,
        source: null,
        reading: {
          id: 501,
          name: 'C200_V3_zh.pdf',
          size: 4096,
          mime: 'application/pdf',
          sha256: 'hash-zh',
          previewable: true,
          createdAt: '2026-12-26T08:00:00Z',
        },
        translations: [
          {
            version: 1,
            id: 9,
            assetId: 17,
            title: 'C200 工业相机调试手册',
            revisionId: 3,
            revisionNo: 3,
            language: 'en',
            status: 'APPROVED',
            translatorId: 4,
            translator: '译者A',
            proofreaderId: 5,
            proofreader: '校对B',
            dueAt: '2026-12-30T08:00:00Z',
            reading: {
              id: 502,
              name: 'C200_V3_en.pdf',
              size: 4200,
              mime: 'application/pdf',
              sha256: 'hash-en',
              previewable: true,
              createdAt: '2026-12-26T09:00:00Z',
            },
            source: null,
            note: null,
            number: 1,
          },
        ],
        version: 2,
        createdAt: '2026-12-26T08:00:00Z',
      },
      {
        id: 4,
        assetId: 17,
        number: null,
        status: 'DRAFT',
        language: 'zh',
        deviceIds: [2],
        devices: ['C200-B'],
        activeDevices: [],
        disabled: false,
        canReview: false,
        general: false,
        changeNote: '准备 V4 草稿',
        parentId: 3,
        startsAt: null,
        endsAt: null,
        source: null,
        reading: null,
        translations: [],
        version: 1,
        createdAt: '2026-12-26T10:00:00Z',
      },
    ],
    comments: [
      {
        id: 101,
        revisionId: 4,
        parentId: null,
        authorId: 2,
        author: '资料负责人',
        body: '请核对第 12 页参数单位',
        location: 'P12',
        required: true,
        resolved: false,
        resolvedAt: null,
        resolvedBy: null,
        createdAt: '2026-12-26T10:05:00Z',
      },
      {
        id: 102,
        revisionId: 4,
        parentId: null,
        authorId: 8,
        author: '协作者小王',
        body: '封面型号拼写已确认',
        location: 'P1',
        required: false,
        resolved: true,
        resolvedAt: '2026-12-26T10:20:00Z',
        resolvedBy: '资料负责人',
        createdAt: '2026-12-26T10:10:00Z',
      },
    ],
    shares: [],
    events: [],
    ...overrides,
  };
}

function makeRouter() {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/assets', component: { template: '<div />' } },
      { path: '/assets/:id', component: AssetDetailView },
      { path: '/approvals', component: { template: '<div />' } },
      { path: '/translations', component: { template: '<div />' } },
      { path: '/distribution/batches/new', component: { template: '<div />' } },
    ],
  });
}

describe('AssetDetailView 错误文件停用、机型退役与批注协作', () => {
  afterEach(() => {
    resetAuthForTest();
    clearGlobalOptions();
    vi.restoreAllMocks();
  });

  it('负责人可发起已审阅读件与译本的错误文件停用两步确认，并办理部分生效机型退役', async () => {
    setSessionUserForTest({
      id: 2,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      tenantTimezone: 'Asia/Shanghai',
      employeeNo: 'owner',
      name: '资料负责人',
      department: '技术资料部',
      roles: ['OWNER'],
      permissions: ['assets', 'author'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-owner',
    });

    const requests: Array<{ url: string; body: Record<string, unknown> }> = [];
    const detail = makeAssetDetail();

    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string, init?: RequestInit) => {
        if (init?.method === 'POST') {
          requests.push({
            url: input,
            body: JSON.parse(String(init.body ?? '{}')) as Record<string, unknown>,
          });
        }
        if (input.includes('/api/options')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                departments: [],
                jobs: [],
                regions: [],
                languages: [{ id: 1, code: 'zh', name: '简体中文', active: true }],
                devices: [],
                categories: [],
                roles: [],
                people: [],
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/assets/17/files/502/disable-preview')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                id: 'dp-88',
                count: 4,
                pending: 1,
                opened: 2,
                downloaded: 1,
                signed: 1,
                retained: 0,
                files: ['C200_V3_en.pdf'],
                batches: ['B-031'],
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/assets/17/files/502/disable')) {
          return Promise.resolve(
            new Response(JSON.stringify({ id: 502 }), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        if (input.includes('/api/revisions/3/retire-preview')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                id: 77,
                devices: ['C200-B'],
                remaining: [],
                active: 6,
                unsigned: 2,
                held: 1,
                downloaded: 2,
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/revisions/3/retire')) {
          return Promise.resolve(
            new Response(JSON.stringify({ id: 3 }), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        if (input.includes('/api/assets/17')) {
          return Promise.resolve(
            new Response(JSON.stringify(detail), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        return Promise.resolve(new Response('{}', { status: 200 }));
      }),
    );

    const router = makeRouter();
    await router.push('/assets/17');
    await router.isReady();

    const wrapper = mount(RouterView, {
      global: { plugins: [router], stubs: { Teleport: true } },
    });

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('部分退役（1/2 生效）');
      expect(wrapper.text()).toContain('当前生效范围：C200-B');
      expect(wrapper.text()).toContain('已退役范围：C200-A');
    });

    // 1. 点击英文译本卡的“停用”触发两步确认
    const transDisableBtn = wrapper
      .findAll('.trans-card button')
      .find((b) => b.text().includes('停用'));
    expect(transDisableBtn).toBeDefined();
    await transDisableBtn!.trigger('click');

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('C200_V3_en.pdf');
      expect(wrapper.text()).toContain('B-031');
      expect(wrapper.text()).toContain('系统不承诺远程删除员工本地文件');
    });

    await wrapper.find('#asset-disable-reason').setValue('英文译本参数错误');
    const confirmDisableBtn = wrapper
      .findAll('button')
      .find((b) => b.text().includes('确认停用错误文件'));
    await confirmDisableBtn!.trigger('click');

    await vi.waitFor(() => {
      const call = requests.find((r) => r.url.endsWith('/api/assets/17/files/502/disable'));
      expect(call).toBeDefined();
      expect(call!.body).toEqual({
        revisionId: 3,
        language: 'en',
        previewId: 'dp-88',
        reason: '英文译本参数错误',
      });
    });

    // 2. 办理修订机型退役两步确认
    const retireBtn = wrapper.findAll('button').find((b) => b.text().includes('办理退役'));
    expect(retireBtn).toBeDefined();
    await retireBtn!.trigger('click');

    const previewRetireBtn = wrapper
      .findAll('button')
      .find((b) => b.text().includes('第一步：预览退役影响'));
    await previewRetireBtn!.trigger('click');

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('无（该修订将全部退出生效）');
      expect(wrapper.text()).toContain('系统不承诺远程删除');
    });

    await wrapper.find('#asset-retire-reason').setValue('C200-B 机型已停产');
    const confirmRetireBtn = wrapper
      .findAll('button')
      .find((b) => b.text().includes('第二步：确认办理退役'));
    await confirmRetireBtn!.trigger('click');

    await vi.waitFor(() => {
      const call = requests.find((r) => r.url.endsWith('/api/revisions/3/retire'));
      expect(call).toBeDefined();
      expect(call!.body).toEqual({
        deviceIds: [2],
        previewId: 77,
        reason: 'C200-B 机型已停产',
      });
    });

    wrapper.unmount();
  });

  it('普通协作者不可标必改且不可关闭他人批注，但可回复（带 parentId）和关闭本人批注并见解决时间', async () => {
    setSessionUserForTest({
      id: 8,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      tenantTimezone: 'Asia/Shanghai',
      employeeNo: 'E008',
      name: '协作者小王',
      department: '技术资料部',
      roles: ['EMPLOYEE'],
      permissions: ['assets'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-collab',
    });

    const commentPayloads: Array<Record<string, unknown>> = [];
    const original = makeAssetDetail();
    const collabDetail = makeAssetDetail({
      revisions: original.revisions.map((rev) => ({
        ...rev,
        activeDevices: [],
        retiredDevices: [],
      })),
      canEdit: false,
      canManage: false,
      canComment: true,
      canShare: false,
      canSubmit: false,
      canDistribute: false,
    });

    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string, init?: RequestInit) => {
        if (input.includes('/api/assets/17/comments') && init?.method === 'POST') {
          commentPayloads.push(JSON.parse(String(init.body ?? '{}')) as Record<string, unknown>);
          return Promise.resolve(
            new Response(JSON.stringify({ id: 109 }), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        if (input.includes('/api/options')) {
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
        }
        if (input.includes('/api/assets/17')) {
          return Promise.resolve(
            new Response(JSON.stringify(collabDetail), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        return Promise.resolve(new Response('{}', { status: 200 }));
      }),
    );

    const router = makeRouter();
    await router.push('/assets/17');
    await router.isReady();

    const wrapper = mount(RouterView, {
      global: { plugins: [router], stubs: { Teleport: true } },
    });

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('草稿 #4');
    });

    // 选中草稿 #4 并切换到协作批注 Tab
    expect(wrapper.text()).toContain('当前未生效');
    expect(wrapper.text()).not.toContain('已退役');
    const draftRevBtn = wrapper.findAll('.rev-item').find((b) => b.text().includes('草稿 #4'));
    await draftRevBtn!.trigger('click');
    expect(wrapper.text()).not.toContain('冻结送审稿');
    const commentsTab = wrapper.findAll('.tab-btn').find((b) => b.text().includes('协作批注'));
    await commentsTab!.trigger('click');

    // 协作者看不到必改勾选框，看到普通批注提示
    expect(wrapper.text()).toContain('协作者可发表普通批注与回复');
    expect(wrapper.find('.composer-foot input[type="checkbox"]').exists()).toBe(false);

    // 两条批注：第一条作者=2（不可关闭），第二条作者=8 且已解决（可重新打开，且显示解决时间）
    const cards = wrapper.findAll('.comment-card');
    expect(cards.length).toBe(2);
    expect(cards[0]!.text()).not.toContain('标为已解决');
    expect(cards[1]!.text()).toContain('重新打开');
    expect(cards[1]!.text()).toContain('解决于');

    // 点击第一条批注的“回复”，发送带 parentId=101 的回复
    const replyBtn = cards[0]!.findAll('button').find((b) => b.text().includes('回复'));
    await replyBtn!.trigger('click');
    await wrapper.find('.composer-box textarea').setValue('已核查并补充说明');
    const submitBtn = wrapper.find('.submit-btn');
    await submitBtn.trigger('click');

    await vi.waitFor(() => {
      expect(commentPayloads.length).toBe(1);
      expect((wrapper.find('.composer-box textarea').element as HTMLTextAreaElement).value).toBe(
        '',
      );
    });
    expect(commentPayloads[0]).toEqual({
      revisionId: 4,
      body: '已核查并补充说明',
      required: false,
      location: 'P12',
      parentId: 101,
    });

    wrapper.unmount();
  });

  it('本次审核人（canManage=false，revision.canReview=true）可在审核中修订标记必改意见', async () => {
    setSessionUserForTest({
      id: 9,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      tenantTimezone: 'Asia/Shanghai',
      employeeNo: 'rev',
      name: '技术审核人',
      department: '技术资料部',
      roles: ['REVIEWER'],
      permissions: ['review'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'csrf-rev',
    });

    const base = makeAssetDetail();
    const reviewerDetail = makeAssetDetail({
      canEdit: false,
      canManage: false,
      canComment: false,
      revisions: [
        {
          ...base.revisions[1]!,
          status: 'REVIEW',
          canReview: true,
        },
      ],
    });
    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string) => {
        if (input.includes('/api/assets/17')) {
          return Promise.resolve(
            new Response(JSON.stringify(reviewerDetail), {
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

    const router = makeRouter();
    await router.push('/assets/17');
    await router.isReady();

    const wrapper = mount(RouterView, {
      global: { plugins: [router], stubs: { Teleport: true } },
    });
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('协作批注');
    });
    await wrapper
      .findAll('.tab-btn')
      .find((b) => b.text().includes('协作批注'))!
      .trigger('click');

    const reqCheckbox = wrapper.find('.composer-foot input[type="checkbox"]');
    expect(reqCheckbox.exists()).toBe(true);
    expect(reqCheckbox.attributes('disabled')).toBeUndefined();

    wrapper.unmount();
  });
});
