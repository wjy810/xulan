import type { PersonalIssue } from '@/types/domain';

export const issueTypes: Record<string, string> = {
  DEVICE: '设备不符',
  LANGUAGE: '语种不符',
  ERROR: '内容勘误',
  UNREADABLE: '无法阅读',
  OTHER: '其他异议',
  COPY: '本地副本处置',
  CORRECTION: '阅读件纠错',
};
export const issueStatuses: Record<PersonalIssue['status'], string> = {
  OPEN: '待处理',
  PROCESSING: '处理中',
  RESOLVED: '已解决',
  CLOSED: '已关闭',
};
