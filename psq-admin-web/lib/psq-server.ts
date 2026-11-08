const DEFAULT_PSQ_ORIGIN = 'https://api.plc-liangpi-cup.xyz';
const REQUEST_TIMEOUT_MS = 30_000;
const RETRYABLE_STATUSES = new Set([408, 502, 503, 504]);

function isTransientError(error: unknown): boolean {
  return (
    (error instanceof Error &&
      (error.name === 'TimeoutError' || error instanceof TypeError)) ||
    (error instanceof PsqUpstreamError && RETRYABLE_STATUSES.has(error.status))
  );
}

export function readAdminToken(request: Request): string | null {
  const token = request.headers.get('x-admin-token')?.trim() ?? '';
  return token.length > 0 && token.length <= 1024 ? token : null;
}

export function jsonNoStore(data: unknown, init: ResponseInit = {}): Response {
  const headers = new Headers(init.headers);
  headers.set('Cache-Control', 'no-store');
  headers.set('Content-Type', 'application/json; charset=utf-8');
  return new Response(JSON.stringify(data), { ...init, headers });
}

export async function fetchPsq(
  path: string,
  token: string,
  init: RequestInit = {},
): Promise<Response> {
  if (!path.startsWith('/api/v2/') && path !== '/health') {
    throw new Error('不允许的 PSQ API 路径');
  }
  const origin = (process.env.PSQ_API_ORIGIN ?? DEFAULT_PSQ_ORIGIN).replace(
    /\/$/,
    '',
  );
  const headers = new Headers(init.headers);
  headers.set('Accept', 'application/json');
  headers.set('X-Admin-Token', token);
  if (init.body) headers.set('Content-Type', 'application/json');

  return fetch(`${origin}${path}`, {
    ...init,
    headers,
    cache: 'no-store',
    redirect: 'manual',
    signal: init.signal
      ? AbortSignal.any([init.signal, AbortSignal.timeout(REQUEST_TIMEOUT_MS)])
      : AbortSignal.timeout(REQUEST_TIMEOUT_MS),
  });
}

// Only reads may be replayed. Include body consumption in the retry boundary:
// fetch can resolve with headers before the response body times out.
export async function fetchPsqJson<T>(
  path: string,
  token: string,
  signal?: AbortSignal,
): Promise<T> {
  for (let attempt = 0; ; attempt += 1) {
    signal?.throwIfAborted();
    try {
      const response = await fetchPsq(path, token, { signal });
      return await readUpstreamJson<T>(response);
    } catch (error) {
      if (signal?.aborted || attempt >= 1 || !isTransientError(error)) throw error;
      await new Promise((resolve) => setTimeout(resolve, 300));
    }
  }
}

export async function readUpstreamJson<T>(response: Response): Promise<T> {
  const text = await response.text();
  if (!response.ok) {
    let detail = `PSQ 服务器返回 ${response.status}`;
    try {
      const problem = JSON.parse(text) as { detail?: string; title?: string };
      detail = problem.detail || problem.title || detail;
    } catch {
      // Keep the sanitized status-only fallback.
    }
    throw new PsqUpstreamError(detail, response.status);
  }
  return JSON.parse(text) as T;
}

export class PsqUpstreamError extends Error {
  status: number;

  constructor(message: string, status: number) {
    super(message);
    this.status = status;
  }
}

export function apiError(error: unknown): Response {
  if (error instanceof Error && error.name === 'TimeoutError') {
    return jsonNoStore(
      { error: '连接 PSQ 服务器超时，请稍后重试' },
      { status: 504 },
    );
  }
  if (error instanceof PsqUpstreamError) {
    const status = error.status === 401 || error.status === 403 ? 401 : 502;
    return jsonNoStore({ error: error.message }, { status });
  }
  if (error instanceof TypeError) {
    return jsonNoStore(
      { error: '暂时无法连接 PSQ 服务器，请检查网络后重试' },
      { status: 502 },
    );
  }
  const message =
    error instanceof Error ? error.message : '连接 PSQ 服务器失败';
  return jsonNoStore({ error: message }, { status: 502 });
}
