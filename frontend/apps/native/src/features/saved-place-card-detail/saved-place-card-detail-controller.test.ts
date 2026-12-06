import {naverDetailResult, naverCardId, naverParsed} from '../auth/naver-direct-test-fixtures';
import {NaverDirectVisibility} from '../auth/naver-direct-visibility';
import { readFileSync } from 'node:fs';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  createSavedPlaceCardDetailR26Fixtures,
  projectSavedPlaceCardDetailPresentation,
  projectSavedPlaceCardDetailAuthProblem,
  type SavedPlaceCardDetailClientState,
} from '@pinpop/shared/saved-place-card-detail-client';
import { AUTH_PROBLEM_CODES } from '@pinpop/shared/auth';
import {
  parseSavedPlaceCardDetailV2Response,
  type AnySavedPlaceCardDetailResponse,
  type SavedPlaceCardDetailV2Response,
  type SavedPlaceCardDetailV3Response,
} from '@pinpop/shared/saved-place-card-query';

import type {
  NativeSavedPlaceDetailAuthCleanupMarker,
  NativeSavedPlaceDetailRequestOwner,
  NativeSavedPlaceCardDetailRequestResult,
  NativeSavedPlaceSessionStepResult,
} from '../auth';
import {
  NativeSavedPlaceCardDetailController,
  type NativeSavedPlaceCardDetailRuntimePort,
} from './saved-place-card-detail-controller';

import { mapOnlyDetailTestFixture } from './map-first-detail-test-fixture';

const CARD_ID = '10000000-0000-4000-8000-000000000149';
const rawReady = () =>
  JSON.parse(
    readFileSync(
      new URL(
        '../../../../../packages/shared/src/saved-place-card-query/fixtures/detail-v2-ready.json',
        import.meta.url,
      ),
      'utf8',
    ),
  ) as Record<string, any>;
const ready = (): SavedPlaceCardDetailV2Response => parseSavedPlaceCardDetailV2Response(rawReady());
const preparing = (disclosable = false): SavedPlaceCardDetailV2Response => {
  const value = rawReady();
  if (disclosable) value.sourceContexts[0].businessHours.push({
    text: '토요일 11:00 - 18:00', provenance: 'CAPTION_MENTION',
  });
  value.placeEnrichment = {
    status: 'PREPARING',
    researchedAt: null,
    facts: [],
    citations: [],
    summaryItems: [],
    keywords: [],
    businessHours: { status: 'NOT_READY' },
  };
  return parseSavedPlaceCardDetailV2Response(value);
};

const detail = (response: AnySavedPlaceCardDetailResponse) =>
  ({ kind: 'detail', result: { kind: 'DETAIL_RESPONSE', response } }) as const;

const personal = (): SavedPlaceCardDetailV3Response => {
  const card = ready().card;
  return {
    schemaVersion: 'pinpop-saved-place-card-detail.v3',
    origin: 'USER_CONFIRMED',
    sourceInformation: null,
    detail: {
      card,
      source: { url: 'https://www.instagram.com/p/Daegu123/', platform: 'INSTAGRAM' },
      place: {
        kind: 'USER_CONFIRMED',
        name: '느린꿈',
        address: '대구 남구 동덕로 84-7',
        longitude: '128.000000000000000',
        latitude: '35.000000000000000',
        confirmedAt: card.savedAt,
      },
      privateNote: null,
    },
  };
};

function harness(results: readonly NativeSavedPlaceCardDetailRequestResult[] = [detail(ready())]) {
  const queue = [...results];
  const request = vi.fn<NativeSavedPlaceCardDetailRuntimePort['request']>(
    async () =>
      queue.shift() ??
      ({
        kind: 'detail',
        result: {
          kind: 'DETAIL_REQUEST_FAILURE',
          failure: { kind: 'TRANSPORT', retryable: true },
        },
      } as const),
  );
  const port: NativeSavedPlaceCardDetailRuntimePort = {
    request,
    recoverAuth: vi.fn(async (): Promise<NativeSavedPlaceSessionStepResult> => 'completed'),
    confirmSession: vi.fn(async (): Promise<NativeSavedPlaceSessionStepResult> => 'completed'),
    handoffAuth: vi.fn(async () => undefined),
    openExternal: vi.fn(async () => undefined),
    now: Date.now,
    setTimeout: (callback, delayMs) => globalThis.setTimeout(callback, delayMs),
    clearTimeout: (handle) => globalThis.clearTimeout(handle),
    onBackToArchive: vi.fn(),
    onDirectionsRequested: vi.fn(),
    onPrincipalUnavailable: vi.fn(),
  };
  return { port, request };
}

async function flush(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
  await Promise.resolve();
}

async function advance(ms: number): Promise<void> {
  await vi.advanceTimersByTimeAsync(ms);
  await vi.advanceTimersByTimeAsync(1);
  await flush();
}

beforeEach(() => {
  vi.useFakeTimers();
  vi.setSystemTime(new Date(0));
});
afterEach(() => vi.useRealTimers());

describe('NativeSavedPlaceCardDetailController', () => {
  it('keeps hostile opaque IDs and repeated Retry entirely local', async () => {
    const { port, request } = harness();
    const opaque = Object.freeze({ cardId: CARD_ID });
    const controller = new NativeSavedPlaceCardDetailController(7, opaque, port);
    controller.start(7);
    controller.retry();
    controller.retry();
    await flush();
    expect(request).not.toHaveBeenCalled();
    expect(controller.snapshot()).toMatchObject({
      phase: 'DETAIL_GET_FAILED',
      invalidCardIdInput: opaque,
      canonicalCardId: null,
      poll: { logicalDispatchCount: 0 },
    });
  });

  it('consumes Back once before the delayed initial start can dispatch', async () => {
    const { port, request } = harness([detail(ready())]);
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port);
    controller.back();
    controller.back();
    controller.foreground({ generation: 1, outcome: 'SAME', principalEpoch: 7 }, 7);
    controller.start(7);
    await flush();
    expect(port.onBackToArchive).toHaveBeenCalledOnce();
    expect(request).not.toHaveBeenCalled();
    expect(controller.snapshot()).toMatchObject({ canonicalCardId: null, presentation: null });
  });

  it('projects a valid response, opens one dropdown at a time and never creates an effect', async () => {
    const maximum = createSavedPlaceCardDetailR26Fixtures().maximumKakao.response;
    const { port, request } = harness([detail(maximum)]);
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port, false);
    controller.start(7);
    await flush();
    expect(request).toHaveBeenCalledOnce();
    expect(controller.snapshot()).toMatchObject({
      phase: 'READY',
      presentation: {
        hero: { title: maximum.place.name, description: null, durationLabel: null },
        expandedDetail: null,
      },
    });
    controller.toggle('BUSINESS_HOURS');
    expect(controller.snapshot().presentation?.expandedDetail).toBe('BUSINESS_HOURS');
    controller.toggle('REPRESENTATIVE_MENU');
    expect(controller.snapshot().presentation?.expandedDetail).toBe('REPRESENTATIVE_MENU');
    expect(port.openExternal).not.toHaveBeenCalled();
  });

  it('keeps the personal v3 address available to copy after loading', async () => {
    const { port } = harness([detail(personal())]);
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port, false);
    controller.start(7);
    await flush();
    expect(controller.snapshot().presentation?.hero.title).toBe('느린꿈');
    expect(controller.presentationDetails()?.addressCopyValue).toBe('대구 남구 동덕로 84-7');
  });

  it('anchors polling, replaces PREPARING in place and clears both schedules on READY', async () => {
    const { port, request } = harness([detail(preparing()), detail(ready())]);
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port);
    controller.start(7);
    await flush();
    expect(controller.snapshot().phase).toBe('PREPARING');
    expect(request).toHaveBeenCalledTimes(1);
    await advance(2_000);
    expect(request).toHaveBeenCalledTimes(2);
    expect(controller.snapshot().phase).toBe('READY');
    await vi.advanceTimersByTimeAsync(12_000);
    expect(request).toHaveBeenCalledTimes(2);
  });

  it('reduces an equal-time completion before a non-boundary slot even when the slot timer fires first', async () => {
    let call = 0;
    const request = vi.fn<NativeSavedPlaceCardDetailRuntimePort['request']>(async () => {
      call += 1;
      if (call === 1) return detail(preparing());
      if (call === 2) {
        return new Promise((resolve) => {
          globalThis.setTimeout(() => resolve(detail(preparing())), 2_000);
        });
      }
      return detail(ready());
    });
    const { port } = harness();
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, {
      ...port,
      request,
    });
    controller.start(7);
    await flush();
    await advance(2_000);
    expect(request).toHaveBeenCalledTimes(2);
    await advance(2_000);
    expect(request).toHaveBeenCalledTimes(3);
    expect(controller.snapshot().phase).toBe('READY');
  });

  it('permanently skips an occupied anchored slot and waits for the next future slot', async () => {
    let resolveSecond!: (value: NativeSavedPlaceCardDetailRequestResult) => void;
    let call = 0;
    const request = vi.fn<NativeSavedPlaceCardDetailRuntimePort['request']>(async () => {
      call += 1;
      if (call === 1) return detail(preparing());
      if (call === 2) return new Promise((resolve) => (resolveSecond = resolve));
      return detail(ready());
    });
    const { port } = harness();
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, {
      ...port,
      request,
    });
    controller.start(7);
    await flush();
    await advance(2_000);
    expect(request).toHaveBeenCalledTimes(2);
    await advance(2_000);
    expect(request).toHaveBeenCalledTimes(2);
    await advance(1_000);
    resolveSecond(detail(preparing()));
    await flush();
    expect(request).toHaveBeenCalledTimes(2);
    await advance(1_000);
    expect(request).toHaveBeenCalledTimes(3);
  });

  it('gives the exact 12-second boundary precedence over an equal-time completion', async () => {
    let resolveSixth!: (value: NativeSavedPlaceCardDetailRequestResult) => void;
    const results: NativeSavedPlaceCardDetailRequestResult[] = [
      detail(preparing()),
      detail(preparing()),
      detail(preparing()),
      detail(preparing()),
      detail(preparing()),
    ];
    const request = vi.fn<NativeSavedPlaceCardDetailRuntimePort['request']>(async () => {
      const next = results.shift();
      if (next !== undefined) return next;
      return new Promise((resolve) => (resolveSixth = resolve));
    });
    const { port } = harness();
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, {
      ...port,
      request,
    });
    controller.start(7);
    await flush();
    for (let index = 0; index < 5; index += 1) {
      await advance(2_000);
    }
    expect(request).toHaveBeenCalledTimes(6);
    expect(controller.snapshot().phase).toBe('PREPARING');

    vi.setSystemTime(new Date(12_000));
    resolveSixth(detail(ready()));
    await flush();

    expect(controller.snapshot().phase).toBe('PREPARING_DELAYED');
    expect(controller.snapshot().activeRequest).toBeNull();
    expect(controller.snapshot().presentation?.hero.title).toBe(preparing().place.name);
  });

  it('gives the exact 12-second boundary precedence over an equal-time Auth completion', async () => {
    let resolveSecond!: (value: NativeSavedPlaceCardDetailRequestResult) => void;
    let requestCount = 0;
    const request = vi.fn<NativeSavedPlaceCardDetailRuntimePort['request']>(async () => {
      requestCount += 1;
      return requestCount === 1
        ? detail(preparing())
        : new Promise((resolve) => (resolveSecond = resolve));
    });
    const { port } = harness();
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, {
      ...port,
      request,
    });
    controller.start(7);
    await flush();
    await advance(2_000);
    vi.setSystemTime(new Date(12_000));
    resolveSecond({
      kind: 'auth',
      code: 'AUTH_ACCESS_EXPIRED',
      retryNotBeforeEpochMs: null,
      principalEpochAfterCleanup: 7,
    });
    await flush();
    expect(controller.snapshot().phase).toBe('PREPARING_DELAYED');
    expect(port.recoverAuth).not.toHaveBeenCalled();
  });

  it('preserves only the target on background and issues exactly one SAME-lineage foreground GET', async () => {
    const { port, request } = harness([detail(ready()), detail(ready())]);
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port);
    controller.start(7);
    await flush();
    controller.background(8);
    expect(controller.snapshot()).toMatchObject({
      phase: 'INITIAL_LOADING',
      canonicalCardId: CARD_ID,
      presentation: null,
      principalEpoch: 8,
    });
    controller.foreground({ generation: 1, outcome: 'SAME', principalEpoch: 8 }, 8);
    await flush();
    expect(request).toHaveBeenCalledTimes(2);
    controller.foreground({ generation: 1, outcome: 'SAME', principalEpoch: 8 }, 8);
    expect(request).toHaveBeenCalledTimes(2);
  });

  it('rejects a stale SAME foreground lease after the current principal epoch advances', async () => {
    const { port, request } = harness([detail(ready())]);
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port);
    controller.start(7);
    await flush();
    controller.background(8);
    controller.foreground({ generation: 1, outcome: 'SAME', principalEpoch: 8 }, 9);
    expect(request).toHaveBeenCalledOnce();
    expect(port.onPrincipalUnavailable).toHaveBeenCalledOnce();
    expect(controller.snapshot()).toMatchObject({
      canonicalCardId: null,
      presentation: null,
      principalEpoch: 9,
    });
  });

  it('settles a pre-start foreground lease exactly once and never starts after principal loss', async () => {
    const sameHarness = harness([detail(ready())]);
    const same = new NativeSavedPlaceCardDetailController(7, CARD_ID, sameHarness.port);
    same.background(8);
    same.foreground({ generation: 1, outcome: 'SAME', principalEpoch: 8 }, 8);
    same.start(8);
    await flush();
    expect(sameHarness.request).toHaveBeenCalledOnce();

    const changedHarness = harness([detail(ready())]);
    const changed = new NativeSavedPlaceCardDetailController(7, CARD_ID, changedHarness.port);
    changed.background(8);
    changed.foreground({ generation: 1, outcome: 'CHANGED' }, 9);
    changed.start(9);
    await flush();
    expect(changedHarness.request).not.toHaveBeenCalled();
    expect(changedHarness.port.onPrincipalUnavailable).toHaveBeenCalledOnce();
  });

  it('purges and closes on a changed/unavailable principal with zero fresh detail GET', async () => {
    const { port, request } = harness([detail(ready())]);
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port);
    controller.start(7);
    await flush();
    controller.background(8);
    controller.foreground({ generation: 1, outcome: 'CHANGED' }, 9);
    expect(request).toHaveBeenCalledOnce();
    expect(port.onPrincipalUnavailable).toHaveBeenCalledOnce();
    expect(controller.snapshot()).toMatchObject({ canonicalCardId: null, presentation: null });
  });

  it('keeps current Auth cleanup in the Shared panel and runs canonical recovery once', async () => {
    const { port, request } = harness([
      {
        kind: 'auth',
        code: 'AUTH_ACCESS_EXPIRED',
        retryNotBeforeEpochMs: null,
        principalEpochAfterCleanup: 7,
      },
      detail(ready()),
    ]);
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port);
    controller.start(7);
    await flush();
    await flush();
    expect(port.recoverAuth).toHaveBeenCalledOnce();
    expect(request).toHaveBeenCalledTimes(2);
    expect(controller.snapshot()).toMatchObject({ phase: 'READY', alreadyRanAutomaticAuth: true });
  });

  it('purges a visible polling body as soon as its exact current Auth cleanup is published', async () => {
    let resolvePoll!: (value: NativeSavedPlaceCardDetailRequestResult) => void;
    let pollSignal: AbortSignal | null = null;
    let call = 0;
    const { port } = harness();
    const request = vi.fn<NativeSavedPlaceCardDetailRuntimePort['request']>(
      async (_dispatch, signal) => {
        call += 1;
        if (call === 2) pollSignal = signal;
        return call === 1 ? detail(preparing()) : new Promise((resolve) => (resolvePoll = resolve));
      },
    );
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, {
      ...port,
      request,
    });
    controller.start(7);
    await flush();
    await advance(2_000);
    expect(controller.snapshot().presentation).not.toBeNull();
    const owner = Object.freeze(Object.create(null)) as NativeSavedPlaceDetailRequestOwner;
    controller.applyCurrentAuthCleanup(
      Object.freeze({
        generation: 1,
        owner,
        code: 'AUTH_REFRESH_AMBIGUOUS_EXPIRED',
        retryNotBeforeEpochMs: null,
        previousPrincipalEpoch: 7,
        principalEpoch: 8,
      }) satisfies NativeSavedPlaceDetailAuthCleanupMarker,
    );
    expect(controller.snapshot()).toMatchObject({
      phase: 'AUTH_LOGIN_REQUIRED',
      canonicalCardId: CARD_ID,
      principalEpoch: 8,
      presentation: null,
      activeRequest: null,
      notice: null,
    });
    expect((pollSignal as AbortSignal | null)?.aborted).toBe(true);
    resolvePoll(detail(ready()));
    await flush();
    expect(controller.snapshot().phase).toBe('AUTH_LOGIN_REQUIRED');
  });

  it('projects every Native Auth code through the Shared matrix without a local reinterpretation', async () => {
    for (const code of AUTH_PROBLEM_CODES) {
      const { port } = harness([
        {
          kind: 'auth',
          code,
          retryNotBeforeEpochMs: 60_000,
          principalEpochAfterCleanup: 7,
        },
      ]);
      vi.mocked(port.recoverAuth).mockImplementation(
        () => new Promise<NativeSavedPlaceSessionStepResult>(() => undefined),
      );
      const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port);
      controller.start(7);
      await flush();
      const expected = projectSavedPlaceCardDetailAuthProblem({
        code,
        channel: 'native',
        alreadyRanAutomaticAuth: false,
        retryNotBeforeEpochMs: 60_000,
      });
      expect(controller.snapshot().auth).toEqual(expected);
      expect(controller.snapshot().presentation).toBeNull();
      controller.dispose();
    }

    for (const code of AUTH_PROBLEM_CODES) {
      const { port } = harness([
        {
          kind: 'auth',
          code: 'AUTH_ACCESS_EXPIRED',
          retryNotBeforeEpochMs: null,
          principalEpochAfterCleanup: 7,
        },
        {
          kind: 'auth',
          code,
          retryNotBeforeEpochMs: 60_000,
          principalEpochAfterCleanup: 7,
        },
      ]);
      const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port);
      controller.start(7);
      await flush();
      await flush();
      const expected = projectSavedPlaceCardDetailAuthProblem({
        code,
        channel: 'native',
        alreadyRanAutomaticAuth: true,
        retryNotBeforeEpochMs: 60_000,
      });
      expect(controller.snapshot().auth).toEqual(expected);
      expect(controller.snapshot().alreadyRanAutomaticAuth).toBe(true);
      expect(port.recoverAuth).toHaveBeenCalledOnce();
      controller.dispose();
    }
  });

  it('enforces Retry-After immediately before and at its exact boundary', async () => {
    const { port, request } = harness([
      {
        kind: 'auth',
        code: 'AUTH_RATE_LIMITED',
        retryNotBeforeEpochMs: 60_000,
        principalEpochAfterCleanup: 7,
      },
      detail(ready()),
    ]);
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port);
    controller.start(7);
    await flush();
    vi.setSystemTime(new Date(59_999));
    controller.activateAuth();
    expect(request).toHaveBeenCalledOnce();
    vi.setSystemTime(new Date(60_000));
    controller.activateAuth();
    await flush();
    expect(request).toHaveBeenCalledTimes(2);
  });

  it('ignores a late not-started recovery after principal cleanup wins', async () => {
    let resolveRecovery!: (value: NativeSavedPlaceSessionStepResult) => void;
    const { port, request } = harness([
      {
        kind: 'auth',
        code: 'AUTH_ACCESS_EXPIRED',
        retryNotBeforeEpochMs: null,
        principalEpochAfterCleanup: 7,
      },
    ]);
    vi.mocked(port.recoverAuth).mockImplementation(
      () => new Promise((resolve) => (resolveRecovery = resolve)),
    );
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port);
    controller.start(7);
    await flush();
    controller.updatePrincipalEpoch(8);
    resolveRecovery('not-started');
    await flush();
    expect(request).toHaveBeenCalledOnce();
    expect(controller.snapshot()).toMatchObject({
      canonicalCardId: null,
      presentation: null,
      principalEpoch: 8,
    });
  });

  it.each(['back', 'background', 'dispose'] as const)(
    'aborts an in-flight request and ignores its late completion on %s',
    async (lifecycle) => {
      let resolve!: (value: NativeSavedPlaceCardDetailRequestResult) => void;
      let signal: AbortSignal | undefined;
      const { port } = harness();
      const request = vi.fn<NativeSavedPlaceCardDetailRuntimePort['request']>(
        (_dispatch, nextSignal) => {
          signal = nextSignal;
          return new Promise((accept) => (resolve = accept));
        },
      );
      const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, {
        ...port,
        request,
      });
      controller.start(7);
      if (lifecycle === 'back') controller.back();
      else if (lifecycle === 'background') controller.background(8);
      else controller.dispose();
      expect(signal?.aborted).toBe(true);
      resolve(detail(ready()));
      await flush();
      expect(controller.snapshot().presentation).toBeNull();
      expect(request).toHaveBeenCalledOnce();
    },
  );

  it('keeps the recovery-exhausted fence and never runs automatic Auth twice', async () => {
    const { port, request } = harness([
      {
        kind: 'auth',
        code: 'AUTH_ACCESS_EXPIRED',
        retryNotBeforeEpochMs: null,
        principalEpochAfterCleanup: 7,
      },
      {
        kind: 'auth',
        code: 'AUTH_ACCESS_EXPIRED',
        retryNotBeforeEpochMs: null,
        principalEpochAfterCleanup: 7,
      },
    ]);
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port);
    controller.start(7);
    await flush();
    await flush();
    expect(request).toHaveBeenCalledTimes(2);
    expect(port.recoverAuth).toHaveBeenCalledOnce();
    expect(controller.snapshot()).toMatchObject({
      phase: 'AUTH_LOGIN_REQUIRED',
      alreadyRanAutomaticAuth: true,
      presentation: null,
    });
  });

  it('confirms a Native session without refetch and requires one explicit retry', async () => {
    const { port, request } = harness([
      {
        kind: 'auth',
        code: 'AUTH_SESSION_CONFIRMATION_REQUIRED',
        retryNotBeforeEpochMs: null,
        principalEpochAfterCleanup: 7,
      },
      detail(ready()),
    ]);
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port);
    controller.start(7);
    await flush();
    expect(controller.snapshot().phase).toBe('AUTH_CONFIRM_SESSION');
    controller.activateAuth();
    await flush();
    expect(port.confirmSession).toHaveBeenCalledOnce();
    expect(request).toHaveBeenCalledOnce();
    expect(controller.snapshot()).toMatchObject({
      phase: 'AUTH_RETRYABLE',
      auth: { action: { type: 'RETRY' } },
    });
    controller.activateAuth();
    await flush();
    expect(request).toHaveBeenCalledTimes(2);
    expect(controller.snapshot().phase).toBe('READY');
  });

  it.each(['failed', 'not-started'] as const)(
    'retains the confirmation panel when confirmation is %s',
    async (outcome) => {
      const { port, request } = harness([
        {
          kind: 'auth',
          code: 'AUTH_SESSION_CONFIRMATION_REQUIRED',
          retryNotBeforeEpochMs: null,
          principalEpochAfterCleanup: 7,
        },
      ]);
      vi.mocked(port.confirmSession).mockResolvedValue(outcome);
      const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port);
      controller.start(7);
      await flush();
      controller.activateAuth();
      await flush();
      expect(controller.snapshot().phase).toBe('AUTH_CONFIRM_SESSION');
      expect(request).toHaveBeenCalledOnce();
    },
  );

  it('purges before the one-way policy handoff and never reopens detail', async () => {
    let release!: () => void;
    const { port, request } = harness([
      {
        kind: 'auth',
        code: 'AUTH_POLICY_ACCEPTANCE_REQUIRED',
        retryNotBeforeEpochMs: null,
        principalEpochAfterCleanup: 7,
      },
    ]);
    vi.mocked(port.handoffAuth).mockImplementation(
      () => new Promise<void>((resolve) => (release = resolve)),
    );
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port);
    controller.start(7);
    await flush();
    expect(controller.snapshot().phase).toBe('AUTH_POLICY_REQUIRED');
    controller.activateAuth();
    expect(controller.snapshot()).toMatchObject({
      phase: 'INITIAL_LOADING',
      canonicalCardId: null,
      presentation: null,
    });
    expect(port.handoffAuth).toHaveBeenCalledOnce();
    release();
    await flush();
    expect(request).toHaveBeenCalledOnce();
    expect(controller.snapshot().canonicalCardId).toBeNull();
  });

  it('keeps each placeholder notice for exactly 2000ms, replaces it, and fences Back', async () => {
    const { port } = harness();
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port);
    controller.start(7);
    await flush();
    for (const controlId of ['CALENDAR', 'SHARE', 'MORE'] as const) {
      controller.activatePlaceholder(controlId);
      expect(controller.snapshot().notice?.message).toBe('개발 예정입니다.');
      await vi.advanceTimersByTimeAsync(1_999);
      expect(controller.snapshot().notice?.message).toBe('개발 예정입니다.');
      await vi.advanceTimersByTimeAsync(1);
      expect(controller.snapshot().notice).toBeNull();
    }
    controller.activatePlaceholder('SHARE');
    const generation = controller.snapshot().notice?.generation;
    controller.activatePlaceholder('MORE');
    expect(controller.snapshot().notice?.generation).toBe((generation ?? 0) + 1);
    controller.back();
    await vi.advanceTimersByTimeAsync(2_000);
    expect(port.onBackToArchive).toHaveBeenCalledOnce();
    expect(controller.snapshot().notice).toBeNull();
  });

  it('recomputes the current Seoul day exactly at midnight without issuing a request', async () => {
    vi.setSystemTime(new Date('2026-09-07T14:59:59.000Z'));
    const fixtures = createSavedPlaceCardDetailR26Fixtures();
    const { port, request } = harness([detail(fixtures.maximumKakao.response)]);
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port);
    controller.start(7);
    await flush();
    expect(controller.snapshot().presentation?.businessHours).toMatchObject({
      kind: 'KAKAO',
      currentDay: 'MON',
    });
    await vi.advanceTimersByTimeAsync(999);
    expect(controller.snapshot().presentation?.businessHours).toMatchObject({ currentDay: 'MON' });
    await vi.advanceTimersByTimeAsync(1);
    expect(controller.snapshot().presentation?.businessHours).toMatchObject({
      kind: 'KAKAO',
      currentDay: 'TUE',
    });
    expect(request).toHaveBeenCalledOnce();
  });

  it('opens only a projected exact URL and maps Native opener rejection to the local notice', async () => {
    const { port } = harness();
    vi.mocked(port.openExternal).mockRejectedValueOnce(new Error('rejected'));
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port);
    controller.start(7);
    await flush();
    const action = controller.snapshot().presentation!.representativeSourceAction;
    controller.activateExternal(action);
    await flush();
    expect(port.openExternal).toHaveBeenCalledWith(action.url);
    expect(controller.snapshot().notice?.message).toBe('링크를 열지 못했어요.');
    controller.activateExternal({ ...action, url: 'https://attacker.test/' });
    expect(port.openExternal).toHaveBeenCalledTimes(1);
  });

  it('replaces a same-day Kakao timer and clears it for a Caption replacement', async () => {
    const fixtures = createSavedPlaceCardDetailR26Fixtures();
    const callbacks = new Map<object, () => void>();
    const cleared: object[] = [];
    const { port } = harness([detail(fixtures.maximumKakao.response)]);
    let handleId = 0;
    const setTimeout = vi.fn<NativeSavedPlaceCardDetailRuntimePort['setTimeout']>((callback) => {
      const handle = Object.freeze({ id: ++handleId });
      callbacks.set(handle, callback);
      return handle as unknown as ReturnType<typeof globalThis.setTimeout>;
    });
    const clearTimeout = vi.fn<NativeSavedPlaceCardDetailRuntimePort['clearTimeout']>((handle) => {
      cleared.push(handle as unknown as object);
      callbacks.delete(handle as unknown as object);
    });
    const now = Date.parse('2026-09-08T03:00:00.000Z');
    vi.setSystemTime(now);
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, {
      ...port,
      setTimeout,
      clearTimeout,
    });
    controller.start(7);
    await flush();
    expect(setTimeout).toHaveBeenCalledOnce();
    const firstHandle = setTimeout.mock.results[0]!.value as unknown as object;
    const firstCallback = callbacks.get(firstHandle)!;

    const internal = controller as unknown as {
      state: SavedPlaceCardDetailClientState;
      syncTimers: () => void;
    };
    const current = internal.state.presentation!;
    const kakaoReplacement = Object.freeze({
      ...current,
      businessHours: Object.freeze({ ...current.businessHours }),
    });
    internal.state = Object.freeze({ ...internal.state, presentation: kakaoReplacement });
    internal.syncTimers();
    expect(clearTimeout).toHaveBeenCalledWith(firstHandle);
    expect(setTimeout).toHaveBeenCalledTimes(2);
    firstCallback();
    expect(internal.state.presentation).toBe(kakaoReplacement);

    const caption = projectSavedPlaceCardDetailPresentation(fixtures.maximumCaption.response, {
      reduceMotion: true,
    });
    internal.state = Object.freeze({ ...internal.state, presentation: caption });
    internal.syncTimers();
    expect(clearTimeout).toHaveBeenCalledTimes(2);
    expect(setTimeout).toHaveBeenCalledTimes(2);
  });
});

describe('Native map-aware original source actions', () => {
  it('map-only original action preserves detail context, creates a local notice and never opens Kakao as an SNS source', async () => {
    const response = mapOnlyDetailTestFixture();
    const h = harness([detail(response)]);
    const controller = new NativeSavedPlaceCardDetailController(7, response.detail.card.id, h.port);
    controller.start(7);
    await flush();
    const before = controller.snapshot();
    expect(before.phase).toBe('READY');
    const action = before.presentation!.representativeSourceAction;
    expect(action.originalUnavailable).toBe(true);
    controller.activateExternal(action);
    expect(h.port.openExternal).not.toHaveBeenCalled();
    expect(controller.snapshot()).toMatchObject({
      phase: 'READY',
      canonicalCardId: before.canonicalCardId,
      notice: { message: '직접 저장한 카드라 원본이 없어요.' },
    });
    expect(controller.snapshot().presentation).toBe(before.presentation);
    controller.dispose();
  });
  it.each(['mixed', 'personal'])(
    'opens valid %s SNS originals and keeps an opener failure separate',
    async (kind) => {
      const response = kind === 'mixed' ? mapOnlyDetailTestFixture(true) : personal();
      const h = harness([detail(response)]);
      const controller = new NativeSavedPlaceCardDetailController(
        7,
        response.detail.card.id,
        h.port,
      );
      controller.start(7);
      await flush();
      const action = controller.snapshot().presentation!.representativeSourceAction;
      controller.activateExternal(action);
      await flush();
      expect(h.port.openExternal).toHaveBeenCalledWith(action.url);
      vi.mocked(h.port.openExternal).mockRejectedValueOnce(new Error('Failed'));
      controller.activateExternal(action);
      await flush();
      expect(controller.snapshot().notice?.message).toBe('링크를 열지 못했어요.');
      controller.dispose();
    },
  );
});


const confirmationLabel = (controller: NativeSavedPlaceCardDetailController) =>
  controller.snapshot().presentation?.infoGrid[2].confirmationProgress?.label;

describe('Native confirmation timer', () => {
  it('adds a single elapsed timer while keeping poll, boundary, notice and disclosure schedules', async () => {
    const { port, request } = harness([detail(preparing(true)), detail(preparing(true))]);
    const setTimeout = vi.fn(port.setTimeout);
    const clearTimeout = vi.fn(port.clearTimeout);
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, {
      ...port, setTimeout, clearTimeout,
    }, true);
    controller.start(7);
    await flush();
    expect(confirmationLabel(controller)).toBe('0초');
    expect(vi.getTimerCount()).toBe(3);
    const pollHandle = setTimeout.mock.results[0]!.value;
    const boundaryHandle = setTimeout.mock.results[1]!.value;
    controller.toggle('BUSINESS_HOURS');
    controller.activatePlaceholder('CALENDAR');
    const noticeHandle = setTimeout.mock.results.at(-1)!.value;
    const hours = controller.snapshot().presentation!.businessHours;
    await vi.advanceTimersByTimeAsync(999);
    expect(confirmationLabel(controller)).toBe('0초');
    await vi.advanceTimersByTimeAsync(1);
    expect(confirmationLabel(controller)).toBe('1초');
    expect(request).toHaveBeenCalledTimes(1);
    expect(controller.snapshot().presentation!.businessHours).toBe(hours);
    expect(controller.snapshot().presentation!.expandedDetail).toBe('BUSINESS_HOURS');
    for (const handle of [pollHandle, boundaryHandle, noticeHandle]) {
      expect(clearTimeout).not.toHaveBeenCalledWith(handle);
    }
    await advance(1_000);
    expect(request).toHaveBeenCalledTimes(2);
    expect(confirmationLabel(controller)).toBe('2초');
    expect(controller.snapshot().notice).toBeNull();
    expect(port.openExternal).not.toHaveBeenCalled();
    controller.dispose();
    expect(vi.getTimerCount()).toBe(0);
  });

  it('discards background time and ignores a queued callback after SAME foreground starts at zero', async () => {
    const { port, request } = harness([detail(preparing()), detail(preparing())]);
    const setTimeout = vi.fn(port.setTimeout);
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, { ...port, setTimeout });
    controller.start(7);
    await flush();
    const oldCallback = setTimeout.mock.calls.find(call => call[1] === 1_000)![0];
    await vi.advanceTimersByTimeAsync(1_000);
    expect(confirmationLabel(controller)).toBe('1초');
    controller.background(7);
    expect(controller.snapshot().presentation).toBeNull();
    expect(vi.getTimerCount()).toBe(0);
    vi.setSystemTime(60_000);
    controller.foreground({ generation: 1, outcome: 'SAME', principalEpoch: 7 }, 7);
    await flush();
    expect(request).toHaveBeenCalledTimes(2);
    expect(confirmationLabel(controller)).toBe('0초');
    const fresh = controller.snapshot();
    oldCallback();
    expect(controller.snapshot()).toBe(fresh);
    await vi.advanceTimersByTimeAsync(1_000);
    expect(confirmationLabel(controller)).toBe('1초');
    controller.dispose();
    expect(vi.getTimerCount()).toBe(0);
  });

  it('settles a late elapsed callback at 12 seconds without catching up or dispatching another GET', async () => {
    const { port, request } = harness([detail(preparing())]);
    const setTimeout = vi.fn(port.setTimeout);
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, { ...port, setTimeout });
    controller.start(7);
    await flush();
    let signal: AbortSignal | undefined;
    request.mockImplementation((_dispatch, currentSignal) => {
      signal = currentSignal;
      return new Promise(() => undefined);
    });
    await advance(2_000);
    vi.setSystemTime(50_000);
    await vi.advanceTimersByTimeAsync(1_000);
    expect(controller.snapshot().phase).toBe('PREPARING_DELAYED');
    expect(confirmationLabel(controller)).toBe('12초 경과');
    expect(signal?.aborted).toBe(true);
    expect(request).toHaveBeenCalledTimes(2);
    expect(vi.getTimerCount()).toBe(0);
    expect(port.recoverAuth).not.toHaveBeenCalled();
    expect(port.openExternal).not.toHaveBeenCalled();
    controller.dispose();
  });

  it.each(['back', 'dispose', 'principal'] as const)('ignores ticks and clears schedules after %s', async action => {
    const { port, request } = harness([detail(preparing())]);
    const setTimeout = vi.fn(port.setTimeout);
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, { ...port, setTimeout });
    controller.start(7);
    await flush();
    const callback = setTimeout.mock.calls.find(call => call[1] === 1_000)![0];
    await vi.advanceTimersByTimeAsync(1_000);
    if (action === 'principal') controller.updatePrincipalEpoch(8);
    else controller[action]();
    const state = controller.snapshot();
    expect(state.presentation).toBeNull();
    expect(vi.getTimerCount()).toBe(0);
    vi.setSystemTime(5_000);
    callback();
    expect(controller.snapshot()).toBe(state);
    expect(request).toHaveBeenCalledTimes(1);
  });

  it('admits a current directions action after a tick and clears timers on subsequent unmount', async () => {
    const { port, request } = harness([detail(preparing())]);
    const controller = new NativeSavedPlaceCardDetailController(7, CARD_ID, port);
    controller.start(7);
    await flush();
    const old = controller.snapshot();
    await vi.advanceTimersByTimeAsync(1_000);
    expect(controller.directions(old)).toBeNull();
    expect(port.onDirectionsRequested).not.toHaveBeenCalled();
    expect(controller.directions(controller.snapshot())).toBe(CARD_ID);
    expect(port.onDirectionsRequested).toHaveBeenCalledExactlyOnceWith();
    expect(request).toHaveBeenCalledTimes(1);
    expect(port.openExternal).not.toHaveBeenCalled();
    controller.dispose();
    expect(vi.getTimerCount()).toBe(0);
  });
});


describe('Naver direct controller lifecycle', () => {
  it('uses only the existing six requests and twelve-second ceiling for pending v3', async () => {
    vi.useFakeTimers(); vi.setSystemTime(0);
    const h = harness(Array.from({length: 8}, () => naverDetailResult('PENDING')));
    const controller = new NativeSavedPlaceCardDetailController(7, naverCardId, h.port, true, 'NAVER_V1');
    controller.start(7); await flush();
    expect(controller.snapshot().phase).toBe('PREPARING');
    await vi.advanceTimersByTimeAsync(12001);
    expect(h.request).toHaveBeenCalledTimes(6); expect(controller.snapshot().phase).toBe('PREPARING_DELAYED');
    controller.dispose(); vi.useRealTimers();
  });
  it('keeps base data and independently valid photos while null removes derived data and polling', async () => {
    vi.useFakeTimers(); vi.setSystemTime(0);
    const store = new NaverDirectVisibility(() => {}), start = store.snapshot('owner:v2:on');
    const h = harness([{...naverDetailResult(), publication: store.stamp('detail', [naverCardId])}]);
    Object.assign(h.port, {currentNaverVisibility: () => store.snapshot(start.context)});
    const controller = new NativeSavedPlaceCardDetailController(7, naverCardId, h.port, true, 'NAVER_V1');
    controller.start(7); await flush();
    const title = controller.snapshot().presentation!.hero.title;
    expect(controller.presentationDetails()!.naverDirect!.status).toBe('READY');
    store.accept(start, naverCardId, 'detail', true); controller.applyNaverVisibility();
    expect(controller.presentationDetails()!.naverDirect).toBeNull();expect(controller.snapshot().presentation!.hero.title).toBe(title);
    await vi.advanceTimersByTimeAsync(20000);expect(h.request).toHaveBeenCalledOnce();
    controller.dispose(); vi.useRealTimers();
  });
  it('rejects a completion from a previous selector/profile context', async () => {
    let context='on', finish!: (value: NativeSavedPlaceCardDetailRequestResult)=>void;
    const h=harness(); Object.assign(h.port,{currentPlaceProjectionContext:()=>context});
    h.request.mockImplementation(()=>new Promise(resolve=>{finish=resolve;}));
    const controller=new NativeSavedPlaceCardDetailController(7,naverCardId,h.port,true,'NAVER_V1');
    controller.start(7);context='off';finish(naverDetailResult());await flush();
    expect(controller.presentationDetails()).toBeNull();controller.dispose();
  });
});
