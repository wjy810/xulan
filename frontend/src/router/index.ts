import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router';
import {
  hasAnyPermission,
  hydrateSession,
  registerSessionInvalidatedCallback,
  useAuth,
} from '@/stores/auth';
import AppShell from '@/components/layout/AppShell.vue';

const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/auth/LoginView.vue'),
    meta: { public: true, title: '登录' },
  },
  {
    path: '/account/activate',
    name: 'activate',
    component: () => import('@/views/auth/ActivateView.vue'),
    meta: { public: true, title: '首次激活与设置密码' },
  },
  {
    path: '/',
    component: AppShell,
    redirect: '/home',
    children: [
      {
        path: 'home',
        name: 'home',
        component: () => import('@/views/workspace/HomeView.vue'),
        meta: { title: '工作台', group: '个人工作区' },
      },
      {
        path: 'tasks',
        name: 'tasks',
        component: () => import('@/views/workspace/TasksMessagesView.vue'),
        meta: { title: '待办与消息', group: '个人工作区' },
      },
      {
        path: 'work/files',
        name: 'work-files',
        component: () => import('@/views/assets/WorkFilesView.vue'),
        meta: {
          title: '我的工作文件',
          group: '个人工作区',
          permissions: ['assets', 'author', 'review', 'translate', 'proofread', 'distribute'],
        },
      },
      {
        path: 'inbox',
        name: 'inbox',
        component: () => import('@/views/workspace/InboxListView.vue'),
        props: { mode: 'inbox' },
        meta: { title: '收件箱', group: '个人工作区' },
      },
      {
        path: 'inbox/:id/read',
        name: 'inbox-read',
        component: () => import('@/views/workspace/InboxReadView.vue'),
        meta: { title: '受控阅读与签收', group: '个人工作区' },
      },
      {
        path: 'my/assets',
        name: 'my-assets',
        component: () => import('@/views/workspace/InboxListView.vue'),
        props: { mode: 'my-assets' },
        meta: { title: '我的资料', group: '个人工作区' },
      },
      {
        path: 'me/receipts',
        name: 'my-receipts',
        component: () => import('@/views/workspace/InboxListView.vue'),
        props: { mode: 'receipts' },
        meta: { title: '我的签收', group: '个人工作区' },
      },
      {
        path: 'settings/profile',
        name: 'profile-settings',
        component: () => import('@/views/workspace/ProfileSettingsView.vue'),
        meta: { title: '账户与企业设置', group: '企业管理' },
      },
      // 阶段 A：资产管理
      {
        path: 'assets',
        name: 'assets',
        component: () => import('@/views/assets/AssetsListView.vue'),
        props: { archiveMode: false },
        meta: {
          title: '统一资产库',
          group: '资产管理',
          permissions: ['assets', 'author', 'review', 'distribute'],
        },
      },
      {
        path: 'assets/archive',
        name: 'assets-archive',
        component: () => import('@/views/assets/AssetsListView.vue'),
        props: { archiveMode: true },
        meta: {
          title: '归档库',
          group: '资产管理',
          permissions: ['author'],
        },
      },
      {
        path: 'assets/:id',
        name: 'asset-detail',
        component: () => import('@/views/assets/AssetDetailView.vue'),
        meta: {
          title: '资产详情与版本',
          group: '资产管理',
          permissions: ['assets', 'author', 'review', 'distribute', 'translate', 'proofread'],
        },
      },
      {
        path: 'files/transfers',
        name: 'files-storage',
        component: () => import('@/views/assets/FilesStorageView.vue'),
        meta: {
          title: '文件与存储用量',
          group: '资产管理',
          permissions: ['upload', 'author', 'translate', 'admin'],
        },
      },
      // 阶段 B：审校与翻译
      {
        path: 'approvals',
        name: 'approvals',
        component: () => import('@/views/collab/ApprovalsView.vue'),
        meta: {
          title: '统一审批中心',
          group: '协作与审校',
          permissions: [
            'review',
            'proofread',
            'approve',
            'author',
            'distribute',
            'translate',
            'admin',
          ],
        },
      },
      {
        path: 'approvals/:id',
        name: 'approval-detail',
        component: () => import('@/views/collab/ApprovalsView.vue'),
        meta: {
          title: '审批详情',
          group: '协作与审校',
          permissions: [
            'review',
            'proofread',
            'approve',
            'author',
            'distribute',
            'translate',
            'admin',
          ],
        },
      },
      {
        path: 'translations',
        name: 'translations',
        component: () => import('@/views/collab/TranslationsView.vue'),
        meta: {
          title: '翻译与逐语种校对',
          group: '协作与审校',
          permissions: ['translate', 'proofread', 'author'],
        },
      },
      // 阶段 B：分发中心
      {
        path: 'distribution/policies',
        name: 'policies',
        component: () => import('@/views/distribution/PoliciesView.vue'),
        meta: {
          title: '分发策略模板',
          group: '分发中心',
          permissions: ['distribute'],
        },
      },
      {
        path: 'distribution/batches',
        name: 'batches',
        component: () => import('@/views/distribution/BatchesView.vue'),
        meta: {
          title: '分发批次',
          group: '分发中心',
          permissions: ['distribute', 'approve', 'track'],
        },
      },
      {
        path: 'distribution/batches/new',
        name: 'batch-new',
        component: () => import('@/views/distribution/BatchWizardView.vue'),
        meta: {
          title: '新建分发批次',
          group: '分发中心',
          permissions: ['distribute'],
        },
      },
      {
        path: 'distribution/batches/:id/edit',
        name: 'batch-edit',
        component: () => import('@/views/distribution/BatchWizardView.vue'),
        meta: {
          title: '编辑批次草稿',
          group: '分发中心',
          permissions: ['distribute'],
        },
      },
      {
        path: 'distribution/batches/:id',
        name: 'batch-detail',
        component: () => import('@/views/distribution/BatchDetailView.vue'),
        meta: {
          title: '批次预览与执行跟踪',
          group: '分发中心',
          permissions: ['distribute', 'approve', 'track'],
        },
      },
      {
        path: 'distribution/batches/:id/preview',
        name: 'batch-preview',
        component: () => import('@/views/distribution/BatchDetailView.vue'),
        meta: {
          title: '影响预览与逐人匹配',
          group: '分发中心',
          permissions: ['distribute', 'approve', 'track'],
        },
      },
      {
        path: 'distribution/reports',
        name: 'distribution-reports',
        component: () => import('@/views/distribution/ReportsView.vue'),
        meta: {
          title: '对账报表与导出',
          group: '分发中心',
          permissions: ['distribute', 'approve', 'track'],
        },
      },
      {
        path: 'distribution/issues',
        name: 'issues-changes',
        component: () => import('@/views/distribution/IssuesChangesView.vue'),
        props: { defaultTab: 'issues' },
        meta: {
          title: '异常队列与人员变动',
          group: '分发中心',
          permissions: ['distribute', 'track', 'org', 'author'],
        },
      },
      {
        path: 'distribution/changes',
        name: 'distribution-changes',
        component: () => import('@/views/distribution/IssuesChangesView.vue'),
        props: { defaultTab: 'changes' },
        meta: {
          title: '人员变动复核',
          group: '分发中心',
          permissions: ['track', 'org'],
        },
      },
      {
        path: 'distribution/recalls',
        name: 'distribution-recalls',
        component: () => import('@/views/distribution/RecallsView.vue'),
        meta: {
          title: '撤回与处置记录',
          group: '分发中心',
          permissions: ['distribute', 'author', 'track'],
        },
      },
      {
        path: 'distribution/recalls/:id',
        name: 'distribution-recall-detail',
        component: () => import('@/views/distribution/RecallsView.vue'),
        meta: {
          title: '撤回处置详情',
          group: '分发中心',
          permissions: ['distribute', 'author', 'track'],
        },
      },
      {
        path: 'distribution/expiring',
        name: 'distribution-expiring',
        component: () => import('@/views/distribution/ExpiringView.vue'),
        meta: {
          title: '到期与换版提醒',
          group: '分发中心',
          permissions: ['distribute', 'author', 'track'],
        },
      },
      // 阶段 A：企业组织与审计
      {
        path: 'org/imports/new',
        redirect: { name: 'members', query: { import: '1' } },
      },
      {
        path: 'org/members/:memberId(\\d+)?',
        name: 'members',
        component: () => import('@/views/org/MembersView.vue'),
        meta: { title: '成员与批量导入', group: '企业管理', permissions: ['org', 'admin'] },
      },
      {
        path: 'org/products',
        redirect: { name: 'org-dict', query: { kind: 'devices' } },
      },
      {
        path: 'org/dictionaries',
        redirect: { name: 'org-dict', query: { kind: 'jobs' } },
      },
      {
        path: 'org/units',
        name: 'org-dict',
        component: () => import('@/views/org/DictOrgView.vue'),
        meta: { title: '组织、设备与字典', group: '企业管理', permissions: ['org', 'admin'] },
      },
      {
        path: 'org/roles',
        name: 'roles',
        component: () => import('@/views/org/RolesView.vue'),
        meta: { title: '角色与权限', group: '企业管理', permissions: ['admin'] },
      },
      {
        path: 'admin/audit',
        name: 'audit',
        component: () => import('@/views/org/AuditLogsView.vue'),
        meta: { title: '操作审计日志', group: '企业管理', permissions: ['audit', 'admin'] },
      },
      {
        path: '403',
        name: 'forbidden',
        component: () => import('@/views/system/ForbiddenView.vue'),
        meta: { title: '无访问权限', group: '系统提示' },
      },
      {
        path: ':pathMatch(.*)*',
        name: 'not-found',
        component: () => import('@/views/system/NotFoundView.vue'),
        meta: { title: '页面未找到', group: '系统提示' },
      },
    ],
  },
];

export const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior(_to, _from, savedPosition) {
    if (savedPosition) return savedPosition;
    return { top: 0 };
  },
});

registerSessionInvalidatedCallback(() => {
  const current = router.currentRoute.value;
  if (!current.meta.public) {
    void router.replace({
      path: '/login',
      query: { redirect: current.fullPath },
    });
  }
});

router.beforeEach(async (to) => {
  const { isAuthenticated, hydrated } = useAuth();
  if (!hydrated.value) {
    await hydrateSession();
  }

  if (to.meta.public) {
    if (to.path === '/login' && isAuthenticated.value) {
      const redirect = typeof to.query.redirect === 'string' ? to.query.redirect : '/home';
      return /^\/(?![\/\\])/.test(redirect) && !redirect.startsWith('/login') ? redirect : '/home';
    }
    return true;
  }

  if (!isAuthenticated.value) {
    return {
      path: '/login',
      query: { redirect: to.fullPath },
    };
  }

  const requiredPerms = to.meta.permissions as string[] | undefined;
  if (requiredPerms && requiredPerms.length > 0 && !hasAnyPermission(requiredPerms)) {
    return { path: '/403' };
  }

  return true;
});

router.afterEach((to) => {
  const title = (to.meta.title as string) || '工作台';
  document.title = `${title} · 序澜`;
});

export default router;
