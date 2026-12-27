import { mount, flushPromises } from '@vue/test-utils';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import RolesView from './RolesView.vue';

const api = vi.hoisted(() => ({
  fetchRoles: vi.fn(),
  fetchRoleMembers: vi.fn(),
  previewRole: vi.fn(),
  updateRole: vi.fn(),
  createRole: vi.fn(),
}));
vi.mock('@/api/org', () => api);
vi.mock('@/stores/auth', () => ({ hydrateSession: vi.fn(), hasPermission: () => true }));
vi.mock('@/stores/options', () => ({ ensureGlobalOptions: vi.fn().mockResolvedValue({}) }));
vi.mock('@/composables/useConfirm', () => ({
  requestConfirm: async () => ({ confirmed: true, reason: '临时维护' }),
}));
const roles = [
  {
    id: 1,
    code: 'ADMIN',
    name: '企业管理员',
    builtin: true,
    version: 1,
    memberCount: 1,
    permissions: ['admin', 'org'],
  },
  {
    id: 2,
    code: 'QA',
    name: '复核',
    builtin: false,
    version: 2,
    memberCount: 2,
    permissions: ['review'],
  },
];
async function setup() {
  const w = mount(RolesView, { global: { stubs: { teleport: true } } });
  await flushPromises();
  async function click(title: string) {
    const button = w.findAll('button').find((b) => b.text() === title);
    expect(button, title).toBeDefined();
    await button!.trigger('click');
    await flushPromises();
  }
  return { w, click };
}

describe('A04-01 角色定义', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    api.fetchRoles.mockResolvedValue(roles);
    api.previewRole.mockResolvedValue({
      affectedMembers: 2,
      added: ['org'],
      removed: [],
      departments: [{ id: 5, name: '技术部', people: 8 }],
      impactHash: 'checked',
    });
  });
  it('复制内置角色不包含管理员权限和成员', async () => {
    const { w, click } = await setup();
    expect(w.find('tbody tr').text()).not.toContain('编辑');
    await click('复制');
    await w.get('#r-code').setValue('OP');
    await w.get('#r-name').setValue('运营');
    await click('确认创建');
    expect(api.createRole).toHaveBeenCalledWith({ code: 'OP', name: '运营', permissions: ['org'] });
    w.unmount();
  });
  it('修改后原影响无效，提交使用已确认的版本、影响和原因', async () => {
    const { w, click } = await setup();
    await click('编辑');
    expect(w.get('#r-code').attributes('readonly')).toBeDefined();
    await w.get('input[type=checkbox]').setValue(true);
    await click('预览影响');
    expect(w.text()).toContain('技术部');
    expect(w.text()).toContain('持有人 2 人');
    expect(api.updateRole).not.toHaveBeenCalled();
    await w.get('#r-name').setValue('运营复核');
    expect(w.text()).not.toContain('技术部');
    await click('预览影响');
    await click('确认变更');
    expect(api.updateRole).toHaveBeenCalledWith(2, {
      code: 'QA',
      name: '运营复核',
      permissions: ['review', 'org'],
      version: 2,
      reason: '临时维护',
      impactHash: 'checked',
    });
    w.unmount();
  });
  it('持有人显示每一项独立的范围与期限', async () => {
    api.fetchRoleMembers.mockResolvedValue({
      total: 1,
      page: 1,
      size: 20,
      items: [
        {
          id: 7,
          name: '陈青',
          employeeNo: '0005',
          department: '服务部',
          status: 'ACTIVE',
          scopes: [{ scopeId: 0, scope: '全企业', expiresAt: null }],
        },
      ],
    });
    const { w, click } = await setup();
    await click('1 人');
    expect(w.text()).toContain('0005');
    expect(w.text()).toContain('全企业');
    expect(w.text()).toContain('长期有效');
    w.unmount();
  });
});
