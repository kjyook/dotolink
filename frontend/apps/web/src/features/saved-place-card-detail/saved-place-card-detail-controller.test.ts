import { afterEach, describe, expect, it, vi } from 'vitest';
import { AUTH_PROBLEM_CODES } from '@pinpop/shared/auth';
import { parseSavedPlaceCardDetailV2Response, type SavedPlaceCardDetailV3Response } from '@pinpop/shared/saved-place-card-query';
import {
  createSavedPlaceCardDetailR26Fixtures,
  projectSavedPlaceCardDetailAuthProblem,
} from '@pinpop/shared/saved-place-card-detail-client';

import {
  classifyWebSavedPlaceCardDetailAuthHandoff,
  WebSavedPlaceCardDetailController,
  type WebSavedPlaceCardDetailRuntimePort,
} from './saved-place-card-detail-controller';
import type { WebSavedPlaceCardDetailRequestResult } from './saved-place-card-detail-request';

const cardId = '10000000-0000-4000-8000-000000000001';

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

function preparingResponse() {
  const raw = JSON.parse(createSavedPlaceCardDetailR26Fixtures().maximumCaption.bodyJson);
  raw.card.id = cardId;
  raw.placeEnrichment = {
    status: 'PREPARING',
    researchedAt: null,
    facts: [],
    citations: [],
    summaryItems: [],
    keywords: [],
    businessHours: { status: 'NOT_READY' },
  };
  return parseSavedPlaceCardDetailV2Response(raw);
}

function readyResponse() {
  const raw = JSON.parse(createSavedPlaceCardDetailR26Fixtures().maximumCaption.bodyJson);
  raw.card.id = cardId;
  return parseSavedPlaceCardDetailV2Response(raw);
}

function personalResponse(): SavedPlaceCardDetailV3Response {
  const card = readyResponse().card;
  return {
    schemaVersion: 'pinpop-saved-place-card-detail.v3', origin: 'USER_CONFIRMED', sourceInformation: null,
    detail: {
      card,
      source: { url: 'https://www.instagram.com/p/Daegu123/', platform: 'INSTAGRAM' },
      place: { kind: 'USER_CONFIRMED', name: '느린꿈', address: '대구 남구 동덕로 84-7', longitude: '128.000000000000000', latitude: '35.000000000000000', confirmedAt: card.savedAt },
      privateNote: null,
    },
  };
}

describe('saved-place card detail Web controller', () => {
  it('keeps the personal v3 address available to copy after loading', async () => {
    vi.stubGlobal('window', { setTimeout: globalThis.setTimeout, clearTimeout: globalThis.clearTimeout });
    const port: WebSavedPlaceCardDetailRuntimePort = {
      request: vi.fn(async () => ({ kind: 'detail', result: { kind: 'DETAIL_RESPONSE', response: personalResponse() } } as const)),
      handleAuthProjection: vi.fn(), recoverAuth: vi.fn(async () => false), confirmSession: vi.fn(async () => false),
      login: vi.fn(async () => 'REDIRECTED' as const), submitPolicy: vi.fn(async () => 'SUCCEEDED' as const),
      currentPrincipalEpoch: () => 1, navigateArchive: vi.fn(), now: () => 1_000,
    };
    const controller = new WebSavedPlaceCardDetailController(1, cardId, port);
    controller.start();
    await vi.waitFor(() => expect(controller.snapshot().presentation).not.toBeNull());
    expect(controller.presentationDetails()?.addressCopyValue).toBe('대구 남구 동덕로 84-7');
    controller.dispose();
  });
  it('atomically retains the exact current Auth panel while Provider cleanup advances epoch', async () => {
    vi.stubGlobal('window', {
      setTimeout: globalThis.setTimeout,
      clearTimeout: globalThis.clearTimeout,
    });
    let epoch = 1;
    const navigateArchive = vi.fn();
    const controllerRef: { current: WebSavedPlaceCardDetailController | null } = {
      current: null,
    };
    const port: WebSavedPlaceCardDetailRuntimePort = {
      request: vi.fn(async () => ({
        kind: 'auth' as const,
        code: 'AUTH_REFRESH_INVALID' as const,
        retryNotBeforeEpochMs: null,
      })),
      handleAuthProjection: vi.fn(() => {
        controllerRef.current?.providerPrincipalCleanup();
        epoch += 1;
      }),
      recoverAuth: vi.fn(async () => false),
      confirmSession: vi.fn(async () => false),
      login: vi.fn(async () => 'REDIRECTED' as const),
      submitPolicy: vi.fn(async () => 'SUCCEEDED' as const),
      currentPrincipalEpoch: () => epoch,
      navigateArchive,
      now: () => 1_000,
    };
    const controller = new WebSavedPlaceCardDetailController(1, cardId, port);
    controllerRef.current = controller;
    controller.start();
    await vi.waitFor(() => expect(controller.snapshot().auth).not.toBeNull());
    expect(controller.snapshot()).toMatchObject({
      canonicalCardId: cardId,
      principalEpoch: 2,
      presentation: null,
    });
    expect(navigateArchive).not.toHaveBeenCalled();
  });

  it('purges and replaces archive for an out-of-band principal cleanup', () => {
    vi.stubGlobal('window', {
      setTimeout: globalThis.setTimeout,
      clearTimeout: globalThis.clearTimeout,
    });
    const navigateArchive = vi.fn();
    const port: WebSavedPlaceCardDetailRuntimePort = {
      request: vi.fn(() => new Promise<never>(() => undefined)),
      handleAuthProjection: vi.fn(),
      recoverAuth: vi.fn(async () => false),
      confirmSession: vi.fn(async () => false),
      login: vi.fn(async () => 'REDIRECTED' as const),
      submitPolicy: vi.fn(async () => 'SUCCEEDED' as const),
      currentPrincipalEpoch: () => 2,
      navigateArchive,
      now: () => 1_000,
    };
    const controller = new WebSavedPlaceCardDetailController(1, cardId, port);
    controller.start();
    controller.providerPrincipalCleanup();
    expect(controller.snapshot()).toMatchObject({
      canonicalCardId: null,
      principalEpoch: 2,
      presentation: null,
      activeRequest: null,
    });
    expect(navigateArchive).toHaveBeenCalledTimes(1);
  });

  it('adopts the Provider bootstrap epoch before its one authenticated start', () => {
    vi.stubGlobal('window', {
      setTimeout: globalThis.setTimeout,
      clearTimeout: globalThis.clearTimeout,
    });
    const request = vi.fn(() => new Promise<never>(() => undefined));
    const port: WebSavedPlaceCardDetailRuntimePort = {
      request,
      handleAuthProjection: vi.fn(),
      recoverAuth: vi.fn(async () => false),
      confirmSession: vi.fn(async () => false),
      login: vi.fn(async () => 'REDIRECTED' as const),
      submitPolicy: vi.fn(async () => 'SUCCEEDED' as const),
      currentPrincipalEpoch: () => 1,
      navigateArchive: vi.fn(),
      now: () => 1_000,
    };
    const controller = new WebSavedPlaceCardDetailController(0, cardId, port);
    controller.principalChanged(1);
    controller.start();
    controller.start();
    expect(controller.snapshot()).toMatchObject({ principalEpoch: 1, canonicalCardId: cardId });
    expect(request).toHaveBeenCalledTimes(1);
    expect(port.navigateArchive).not.toHaveBeenCalled();
  });

  it('rebinds after a StrictMode mount-cleanup-mount cycle and ignores the disposed request', async () => {
    vi.stubGlobal('window', {
      setTimeout: globalThis.setTimeout,
      clearTimeout: globalThis.clearTimeout,
    });
    const first = Promise.withResolvers<WebSavedPlaceCardDetailRequestResult>();
    const second = Promise.withResolvers<WebSavedPlaceCardDetailRequestResult>();
    const signals: AbortSignal[] = [];
    const request = vi.fn((_dispatch, signal: AbortSignal) => {
      signals.push(signal);
      return signals.length === 1 ? first.promise : second.promise;
    });
    const port: WebSavedPlaceCardDetailRuntimePort = {
      request,
      handleAuthProjection: vi.fn(),
      recoverAuth: vi.fn(async () => false),
      confirmSession: vi.fn(async () => false),
      login: vi.fn(async () => 'REDIRECTED' as const),
      submitPolicy: vi.fn(async () => 'SUCCEEDED' as const),
      currentPrincipalEpoch: () => 1,
      navigateArchive: vi.fn(),
      now: () => 1_000,
    };
    const controller = new WebSavedPlaceCardDetailController(1, cardId, port);

    controller.start();
    controller.dispose();
    controller.updatePort(port);
    controller.start();

    expect(request).toHaveBeenCalledTimes(2);
    expect(signals[0]?.aborted).toBe(true);
    expect(signals[1]?.aborted).toBe(false);
    second.resolve({
      kind: 'detail',
      result: { kind: 'DETAIL_RESPONSE', response: readyResponse() },
    });
    await vi.waitFor(() => expect(controller.snapshot().presentation).not.toBeNull());
    const mountedPresentation = controller.snapshot().presentation;
    first.resolve({
      kind: 'detail',
      result: { kind: 'DETAIL_RESPONSE', response: preparingResponse() },
    });
    await Promise.resolve();
    expect(controller.snapshot().presentation).toBe(mountedPresentation);
  });

  it('closes a settled unusable Provider before dispatching a detail GET', () => {
    vi.stubGlobal('window', {
      setTimeout: globalThis.setTimeout,
      clearTimeout: globalThis.clearTimeout,
    });
    const request = vi.fn(() => new Promise<never>(() => undefined));
    const port: WebSavedPlaceCardDetailRuntimePort = {
      request,
      handleAuthProjection: vi.fn(),
      recoverAuth: vi.fn(async () => false),
      confirmSession: vi.fn(async () => false),
      login: vi.fn(async () => 'REDIRECTED' as const),
      submitPolicy: vi.fn(async () => 'SUCCEEDED' as const),
      currentPrincipalEpoch: () => 0,
      navigateArchive: vi.fn(),
      now: () => 1_000,
    };
    const controller = new WebSavedPlaceCardDetailController(0, cardId, port);
    controller.unavailableBeforeStart();
    controller.start();
    expect(request).not.toHaveBeenCalled();
    expect(port.navigateArchive).toHaveBeenCalledTimes(1);
  });

  it.each([
    'A0000000-0000-4000-8000-000000000001',
    '10000000-0000-4000-8000-000000000001/extra',
    '10000000-0000-4000-8000-000000000001%2Fextra',
    Object.freeze({ cardId }),
  ])('keeps an invalid browser target local across Retry without a GET: %s', (invalidCardId) => {
    vi.stubGlobal('window', {
      setTimeout: globalThis.setTimeout,
      clearTimeout: globalThis.clearTimeout,
    });
    const request = vi.fn(() => new Promise<never>(() => undefined));
    const port: WebSavedPlaceCardDetailRuntimePort = {
      request,
      handleAuthProjection: vi.fn(),
      recoverAuth: vi.fn(async () => false),
      confirmSession: vi.fn(async () => false),
      login: vi.fn(async () => 'REDIRECTED' as const),
      submitPolicy: vi.fn(async () => 'SUCCEEDED' as const),
      currentPrincipalEpoch: () => 1,
      navigateArchive: vi.fn(),
      now: () => 1_000,
    };
    const controller = new WebSavedPlaceCardDetailController(1, invalidCardId, port);
    controller.start();
    expect(controller.snapshot()).toMatchObject({
      canonicalCardId: null,
      phase: 'DETAIL_GET_FAILED',
      invalidTarget: true,
    });
    controller.retry();
    expect(request).not.toHaveBeenCalled();
  });

  it('aborts and consumes Back exactly once before any late completion', async () => {
    vi.stubGlobal('window', {
      setTimeout: globalThis.setTimeout,
      clearTimeout: globalThis.clearTimeout,
    });
    const deferred = Promise.withResolvers<never>();
    let signal: AbortSignal | null = null;
    const navigateArchive = vi.fn();
    const port: WebSavedPlaceCardDetailRuntimePort = {
      request: vi.fn((_dispatch, currentSignal) => {
        signal = currentSignal;
        return deferred.promise;
      }),
      handleAuthProjection: vi.fn(),
      recoverAuth: vi.fn(async () => false),
      confirmSession: vi.fn(async () => false),
      login: vi.fn(async () => 'REDIRECTED' as const),
      submitPolicy: vi.fn(async () => 'SUCCEEDED' as const),
      currentPrincipalEpoch: () => 1,
      navigateArchive,
      now: () => 0,
    };
    const controller = new WebSavedPlaceCardDetailController(1, cardId, port);
    controller.start();
    controller.back();
    controller.back();
    expect((signal as AbortSignal | null)?.aborted).toBe(true);
    expect(controller.snapshot()).toMatchObject({ canonicalCardId: null, activeRequest: null });
    expect(navigateArchive).toHaveBeenCalledTimes(1);
    await Promise.resolve();
  });

  it('runs one anchored Web poll and clears it on Back', async () => {
    vi.useFakeTimers();
    vi.stubGlobal('window', {
      setTimeout: globalThis.setTimeout,
      clearTimeout: globalThis.clearTimeout,
    });
    let now = 0;
    const request = vi.fn(async () => ({
      kind: 'detail' as const,
      result: { kind: 'DETAIL_RESPONSE' as const, response: preparingResponse() },
    }));
    const port: WebSavedPlaceCardDetailRuntimePort = {
      request,
      handleAuthProjection: vi.fn(),
      recoverAuth: vi.fn(async () => false),
      confirmSession: vi.fn(async () => false),
      login: vi.fn(async () => 'REDIRECTED' as const),
      submitPolicy: vi.fn(async () => 'SUCCEEDED' as const),
      currentPrincipalEpoch: () => 1,
      navigateArchive: vi.fn(),
      now: () => now,
    };
    const controller = new WebSavedPlaceCardDetailController(1, cardId, port);
    controller.start();
    await vi.waitFor(() => expect(controller.snapshot().phase).toBe('PREPARING'));
    expect(request).toHaveBeenCalledTimes(1);
    now = 1_999;
    await vi.advanceTimersByTimeAsync(1_999);
    expect(request).toHaveBeenCalledTimes(1);
    now = 2_000;
    await vi.advanceTimersByTimeAsync(1);
    await vi.waitFor(() => expect(request).toHaveBeenCalledTimes(2));
    controller.back();
    now = 10_000;
    await vi.advanceTimersByTimeAsync(8_000);
    expect(request).toHaveBeenCalledTimes(2);
  });

  it('restarts the exact local notice timer without additional network', async () => {
    vi.useFakeTimers();
    vi.stubGlobal('window', {
      setTimeout: globalThis.setTimeout,
      clearTimeout: globalThis.clearTimeout,
    });
    const request = vi.fn(async () => ({
      kind: 'detail' as const,
      result: { kind: 'DETAIL_RESPONSE' as const, response: readyResponse() },
    }));
    const port: WebSavedPlaceCardDetailRuntimePort = {
      request,
      handleAuthProjection: vi.fn(),
      recoverAuth: vi.fn(async () => false),
      confirmSession: vi.fn(async () => false),
      login: vi.fn(async () => 'REDIRECTED' as const),
      submitPolicy: vi.fn(async () => 'SUCCEEDED' as const),
      currentPrincipalEpoch: () => 1,
      navigateArchive: vi.fn(),
      now: () => 0,
    };
    const controller = new WebSavedPlaceCardDetailController(1, cardId, port);
    controller.start();
    await vi.waitFor(() => expect(controller.snapshot().presentation).not.toBeNull());
    controller.placeholder('CALENDAR');
    const firstGeneration = controller.snapshot().notice?.generation;
    await vi.advanceTimersByTimeAsync(1_999);
    expect(controller.snapshot().notice?.generation).toBe(firstGeneration);
    controller.placeholder('SHARE');
    expect(controller.snapshot().notice?.generation).toBeGreaterThan(firstGeneration ?? 0);
    await vi.advanceTimersByTimeAsync(1_999);
    expect(controller.snapshot().notice).not.toBeNull();
    await vi.advanceTimersByTimeAsync(1);
    expect(controller.snapshot().notice).toBeNull();
    expect(request).toHaveBeenCalledTimes(1);
  });

  it('keeps one automatic Auth attempt and denies a second recovery', async () => {
    vi.stubGlobal('window', {
      setTimeout: globalThis.setTimeout,
      clearTimeout: globalThis.clearTimeout,
    });
    const request = vi.fn<WebSavedPlaceCardDetailRuntimePort['request']>().mockResolvedValue({
      kind: 'auth',
      code: 'AUTH_ACCESS_EXPIRED',
      retryNotBeforeEpochMs: null,
    });
    const recoverAuth = vi.fn(async () => true);
    const port: WebSavedPlaceCardDetailRuntimePort = {
      request,
      handleAuthProjection: vi.fn(),
      recoverAuth,
      confirmSession: vi.fn(async () => false),
      login: vi.fn(async () => 'REDIRECTED' as const),
      submitPolicy: vi.fn(async () => 'SUCCEEDED' as const),
      currentPrincipalEpoch: () => 1,
      navigateArchive: vi.fn(),
      now: () => 0,
    };
    const controller = new WebSavedPlaceCardDetailController(1, cardId, port);
    controller.start();
    await vi.waitFor(() => expect(request).toHaveBeenCalledTimes(2));
    await vi.waitFor(() => expect(controller.snapshot().phase).toBe('AUTH_LOGIN_REQUIRED'));
    expect(recoverAuth).toHaveBeenCalledTimes(1);
    expect(controller.snapshot().alreadyRanAutomaticAuth).toBe(true);
  });

  it('classifies provider redirect, success, local failure, and unchanged Auth outcomes', () => {
    const anonymous = { kind: 'anonymous' };
    const redirecting = { kind: 'redirecting' };
    const policyRequired = {
      kind: 'authenticated',
      account: { policyAcceptanceRequired: true },
    };
    const policyAccepted = {
      kind: 'authenticated',
      account: { policyAcceptanceRequired: false },
    };
    expect(
      classifyWebSavedPlaceCardDetailAuthHandoff({
        operation: 'LOGIN',
        before: anonymous,
        after: redirecting,
        locationChanged: false,
      }),
    ).toBe('REDIRECTED');
    expect(
      classifyWebSavedPlaceCardDetailAuthHandoff({
        operation: 'SHOW_POLICY_CONSENT',
        before: policyRequired,
        after: policyAccepted,
        locationChanged: false,
      }),
    ).toBe('SUCCEEDED');
    for (const kind of ['retryable-error', 'terminal-error']) {
      expect(
        classifyWebSavedPlaceCardDetailAuthHandoff({
          operation: 'SHOW_POLICY_CONSENT',
          before: policyRequired,
          after: { kind },
          locationChanged: false,
        }),
      ).toBe('FAILED');
    }
    expect(
      classifyWebSavedPlaceCardDetailAuthHandoff({
        operation: 'LOGIN',
        before: anonymous,
        after: anonymous,
        locationChanged: false,
      }),
    ).toBe('UNCHANGED');
    expect(
      classifyWebSavedPlaceCardDetailAuthHandoff({
        operation: 'LOGIN',
        before: redirecting,
        after: redirecting,
        locationChanged: false,
      }),
    ).toBe('UNCHANGED');
    expect(
      classifyWebSavedPlaceCardDetailAuthHandoff({
        operation: 'SHOW_POLICY_CONSENT',
        before: policyAccepted,
        after: policyAccepted,
        locationChanged: false,
      }),
    ).toBe('UNCHANGED');
  });

  it('projects every Web Auth code through the controller for both recovery fences', async () => {
    vi.stubGlobal('window', {
      setTimeout: globalThis.setTimeout,
      clearTimeout: globalThis.clearTimeout,
    });
    for (const code of AUTH_PROBLEM_CODES) {
      const retryNotBeforeEpochMs = code === 'AUTH_RATE_LIMITED' ? 12_345 : null;
      const request = vi.fn(async () => ({
        kind: 'auth' as const,
        code,
        retryNotBeforeEpochMs,
      }));
      const controller = new WebSavedPlaceCardDetailController(1, cardId, {
        request,
        handleAuthProjection: vi.fn(),
        recoverAuth: vi.fn(() => new Promise<boolean>(() => undefined)),
        confirmSession: vi.fn(() => new Promise<boolean>(() => undefined)),
        login: vi.fn(async () => 'UNCHANGED' as const),
        submitPolicy: vi.fn(async () => 'UNCHANGED' as const),
        currentPrincipalEpoch: () => 1,
        navigateArchive: vi.fn(),
        now: () => 0,
      });
      controller.start();
      const expected = projectSavedPlaceCardDetailAuthProblem({
        code,
        channel: 'web',
        alreadyRanAutomaticAuth: false,
        retryNotBeforeEpochMs,
      });
      await vi.waitFor(() => expect(controller.snapshot().auth).toEqual(expected));
      expect(controller.snapshot().phase).toBe(expected.phase);
      expect(request).toHaveBeenCalledTimes(1);
      controller.dispose();
    }

    for (const code of AUTH_PROBLEM_CODES) {
      const retryNotBeforeEpochMs = code === 'AUTH_RATE_LIMITED' ? 12_345 : null;
      const request = vi
        .fn<WebSavedPlaceCardDetailRuntimePort['request']>()
        .mockResolvedValueOnce({
          kind: 'auth',
          code: 'AUTH_ACCESS_EXPIRED',
          retryNotBeforeEpochMs: null,
        })
        .mockResolvedValueOnce({ kind: 'auth', code, retryNotBeforeEpochMs });
      const controller = new WebSavedPlaceCardDetailController(1, cardId, {
        request,
        handleAuthProjection: vi.fn(),
        recoverAuth: vi.fn(async () => true),
        confirmSession: vi.fn(async () => false),
        login: vi.fn(async () => 'UNCHANGED' as const),
        submitPolicy: vi.fn(async () => 'UNCHANGED' as const),
        currentPrincipalEpoch: () => 1,
        navigateArchive: vi.fn(),
        now: () => 0,
      });
      controller.start();
      const expected = projectSavedPlaceCardDetailAuthProblem({
        code,
        channel: 'web',
        alreadyRanAutomaticAuth: true,
        retryNotBeforeEpochMs,
      });
      await vi.waitFor(() => expect(request).toHaveBeenCalledTimes(2));
      await vi.waitFor(() => expect(controller.snapshot().auth).toEqual(expected));
      expect(controller.snapshot().phase).toBe(expected.phase);
      expect(controller.snapshot().alreadyRanAutomaticAuth).toBe(true);
      controller.dispose();
    }
  });

  it('retains no-op Auth panels and navigates only current success or failure handoffs', async () => {
    vi.stubGlobal('window', {
      setTimeout: globalThis.setTimeout,
      clearTimeout: globalThis.clearTimeout,
    });
    const navigateArchive = vi.fn();
    const login = vi
      .fn<WebSavedPlaceCardDetailRuntimePort['login']>()
      .mockResolvedValueOnce('UNCHANGED')
      .mockResolvedValueOnce('FAILED');
    const loginPort: WebSavedPlaceCardDetailRuntimePort = {
      request: vi.fn(async () => ({
        kind: 'auth' as const,
        code: 'AUTH_REFRESH_AMBIGUOUS_EXPIRED' as const,
        retryNotBeforeEpochMs: null,
      })),
      handleAuthProjection: vi.fn(),
      recoverAuth: vi.fn(async () => false),
      confirmSession: vi.fn(async () => false),
      login,
      submitPolicy: vi.fn(async () => 'SUCCEEDED' as const),
      currentPrincipalEpoch: () => 1,
      navigateArchive,
      now: () => 0,
    };
    const loginController = new WebSavedPlaceCardDetailController(1, cardId, loginPort);
    loginController.start();
    await vi.waitFor(() => expect(loginController.snapshot().phase).toBe('AUTH_LOGIN_REQUIRED'));
    loginController.authAction();
    await vi.waitFor(() => expect(login).toHaveBeenCalledTimes(1));
    expect(navigateArchive).not.toHaveBeenCalled();
    expect(loginController.snapshot().phase).toBe('AUTH_LOGIN_REQUIRED');
    loginController.authAction();
    await vi.waitFor(() => expect(navigateArchive).toHaveBeenCalledTimes(1));
    expect(login).toHaveBeenCalledTimes(2);

    const policyNavigate = vi.fn();
    const submitPolicy = vi
      .fn<WebSavedPlaceCardDetailRuntimePort['submitPolicy']>()
      .mockResolvedValueOnce('UNCHANGED')
      .mockResolvedValueOnce('SUCCEEDED');
    const policyPort: WebSavedPlaceCardDetailRuntimePort = {
      ...loginPort,
      request: vi.fn(async () => ({
        kind: 'auth' as const,
        code: 'AUTH_POLICY_ACCEPTANCE_REQUIRED' as const,
        retryNotBeforeEpochMs: null,
      })),
      login: vi.fn(async () => 'REDIRECTED' as const),
      submitPolicy,
      navigateArchive: policyNavigate,
    };
    const policyController = new WebSavedPlaceCardDetailController(1, cardId, policyPort);
    policyController.start();
    await vi.waitFor(() => expect(policyController.snapshot().phase).toBe('AUTH_POLICY_REQUIRED'));
    policyController.authAction();
    await vi.waitFor(() => expect(submitPolicy).toHaveBeenCalledTimes(1));
    expect(policyNavigate).not.toHaveBeenCalled();
    expect(policyController.snapshot().phase).toBe('AUTH_POLICY_REQUIRED');
    policyController.authAction();
    await vi.waitFor(() => expect(policyNavigate).toHaveBeenCalledTimes(1));
    expect(submitPolicy).toHaveBeenCalledTimes(2);

    const redirectNavigate = vi.fn();
    const redirectController = new WebSavedPlaceCardDetailController(1, cardId, {
      ...loginPort,
      login: vi.fn(async () => 'REDIRECTED' as const),
      navigateArchive: redirectNavigate,
    });
    redirectController.start();
    await vi.waitFor(() => expect(redirectController.snapshot().phase).toBe('AUTH_LOGIN_REQUIRED'));
    redirectController.authAction();
    await Promise.resolve();
    expect(redirectNavigate).not.toHaveBeenCalled();
  });

  it('ignores stale and post-dispose Auth handoff completions', async () => {
    vi.stubGlobal('window', {
      setTimeout: globalThis.setTimeout,
      clearTimeout: globalThis.clearTimeout,
    });
    let resolveLogin!: (outcome: 'FAILED') => void;
    const login = vi.fn(() => new Promise<'FAILED'>((resolve) => (resolveLogin = resolve)));
    const navigateArchive = vi.fn();
    const port: WebSavedPlaceCardDetailRuntimePort = {
      request: vi.fn(async () => ({
        kind: 'auth' as const,
        code: 'AUTH_REFRESH_AMBIGUOUS_EXPIRED' as const,
        retryNotBeforeEpochMs: null,
      })),
      handleAuthProjection: vi.fn(),
      recoverAuth: vi.fn(async () => false),
      confirmSession: vi.fn(async () => false),
      login,
      submitPolicy: vi.fn(async () => 'UNCHANGED' as const),
      currentPrincipalEpoch: () => 1,
      navigateArchive,
      now: () => 0,
    };
    const controller = new WebSavedPlaceCardDetailController(1, cardId, port);
    controller.start();
    await vi.waitFor(() => expect(controller.snapshot().phase).toBe('AUTH_LOGIN_REQUIRED'));
    controller.authAction();
    await vi.waitFor(() => expect(login).toHaveBeenCalledTimes(1));
    controller.principalChanged(2);
    expect(navigateArchive).toHaveBeenCalledTimes(1);
    resolveLogin('FAILED');
    await Promise.resolve();
    expect(navigateArchive).toHaveBeenCalledTimes(1);

    let resolvePolicy!: (outcome: 'SUCCEEDED') => void;
    const postDisposeNavigate = vi.fn();
    const policyController = new WebSavedPlaceCardDetailController(1, cardId, {
      ...port,
      request: vi.fn(async () => ({
        kind: 'auth' as const,
        code: 'AUTH_POLICY_ACCEPTANCE_REQUIRED' as const,
        retryNotBeforeEpochMs: null,
      })),
      submitPolicy: vi.fn(() => new Promise<'SUCCEEDED'>((resolve) => (resolvePolicy = resolve))),
      navigateArchive: postDisposeNavigate,
    });
    policyController.start();
    await vi.waitFor(() => expect(policyController.snapshot().phase).toBe('AUTH_POLICY_REQUIRED'));
    policyController.authAction();
    policyController.dispose();
    resolvePolicy('SUCCEEDED');
    await Promise.resolve();
    expect(postDisposeNavigate).not.toHaveBeenCalled();
  });
});


function confirmationHarness(result: WebSavedPlaceCardDetailRequestResult = {
  kind: 'detail', result: { kind: 'DETAIL_RESPONSE', response: preparingResponse() },
}) {
  vi.useFakeTimers();
  vi.setSystemTime(0);
  const setTimeout = vi.fn(globalThis.setTimeout);
  const clearTimeout = vi.fn(globalThis.clearTimeout);
  vi.stubGlobal('window', { setTimeout, clearTimeout });
  const request = vi.fn<WebSavedPlaceCardDetailRuntimePort['request']>(async () => result);
  const port: WebSavedPlaceCardDetailRuntimePort = {
    request, handleAuthProjection: vi.fn(), recoverAuth: vi.fn(async () => false),
    confirmSession: vi.fn(async () => false), login: vi.fn(async () => 'REDIRECTED' as const),
    submitPolicy: vi.fn(async () => 'SUCCEEDED' as const), currentPrincipalEpoch: () => 1,
    navigateArchive: vi.fn(), now: Date.now,
  };
  const controller = new WebSavedPlaceCardDetailController(1, cardId, port);
  controller.start();
  return { controller, port, request, setTimeout, clearTimeout };
}
async function flushConfirmation() {
  await Promise.resolve();
  await Promise.resolve();
  await Promise.resolve();
}
const elapsedLabel = (controller: WebSavedPlaceCardDetailController) =>
  controller.snapshot().presentation?.infoGrid[2].confirmationProgress?.label;

describe('Web confirmation timer', () => {
  it('adds one elapsed timer without resetting the poll, boundary, notice or disclosure', async () => {
    const { controller, request, setTimeout, clearTimeout } = confirmationHarness();
    await flushConfirmation();
    expect(elapsedLabel(controller)).toBe('0초');
    expect(vi.getTimerCount()).toBe(3);
    const pollHandle = setTimeout.mock.results[0]!.value;
    const boundaryHandle = setTimeout.mock.results[1]!.value;
    controller.toggle('BUSINESS_HOURS');
    controller.placeholder('CALENDAR');
    const noticeHandle = setTimeout.mock.results.at(-1)!.value;
    const hours = controller.snapshot().presentation!.businessHours;
    await vi.advanceTimersByTimeAsync(999);
    expect(elapsedLabel(controller)).toBe('0초');
    await vi.advanceTimersByTimeAsync(1);
    expect(elapsedLabel(controller)).toBe('1초');
    expect(request).toHaveBeenCalledTimes(1);
    expect(controller.snapshot().presentation!.businessHours).toBe(hours);
    expect(controller.snapshot().presentation!.expandedDetail).toBe('BUSINESS_HOURS');
    for (const handle of [pollHandle, boundaryHandle, noticeHandle]) {
      expect(clearTimeout).not.toHaveBeenCalledWith(handle);
    }
    await vi.advanceTimersByTimeAsync(1_000);
    expect(request).toHaveBeenCalledTimes(2);
    expect(elapsedLabel(controller)).toBe('2초');
    expect(controller.snapshot().notice).toBeNull();
    controller.dispose();
    expect(vi.getTimerCount()).toBe(0);
  });

  it('settles a throttled callback at the boundary, freezes 12 seconds and aborts without another GET', async () => {
    const { controller, request, port } = confirmationHarness();
    await flushConfirmation();
    let signal: AbortSignal | undefined;
    request.mockImplementation((_dispatch, currentSignal) => {
      signal = currentSignal;
      return new Promise(() => undefined);
    });
    await vi.advanceTimersByTimeAsync(2_000);
    vi.setSystemTime(50_000);
    await vi.advanceTimersByTimeAsync(1_000);
    expect(controller.snapshot().phase).toBe('PREPARING_DELAYED');
    expect(elapsedLabel(controller)).toBe('12초 경과');
    expect(signal?.aborted).toBe(true);
    expect(request).toHaveBeenCalledTimes(2);
    expect(vi.getTimerCount()).toBe(0);
    expect(port.recoverAuth).not.toHaveBeenCalled();
    expect(port.navigateArchive).not.toHaveBeenCalled();
    controller.dispose();
  });

  it.each(['back', 'dispose', 'principal'] as const)('clears timers and ignores queued ticks after %s', async action => {
    const { controller, request, setTimeout } = confirmationHarness();
    await flushConfirmation();
    const callback = setTimeout.mock.calls.find((call) => call[1] === 1_000)![0] as () => void;
    await vi.advanceTimersByTimeAsync(1_000);
    if (action === 'principal') controller.principalChanged(2);
    else controller[action]();
    const state = controller.snapshot();
    expect(state.presentation).toBeNull();
    expect(vi.getTimerCount()).toBe(0);
    vi.setSystemTime(5_000);
    callback();
    expect(controller.snapshot()).toBe(state);
    expect(request).toHaveBeenCalledTimes(1);
  });

  it('keeps a fresh directions activation usable after an elapsed tick', async () => {
    const { controller, request } = confirmationHarness();
    await flushConfirmation();
    const old = controller.snapshot();
    await vi.advanceTimersByTimeAsync(1_000);
    expect(controller.directions(old)).toBeNull();
    expect(controller.directions(controller.snapshot())).toBe(cardId);
    expect(request).toHaveBeenCalledTimes(1);
    controller.dispose();
    expect(vi.getTimerCount()).toBe(0);
  });
});
