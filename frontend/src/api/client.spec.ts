import { afterEach, describe, expect, it, vi } from 'vitest';
import { apiRequest, configureApiClient, protectedContent } from '@/api/client';
import { ApiError } from '@/types/api';

describe('apiRequest 契约与认证头约束 (AT-02 / Q01 / Q02)', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    sessionStorage.clear();
    vi.restoreAllMocks();
    configureApiClient({ getCsrfToken: () => null });
  });

  it('登录写请求不附加 X-CSRF-Token 与 X-Request-Id，且使用 same-origin Cookie', async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ id: 1, csrf: 'token-1' }), {
        status: 200,
        headers: { 'content-type': 'application/json' },
      }),
    );
    vi.stubGlobal('fetch', fetchMock);
    configureApiClient({ getCsrfToken: () => 'existing-csrf' });

    await apiRequest('/api/login', {
      method: 'POST',
      body: { tenantCode: 'HAILAN', employeeNo: 'E001', password: 'secret' },
    });

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    const headers = init.headers as Record<string, string>;
    expect(init.credentials).toBe('same-origin');
    expect(headers['X-CSRF-Token']).toBeUndefined();
    expect(headers['X-Request-Id']).toBeUndefined();
  });

  it('非登录写请求自动携带 X-CSRF-Token 与 UUID X-Request-Id，并支持重试复用同请求号', async () => {
    const fetchMock = vi.fn().mockImplementation(() =>
      Promise.resolve(
        new Response(JSON.stringify({ id: 31 }), {
          status: 200,
          headers: { 'content-type': 'application/json' },
        }),
      ),
    );
    vi.stubGlobal('fetch', fetchMock);
    configureApiClient({ getCsrfToken: () => 'csrf-abc-123' });

    await apiRequest('/api/batches/31/preview', { method: 'POST', body: {} });
    const [, init1] = fetchMock.mock.calls[0] as [string, RequestInit];
    const headers1 = init1.headers as Record<string, string>;
    expect(headers1['X-CSRF-Token']).toBe('csrf-abc-123');
    expect(headers1['X-Request-Id']).toMatch(/^[0-9a-f-]{12,}$/i);

    await apiRequest('/api/batches/31/preview', {
      method: 'POST',
      body: {},
      requestId: 'fixed-retry-id-001',
    });
    const [, init2] = fetchMock.mock.calls[1] as [string, RequestInit];
    const headers2 = init2.headers as Record<string, string>;
    expect(headers2['X-Request-Id']).toBe('fixed-retry-id-001');
  });

  it('非登录接口返回 401 时触发会话失效回调并抛出带 traceId 的 ApiError', async () => {
    const onUnauthorized = vi.fn();
    configureApiClient({ getCsrfToken: () => 'csrf-1', onUnauthorized });

    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        new Response(
          JSON.stringify({
            code: 'UNAUTHORIZED',
            message: '会话已停用',
            traceId: 'trace-401-xyz',
          }),
          { status: 401, headers: { 'content-type': 'application/json' } },
        ),
      ),
    );

    await expect(apiRequest('/api/home')).rejects.toMatchObject({
      name: 'ApiError',
      status: 401,
      code: 'UNAUTHORIZED',
      traceId: 'trace-401-xyz',
    } satisfies Partial<ApiError>);

    expect(onUnauthorized).toHaveBeenCalledTimes(1);
  });
  it('Q02 响应中断先按原请求号查已落库结果，不盲目重发写请求', async () => {
    configureApiClient({ getCsrfToken: () => 'session-A' });
    const mock = vi
      .fn()
      .mockRejectedValueOnce(new TypeError('offline'))
      .mockResolvedValueOnce(
        Response.json({ operation: 'batch.save.null', result: { id: 12, version: 1 } }),
      );
    vi.stubGlobal('fetch', mock);
    const result = await apiRequest('/api/batches', {
      method: 'POST',
      body: { title: '仅供测试' },
    });
    const id = mock.mock.calls[0]?.[1].headers['X-Request-Id'];
    expect(result).toEqual({ id: 12, version: 1 });
    expect(mock.mock.calls[1]?.[0]).toBe('/api/requests/' + id);
    expect(mock).toHaveBeenCalledTimes(2);
    expect(sessionStorage.length).toBe(0);
  });

  it('Q02 无法查询时手工重试沿用原编号，成功后同输入开启新操作', async () => {
    configureApiClient({ getCsrfToken: () => 'session-B' });
    const mock = vi
      .fn()
      .mockRejectedValueOnce(new TypeError('offline'))
      .mockRejectedValueOnce(new TypeError('offline'))
      .mockResolvedValueOnce(new Response('{}', { status: 404 }))
      .mockResolvedValueOnce(Response.json({ id: 1 }))
      .mockResolvedValueOnce(Response.json({ id: 2 }));
    vi.stubGlobal('fetch', mock);
    const send = () =>
      apiRequest('/api/assets', { method: 'POST', body: { title: '仅供验证的标题' } });
    await expect(send()).rejects.toMatchObject({ code: 'NETWORK_ERROR' });
    const id = mock.mock.calls[0]?.[1].headers['X-Request-Id'];
    expect(JSON.stringify(sessionStorage)).not.toMatch(/session-B|仅供验证/);
    expect(await send()).toEqual({ id: 1 });
    expect(mock.mock.calls[2]?.[0]).toBe('/api/requests/' + id);
    expect(mock.mock.calls[3]?.[1].headers['X-Request-Id']).toBe(id);
    expect(await send()).toEqual({ id: 2 });
    expect(mock.mock.calls[4]?.[1].headers['X-Request-Id']).not.toBe(id);
  });

  it('AT-02 读取文件二进制也会使失效会话退出，迟到的旧响应不能退出新身份', async () => {
    const invalid = vi.fn();
    let current = 's1';
    configureApiClient({ getCsrfToken: () => current, onUnauthorized: invalid });
    const controller = new AbortController();
    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation(() => Promise.resolve(new Response('', { status: 401 }))),
    );
    await protectedContent('/api/files/1/content', controller.signal);
    expect(invalid).toHaveBeenCalledTimes(1);
    const earlier = protectedContent('/api/files/1/content', controller.signal);
    current = 's2';
    await expect(earlier).rejects.toMatchObject({ name: 'AbortError' });
    expect(invalid).toHaveBeenCalledTimes(1);
  });
});
