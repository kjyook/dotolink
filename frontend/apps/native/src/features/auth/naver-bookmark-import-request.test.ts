import { expect, it, vi } from 'vitest';
import { NativeNaverBookmarkImportRequester } from './naver-bookmark-import-request';
import { NaverImportController } from '../naver-bookmark-import/import-controller';

const origin = 'https://api.pinpop.example';
const token = `pp_at_v1.${'A'.repeat(43)}`;
const url = 'https://naver.me/abcdefgh';
const headers = { 'Cache-Control': 'private, no-store', 'Content-Type': 'application/problem+json' };

it('sends the pasted text intact from the controller and displays the returned list', async () => {
  const shareText = `[네이버지도]\n내카페\n${url}\n`;
  const fetch = vi.fn<(_url: unknown, _options?: RequestInit) => Promise<Response>>().mockResolvedValue(
    new Response(JSON.stringify({
      schemaVersion: 'naver-bookmark-import.v1', snapshotId: '10000000-0000-4000-8000-000000000001',
      observedAt: '2026-11-14T00:00:00Z', expiresAt: '2026-11-14T00:30:00Z',
      listTitle: '내카페', reportedCount: 0, collectedCount: 0,
      completeness: 'COMPLETE', selectionScope: 'COMPLETE_LIST', reason: null, items: [],
    }), { headers: { 'Cache-Control': 'private, no-store', 'Content-Type': 'application/json' } }),
  );
  const requester = new NativeNaverBookmarkImportRequester({ apiOrigin: origin, fetch });
  const controller = new NaverImportController({
    owner: () => ({ principal: 1, dataEpoch: null }),
    preview: async (input, signal) => {
      const response = await requester.preview(token, input, signal);
      return response.kind === 'auth' ? { kind: 'inactive' } : response;
    },
    resolve: vi.fn(), save: vi.fn(), createKey: vi.fn(),
    now: () => Date.parse('2026-11-14T00:01:00Z'), saved: vi.fn(),
  });
  controller.open();
  controller.editInput(`${url} ${url}`);
  await controller.load();
  expect(controller.getSnapshot()).toMatchObject({ phase: 'entry', message: expect.any(String) });
  expect(fetch).not.toHaveBeenCalled();
  controller.editInput(shareText);
  const load = controller.load();
  expect(controller.getSnapshot().phase).toBe('loading');
  await load;
  expect(fetch.mock.calls[0]?.[1]?.body).toBe(JSON.stringify({ url: shareText }));
  expect(controller.getSnapshot()).toMatchObject({ phase: 'list', snapshot: { listTitle: '내카페' } });
});

it('distinguishes provider response and malformed private response from never receiving headers', async () => {
  const fetch = vi.fn<(_url: unknown, _options?: RequestInit) => Promise<Response>>();
  const requester = new NativeNaverBookmarkImportRequester({ apiOrigin: origin, fetch });
  fetch.mockResolvedValueOnce(new Response(JSON.stringify({ status: 403, code: 'IMPORT_ACCESS_DENIED', retryable: false }), { status: 403, headers }));
  expect(await requester.preview(token, url, new AbortController().signal)).toMatchObject({ kind: 'problem', status: 403 });
  expect(fetch.mock.calls[0]).toEqual([`${origin}/api/v3/naver-bookmark-imports/preview`, expect.objectContaining({
    credentials: 'omit', redirect: 'error', body: JSON.stringify({ url }), headers: expect.objectContaining({ Authorization: `Bearer ${token}` }),
  })]);
  fetch.mockResolvedValueOnce(new Response('malformed', { status: 503, headers }));
  expect(await requester.preview(token, url, new AbortController().signal)).toEqual({ kind: 'invalid-response' });
  fetch.mockRejectedValueOnce(new Error('unreachable'));
  expect(await requester.preview(token, url, new AbortController().signal)).toEqual({ kind: 'unobserved' });
});

it('never sends a preview for a redirect-like or pre-aborted input', async () => {
  const fetch = vi.fn<(_url: unknown, _options?: RequestInit) => Promise<Response>>();
  const requester = new NativeNaverBookmarkImportRequester({ apiOrigin: origin, fetch });
  expect(() => requester.preview(token, 'https://naver.me.evil.test/abcdefgh', new AbortController().signal)).toThrow();
  const abort = new AbortController(); abort.abort();
  await expect(requester.preview(token, url, abort.signal)).resolves.toEqual({ kind: 'inactive' });
  expect(fetch).not.toHaveBeenCalled();
});

it('routes only a canonical auth problem through the existing private-session recovery', async () => {
  const fetch = vi.fn<(_url: unknown, _options?: RequestInit) => Promise<Response>>();
  const requester = new NativeNaverBookmarkImportRequester({ apiOrigin: origin, fetch });
  const problem = { type: 'https://pinpop.example/problems/auth', title: 'Authentication request failed',
    status: 401, code: 'AUTH_ACCESS_EXPIRED', retryable: true };
  fetch.mockResolvedValueOnce(new Response(JSON.stringify(problem), { status: 401,
    headers: { 'Cache-Control': 'no-store', 'Content-Type': 'application/problem+json' } }));
  await expect(requester.preview(token, url, new AbortController().signal)).resolves.toEqual({
    kind: 'auth', problem, retryNotBeforeEpochMs: null,
  });
  fetch.mockResolvedValueOnce(new Response(JSON.stringify({ ...problem, status: 403 }), { status: 401, headers }));
  await expect(requester.preview(token, url, new AbortController().signal)).resolves.toEqual({ kind: 'invalid-response' });
});
