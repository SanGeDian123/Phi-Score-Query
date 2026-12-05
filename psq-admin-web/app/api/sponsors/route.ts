import {
  apiError,
  fetchPsq,
  fetchPsqJson,
  jsonNoStore,
  PsqUpstreamError,
  readAdminToken,
  readUpstreamJson,
} from '@/lib/psq-server';

export const dynamic = 'force-dynamic';
const rosterPath = '/api/v2/admin/sponsors';

export async function GET(request: Request): Promise<Response> {
  const token = readAdminToken(request);
  if (!token) return jsonNoStore({ error: '请输入管理员令牌' }, { status: 401 });
  try {
    return jsonNoStore(await fetchPsqJson(rosterPath, token, request.signal));
  } catch (error) {
    return apiError(error);
  }
}

export async function PUT(request: Request): Promise<Response> {
  const token = readAdminToken(request);
  if (!token) return jsonNoStore({ error: '请输入管理员令牌' }, { status: 401 });
  const draft = await request.json().catch(() => null) as { revision?: unknown; names?: unknown } | null;
  if (
    typeof draft?.revision !== 'number' || !Number.isSafeInteger(draft.revision) ||
    draft.revision < 0 || !Array.isArray(draft.names) ||
    !draft.names.every((name) => typeof name === 'string')
  ) {
    return jsonNoStore({ error: '名单或版本格式无效' }, { status: 422 });
  }
  try {
    const response = await fetchPsq(rosterPath, token, {
      method: 'PUT',
      body: JSON.stringify({ revision: draft.revision, names: draft.names }),
    });
    return jsonNoStore(await readUpstreamJson(response));
  } catch (error) {
    if (error instanceof PsqUpstreamError && [400, 409, 422].includes(error.status)) {
      return jsonNoStore({ error: error.message }, { status: error.status });
    }
    return apiError(error);
  }
}
