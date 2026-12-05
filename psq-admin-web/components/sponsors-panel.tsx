'use client';

import { useCallback, useEffect, useState } from 'react';
import { HeartHandshake, RefreshCw } from 'lucide-react';

import {
  AlertDialog,
  AlertDialogAction,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
} from '@/components/ui/alert-dialog';
import { Button } from '@/components/ui/button';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { Textarea } from '@/components/ui/textarea';

type Roster = { revision: number; names: string[] };
type PendingAction = 'save' | 'reload';

class RosterRequestError extends Error {
  constructor(message: string, readonly status: number) {
    super(message);
  }
}

async function rosterRequest(token: string, draft?: Roster, signal?: AbortSignal): Promise<Roster> {
  const response = await fetch('/api/sponsors', {
    method: draft ? 'PUT' : 'GET',
    headers: { 'X-Admin-Token': token, ...(draft && { 'Content-Type': 'application/json' }) },
    body: draft ? JSON.stringify(draft) : undefined,
    signal,
  });
  const data = await response.json() as (Partial<Roster> & { error?: string }) | null;
  if (!response.ok) throw new RosterRequestError(data?.error ?? '无法访问赞助者名单', response.status);
  if (typeof data?.revision !== 'number' || !Array.isArray(data.names)) {
    throw new Error('赞助者名单格式无效');
  }
  return { revision: data.revision, names: data.names };
}

export function SponsorsPanel({ token, connected }: { token: string; connected: boolean }) {
  const activeToken = connected ? token.trim() : '';
  return (
    <Card id="sponsors" className="psq-glass-card scroll-mt-36 rounded-2xl lg:scroll-mt-24">
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <HeartHandshake aria-hidden="true" className="size-5 text-primary" />
          赞助者
        </CardTitle>
      </CardHeader>
      <CardContent>
        {activeToken ? (
          <RosterEditor key={activeToken} token={activeToken} />
        ) : (
          <p className="text-sm text-muted-foreground">连接服务器后可编辑名单。</p>
        )}
      </CardContent>
    </Card>
  );
}

function RosterEditor({ token }: { token: string }) {
  const [roster, setRoster] = useState<Roster | null>(null);
  const [draft, setDraft] = useState('');
  const [busy, setBusy] = useState(true);
  const [stale, setStale] = useState(false);
  const [pending, setPending] = useState<PendingAction | null>(null);
  const [notice, setNotice] = useState<{ text: string; error?: boolean } | null>(null);
  const names = draft.split(/\r?\n/).map((name) => name.trim()).filter(Boolean);
  const changed = roster !== null && roster.names.join('\n') !== names.join('\n');

  const load = useCallback(async (signal?: AbortSignal) => {
    setBusy(true);
    setNotice(null);
    try {
      const next = await rosterRequest(token, undefined, signal);
      if (signal?.aborted) return;
      setRoster(next);
      setDraft(next.names.join('\n'));
      setStale(false);
    } catch (error) {
      if (!signal?.aborted) setNotice({ text: (error as Error).message, error: true });
    } finally {
      if (!signal?.aborted) setBusy(false);
    }
  }, [token]);

  useEffect(() => {
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load]);

  async function save() {
    if (!roster || !changed || busy || stale) return;
    setBusy(true);
    setNotice(null);
    try {
      const saved = await rosterRequest(token, { revision: roster.revision, names });
      setRoster(saved);
      setDraft(saved.names.join('\n'));
      setNotice({ text: '赞助者名单已更新' });
    } catch (error) {
      if (error instanceof RosterRequestError && error.status === 409) setStale(true);
      setNotice({ text: (error as Error).message, error: true });
    } finally {
      setBusy(false);
    }
  }

  function confirmAction() {
    setPending(null);
    if (pending === 'save') void save();
    if (pending === 'reload') void load();
  }

  return (
    <div className="space-y-3">
      <form className="space-y-3" onSubmit={(event) => {
        event.preventDefault();
        if (changed && !busy && !stale) setPending('save');
      }}>
        <label htmlFor="sponsor-names" className="block text-sm font-medium">公开昵称（每行一个）</label>
        <Textarea
          id="sponsor-names"
          className="psq-glass-control min-h-32 resize-y"
          disabled={busy || !roster}
          value={draft}
          onChange={(event) => setDraft(event.target.value)}
        />
        <div className="flex flex-wrap items-center justify-end gap-2">
          <Button type="button" variant="outline" disabled={busy} onClick={() => {
            if (changed) setPending('reload');
            else void load();
          }}>
            <RefreshCw aria-hidden="true" />
            重新读取
          </Button>
          <Button type="submit" disabled={busy || stale || !changed}>保存名单</Button>
        </div>
      </form>
      {busy && <p role="status" className="text-sm text-muted-foreground">正在处理名单…</p>}
      {notice && (
        <p role={notice.error ? 'alert' : 'status'} className={notice.error ? 'text-sm text-destructive' : 'text-sm text-primary'}>
          {notice.text}
        </p>
      )}
      <AlertDialog open={pending !== null} onOpenChange={(open) => { if (!open) setPending(null); }}>
        <AlertDialogContent>
          <AlertDialogHeader>
            <AlertDialogTitle>{pending === 'reload' ? '重新读取名单？' : '更新赞助者名单？'}</AlertDialogTitle>
            <AlertDialogDescription>
              {pending === 'reload'
                ? '重新读取会丢弃本次尚未保存的编辑。'
                : names.length === 0
                  ? '保存后将清空 APP「关于」页的赞助者名单。'
                  : '保存后，APP「关于」页将按填写顺序公开这些昵称。'}
            </AlertDialogDescription>
          </AlertDialogHeader>
          <AlertDialogFooter>
            <AlertDialogCancel>取消</AlertDialogCancel>
            <AlertDialogAction onClick={confirmAction}>{pending === 'reload' ? '重新读取' : '确认保存'}</AlertDialogAction>
          </AlertDialogFooter>
        </AlertDialogContent>
      </AlertDialog>
    </div>
  );
}
