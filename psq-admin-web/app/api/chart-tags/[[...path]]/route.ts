import { apiError, fetchPsq, jsonNoStore, PsqUpstreamError, readAdminToken, readUpstreamJson } from '@/lib/psq-server';
export const dynamic = 'force-dynamic';
async function proxy(request: Request): Promise<Response> {
  const token = readAdminToken(request);
  if (!token) return jsonNoStore({ error: '请输入管理员令牌' }, { status: 401 });
  const path = new URL(request.url).pathname;
  const actions = path === '/api/chart-tags/actions';
  if (!(path === '/api/chart-tags' && ['GET', 'PUT'].includes(request.method)) && !(actions && request.method === 'POST')) return jsonNoStore({ error: '接口不存在' }, { status: 404 });
  try {
    const response = await fetchPsq('/api/v2/admin/chart-tags' + (actions ? '/actions' : ''), token, { method: request.method, ...(request.method !== 'GET' ? { headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(await request.json()) } : {}) });
    return jsonNoStore(await readUpstreamJson(response));
  } catch (error) {
    if (error instanceof PsqUpstreamError) return jsonNoStore({ error: error.message }, { status: error.status });
    if (error instanceof SyntaxError) return jsonNoStore({ error: '请求正文必须为有效 JSON' }, { status: 400 });
    return apiError(error);
  }
}
export const GET = proxy;
export const PUT = proxy;
export const POST = proxy;
