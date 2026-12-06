import { beforeEach, describe, expect, it, vi } from 'vitest';
import { projectAuthProblemAction, type SavedPlaceCardSaveRequest } from '@pinpop/shared';

const compatibilityHarness = vi.hoisted(() => ({
  commitments: [] as unknown[],
  responses: [] as unknown[],
  reset() {
    compatibilityHarness.commitments = [];
    compatibilityHarness.responses = [];
  },
}));

vi.mock('../auth', () => ({
  AuthenticatedNativeSavedPlaceCardRequestAborted: class extends Error {},
}));

vi.mock('@pinpop/shared/saved-place-card-client', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@pinpop/shared/saved-place-card-client')>();
  return {
    ...actual,
    startSavedPlaceCardSave: (
      state: Parameters<typeof actual.startSavedPlaceCardSave>[0],
      input: Parameters<typeof actual.startSavedPlaceCardSave>[1],
    ) => {
      compatibilityHarness.responses.push(input.response);
      compatibilityHarness.commitments.push(input.commitment);
      return actual.startSavedPlaceCardSave(state, input);
    },
  };
});

import { createNativePlaceResolutionDevFixtureV3 } from './dev-fixtures';
import { createPlaceCandidateSelectionPresentation } from './resolution-model';
import { createPlaceCandidateSelectionState } from './selection-state';
import {
  NativeSavedPlaceSaveController,
  NativeSavedPlaceSaveRuntimeBridge,
  classifyNativeSavedPlaceSaveAuthEntry,
  projectNativeSavedPlaceSaveAuthBoundary,
  projectNativeSavedPlaceSavePresentation,
} from './saved-place-save-controller';
import controllerSource from './saved-place-save-controller.ts?raw';

const KEY = '10000000-0000-4000-8000-000000000150';

function input() {
  const response = createNativePlaceResolutionDevFixtureV3('ready', true);
  const initial = createPlaceCandidateSelectionPresentation(response, {});
  const selections = createPlaceCandidateSelectionState(initial.view.rows);
  return {
    response,
    commitment: createPlaceCandidateSelectionPresentation(response, selections).commitment,
  };
}

const success = {
  kind: 'success' as const,
  body: {
    schemaVersion: 'saved-place-card-batch.v1',
    items: [
      {
        selectionIndex: 0,
        cardId: '20000000-0000-4000-8000-000000000150',
        outcome: 'CREATED',
        revision: 1,
      },
    ],
  },
};

describe('Native saved-place save controller', () => {
  beforeEach(() => compatibilityHarness.reset());

  it.each(['CREATED', 'SOURCE_ATTACHED', 'ALREADY_SAVED'] as const)(
    'observes only a newly created card for %s and isolates observer errors', async (outcome) => {
      const onCardCreated = vi.fn(() => { throw new Error('Synthetic observer failure'); });
      const controller = new NativeSavedPlaceSaveController({
        createIdempotencyKey: () => KEY,
        currentPrincipalEpoch: () => 1,
        now: () => 1_000,
        onCardCreated,
        request: vi.fn(async () => ({ ...success, body: {
          ...success.body, items: success.body.items.map((item) => ({ ...item, outcome })),
        } })),
      });
      const current = input();
      controller.start(current.response, current.commitment);
      controller.start(current.response, current.commitment);
      await vi.waitFor(() => expect(controller.snapshot().phase).toBe('succeeded'));
      controller.retry();
      expect(onCardCreated).toHaveBeenCalledTimes(outcome === 'CREATED' ? 1 : 0);
      if (outcome === 'CREATED') expect(onCardCreated).toHaveBeenCalledExactlyOnceWith();
    },
  );

  it('names all three complete outcomes using counts only', () => {
    const presentation = projectNativeSavedPlaceSavePresentation({
      phase: 'succeeded',
      busy: false,
      canRetry: false,
      failure: null,
      summary: {
        total: 3,
        created: 1,
        sourceAttached: 1,
        alreadySaved: 1,
        outcomes: ['CREATED', 'SOURCE_ATTACHED', 'ALREADY_SAVED'],
      },
    });

    expect(presentation.message).toBe(
      '장소 3곳을 저장했어요. 새 카드 1곳, 출처 추가 1곳, 이미 저장됨 1곳이에요.',
    );
    expect(presentation.outcomeCounts).toEqual({
      total: 3,
      created: 1,
      sourceAttached: 1,
      alreadySaved: 1,
    });
    expect(presentation.outcomeCounts!.total).toBe(
      presentation.outcomeCounts!.created +
        presentation.outcomeCounts!.sourceAttached +
        presentation.outcomeCounts!.alreadySaved,
    );
    expect(presentation).not.toHaveProperty('outcomes');
    expect(presentation.message).not.toContain('20000000');
  });

  it('classifies authenticated, policy, anonymous and unavailable auth boundaries', () => {
    expect(classifyNativeSavedPlaceSaveAuthEntry({ phase: 'authenticated' })).toBe('save');
    expect(classifyNativeSavedPlaceSaveAuthEntry({ phase: 'policy-required' })).toBe('policy');
    expect(classifyNativeSavedPlaceSaveAuthEntry({ phase: 'anonymous' })).toBe('login');
    expect(
      classifyNativeSavedPlaceSaveAuthEntry({
        phase: 'terminal-error',
        reason: 'account-unavailable',
      }),
    ).toBe('blocked');
  });

  it('does not overwrite an exact terminal auth action with ambient account state', () => {
    const exactPresentation = {
      action: 'login' as const,
      busy: false,
      buttonLabel: '선택 완료' as const,
      message: '로그인 상태를 다시 확인해 주세요.',
      outcomeCounts: null,
      phase: 'terminal-failed' as const,
      tone: 'error' as const,
    };

    expect(
      projectNativeSavedPlaceSaveAuthBoundary(exactPresentation, {
        phase: 'terminal-error',
        reason: 'account-unavailable',
      }),
    ).toBe(exactPresentation);
    expect(
      projectNativeSavedPlaceSaveAuthBoundary(
        {
          action: null,
          busy: false,
          buttonLabel: '선택 완료',
          message: null,
          outcomeCounts: null,
          phase: 'idle',
          tone: 'neutral',
        },
        { phase: 'terminal-error', reason: 'account-unavailable' },
      ),
    ).toMatchObject({ phase: 'terminal-failed', action: null });
  });

  it('freezes one explicit attempt, blocks double press and projects safe success counts', async () => {
    const request = vi.fn(
      async (_request: SavedPlaceCardSaveRequest, _signal: AbortSignal) => success,
    );
    const controller = new NativeSavedPlaceSaveController({
      createIdempotencyKey: () => KEY,
      currentPrincipalEpoch: () => 1,
      now: () => 1_000,
      request,
    });
    const current = input();

    controller.start(current.response, current.commitment);
    controller.start(current.response, current.commitment);

    expect(controller.snapshot()).toMatchObject({
      busy: true,
      buttonLabel: '저장 중…',
      outcomeCounts: null,
    });
    expect(compatibilityHarness.responses).toHaveLength(2);
    expect(compatibilityHarness.responses[0]).toBe(current.response);
    expect(compatibilityHarness.responses[1]).toBe(current.response);
    expect(compatibilityHarness.commitments[0]).toBe(current.commitment);
    expect(compatibilityHarness.commitments[1]).toBe(current.commitment);
    expect(
      (compatibilityHarness.responses[0] as typeof current.response).places[0]?.lookup
        .candidates[0],
    ).toBe(current.response.places[0]?.lookup.candidates[0]);
    expect((compatibilityHarness.responses[0] as typeof current.response).schemaVersion).toBe(
      'instagram-place-candidate-resolution.v3',
    );
    await vi.waitFor(() => expect(controller.snapshot().phase).toBe('succeeded'));
    expect(request).toHaveBeenCalledTimes(1);
    expect(request.mock.calls[0]![0]).toMatchObject({
      idempotencyKey: KEY,
      saveProof: current.response.saveProof,
      selectedCandidateIds: current.commitment.selections.map(
        (selection) => `${selection.placeContextId}:kakao:${selection.providerPlaceId}`,
      ),
    });
    expect(controller.snapshot()).toMatchObject({
      buttonLabel: '저장 완료',
      message: expect.stringContaining('새 카드 1곳'),
      outcomeCounts: { total: 1, created: 1, sourceAttached: 0, alreadySaved: 0 },
    });
    expect(controller.snapshot()).not.toHaveProperty('outcomes');
    expect(JSON.stringify(controller.snapshot())).not.toContain('20000000-0000');
  });

  it('retries outcome unknown with the same frozen request and key', async () => {
    const request = vi
      .fn()
      .mockResolvedValueOnce({ kind: 'failure', completion: { kind: 'outcome-unknown' } })
      .mockResolvedValueOnce(success);
    const controller = new NativeSavedPlaceSaveController({
      createIdempotencyKey: () => KEY,
      currentPrincipalEpoch: () => 1,
      now: () => 1_000,
      request,
    });
    const current = input();

    controller.start(current.response, current.commitment);
    await vi.waitFor(() => expect(controller.snapshot().action).toBe('retry'));
    expect(controller.snapshot().outcomeCounts).toBeNull();
    expect(controller.snapshot().selectionFrozen).toBe(true);
    controller.cancel();
    expect(controller.snapshot()).toMatchObject({ phase: 'retryable-failed', selectionFrozen: true });
    controller.retry();
    await vi.waitFor(() => expect(controller.snapshot().phase).toBe('succeeded'));

    expect(request).toHaveBeenCalledTimes(2);
    expect(request.mock.calls[1]![0]).toBe(request.mock.calls[0]![0]);
    expect(request.mock.calls[1]![0].idempotencyKey).toBe(KEY);
  });

  it('requires exact Native confirmation before one same-attempt retry', async () => {
    const request = vi
      .fn()
      .mockResolvedValueOnce({
        kind: 'failure',
        completion: {
          kind: 'auth-action',
          action: projectAuthProblemAction('AUTH_SESSION_CONFIRMATION_REQUIRED', 'native'),
        },
      })
      .mockResolvedValueOnce(success);
    const controller = new NativeSavedPlaceSaveController({
      createIdempotencyKey: () => KEY,
      currentPrincipalEpoch: () => 1,
      now: () => 1_000,
      request,
    });
    const current = input();

    controller.start(current.response, current.commitment);
    await vi.waitFor(() => expect(controller.snapshot().action).toBe('confirm'));
    controller.retry();
    expect(request).toHaveBeenCalledTimes(1);

    const lease = controller.beginRequiredAuthStep('confirm-session');
    expect(lease).not.toBeNull();
    controller.completeRequiredAuthStep(lease!);
    await vi.waitFor(() => expect(controller.snapshot().phase).toBe('succeeded'));

    expect(request).toHaveBeenCalledTimes(2);
    expect(request.mock.calls[1]![0]).toBe(request.mock.calls[0]![0]);
  });

  it('turns an exhausted confirmation into terminal recheck and never loops', async () => {
    const authFailure = {
      kind: 'failure',
      completion: {
        kind: 'auth-action',
        action: projectAuthProblemAction('AUTH_SESSION_CONFIRMATION_REQUIRED', 'native'),
      },
    } as const;
    const request = vi.fn().mockResolvedValue(authFailure);
    const controller = new NativeSavedPlaceSaveController({
      createIdempotencyKey: () => KEY,
      currentPrincipalEpoch: () => 1,
      now: () => 1_000,
      request,
    });
    const current = input();

    controller.start(current.response, current.commitment);
    await vi.waitFor(() => expect(controller.snapshot().action).toBe('confirm'));
    const lease = controller.beginRequiredAuthStep('confirm-session')!;
    controller.completeRequiredAuthStep(lease);
    await vi.waitFor(() => expect(request).toHaveBeenCalledTimes(2));
    await vi.waitFor(() => expect(controller.snapshot().action).toBe('recheck'));

    expect(controller.beginRequiredAuthStep('confirm-session')).toBeNull();
    expect(request).toHaveBeenCalledTimes(2);
  });

  it('drops a late completion after the auth-owned principal epoch changes', async () => {
    let epoch = 1;
    let settle!: (value: typeof success) => void;
    const requester = vi.fn(
      () =>
        new Promise<typeof success>((resolve) => {
          settle = resolve;
        }),
    );
    const bridge = new NativeSavedPlaceSaveRuntimeBridge(() => epoch, requester);
    const controller = new NativeSavedPlaceSaveController({
      createIdempotencyKey: () => KEY,
      currentPrincipalEpoch: bridge.currentPrincipalEpoch,
      now: () => 1_000,
      request: bridge.request,
    });
    const current = input();

    controller.start(current.response, current.commitment);
    epoch = 2;
    settle(success);
    await vi.waitFor(() => expect(controller.snapshot().phase).toBe('idle'));

    expect(controller.snapshot().message).toBeNull();
  });

  it('drops the old attempt but preserves an auth-attributed restart-login remediation', async () => {
    let epoch = 1;
    const keys = [KEY, '20000000-0000-4000-8000-000000000150'];
    const createIdempotencyKey = vi.fn(() => keys.shift()!);
    const request = vi.fn(async (_request: SavedPlaceCardSaveRequest, _signal: AbortSignal) => {
      epoch += 1;
      return {
        kind: 'failure' as const,
        terminalRemediation: 'restart-login' as const,
        completion: {
          kind: 'auth-action' as const,
          action: projectAuthProblemAction('AUTH_REFRESH_AMBIGUOUS_EXPIRED', 'native'),
        },
      };
    });
    const controller = new NativeSavedPlaceSaveController({
      createIdempotencyKey,
      currentPrincipalEpoch: () => epoch,
      now: () => 1_000,
      request,
    });
    const current = input();

    controller.start(current.response, current.commitment);
    await vi.waitFor(() => expect(controller.snapshot().action).toBe('login'));

    expect(controller.snapshot()).toMatchObject({ phase: 'terminal-failed', action: 'login' });
    controller.invalidatePrincipal();
    expect(controller.snapshot()).toMatchObject({ phase: 'terminal-failed', action: 'login' });
    controller.retry();
    controller.start(current.response, current.commitment);
    expect(request).toHaveBeenCalledTimes(1);

    controller.cancel();
    expect(controller.snapshot().phase).toBe('idle');
    controller.start(current.response, current.commitment);
    await vi.waitFor(() => expect(request).toHaveBeenCalledTimes(2));
    expect(createIdempotencyKey).toHaveBeenCalledTimes(2);
    expect(request.mock.calls[1]![0]).not.toBe(request.mock.calls[0]![0]);
    expect(request.mock.calls[1]![0].idempotencyKey).toBe('20000000-0000-4000-8000-000000000150');
  });

  it('clears an accepted remediation when a later principal replaces its cleanup epoch', async () => {
    let epoch = 1;
    const request = vi.fn(async (_request: SavedPlaceCardSaveRequest, _signal: AbortSignal) => {
      epoch += 1;
      return {
        kind: 'failure' as const,
        terminalRemediation: 'restart-login' as const,
        completion: {
          kind: 'auth-action' as const,
          action: projectAuthProblemAction('AUTH_REFRESH_AMBIGUOUS_EXPIRED', 'native'),
        },
      };
    });
    const controller = new NativeSavedPlaceSaveController({
      createIdempotencyKey: () => KEY,
      currentPrincipalEpoch: () => epoch,
      now: () => 1_000,
      request,
    });
    const current = input();

    controller.start(current.response, current.commitment);
    await vi.waitFor(() => expect(controller.snapshot().action).toBe('login'));
    controller.invalidatePrincipal();
    expect(controller.snapshot().action).toBe('login');

    epoch += 1;
    controller.invalidatePrincipal();
    expect(controller.snapshot()).toMatchObject({ phase: 'idle', action: null });
  });

  it('ignores a late marked remediation after cancellation or principal invalidation', async () => {
    let epoch = 1;
    let settle!: (value: {
      readonly kind: 'failure';
      readonly terminalRemediation: 'restart-login';
      readonly completion: {
        readonly kind: 'auth-action';
        readonly action: ReturnType<typeof projectAuthProblemAction>;
      };
    }) => void;
    const request = vi.fn(
      () =>
        new Promise<Parameters<typeof settle>[0]>((resolve) => {
          settle = resolve;
        }),
    );
    const controller = new NativeSavedPlaceSaveController({
      createIdempotencyKey: () => KEY,
      currentPrincipalEpoch: () => epoch,
      now: () => 1_000,
      request,
    });
    const current = input();

    controller.start(current.response, current.commitment);
    epoch += 1;
    controller.invalidatePrincipal();
    settle({
      kind: 'failure',
      terminalRemediation: 'restart-login',
      completion: {
        kind: 'auth-action',
        action: projectAuthProblemAction('AUTH_REFRESH_AMBIGUOUS_EXPIRED', 'native'),
      },
    });
    await Promise.resolve();
    await Promise.resolve();

    expect(controller.snapshot()).toMatchObject({ phase: 'idle', action: null });
    expect(request).toHaveBeenCalledOnce();
  });

  it('fails locally with recheck and request zero when proof is absent', () => {
    const request = vi.fn();
    const controller = new NativeSavedPlaceSaveController({
      createIdempotencyKey: () => KEY,
      currentPrincipalEpoch: () => 1,
      now: () => 1_000,
      request,
    });
    const current = input();

    controller.start({ ...current.response, saveProof: null }, current.commitment);

    expect(controller.snapshot()).toMatchObject({
      action: 'recheck',
      outcomeCounts: null,
      phase: 'terminal-failed',
    });
    expect(request).not.toHaveBeenCalled();
    expect(compatibilityHarness.responses).toHaveLength(0);
  });

  it('fails POLICY_BLOCKED locally before the compatibility seam with request zero', () => {
    const request = vi.fn();
    const controller = new NativeSavedPlaceSaveController({
      createIdempotencyKey: () => KEY,
      currentPrincipalEpoch: () => 1,
      now: () => 1_000,
      request,
    });
    const current = input();
    const policyBlockedResponse = {
      ...current.response,
      saveProof: null,
      status: 'POLICY_BLOCKED' as const,
    };

    controller.start(policyBlockedResponse, current.commitment);

    expect(controller.snapshot()).toMatchObject({
      action: 'recheck',
      outcomeCounts: null,
      phase: 'terminal-failed',
    });
    expect(request).not.toHaveBeenCalled();
    expect(compatibilityHarness.responses).toHaveLength(0);
  });

  it('passes the v3 response to the shared save client without a v2 assertion', () => {
    expect(controllerSource).not.toContain('withV3ResponseAsV2SaveInput');
    expect(controllerSource).not.toMatch(/as PlaceCandidateResolutionResponse\b/);
    expect(controllerSource).toContain('startSavedPlaceCardSave(this.state, {');
  });
});
