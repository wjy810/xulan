import type { BadgeTone, BatchApprovalSnapshot } from '@/types/domain';

/** 旧审批快照只有义务数，不能用它推算人数。 */
export function formatBatchImpact(
  snapshot: Pick<BatchApprovalSnapshot, 'personStats' | 'stats'> | null | undefined,
  key: 'ready' | 'held' | 'kept' | 'excluded' | 'original',
): string {
  const items = snapshot?.stats?.[key];
  if (items == null) return '—';
  const people = snapshot?.personStats?.[key];
  return people == null ? `${items} 项` : `${people} 人 · ${items} 项`;
}

/**
 * 格式化百分比：按 requirements.md 2.6.4 口径，分母为 0 显示“不适用”，否则保留一位小数。
 */
export function formatRate(numerator: number, denominator: number): string {
  if (!Number.isFinite(denominator) || denominator <= 0) {
    return '不适用';
  }
  return `${((numerator / denominator) * 100).toFixed(1)}%`;
}

/**
 * 后端 Stats 返回的 coverage/signRate/completion（0-100 或 null）格式化。
 */
export function formatServerPercent(value: number | null | undefined): string {
  if (value === null || value === undefined || !Number.isFinite(value)) {
    return '不适用';
  }
  return `${value.toFixed(1)}%`;
}

export function formatDateTime(isoString: string | null | undefined, timezone?: string): string {
  if (!isoString) {
    return '—';
  }
  const date = new Date(isoString);
  if (Number.isNaN(date.getTime())) {
    return isoString;
  }
  try {
    return new Intl.DateTimeFormat('zh-CN', {
      timeZone: timezone || undefined,
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      hour12: false,
    }).format(date);
  } catch {
    return date.toLocaleString('zh-CN', { hour12: false });
  }
}

export function formatFileSize(bytes: number | null | undefined): string {
  if (bytes === null || bytes === undefined || !Number.isFinite(bytes) || bytes < 0) {
    return '—';
  }
  if (bytes < 1024) return `${bytes} B`;
  const kb = bytes / 1024;
  if (kb < 1024) return `${kb.toFixed(1)} KB`;
  const mb = kb / 1024;
  if (mb < 1024) return `${mb.toFixed(1)} MB`;
  return `${(mb / 1024).toFixed(2)} GB`;
}

export function formatRoleLabel(role: string): string {
  const map: Record<string, string> = {
    ADMIN: '企业管理员',
    ORG: '组织管理员',
    OWNER: '资料负责人',
    REVIEWER: '技术审核人',
    TRANSLATOR: '翻译人员',
    PROOFREADER: '语言校对人',
    DISTRIBUTOR: '分发专员',
    APPROVER: '售后负责人',
    SUPERVISOR: '区域主管',
    EMPLOYEE: '员工',
  };
  return map[role] ?? role;
}

export function formatLanguageLabel(code: string | null | undefined): string {
  if (!code) return '未登记';
  const map: Record<string, string> = {
    zh: '简体中文',
    en: '英语',
    ja: '日语',
  };
  return map[code] ?? code;
}

export function formatAssetType(type: string): string {
  const map: Record<string, string> = {
    MANUAL: '技术手册',
    POLICY: '规范制度',
    IMAGE: '图片素材',
    VIDEO: '培训视频',
    OTHER: '其他资料',
  };
  return map[type] ?? type;
}

export function formatAssetLevel(level: string): { label: string; tone: BadgeTone } {
  if (level === 'RESTRICTED') return { label: '受限', tone: 'warning' };
  return { label: '内部', tone: 'info' };
}

export function formatStatusBadge(status: string): { label: string; tone: BadgeTone } {
  const map: Record<string, { label: string; tone: BadgeTone }> = {
    // 成员与通用
    ACTIVE: { label: '有效', tone: 'success' },
    PENDING: { label: '待处理', tone: 'info' },
    DISABLED: { label: '已停用', tone: 'danger' },
    ARCHIVED: { label: '已归档', tone: 'neutral' },

    // 修订与审校
    DRAFT: { label: '草稿', tone: 'neutral' },
    FROZEN: { label: '已冻结待送审', tone: 'info' },
    REVIEW: { label: '审核中', tone: 'warning' },
    APPROVED: { label: '已通过', tone: 'success' },
    RETURNED: { label: '已退回', tone: 'danger' },
    OPEN: { label: '待处理', tone: 'info' },
    CANCELLED: { label: '已取消', tone: 'neutral' },
    STALE: { label: '快照失效', tone: 'warning' },

    // 批次状态
    SCHEDULED: { label: '待生效', tone: 'info' },
    RUNNING: { label: '执行中', tone: 'info' },
    PARTIAL: { label: '部分完成', tone: 'warning' },
    DELIVERED: { label: '发放完成', tone: 'success' },
    STOPPED: { label: '已终止', tone: 'danger' },
    DISCARDED: { label: '已作废', tone: 'neutral' },
    RESCHEDULE: { label: '待重新排期', tone: 'warning' },
    CLOSED: { label: '正常结案', tone: 'success' },
    EXCEPTION: { label: '终止有例外', tone: 'warning' },

    // 预览结果
    READY: { label: '可发', tone: 'success' },
    HELD: { label: '缺译暂缓', tone: 'warning' },
    KEEP: { label: '保留旧版', tone: 'neutral' },
    EXCLUDE: { label: '已排除', tone: 'neutral' },
    BLOCK: { label: '阻塞待核查', tone: 'danger' },

    // 发放、通知、访问权
    FAILED: { label: '失败', tone: 'danger' },
    SENT: { label: '已发送', tone: 'success' },
    REVOKED: { label: '已撤回', tone: 'danger' },
    EXPIRED: { label: '已到期', tone: 'neutral' },
    REPLACED: { label: '已被替代', tone: 'neutral' },
    NONE: { label: '无', tone: 'neutral' },
    RESOLVED: { label: '已解决', tone: 'success' },
    BOUND: { label: '已绑定', tone: 'success' },
    PROCESSING: { label: '处理中', tone: 'info' },
  };
  return map[status] ?? { label: status, tone: 'neutral' };
}

export function formatTaskType(type: string): string {
  const labels: Record<string, string> = {
    BATCH: '分发',
    ASSET: '资料',
    APPROVAL: '审批',
    TRANSLATION: '翻译',
    ISSUE: '异常',
    SIGN: '签收',
    CHANGE: '人员变动',
    COMMENT: '批注',
    REASSIGN: '待改派',
  };
  return labels[type] ?? '工作事项';
}

export function formatApprovalType(type: string): string {
  const map: Record<string, string> = {
    SOURCE: '源稿技术审核',
    TRANSLATION: '语种译本校对',
    BATCH: '初发批次审批',
    SUPPLEMENT: '缺译增量补发',
  };
  return map[type] ?? type;
}
