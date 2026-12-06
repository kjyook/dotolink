import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { expect, it, vi } from 'vitest';
import type { CommunicationOwner } from '../auth';
import { WebCommunicationTransport } from '../auth/communication-request';
import { SupportOperationsScreen } from './feature';
import { WebOperatorController } from './model';

let model: WebOperatorController;
vi.mock('./provider', () => ({ useSupportOperationsSession: () => ({ model }) }));
vi.mock('next/link', () => ({ default: 'mock-link' }));
vi.mock('react', async (importOriginal) => ({
  ...await importOriginal<typeof import('react')>(),
  // Render the current client snapshots without mounting a browser session.
  useSyncExternalStore: (_subscribe: unknown, snapshot: () => unknown) => snapshot(),
}));

const retryLabel = '사진 복구 목록 다시 시도';
const tab = '>사진 복구</button>';
const screen = () => renderToStaticMarkup(createElement(SupportOperationsScreen));
const path = '/api/v1/ops/place-photo-repairs';
const origin = 'https://pinpop.example';
function response(status: number, body: unknown) {
  const result = new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store', 'Referrer-Policy': 'no-referrer' },
  });
  Object.defineProperty(result, 'url', { value: origin + path });
  return result;
}
const problem = (status: number, code: string) => response(status, { schemaVersion: 1, code, field: null });
const unavailable = () => problem(503, 'TEMPORARILY_UNAVAILABLE');
const disabled = () => response(404, { timestamp: '2026-11-05T00:00:00Z', status: 404, error: 'Not Found', path });
const success = () => response(200, { items: [], nextCursor: null });

function setup(fetch: typeof globalThis.fetch) {
  const owner = {} as CommunicationOwner;
  const transport = new WebCommunicationTransport({
    fetch, origin: () => origin, binding: (value) => value === owner ? { csrf: 'bound' } : null,
    recover: async () => false, projectAuth: () => undefined,
  });
  model = new WebOperatorController({
    currentOwner: () => owner, checkOwner: (value) => value === owner, prepare: async () => owner,
    registerCleanup: () => () => undefined, createKey: async () => 'unused',
    request: (operation, signal, value) => transport.request(operation, signal, value),
  }, owner);
}

it.each([
  ['network failure then success', null, success],
  ['503 then success', unavailable, success],
  ['503 then forbidden', unavailable, () => problem(403, 'OPERATOR_FORBIDDEN')],
  ['503 then typed 404', unavailable, () => problem(404, 'NOT_FOUND')],
  ['503 then default 404', unavailable, disabled],
] as const)(
  'keeps a read-only retry available after %s', async (_name, first, result) => {
    let finishRetry!: (result: Response) => void;
    const waiting = new Promise<Response>((resolve) => { finishRetry = resolve; });
    const fetch = vi.fn<typeof globalThis.fetch>();
    if (first) fetch.mockResolvedValueOnce(first());
    else fetch.mockRejectedValueOnce(new TypeError('Network error'));
    fetch.mockReturnValueOnce(waiting);
    setup(fetch);
    model.photos.setVisible(true);
    await vi.waitFor(() => expect(model.photos.snapshot().loading).toBe(false));
    expect(screen()).toContain('사진 복구 목록을 불러오지 못했어요.');
    expect(screen()).toContain(`>${retryLabel}</button>`);
    expect(screen()).not.toContain(tab);

    const retry = model.photos.refresh();
    expect(screen()).toMatch(new RegExp(`<button[^>]*disabled[^>]*>${retryLabel}</button>`));
    await model.photos.refresh();
    expect(fetch.mock.calls.map(([input, init]) => [input, init?.method])).toEqual([
      [path, 'GET'], [path, 'GET'],
    ]);
    const final = result();
    finishRetry(final);
    await retry;
    expect(screen()).not.toContain(retryLabel);
    expect(screen()).not.toContain('사진 복구 목록을 불러오지 못했어요.');
    expect(model.photos.snapshot().allowed).toBe(final.status === 200);
    if (final.status === 200) expect(screen()).toContain(tab);
    else expect(screen()).not.toContain(tab);
  },
);

it('keeps the retry and tab hidden when the initial request receives a default 404', async () => {
  setup(vi.fn<typeof globalThis.fetch>().mockResolvedValueOnce(disabled()));
  model.photos.setVisible(true);
  await vi.waitFor(() => expect(model.photos.snapshot().loading).toBe(false));
  expect(screen()).not.toContain(retryLabel);
  expect(screen()).not.toContain(tab);
});
