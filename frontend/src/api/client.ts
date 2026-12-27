import { ApiError, type ApiErrorPayload } from '@/types/api';
import { commandSlot, findPending, finished, remember } from './recovery';

export type HttpMethod = 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';

export interface RequestOptions {
  method?: HttpMethod;
  body?: unknown;
  query?: Record<string, string | number | boolean | null | undefined>;
  headers?: Record<string, string>;
  signal?: AbortSignal;
  /** 浏览器发送 multipart 请求的字节进度。100 表示已发出，需等服务端校验。 */
  onUploadProgress?: (percent: number) => void;
  /** 超时重试时传入原请求编号，保证幂等 */
  requestId?: string;
  /** 静默处理 401（用于启动时探测 /api/me），不触发全局失效回调 */
  suppressUnauthorizedHandler?: boolean;
  /** 显式跳过 CSRF 头（仅用于登录与首次激活端点） */
  skipCsrf?: boolean;
}

type CsrfProvider = () => string | null;
type UnauthorizedHandler = () => void;

let csrfProvider: CsrfProvider = () => null;
let unauthorizedHandler: UnauthorizedHandler | null = null;

export function configureApiClient(hooks: {
  getCsrfToken: CsrfProvider;
  onUnauthorized?: UnauthorizedHandler;
}): void {
  csrfProvider = hooks.getCsrfToken;
  unauthorizedHandler = hooks.onUnauthorized ?? null;
}

const WRITE_METHODS = new Set<HttpMethod>(['POST', 'PUT', 'PATCH', 'DELETE']);

function isPublicAuthWriteEndpoint(path: string): boolean {
  const cleanPath = path.split('?')[0] ?? path;
  return cleanPath === '/api/login' || cleanPath === '/api/activate';
}

export function buildUrl(path: string, query?: RequestOptions['query']): string {
  if (!query) return path;
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(query)) {
    if (value !== undefined && value !== null && value !== '') {
      params.set(key, String(value));
    }
  }
  const qs = params.toString();
  if (!qs) return path;
  return path.includes('?') ? `${path}&${qs}` : `${path}?${qs}`;
}

export function generateRequestId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return `req-${Date.now()}-${Math.random().toString(16).slice(2, 10)}`;
}

async function parseErrorBody(response: Response): Promise<Partial<ApiErrorPayload>> {
  const contentType = response.headers.get('content-type') ?? '';
  if (!contentType.includes('application/json')) {
    return {};
  }
  try {
    const data: unknown = await response.json();
    if (data && typeof data === 'object') {
      return data as Partial<ApiErrorPayload>;
    }
    return {};
  } catch {
    return {};
  }
}

/** Protected binary reads use the same session invalidation path as JSON reads. */
export async function protectedContent(
  path: string,
  signal: AbortSignal,
  method: 'GET' | 'HEAD' = 'GET',
): Promise<Response> {
  const session = csrfProvider();
  const response = await fetch(path, {
    method,
    credentials: 'same-origin',
    signal,
    cache: 'no-store',
    redirect: 'error',
  });
  if (signal.aborted || session !== csrfProvider())
    throw new DOMException('请求失效', 'AbortError');
  if (response.status === 401) unauthorizedHandler?.();
  return response;
}

interface SaveHandle {
  createWritable(): Promise<WritableStream<Uint8Array>>;
}
type SavePicker = (options: { suggestedName: string }) => Promise<SaveHandle>;

/** A denial is handled by the calling page and never replaces the reader with JSON. */
export async function downloadProtected(
  path: string,
  file: { name: string; size: number },
  signal: AbortSignal,
): Promise<void> {
  const current = csrfProvider();
  const picker = (window as Window & { showSaveFilePicker?: SavePicker }).showSaveFilePicker;
  const handle =
    picker && file.size > 16 * 1024 * 1024
      ? await picker.call(window, { suggestedName: file.name })
      : null;
  if (signal.aborted || current !== csrfProvider()) return;
  const response = await protectedContent(path, signal);
  if (!response.ok) {
    const error = await parseErrorBody(response);
    throw new ApiError({
      status: response.status,
      code: error.code ?? 'DOWNLOAD_FAILED',
      message: error.message ?? '下载失败，请稍后重试',
      traceId: error.traceId,
    });
  }
  if (handle && response.body) {
    const target = await handle.createWritable();
    await response.body.pipeTo(target, { signal });
    return;
  }
  const blob = await response.blob();
  if (signal.aborted || current !== csrfProvider()) return;
  if (blob.size !== file.size) throw new Error('下载未完成，请重新获取阅读件');
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = file.name;
  try {
    link.click();
  } finally {
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
}

async function findResult<T>(
  id: string,
  session: string | null,
): Promise<{ result: T } | undefined> {
  if (!session || session !== csrfProvider()) return;
  try {
    const response = await fetch('/api/requests/' + encodeURIComponent(id), {
      credentials: 'same-origin',
      cache: 'no-store',
      signal: AbortSignal.timeout(5000),
    });
    if (session !== csrfProvider()) return;
    if (response.status === 401) unauthorizedHandler?.();
    if (!response.ok) return;
    const item: { operation?: string; result?: T } = await response.json();
    if (item.operation && item.result !== undefined && session === csrfProvider())
      return { result: item.result };
  } catch {
    /* The same identifier remains pending until a confirmed result. */
  }
}

/** XHR exposes the real upload events. Validation and request recovery stay in apiRequest. */
function sendForm(
  url: string,
  body: FormData,
  headers: Record<string, string>,
  signal: AbortSignal,
  progress: (percent: number) => void,
): Promise<Response> {
  return new Promise((resolve, reject) => {
    if (signal.aborted) {
      reject(signal.reason);
      return;
    }
    const xhr = new XMLHttpRequest();
    const abort = () => xhr.abort();
    const failed = () => reject(new TypeError('上传连接中断'));
    xhr.open('POST', url);
    for (const [header, value] of Object.entries(headers)) xhr.setRequestHeader(header, value);
    xhr.upload.onprogress = (event) => {
      if (!signal.aborted && event.lengthComputable && event.total > 0)
        progress(Math.min(100, Math.floor((100 * event.loaded) / event.total)));
    };
    xhr.upload.onload = () => {
      if (!signal.aborted) progress(100);
    };
    xhr.onload = () => {
      if (xhr.status < 200) {
        failed();
        return;
      }
      const type = xhr.getResponseHeader('Content-Type') ?? '';
      resolve(
        new Response([204, 205, 304].includes(xhr.status) ? null : xhr.responseText, {
          status: xhr.status,
          headers: { 'Content-Type': type },
        }),
      );
    };
    xhr.onerror = failed;
    xhr.ontimeout = failed;
    xhr.onabort = () => reject(signal.reason ?? new DOMException('已取消上传', 'AbortError'));
    xhr.onloadend = () => signal.removeEventListener('abort', abort);
    signal.addEventListener('abort', abort, { once: true });
    try {
      xhr.send(body);
    } catch (err) {
      signal.removeEventListener('abort', abort);
      reject(err);
    }
  });
}

export async function apiRequest<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const method: HttpMethod = options.method ?? 'GET';
  const isWrite = WRITE_METHODS.has(method);
  const publicAuthWrite = isPublicAuthWriteEndpoint(path);

  const headers: Record<string, string> = {
    Accept: 'application/json',
    ...options.headers,
  };

  const session = csrfProvider();
  let requestId: string | undefined;
  if (isWrite && !publicAuthWrite) {
    requestId = options.requestId ?? generateRequestId();
    headers['X-Request-Id'] = requestId;
    if (!options.skipCsrf) {
      if (session) {
        headers['X-CSRF-Token'] = session;
      }
    }
  } else if (options.requestId) {
    requestId = options.requestId;
    headers['X-Request-Id'] = requestId;
  }

  let bodyInit: BodyInit | undefined;
  if (options.body !== undefined) {
    if (options.body instanceof FormData) {
      bodyInit = options.body;
    } else {
      headers['Content-Type'] = 'application/json';
      bodyInit = JSON.stringify(options.body);
    }
  } else if (isWrite && !publicAuthWrite) {
    headers['Content-Type'] = 'application/json';
    bodyInit = '{}';
  }

  const url = buildUrl(path, options.query);
  const canRecover = Boolean(
    isWrite &&
    requestId &&
    !publicAuthWrite &&
    session &&
    ![
      '/api/profile',
      '/api/logout',
      '/api/imports',
      '/api/imports/columns',
      '/api/assets/organize-preview',
    ].includes(path),
  );
  const slot = canRecover && !options.requestId ? await commandSlot(url, bodyInit, session) : null;
  const previous = findPending(slot);
  if (previous) {
    requestId = previous;
    headers['X-Request-Id'] = previous;
    const saved = await findResult<T>(previous, session);
    if (saved) {
      finished(slot, previous);
      return saved.result;
    }
  }
  if (options.signal?.aborted || (session && session !== csrfProvider()))
    throw new DOMException('请求失效', 'AbortError');
  if (requestId) remember(slot, requestId);
  const timer = AbortSignal.timeout(bodyInit instanceof FormData ? 600000 : 35000);
  const signal = options.signal ? AbortSignal.any([options.signal, timer]) : timer;
  let response: Response;
  let responseText: string | undefined;
  try {
    response =
      method === 'POST' && bodyInit instanceof FormData && options.onUploadProgress
        ? await sendForm(url, bodyInit, headers, signal, options.onUploadProgress)
        : await fetch(url, { method, headers, body: bodyInit, credentials: 'same-origin', signal });
    if (response.ok && response.status !== 204) responseText = await response.text();
    if (options.signal?.aborted || (session && !publicAuthWrite && session !== csrfProvider()))
      throw new DOMException('请求失效', 'AbortError');
    if (canRecover && [502, 504].includes(response.status)) throw new Error('响应未到达');
  } catch (err) {
    if (
      options.signal?.aborted ||
      (err instanceof DOMException && err.name === 'AbortError' && !timer.aborted)
    )
      throw err;
    if (canRecover && requestId) {
      const saved = await findResult<T>(requestId, session);
      if (saved) {
        finished(slot, requestId);
        return saved.result;
      }
    }
    throw new ApiError({
      status: 0,
      code: 'NETWORK_ERROR',
      message: slot
        ? '暂时无法确认操作结果。请在网络恢复后用原内容重试，系统将核对原请求。'
        : '连接中断，请检查网络或服务状态。',
      requestId,
    });
  }

  if (!response.ok) {
    if (requestId && response.status < 500 && response.status !== 408) finished(slot, requestId);
    const payload = await parseErrorBody(response);
    const code =
      payload.code ??
      (response.status === 401
        ? 'UNAUTHORIZED'
        : response.status === 403
          ? 'ACCESS_DENIED'
          : 'UNKNOWN_ERROR');
    const message =
      payload.message ??
      (response.status === 401
        ? '登录状态已失效，请重新登录。'
        : response.status === 403
          ? '当前账号无权执行该操作。'
          : response.status >= 500
            ? '服务暂时不可用，请稍后重试。'
            : `请求失败（HTTP ${response.status}）`);

    if (
      response.status === 401 &&
      session === csrfProvider() &&
      !publicAuthWrite &&
      !options.suppressUnauthorizedHandler
    ) {
      unauthorizedHandler?.();
    }

    throw new ApiError({
      status: response.status,
      code,
      message,
      traceId: payload.traceId,
      fields: payload.fields,
      requestId,
    });
  }

  if (requestId) finished(slot, requestId);
  if (!responseText) return undefined as T;
  return JSON.parse(responseText) as T;
}

export const http = {
  get<T>(path: string, options?: Omit<RequestOptions, 'method' | 'body'>): Promise<T> {
    return apiRequest<T>(path, { ...options, method: 'GET' });
  },
  post<T>(
    path: string,
    body?: unknown,
    options?: Omit<RequestOptions, 'method' | 'body'>,
  ): Promise<T> {
    return apiRequest<T>(path, { ...options, method: 'POST', body });
  },
};
