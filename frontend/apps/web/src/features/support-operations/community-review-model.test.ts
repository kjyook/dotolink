import { expect, it, vi } from 'vitest';
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import type { CommunicationOwner, WebCommunicationPort, WebCommunicationResult } from '../auth';
import { CommunityReviewController } from './community-review-model';
import { CommunityReviewPanel } from './community-review-panel';

const reasons = { ABUSE: 0, FALSE_INFO: 0, OTHER: 1, PRIVACY: 0, SEXUAL: 0, SPAM: 2 };
const item = (targetId: string, state: string, targetKind = 'POST') => ({
  targetKind, targetId, state, reportCount: 3, reasons, lastReportedAt: '2026-11-19T00:00:00Z', snapshot: '할인쿠폰 줘요', authorDisplayName: '부지런한 토끼 #0712',
});
const HIDDEN = '11111111-1111-4111-8111-111111111111';
const VISIBLE = '22222222-2222-4222-8222-222222222222';
const USER = '33333333-3333-4333-8333-333333333333';
const ok = (body: unknown, status = 200): WebCommunicationResult => ({ kind: 'response', status, body, retryAfterSeconds: null });

function harness(answer: (request: Parameters<WebCommunicationPort['request']>[0], index: number) => WebCommunicationResult) {
  const owner = {} as CommunicationOwner;
  let serial = 0;
  let index = 0;
  const request = vi.fn<WebCommunicationPort['request']>(async (value) => answer(value, index++));
  const port: WebCommunicationPort = {
    currentOwner: () => owner, checkOwner: (value) => value === owner, prepare: async () => owner,
    registerCleanup: () => () => undefined, createKey: async () => 'key-' + ++serial, request,
  };
  return { model: new CommunityReviewController(port, owner), request };
}

it('offers restore or remove for hidden items, dismiss for users, confirms removal and retries an unknown decision with the same key', async () => {
  const items = [item(HIDDEN, 'HIDDEN'), item(VISIBLE, 'VISIBLE'), item(USER, 'USER', 'USER')];
  const { model, request } = harness((value, index) => {
    if (value.kind === 'operator-community-reports') return ok({ items, nextCursor: null });
    return index === 1 ? { kind: 'transport', reason: 'network', outcomeUnknown: true } : ok(null, 204);
  });
  model.setVisible(true);
  await vi.waitFor(() => expect(model.snapshot().items).toHaveLength(3));
  const html = renderToStaticMarkup(createElement(CommunityReviewPanel, { model, state: model.snapshot() }));
  expect(html).toContain('자동 숨김 1');
  expect(html).toContain('스팸·광고 2 · 기타 1');
  expect(html).toContain('복구');
  expect(html).toContain('숨김 없이 종결');
  expect(html).toContain('종결');

  await model.choose(items[0] as never, 'REMOVE');
  expect(model.snapshot().confirm).toMatchObject({ action: 'REMOVE' });
  expect(request).toHaveBeenCalledTimes(1);
  await model.confirm();
  expect(model.snapshot()).toMatchObject({ pending: { action: 'REMOVE' }, running: false });
  await model.resume();
  const decisions = request.mock.calls.filter(([value]) => value.kind === 'operator-community-moderate').map(([value]) => value);
  expect(decisions).toHaveLength(2);
  expect(decisions[0]).toEqual(decisions[1]);
  expect(JSON.parse((decisions[0] as { body: string }).body)).toEqual({ targetKind: 'POST', targetId: HIDDEN, action: 'REMOVE' });
  expect(model.snapshot().items.map(row => row.targetId)).toEqual([VISIBLE, USER]);

  await model.choose(items[2] as never, 'REMOVE');
  expect(model.snapshot().confirm).toBeNull();
});

it('shows the no-permission and switched-off cards for 403 and 404', async () => {
  for (const [status, text] of [[403, '커뮤니티 신고를 볼 권한이 없어요'], [404, '커뮤니티 기능이 꺼져 있어요']] as const) {
    const { model } = harness(() => ok({ code: status === 403 ? 'OPERATOR_FORBIDDEN' : 'NOT_FOUND', retryable: false }, status));
    model.setVisible(true);
    await vi.waitFor(() => expect(model.snapshot().access).not.toBe('unknown'));
    expect(renderToStaticMarkup(createElement(CommunityReviewPanel, { model, state: model.snapshot() }))).toContain(text);
  }
});

it('treats a decision 404 as already decided, drops the row and reloads the queue', async () => {
  let lists = 0;
  const { model } = harness((value) => {
    if (value.kind === 'operator-community-reports') return ok({ items: lists++ === 0 ? [item(VISIBLE, 'VISIBLE')] : [], nextCursor: null });
    return ok({ code: 'NOT_FOUND', retryable: false }, 404);
  });
  model.setVisible(true);
  await vi.waitFor(() => expect(model.snapshot().items).toHaveLength(1));
  await model.choose(model.snapshot().items[0]!, 'DISMISS');
  await vi.waitFor(() => expect(lists).toBe(2));
  expect(model.snapshot()).toMatchObject({ access: 'allowed', pending: null, items: [], message: '이미 처리됐거나 사라진 신고예요. 목록을 새로 불러왔어요.' });
});

it('drops an open removal confirmation when the queue reloads so the rows stay usable', async () => {
  const { model } = harness(() => ok({ items: [item(VISIBLE, 'VISIBLE')], nextCursor: null }));
  model.setVisible(true);
  await vi.waitFor(() => expect(model.snapshot().items).toHaveLength(1));
  await model.choose(model.snapshot().items[0]!, 'REMOVE');
  expect(model.snapshot().confirm).not.toBeNull();
  await model.refresh();
  expect(model.snapshot()).toMatchObject({ confirm: null, items: [{ targetId: VISIBLE }] });
});
