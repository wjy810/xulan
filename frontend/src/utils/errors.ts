import type { ApiError, BusinessErrorCode } from '@/types/api';

export interface ErrorGuidance {
  title: string;
  actionHint: string;
  retryable: boolean;
}

const ERROR_GUIDANCE_MAP: Record<string, ErrorGuidance> = {
  INVALID_INPUT: {
    title: '请检查填写内容',
    actionHint: '更正提示的问题后重新提交。',
    retryable: false,
  },
  FROZEN_REVISION: {
    title: '当前草稿已冻结',
    actionHint: '可从冻结版本复制为新草稿。',
    retryable: false,
  },
  ACCESS_DENIED: {
    title: '暂无操作权限',
    actionHint: '请返回列表或联系具备管理范围的负责人核实授权。',
    retryable: false,
  },
  STALE_SNAPSHOT: {
    title: '内容或预览快照已变化',
    actionHint: '请刷新最新状态并核对差异后重新预览或提交。',
    retryable: true,
  },
  PROFILE_INCOMPLETE: {
    title: '人员基础资料不完整',
    actionHint: '员工机型、主管或工作语言无法确定，请交给组织管理员核实完善。',
    retryable: false,
  },
  VERSION_CONFLICT: {
    title: '同一适用范围存在版本冲突',
    actionHint: '请查看冲突修订版并补齐明确的替代关系后再继续。',
    retryable: false,
  },
  TRANSLATION_PENDING: {
    title: '目标语种尚未通过校对',
    actionHint: '请查看或创建对应翻译任务，当前明细将保持暂缓状态。',
    retryable: false,
  },
  FILE_UNAVAILABLE: {
    title: '文件当前不可用',
    actionHint: '文件可能处理失败、已被停用或暂不可读，请核对文件状态或提交新修订。',
    retryable: true,
  },
  TARGET_CHANGED: {
    title: '接收对象状态已变化',
    actionHint: '员工可能已调岗、离职或名单发生扩大，请核对原名单与现状差异。',
    retryable: false,
  },
  DELIVERY_FAILED: {
    title: '个人发放未一致完成',
    actionHint: '请查看失败步骤，并按原明细编号发起发放重试。',
    retryable: true,
  },
  NOTICE_FAILED: {
    title: '站内通知投递失败',
    actionHint: '有效授权与收件记录已保留，请仅重试通知发送。',
    retryable: true,
  },
  GRANT_EXPIRED: {
    title: '当前授权已失效',
    actionHint: '该版本可能已到期、撤回或被替代，请停止旧版操作并查看当前有效版本。',
    retryable: false,
  },
  UNAUTHORIZED: {
    title: '登录状态已失效',
    actionHint: '请重新登录企业账号以继续操作。',
    retryable: false,
  },
  NETWORK_ERROR: {
    title: '服务连接异常',
    actionHint: '无法连接到后端服务，请确认服务可用后重试；写操作重试将沿用原请求编号。',
    retryable: true,
  },
};

export function getErrorGuidance(code: BusinessErrorCode): ErrorGuidance {
  return (
    ERROR_GUIDANCE_MAP[code] ?? {
      title: '请求未能完成',
      actionHint: '请核对输入条件或稍后重试，必要时携带追踪编号联系管理员。',
      retryable: true,
    }
  );
}

export function formatErrorMessage(err: unknown): {
  code: BusinessErrorCode;
  message: string;
  traceId?: string;
  requestId?: string;
  guidance: ErrorGuidance;
} {
  if (err && typeof err === 'object' && 'code' in err && 'message' in err) {
    const apiErr = err as ApiError;
    return {
      code: apiErr.code,
      message: apiErr.message || '请求处理失败',
      traceId: apiErr.traceId,
      requestId: apiErr.requestId,
      guidance: getErrorGuidance(apiErr.code),
    };
  }
  return {
    code: 'UNKNOWN_ERROR',
    message: err instanceof Error ? err.message : '发生未知错误，请稍后重试',
    guidance: getErrorGuidance('UNKNOWN_ERROR'),
  };
}
