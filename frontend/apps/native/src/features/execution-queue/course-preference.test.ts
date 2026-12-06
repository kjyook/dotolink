import { expect, it, vi } from 'vitest';
vi.mock('../auth', async () => ({ ...await import('../auth/course-schedule-request/contract'), ...await import('../auth/recommendation-request/contract'), ...await import('../auth/recommendation-preference-request/contract') }));
import type { NativeCoursePort } from './course-controller';
import type { NativePreferenceResult, NativeRecommendationResult } from '../auth';
import { AuthenticatedNativePreferenceRequester } from '../auth/recommendation-preference-request/request';
import { keywordPreferenceDraft } from './preference-keywords';
const words = keywordPreferenceDraft(['quiet', 'cozy', 'latte']);
import { nativeCourseFixture, tick } from './course-test-fixtures';

const emptyRecommendation: NativeRecommendationResult = { kind: 'success', value: { status: 'EMPTY', scope: 'MY_PLACES', mode: 'COURSE', items: [] } };
const deferred = () => { let resolve!: (value: NativePreferenceResult) => void; const promise = new Promise<NativePreferenceResult>(r => { resolve = r; }); return { promise, resolve }; };

it('requires confirmed nonempty storage before both creation methods, then submits an empty optional query', async () => {
  let saved = ''; const preference = vi.fn<NonNullable<NativeCoursePort['preference']>>(async (request) => { if (request.kind === 'write') saved = request.preferenceText; return { kind: 'success', preferenceText: saved } as const; });
  const recommend = vi.fn<NonNullable<NativeCoursePort['recommend']>>(async () => emptyRecommendation), f = nativeCourseFixture({ preference, recommend });
  f.controller.openRecommendation();
  expect(f.controller.getSnapshot().preference.phase).toBe('loading');
  f.controller.switchCreationMethod('manual'); await f.controller.requestRecommendation(); expect(f.library).not.toHaveBeenCalled();
  await tick(); expect(f.controller.getSnapshot().view.kind).toBe('preference');
  await f.controller.savePreference(); expect(preference).toHaveBeenCalledTimes(1);
  f.controller.setPreferenceDraft(words); await f.controller.savePreference();
  expect(f.controller.getSnapshot()).toMatchObject({ view: { kind: 'recommendation' }, preference: { saved: words } });
  expect(recommend).not.toHaveBeenCalled();
  await f.controller.requestRecommendation(); expect(recommend.mock.calls[0]![0]).toMatchObject({ query: '' });
  f.controller.recommendationConditions(); f.controller.setRecommendationInput({ query: '오늘은 산책' }); await f.controller.requestRecommendation();
  expect(recommend.mock.calls[1]![0]).toMatchObject({ query: '오늘은 산책' }); expect(saved).toBe(words);
  expect(preference).toHaveBeenCalledTimes(2); f.controller.dispose();
});

it.each([{ kind: 'unavailable', outcomeUnknown: false }, { kind: 'transport', reason: 'contract', outcomeUnknown: false }, { kind: 'auth-required' }] as const)('never treats failed read %j as absent preferences or bypasses manual gate', async result => {
  const f = nativeCourseFixture({ preference: async () => result }); f.controller.openRecommendation(); await tick();
  expect(f.controller.getSnapshot().preference.phase).toBe('load-error'); f.controller.switchCreationMethod('manual');
  expect(f.controller.getSnapshot().view.kind).toBe('preference'); expect(f.library).not.toHaveBeenCalled();
  f.controller.back(); expect(f.controller.getSnapshot().view.kind).toBe('home'); f.controller.dispose();
});

it.each(['match', 'different', 'empty', 'failure'] as const)('reconciles unknown PUT by GET (%s) without automatic overwrite', async outcome => {
  let reads = 0;
  const preference = vi.fn<NonNullable<NativeCoursePort['preference']>>(async (request): Promise<NativePreferenceResult> => {
    if (request.kind === 'write') return { kind: 'transport', reason: 'timeout', outcomeUnknown: true };
    if (++reads === 1) return { kind: 'success', preferenceText: '' };
    return outcome === 'failure' ? { kind: 'unavailable', outcomeUnknown: false } : { kind: 'success', preferenceText: outcome === 'match' ? words : outcome === 'different' ? '다른 기기의 취향' : '' };
  });
  const f = nativeCourseFixture({ preference }); f.controller.openRecommendation(); await tick(); f.controller.setPreferenceDraft(words);
  await f.controller.savePreference(); expect(f.controller.getSnapshot().preference.phase).toBe('unknown');
  await f.controller.savePreference(); f.controller.back(); expect(preference).toHaveBeenCalledTimes(2);
  await f.controller.loadPreference();
  expect(preference.mock.calls.map(([r]) => r.kind)).toEqual(['read', 'write', 'read']);
  expect(f.controller.getSnapshot().preference).toMatchObject({ draft: words, phase: outcome === 'match' ? 'idle' : outcome === 'failure' ? 'unknown' : 'conflict' });
  if (outcome === 'match') expect(f.controller.getSnapshot().view.kind).toBe('recommendation');
  else expect(f.controller.getSnapshot().view.kind).toBe('preference');
  f.controller.dispose();
});

it('retains draft across explicit failure, edit/cancel and background, while preserving optional input', async () => {
  let epoch = 1; const f = nativeCourseFixture({ principalEpoch: () => epoch }); f.controller.openRecommendation(); await tick();
  f.controller.setRecommendationInput({ query: '오늘 원하는 점' }); f.controller.editPreference();
  f.controller.setPreferenceDraft('바뀐 취향'); expect(f.controller.backKind()).toBe('discard'); f.controller.back();
  expect(f.controller.getSnapshot().view.kind).toBe('preference');
  epoch = 2; f.controller.setContext(1, false, false, false, 2); f.controller.setContext(1, true, true, true, 2); await tick();
  expect(f.controller.getSnapshot().preference.draft).toBe('바뀐 취향');
  f.controller.discardAndReturn(); expect(f.controller.getSnapshot().recommendation.input.query).toBe('오늘 원하는 점');
  expect(f.controller.getSnapshot().preference.saved).not.toBe('바뀐 취향');
  f.controller.editPreference(); f.controller.setPreferenceDraft(words); await f.controller.savePreference();
  expect(f.controller.getSnapshot().preference.saved).toBe(words);
  expect(f.controller.getSnapshot().recommendation.input.query).toBe('오늘 원하는 점'); f.controller.dispose();
});

it.each(['background', 'owner', 'epoch', 'dispose'] as const)('fences a pending PUT after %s and rejects duplicates/late completion', async boundary => {
  const pending = deferred(); let epoch = 1;
  const preference = vi.fn<NonNullable<NativeCoursePort['preference']>>(async (request, _signal, dispatched) => {
    if (request.kind === 'read') return { kind: 'success', preferenceText: '' } as const;
    dispatched(); return pending.promise;
  });
  const f = nativeCourseFixture({ preference, principalEpoch: () => epoch }); f.controller.openRecommendation(); await tick();
  f.controller.setPreferenceDraft(words); const save = f.controller.savePreference(); await f.controller.savePreference();
  expect(preference).toHaveBeenCalledTimes(2); expect(f.controller.preferenceBackBlocked()).toBe(true);
  if (boundary === 'background') f.controller.setContext(1, false, false);
  if (boundary === 'owner') { f.store.owner = 2; f.controller.setContext(2, true, true); }
  if (boundary === 'epoch') { epoch = 2; f.controller.setContext(1, true, true, true, epoch); }
  if (boundary === 'dispose') f.controller.dispose();
  pending.resolve({ kind: 'success', preferenceText: words }); await save;
  expect(f.controller.getSnapshot().preference.saved).not.toBe(words);
  if (boundary === 'background') expect(f.controller.getSnapshot().preference).toMatchObject({ phase: 'unknown', draft: words });
  else if (boundary === 'epoch') expect(f.controller.getSnapshot().preference.draft).toBe(words);
  else expect(f.controller.getSnapshot().preference.draft).toBe(''); f.controller.dispose();
});

it.each(['AUTH_INTERNAL_RETRYABLE', 'AUTH_PROVIDER_UNAVAILABLE'])('checks stored state before another PUT after %s', async code => {
  const calls: string[] = []; let saved = '';
  const requester = new AuthenticatedNativePreferenceRequester({ apiOrigin: 'https://api.pinpop.test', fetch: async (_url, init) => {
    calls.push(init!.method!); const write = init!.method === 'PUT';
    if (write) saved = JSON.parse(String(init!.body)).preferenceText;
    return new Response(JSON.stringify(write ? { type: 'https://pinpop.example/problems/auth', title: 'Authentication request failed', status: 503, code, retryable: true } : { preferenceText: saved }), {
      status: write ? 503 : 200, headers: { 'Content-Type': write ? 'application/problem+json' : 'application/json', 'Cache-Control': 'no-store' },
    });
  } });
  const f = nativeCourseFixture({ preference: (request, signal, dispatched) => requester.request('pp_at_v1.' + 'A'.repeat(43), request, signal, dispatched) });
  f.controller.openRecommendation(); await vi.waitFor(() => expect(f.controller.getSnapshot().preference.phase).toBe('input'));
  f.controller.setPreferenceDraft(words); await f.controller.savePreference();
  expect(f.controller.getSnapshot().preference).toMatchObject({ phase: 'unknown', submitted: words });
  await f.controller.savePreference(); expect(calls).toEqual(['GET', 'PUT']);
  await f.controller.loadPreference(); expect(calls).toEqual(['GET', 'PUT', 'GET']);
  expect(f.controller.getSnapshot()).toMatchObject({ view: { kind: 'recommendation' }, preference: { saved: words, submitted: null } });
  f.controller.dispose();
});
