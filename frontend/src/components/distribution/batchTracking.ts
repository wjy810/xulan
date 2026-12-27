import type { BatchDetailQuery } from '@/api/distribution';
import type { BatchFilterOptions, BatchRow, GlobalOptions, RemindSkip } from '@/types/domain';
import { formatLanguageLabel } from '@/utils/format';

type StatusKey = 'receipt' | 'notice' | 'exception';
type Labels<K extends StatusKey> = Record<NonNullable<BatchDetailQuery[K]>, string>;

const receiptLabels: Labels<'receipt'> = {
  UNSIGNED: '已发未签',
  UNOPENED: '待打开',
  OPENED_UNSIGNED: '已打开未签',
  OVERDUE: '逾期未签',
  SIGNED: '已签收',
  LATE: '逾期签收',
  NOT_REQUIRED: '无需签收',
  NOT_SENT: '尚未获发',
  NONE: '无签收义务',
};

const noticeLabels: Labels<'notice'> = {
  PENDING: '待发送',
  SENT: '已发送',
  READ: '已发送且已读',
  UNREAD: '已发送未读',
  FAILED: '通知失败',
  NONE: '无发放通知',
};

const exceptionLabels: Labels<'exception'> = {
  ANY: '有异常',
  UNRESOLVED: '未结工单',
  DEVICE: '设备不符',
  LANGUAGE: '语种不符',
  ERROR: '内容勘误',
  UNREADABLE: '无法阅读',
  OTHER: '其他异议',
  COPY: '本地副本处置',
  CORRECTION: '阅读件纠错',
  BLOCKED: '阻塞待核查',
  HELD: '缺译暂缓',
  DELIVERY_FAILED: '发放失败',
  REVIEW: '待重新审批',
  NOTICE_FAILED: '通知失败',
  OVERDUE: '逾期未签',
  EXPIRED_UNSIGNED: '到期未签',
  REVOKED: '已撤回',
  NONE: '无上述异常',
};

export function exceptionText(row: BatchRow) {
  return row.exceptions
    ?.filter((key) => key !== 'UNRESOLVED')
    .map((key) => exceptionLabels[key])
    .join('、');
}

type FilterKey = 'departmentId' | 'deviceId' | 'regionId' | 'jobId' | 'language' | StatusKey;
export type TrackingQuery = Pick<BatchDetailQuery, FilterKey>;
export interface TrackingField {
  key: FilterKey;
  label: string;
  options: { value: number | string; name: string }[];
}

export function trackingFields(
  frozen?: BatchFilterOptions,
  directory?: GlobalOptions | null,
): TrackingField[] {
  const codes = (labels: Record<string, string>) =>
    Object.entries(labels).map(([value, name]) => ({ value, name }));
  const items = (key: 'departments' | 'regions' | 'jobs' | 'devices') =>
    (frozen?.[key] ?? directory?.[key] ?? []).map(({ id, name }) => ({ value: id, name }));
  const languages = frozen?.languages ?? directory?.languages?.map((item) => item.code) ?? [];
  return [
    { key: 'departmentId', label: '部门', options: items('departments') },
    { key: 'deviceId', label: '设备', options: items('devices') },
    {
      key: 'language',
      label: '语种',
      options: languages.map((value) => ({ value, name: formatLanguageLabel(value) })),
    },
    { key: 'regionId', label: '地区', options: items('regions') },
    { key: 'jobId', label: '岗位', options: items('jobs') },
    { key: 'receipt', label: '签收状态', options: codes(receiptLabels) },
    { key: 'notice', label: '通知状态', options: codes(noticeLabels) },
    { key: 'exception', label: '异常类型', options: codes(exceptionLabels) },
  ];
}

export function updateTracking(
  query: TrackingQuery,
  field: TrackingField,
  event: Event,
): TrackingQuery {
  const select = event.target;
  if (!(select instanceof HTMLSelectElement)) return query;
  const choice = field.options.find((option) => String(option.value) === select.value);
  // The parent may first ask the operator to clear an explicit selection.
  select.value = String(query[field.key] ?? '');
  return { ...query, [field.key]: choice?.value };
}

export function filterSummary(
  filters: BatchDetailQuery,
  frozen?: BatchFilterOptions,
  directory?: GlobalOptions | null,
) {
  return trackingFields(frozen, directory).flatMap((field) => {
    const value = filters[field.key];
    if (value == null || value === '') return [];
    const choice = field.options.find((option) => String(option.value) === String(value));
    return [
      field.label +
        ' ' +
        (choice?.name ??
          (field.key === 'language' ? formatLanguageLabel(String(value)) : '#' + value)),
    ];
  });
}

const skipLabels: Record<RemindSkip, string> = {
  SIGNED: '已签',
  NOT_SENT: '未发',
  NOT_REQUIRED: '无需签收',
  INACTIVE: '授权失效',
  RECENT: '24 小时内已提醒',
  OUT_OF_SCOPE: '无催签权限',
  CLOSED: '跟进已结束',
};

export function reminderSummary(rows: BatchRow[]) {
  const counts = new Map<string, number>();
  for (const row of rows) {
    if (row.canRemind) continue;
    const reason = row.remindSkip ? skipLabels[row.remindSkip] : '不可催签';
    counts.set(reason, (counts.get(reason) ?? 0) + 1);
  }
  return Array.from(counts, ([name, count]) => name + ' ' + count + ' 项').join('、');
}
