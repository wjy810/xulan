export type BusinessErrorCode =
  | 'ACCESS_DENIED'
  | 'STALE_SNAPSHOT'
  | 'PROFILE_INCOMPLETE'
  | 'VERSION_CONFLICT'
  | 'TRANSLATION_PENDING'
  | 'FILE_UNAVAILABLE'
  | 'TARGET_CHANGED'
  | 'DELIVERY_FAILED'
  | 'NOTICE_FAILED'
  | 'GRANT_EXPIRED'
  | 'UNAUTHORIZED'
  | 'VALIDATION_ERROR'
  | 'CONFLICT'
  | 'NETWORK_ERROR'
  | 'UNKNOWN_ERROR'
  | (string & {});

export interface ApiErrorPayload {
  code: BusinessErrorCode;
  message: string;
  traceId?: string;
  fields?: Record<string, string>;
}

export class ApiError extends Error {
  readonly status: number;
  readonly code: BusinessErrorCode;
  readonly traceId: string | undefined;
  readonly fields: Record<string, string> | undefined;
  readonly requestId: string | undefined;

  constructor(params: {
    status: number;
    code: BusinessErrorCode;
    message: string;
    traceId?: string;
    fields?: Record<string, string>;
    requestId?: string;
  }) {
    super(params.message);
    this.name = 'ApiError';
    this.status = params.status;
    this.code = params.code;
    this.traceId = params.traceId;
    this.fields = params.fields;
    this.requestId = params.requestId;
  }
}

export interface PageQuery {
  q?: string;
  page?: number;
  size?: number;
}

export interface PageResponse<T> {
  items: T[];
  total: number;
  page: number;
  size: number;
}

export interface IdResult {
  id: number;
  token?: string;
}
