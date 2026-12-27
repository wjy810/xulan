import type { BatchMetric, BatchRow } from '@/types/domain';

export const metricLabels: Record<BatchMetric, string> = {
  original: '原始应发',
  current: '当前应发',
  ready: '首批可发',
  held: '缺译暂缓',
  kept: '保留原版',
  excluded: '已排除',
  blocked: '待核查',
  delivered: '已发放',
  failed: '发放失败',
  cancelled: '已取消',
  signed: '已签收',
  opened: '已打开',
  overdue: '逾期未签',
  recalled: '已撤回',
  toRemind: '应催签',
  requiredSent: '已发应签',
  requiredCurrent: '全体应签',
  active: '当前有效',
  pending: '待执行',
  unsigned: '已发未签',
  expired: '已到期',
  replaced: '已被替代',
  noticeFailed: '通知失败',
  openedUnsigned: '打开未签',
  expiredUnsigned: '到期未签',
  readyReplacing: '可发且替换旧版',
  remindNow: '当前可催办',
  late: '逾期签收',
  downloaded: '已下载',
  gaps: '旧版失效缺口',
  retiredLinks: '涉及旧版失效',
};

/** 汇总及下钻资格均来自服务端同一统计时刻。 */
export function matchesMetric(
  row: BatchRow,
  key: BatchMetric | '',
  unit: 'people' | 'obligations',
): boolean {
  if (!key) return true;
  const keys = unit === 'people' ? row.personMetrics : row.obligationMetrics;
  return keys?.includes(key) ?? false;
}

export function matchesReportKeyword(row: BatchRow, value: string): boolean {
  const term = value.trim().toLowerCase();
  if (!term) return true;
  return [
    row.employeeNo,
    row.name,
    row.department,
    row.job,
    row.device,
    row.fileName,
    row.reason,
    row.source,
  ]
    .join(' ')
    .toLowerCase()
    .includes(term);
}
