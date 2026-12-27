import { mount } from '@vue/test-utils';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import ApprovalSnapshotView from '@/components/collab/ApprovalSnapshotView.vue';
import * as confirmMod from '@/composables/useConfirm';
import * as toastMod from '@/composables/useToast';
import { resetAuthForTest, setSessionUserForTest } from '@/stores/auth';
import { clearGlobalOptions } from '@/stores/options';
import type { ApprovalItem } from '@/types/domain';
import ApprovalsView from '@/views/collab/ApprovalsView.vue';

describe('ApprovalSnapshotView 中文结构化审批快照渲染 (B01 / B02 / B06)', () => {
  afterEach(() => {
    resetAuthForTest();
    vi.restoreAllMocks();
  });

  it('BATCH 审批展示中文指标、缺译警示与人员明细表，不输出裸 JSON', () => {
    setSessionUserForTest({
      id: 3,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      employeeNo: 'lead',
      name: '陈远',
      department: '运营管理部',
      roles: ['APPROVER'],
      permissions: ['approve'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'c-lead',
    });

    const approval: ApprovalItem = {
      id: 88,
      type: 'BATCH',
      title: 'C200 B型 V3 初发审批',
      targetId: 31,
      assetId: 17,
      revisionId: 3,
      applicantId: 2,
      applicant: '许知夏',
      reviewerId: 3,
      reviewer: '陈远',
      status: 'PENDING',
      round: 1,
      note: '按部分先发模式提交',
      opinion: null,
      createdAt: '2026-12-26T08:00:00Z',
      decidedAt: null,
      snapshot: {
        assetTitle: 'C200 工业相机调试手册',
        revisionNo: 3,
        previewId: 'prev-31',
        rules: {
          title: 'B-031',
          policyId: 1,
          revisionId: 3,
          deviceIds: [2],
          departmentIds: [12],
          includeChildren: true,
          memberIds: [],
          excludeIds: [],
          jobIds: [21],
          regionIds: [],
          required: true,
          allowDownload: false,
          partial: true,
          hours: 48,
          responsibleId: 2,
          repeat: true,
          repeatReason: '年度合规复训确认',
        },
        stats: {
          candidates: 12,
          original: 9,
          current: 9,
          ready: 7,
          held: 2,
          kept: 1,
          excluded: 2,
          blocked: 0,
          delivered: 0,
          failed: 0,
          cancelled: 0,
          signed: 0,
          opened: 0,
          overdue: 0,
          recalled: 0,
          toRemind: 0,
          coverage: null,
          signRate: null,
          completion: null,
        },
        rows: [
          {
            id: 1,
            memberId: 18,
            employeeNo: 'E008',
            name: '佐藤',
            department: '日本售后',
            job: '售后工程师',
            device: 'C200-B',
            language: 'ja',
            result: 'HELD',
            reason: '日文译本待校对',
            source: '部门：售后技术部',
            previous: 'V2',
            target: null,
            delivery: 'HELD',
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
      },
    };

    const wrapper = mount(ApprovalSnapshotView, { props: { approval } });
    const text = wrapper.text();
    expect(text).toContain('C200 工业相机调试手册');
    expect(text).toContain('缺译暂缓');
    expect(text).toContain('年度合规复训确认');
    expect(text).toContain('佐藤');
    expect(text).not.toContain('"candidates"');
  });

  it('TRANSLATION 审批展示源版与待校译本两栏对照结构', () => {
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockResolvedValue(
          new Response('ok', { status: 200, headers: { 'content-type': 'text/plain' } }),
        ),
    );

    const approval: ApprovalItem = {
      id: 89,
      type: 'TRANSLATION',
      title: 'C200 调试手册日文译本校对',
      targetId: 9,
      assetId: 17,
      revisionId: 3,
      applicantId: 4,
      applicant: '高桥遥',
      reviewerId: 3,
      reviewer: '陈远',
      status: 'PENDING',
      round: 2,
      note: '已核对全部调试术语',
      opinion: null,
      createdAt: '2026-12-26T09:00:00Z',
      decidedAt: null,
      snapshot: {
        revisionNo: 3,
        language: 'ja',
        number: 2,
        note: '已修正第 4 页参数表',
        source: {
          id: 501,
          name: 'C200_V3_zh.txt',
          size: 2048,
          mime: 'text/plain',
          sha256: 'aaa',
          previewable: true,
          createdAt: '2026-12-26T08:00:00Z',
        },
        reading: {
          id: 502,
          name: 'C200_V3_ja.txt',
          size: 2200,
          mime: 'text/plain',
          sha256: 'bbb',
          previewable: true,
          createdAt: '2026-12-26T08:30:00Z',
        },
      },
    };

    const wrapper = mount(ApprovalSnapshotView, { props: { approval } });
    expect(wrapper.text()).toContain('已审源稿（V3）');
    expect(wrapper.text()).toContain('待校译本（日语 #2）');
    expect(wrapper.text()).toContain('C200_V3_zh.txt');
    expect(wrapper.text()).toContain('C200_V3_ja.txt');
  });

  it('ApprovalsView 展示历史轮次与事件，decision 返回 STALE 时警示重新送审而非批准成功', async () => {
    setSessionUserForTest({
      id: 3,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      tenantTimezone: 'Asia/Shanghai',
      employeeNo: 'lead',
      name: '陈远',
      department: '运营管理部',
      roles: ['APPROVER'],
      permissions: ['approve'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'c-lead',
    });

    vi.spyOn(confirmMod, 'requestConfirm').mockResolvedValue({ confirmed: true, reason: '' });
    const toastSpy = vi.spyOn(toastMod, 'pushToast');

    let currentStatus: 'PENDING' | 'STALE' = 'PENDING';
    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((input: string) => {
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
        if (input.includes('/api/approvals/88/decision')) {
          currentStatus = 'STALE';
          return Promise.resolve(
            new Response(JSON.stringify({ id: 88, status: 'STALE' }), {
              status: 200,
              headers: { 'content-type': 'application/json' },
            }),
          );
        }
        if (input.includes('/api/approvals/88')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                id: 88,
                type: 'SOURCE',
                title: 'C200 V3 技术审核',
                targetId: 3,
                assetId: 17,
                revisionId: 3,
                applicantId: 2,
                applicant: '许知夏',
                reviewerId: 3,
                reviewer: '陈远',
                status: currentStatus,
                round: 2,
                note: '已按第 1 轮意见修订',
                opinion: null,
                createdAt: '2026-12-26T09:00:00Z',
                decidedAt: null,
                snapshot: {
                  asset: { id: 17, code: 'DOC-C200', title: 'C200 调试手册' },
                  number: 3,
                  language: 'zh',
                },
                history: [
                  {
                    id: 88,
                    round: 2,
                    status: currentStatus,
                    opinion: null,
                    decidedAt: null,
                    createdAt: '2026-12-26T09:00:00Z',
                    reviewer: '陈远',
                  },
                  {
                    id: 80,
                    round: 1,
                    status: 'RETURNED',
                    opinion: '第 2 章接线图不清晰',
                    decidedAt: '2026-12-26T08:30:00Z',
                    createdAt: '2026-12-26T08:00:00Z',
                    reviewer: '陈远',
                  },
                ],
                events: [
                  {
                    id: 1,
                    actor: '许知夏',
                    action: '提交审批',
                    objectType: 'APPROVAL',
                    objectId: 88,
                    detail: 'SOURCE · 第 2 轮',
                    createdAt: '2026-12-26T09:00:00Z',
                  },
                ],
              }),
              { status: 200, headers: { 'content-type': 'application/json' } },
            ),
          );
        }
        if (input.includes('/api/approvals')) {
          return Promise.resolve(
            new Response(JSON.stringify({ items: [], total: 0, page: 1, size: 20 }), {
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
        { path: '/approvals', component: ApprovalsView },
        { path: '/approvals/:id', component: ApprovalsView },
        { path: '/assets/:id', component: { template: '<div />' } },
      ],
    });
    await router.push('/approvals/88');
    await router.isReady();

    const wrapper = mount(ApprovalsView, {
      global: { plugins: [router], stubs: { Teleport: true } },
    });

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('审批轮次历史（共 2 轮）');
      expect(wrapper.text()).toContain('第 2 章接线图不清晰');
      expect(wrapper.text()).toContain('本轮审批轨迹');
    });

    const approveBtn = wrapper.findAll('button').find((b) => b.text().includes('批准通过'));
    expect(approveBtn).toBeDefined();
    await approveBtn!.trigger('click');

    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('快照已变化或排期已错过，需重新送审');
    });

    expect(
      toastSpy.mock.calls.some(([arg]) => arg.title.includes('快照已变化或排期已错过，需重新送审')),
    ).toBe(true);
    expect(toastSpy.mock.calls.some(([arg]) => arg.title.includes('批准通过'))).toBe(false);

    clearGlobalOptions();
  });
});
