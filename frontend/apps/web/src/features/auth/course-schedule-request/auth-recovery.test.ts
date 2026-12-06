import { afterEach, describe, expect, it, vi } from 'vitest';
import type { AuthProblem } from '@pinpop/shared/auth';
import { SAVED_PLACE_COURSE_MUTATION_STATUS } from '@pinpop/shared/saved-place-course';
import { AuthenticatedWebCourseScheduleRequester } from './request';
import { courseTestMutations, courseTestReads, courseTestResponse } from './request-fixtures';

const ORIGIN = 'https://web.pinpop.test';
const CSRF = 'cGlucG9wLWZpeHR1cmUtc2lnbnVwAAAAAAAAAAAAAAA';
const ROTATED = 'cGlucG9wLWZpeHR1cmUtc2lnbnVwAAAAAAAAAAAAAAE';
export const authProblem = (code: AuthProblem['code'], status = 401): AuthProblem => ({
  type: 'https://pinpop.example/problems/auth',
  title: 'Authentication request failed',
  status,
  code,
  retryable: code.startsWith('AUTH_ACCESS_') || code === 'AUTH_CSRF_INVALID',
});
const authResponse = (code: AuthProblem['code'], status = 401) =>
  courseTestResponse(authProblem(code, status), status, {
    'Content-Type': 'application/problem+json',
    'Cache-Control': 'no-store',
  });
function fixture(responses: Array<Response | 'network'>) {
  const authority = { owner: 1 as number | null, cookie: '__Host-pinpop_csrf=' + CSRF };
  const fetch = vi.fn<typeof globalThis.fetch>(async (path) => {
    const response = responses.shift();
    if (response === 'network') throw new Error('Synthetic disconnect');
    if (response === undefined) throw new Error('Unexpected resend');
    Object.defineProperty(response, 'url', { value: ORIGIN + String(path) });
    return response;
  });
  const recoverSession = vi.fn(async () => true);
  const rebindCsrf = vi.fn(async () => {
    authority.cookie = '__Host-pinpop_csrf=' + ROTATED;
  });
  const client = new AuthenticatedWebCourseScheduleRequester({
    fetch,
    currentOwner: () => authority.owner,
    cookieHeader: () => authority.cookie,
    origin: () => ORIGIN,
    recoverSession,
    rebindCsrf,
  });
  return { authority, fetch, recoverSession, rebindCsrf, client };
}
const signal = () => new AbortController().signal;
const accessCodes = ['AUTH_ACCESS_MISSING', 'AUTH_ACCESS_EXPIRED', 'AUTH_ACCESS_INVALID'] as const;
afterEach(() => vi.useRealTimers());

describe('Web course one-shot Auth recovery and original intent', () => {
  it.each(courseTestReads.flatMap((row) => accessCodes.map((code) => ({ ...row, code }))))(
    'recovers $code then reads the original $request.kind once',
    async ({ request, path, value, code }) => {
      const f = fixture([authResponse(code), courseTestResponse(value)]);
      expect(await f.client.read(request, signal())).toEqual({ kind: 'success', value });
      expect(f.fetch.mock.calls.map((call) => call[0])).toEqual([path, path]);
      expect(f.recoverSession).toHaveBeenCalledOnce();
      expect(f.rebindCsrf).not.toHaveBeenCalled();
    },
  );
  it.each(courseTestMutations.flatMap((row) => accessCodes.map((code) => ({ ...row, code }))))(
    'recovers $code with unchanged $input.action key/body/headers',
    async ({ snapshot, receipt, code }) => {
      const f = fixture([
        authResponse(code),
        courseTestResponse(receipt, SAVED_PLACE_COURSE_MUTATION_STATUS[snapshot.action]),
      ]);
      expect(await f.client.mutate(snapshot, signal())).toEqual({
        kind: 'success',
        value: receipt,
      });
      expect(f.fetch).toHaveBeenCalledTimes(2);
      expect(f.recoverSession).toHaveBeenCalledOnce();
      for (const [path, init] of f.fetch.mock.calls) {
        expect(path).toBe(snapshot.path);
        expect(init?.method).toBe(snapshot.method);
        expect(init?.body).toBe(snapshot.body);
        for (const [key, value] of Object.entries(snapshot.headers))
          expect(new Headers(init?.headers).get(key)).toBe(value);
      }
    },
  );
  it.each(courseTestMutations)(
    'rebinds CSRF once and preserves $input.action intent',
    async ({ snapshot, receipt }) => {
      const f = fixture([
        authResponse('AUTH_CSRF_INVALID', 403),
        courseTestResponse(receipt, SAVED_PLACE_COURSE_MUTATION_STATUS[snapshot.action]),
      ]);
      expect(await f.client.mutate(snapshot, signal())).toEqual({
        kind: 'success',
        value: receipt,
      });
      expect(f.rebindCsrf).toHaveBeenCalledOnce();
      expect(f.recoverSession).not.toHaveBeenCalled();
      expect(f.fetch).toHaveBeenCalledTimes(2);
      f.fetch.mock.calls.forEach(([path, init], index) => {
        expect(path).toBe(snapshot.path);
        expect(init?.body).toBe(snapshot.body);
        const headers = new Headers(init?.headers);
        expect(headers.get('X-PinPop-CSRF')).toBe(index === 0 ? CSRF : ROTATED);
        for (const [key, value] of Object.entries(snapshot.headers))
          expect(headers.get(key)).toBe(value);
      });
    },
  );
  it.each(courseTestReads)(
    'stops $request.kind on repeated Auth or failed recovery',
    async ({ request }) => {
      for (const recovered of [true, false]) {
        const f = fixture([
          authResponse('AUTH_ACCESS_EXPIRED'),
          authResponse('AUTH_ACCESS_EXPIRED'),
        ]);
        f.recoverSession.mockResolvedValue(recovered);
        expect(await f.client.read(request, signal())).toMatchObject({
          kind: 'auth',
          problem: { code: 'AUTH_ACCESS_EXPIRED' },
        });
        expect(f.fetch).toHaveBeenCalledTimes(recovered ? 2 : 1);
        expect(f.recoverSession).toHaveBeenCalledOnce();
      }
    },
  );
  it.each(courseTestMutations)(
    'blocks $input.action resend after recovery fails or owner changes',
    async ({ snapshot }) => {
      for (const changed of [true, false]) {
        const f = fixture([authResponse('AUTH_ACCESS_EXPIRED')]);
        f.recoverSession.mockImplementation(async () => {
          if (changed) f.authority.owner = 2;
          return changed;
        });
        expect(await f.client.mutate(snapshot, signal())).toMatchObject({
          kind: changed ? 'transport' : 'auth',
        });
        expect(f.fetch).toHaveBeenCalledOnce();
      }
      const f = fixture([authResponse('AUTH_CSRF_INVALID', 403)]);
      f.rebindCsrf.mockImplementation(async () => {
        f.authority.owner = null;
      });
      expect(await f.client.mutate(snapshot, signal())).toMatchObject({ kind: 'transport' });
      expect(f.fetch).toHaveBeenCalledOnce();
    },
  );
  it.each(['AUTH_ACCOUNT_DISABLED', 'AUTH_POLICY_ACCEPTANCE_REQUIRED'] as const)(
    'never automatically retries %s',
    async (code) => {
      const f = fixture([authResponse(code, code === 'AUTH_ACCOUNT_DISABLED' ? 401 : 403)]);
      expect(await f.client.read(courseTestReads[0]!.request, signal())).toMatchObject({
        kind: 'auth',
        problem: { code },
      });
      expect(f.fetch).toHaveBeenCalledOnce();
      expect(f.recoverSession).not.toHaveBeenCalled();
      expect(f.rebindCsrf).not.toHaveBeenCalled();
    },
  );
  it('repairs missing CSRF before dispatch, and cannot loop if it remains absent', async () => {
    const row = courseTestMutations[0]!;
    const f = fixture([courseTestResponse(row.receipt, 201)]);
    f.authority.cookie = '';
    expect(await f.client.mutate(row.snapshot, signal())).toMatchObject({ kind: 'success' });
    expect(f.rebindCsrf).toHaveBeenCalledOnce();
    expect(f.fetch).toHaveBeenCalledOnce();
    const empty = fixture([]);
    empty.authority.cookie = '';
    empty.rebindCsrf.mockImplementation(async () => undefined);
    expect(await empty.client.mutate(row.snapshot, signal())).toMatchObject({
      kind: 'transport',
      outcomeUnknown: false,
    });
    expect(empty.rebindCsrf).toHaveBeenCalledOnce();
    expect(empty.fetch).not.toHaveBeenCalled();
  });
  it('returns a network outcome without any automatic mutation retry', async () => {
    const f = fixture(['network']);
    expect(await f.client.mutate(courseTestMutations[0]!.snapshot, signal())).toMatchObject({
      kind: 'transport',
      reason: 'network',
      outcomeUnknown: true,
    });
    expect(f.fetch).toHaveBeenCalledOnce();
    expect(f.recoverSession).not.toHaveBeenCalled();
  });
});
