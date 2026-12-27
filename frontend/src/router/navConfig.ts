export interface NavItemConfig {
  id: string;
  label: string;
  to: string;
  icon:
    | 'home'
    | 'tasks'
    | 'inbox'
    | 'book'
    | 'check'
    | 'folder'
    | 'files'
    | 'archive'
    | 'languages'
    | 'stamp'
    | 'sliders'
    | 'send'
    | 'chart'
    | 'alert'
    | 'users'
    | 'building'
    | 'shield'
    | 'activity'
    | 'settings';
  /** 空数组表示所有已登录员工均可进入 */
  permissions?: string[];
  matchPrefix?: string;
}

export interface NavGroupConfig {
  id: string;
  title: string;
  items: NavItemConfig[];
}

export const NAV_GROUPS: NavGroupConfig[] = [
  {
    id: 'personal',
    title: '个人工作区',
    items: [
      { id: 'home', label: '工作台', to: '/home', icon: 'home' },
      { id: 'tasks', label: '待办与消息', to: '/tasks', icon: 'tasks' },
      {
        id: 'work-files',
        label: '我的工作文件',
        to: '/work/files',
        icon: 'folder',
        permissions: ['assets', 'author', 'review', 'translate', 'proofread', 'distribute'],
      },
      { id: 'inbox', label: '收件箱', to: '/inbox', icon: 'inbox', matchPrefix: '/inbox' },
      { id: 'my-assets', label: '我的资料', to: '/my/assets', icon: 'book' },
      { id: 'my-receipts', label: '我的签收', to: '/me/receipts', icon: 'check' },
    ],
  },
  {
    id: 'assets',
    title: '资产管理',
    items: [
      {
        id: 'assets-lib',
        label: '统一资产库',
        to: '/assets',
        icon: 'folder',
        permissions: ['assets', 'author', 'review', 'distribute'],
        matchPrefix: '/assets',
      },
      {
        id: 'files-storage',
        label: '文件与存储',
        to: '/files/transfers',
        icon: 'files',
        permissions: ['upload', 'author', 'translate', 'admin'],
      },
      {
        id: 'assets-archive',
        label: '归档库',
        to: '/assets/archive',
        icon: 'archive',
        permissions: ['author'],
      },
    ],
  },
  {
    id: 'collab',
    title: '协作与审校',
    items: [
      {
        id: 'approvals',
        label: '审批中心',
        to: '/approvals',
        icon: 'stamp',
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
      {
        id: 'translations',
        label: '翻译与校对',
        to: '/translations',
        icon: 'languages',
        permissions: ['translate', 'proofread', 'author'],
      },
    ],
  },
  {
    id: 'distribution',
    title: '分发中心',
    items: [
      {
        id: 'batches',
        label: '分发批次',
        to: '/distribution/batches',
        icon: 'send',
        permissions: ['distribute', 'approve', 'track'],
        matchPrefix: '/distribution/batches',
      },
      {
        id: 'reports',
        label: '对账报表',
        to: '/distribution/reports',
        icon: 'chart',
        permissions: ['distribute', 'approve', 'track'],
      },
      {
        id: 'policies',
        label: '分发策略模板',
        to: '/distribution/policies',
        icon: 'sliders',
        permissions: ['distribute'],
      },
      {
        id: 'issues',
        label: '异常与变动复核',
        to: '/distribution/issues',
        icon: 'alert',
        permissions: ['distribute', 'track', 'org', 'author'],
      },
      {
        id: 'recalls',
        label: '撤回与处置记录',
        to: '/distribution/recalls',
        icon: 'shield',
        permissions: ['distribute', 'author', 'track'],
        matchPrefix: '/distribution/recalls',
      },
      {
        id: 'expiring',
        label: '到期与换版提醒',
        to: '/distribution/expiring',
        icon: 'activity',
        permissions: ['distribute', 'author', 'track'],
      },
    ],
  },
  {
    id: 'org',
    title: '企业管理',
    items: [
      {
        id: 'members',
        label: '成员与批量导入',
        to: '/org/members',
        icon: 'users',
        permissions: ['org', 'admin'],
      },
      {
        id: 'org-dict',
        label: '组织、设备与字典',
        to: '/org/units',
        icon: 'building',
        permissions: ['org', 'admin'],
      },
      {
        id: 'roles',
        label: '角色与权限',
        to: '/org/roles',
        icon: 'shield',
        permissions: ['admin'],
      },
      {
        id: 'audit',
        label: '操作审计日志',
        to: '/admin/audit',
        icon: 'activity',
        permissions: ['audit', 'admin'],
      },
      {
        id: 'settings',
        label: '账户与企业设置',
        to: '/settings/profile',
        icon: 'settings',
      },
    ],
  },
];
