import { mount } from '@vue/test-utils';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import SidebarNav from '@/components/layout/SidebarNav.vue';
import { resetAuthForTest, setSessionUserForTest } from '@/stores/auth';
import LoginView from '@/views/auth/LoginView.vue';

function createTestRouter() {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/login', component: LoginView },
      { path: '/home', component: { template: '<div>home</div>' } },
      { path: '/account/activate', component: { template: '<div>activate</div>' } },
      { path: '/tasks', component: { template: '<div>tasks</div>' } },
      { path: '/inbox', component: { template: '<div>inbox</div>' } },
      { path: '/my/assets', component: { template: '<div>my</div>' } },
      { path: '/me/receipts', component: { template: '<div>receipts</div>' } },
      { path: '/settings/profile', component: { template: '<div>profile</div>' } },
      { path: '/distribution/batches', component: { template: '<div>batches</div>' } },
      { path: '/org/members', component: { template: '<div>members</div>' } },
      { path: '/:pathMatch(.*)*', component: { template: '<div>other</div>' } },
    ],
  });
}

describe('LoginView 与权限导航 (AT-01 / AT-04 / Q01)', () => {
  afterEach(() => {
    resetAuthForTest();
    vi.restoreAllMocks();
  });

  it('登录表单不含硬编码默认密码，且登录失败时展示真实错误而非假成功', async () => {
    const router = createTestRouter();
    await router.push('/login');
    await router.isReady();

    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        new Response(
          JSON.stringify({
            code: 'UNAUTHORIZED',
            message: '认证失败',
            traceId: 'tr-login-99',
          }),
          { status: 401, headers: { 'content-type': 'application/json' } },
        ),
      ),
    );

    const wrapper = mount(LoginView, { global: { plugins: [router] } });
    const pwdInput = wrapper.get('#login-password');
    expect((pwdInput.element as HTMLInputElement).value).toBe('');

    await wrapper.get('#login-tenant').setValue('HAILAN');
    await wrapper.get('#login-employee').setValue('E001');
    await pwdInput.setValue('wrong-pass');
    await wrapper.get('form').trigger('submit');
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('tr-login-99');
    });
    expect(router.currentRoute.value.path).toBe('/login');
  });

  it('普通员工隐藏管理导航，分发专员展示分发入口', async () => {
    const router = createTestRouter();
    await router.push('/home');
    await router.isReady();

    setSessionUserForTest({
      id: 10,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      employeeNo: 'E001',
      name: '林岚',
      department: '华东售后',
      roles: ['EMPLOYEE'],
      permissions: [],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'c1',
    });

    const empWrapper = mount(SidebarNav, { global: { plugins: [router] } });
    expect(empWrapper.text()).toContain('收件箱');
    expect(empWrapper.text()).not.toContain('成员与批量导入');
    expect(empWrapper.text()).not.toContain('分发批次');

    setSessionUserForTest({
      id: 2,
      tenantCode: 'HAILAN',
      tenantName: '海岚设备',
      employeeNo: 'owner',
      name: '资料负责人',
      department: '技术资料部',
      roles: ['OWNER', 'DISTRIBUTOR'],
      permissions: ['assets', 'author', 'distribute'],
      timezone: 'Asia/Shanghai',
      language: 'zh',
      csrf: 'c2',
    });

    const distWrapper = mount(SidebarNav, { global: { plugins: [router] } });
    expect(distWrapper.get('a[href="/distribution/batches"]').text()).toBe('分发批次');
    expect(distWrapper.text()).not.toContain('成员与批量导入');
  });
});
