import { readFileSync } from 'node:fs';

import { describe, expect, it, vi } from 'vitest';
import { projectAuthProblemAction } from '@pinpop/shared';

import { createWebPlaceResolutionDevFixtureV3 } from './dev-fixtures';
import { createPlaceCandidateSelectionPresentation } from './selection-model';
import { createPlaceCandidateSelectionState } from './selection-state';
import {
  SavedPlaceSaveController,
  SavedPlaceSaveRuntimeBridge,
  classifySavedPlaceSaveAuthEntry,
  projectSavedPlaceSaveAuthBoundary,
  projectSavedPlaceSavePresentation,
  type SavedPlaceSaveControllerDependencies,
} from './saved-place-save-controller';

const KEY = '10000000-0000-4000-8000-000000000150';
const controllerSource = readFileSync(
  new URL('./saved-place-save-controller.ts', import.meta.url),
  'utf8',
);

function input() {
  const response = createWebPlaceResolutionDevFixtureV3('ready', 'test');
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

describe('Web saved-place save controller', () => {
  it('passes the v3 response to the shared save client without a v2 assertion', () => {
    expect(controllerSource).not.toContain('withV3ResponseAsV2SaveInput');
    expect(controllerSource).not.toMatch(/as PlaceCandidateResolutionResponse\b/);
    expect(controllerSource).toContain('startSavedPlaceCardSave(this.state, {');
  });

  it('names all three complete batch outcomes using counts only', () => {
    const presentation = projectSavedPlaceSavePresentation({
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
  });

  it('preserves account-disabled next=none without inventing a login action', () => {
    const presentation = projectSavedPlaceSavePresentation({
      phase: 'terminal-failed',
      busy: false,
      canRetry: false,
      failure: {
        reason: 'AUTH_ACTION',
        retryable: false,
        savedPlaceProblemCode: null,
        authAction: {
          code: 'AUTH_ACCOUNT_DISABLED',
          channel: 'web',
          retryable: false,
          cleanup: 'web-all-five-cookies',
          next: 'none',
          consentReload: null,
        },
        retryNotBeforeEpochMs: null,
        requiredAuthStep: null,
      },
      summary: null,
    });

    expect(presentation).toMatchObject({
      action: null,
      message: '비활성화된 계정은 장소를 저장할 수 없어요.',
      phase: 'terminal-failed',
    });
    expect(
      classifySavedPlaceSaveAuthEntry({ kind: 'terminal-error', reason: 'account-disabled' }),
    ).toBe('blocked');
    expect(
      projectSavedPlaceSaveAuthBoundary(
        {
          action: null,
          busy: false,
          buttonLabel: '선택 완료',
          message: null,
          outcomeCounts: null,
          phase: 'idle',
          tone: 'neutral',
        },
        { kind: 'terminal-error', reason: 'account-disabled' },
      ),
    ).toMatchObject({
      action: null,
      message: '비활성화된 계정은 장소를 저장할 수 없어요.',
      phase: 'terminal-failed',
    });
  });

  it('does not turn exhausted refresh or CSRF rebind actions into a new login', () => {
    const project = (
      code: 'AUTH_ACCESS_MISSING' | 'AUTH_CSRF_INVALID' | 'AUTH_LOGIN_STATE_INVALID',
    ) =>
      projectSavedPlaceSavePresentation({
        phase: 'terminal-failed',
        busy: false,
        canRetry: false,
        failure: {
          reason: 'AUTH_ACTION',
          retryable: false,
          savedPlaceProblemCode: null,
          authAction: projectAuthProblemAction(code, 'web'),
          retryNotBeforeEpochMs: null,
          requiredAuthStep: null,
        },
        summary: null,
      });

    expect(project('AUTH_ACCESS_MISSING').action).toBe('recheck');
    expect(project('AUTH_CSRF_INVALID').action).toBe('recheck');
    expect(project('AUTH_LOGIN_STATE_INVALID').action).toBe('login');
  });

  it('freezes one explicit attempt, blocks double press and projects safe success counts', async () => {
    const request = vi.fn<SavedPlaceSaveControllerDependencies['request']>(async () => success);
    const controller = new SavedPlaceSaveController({
      createIdempotencyKey: () => KEY,
      currentPrincipalEpoch: () => 1,
      now: () => 1_000,
      request,
    });
    const current = input();

    controller.start(current.response, current.commitment);
    controller.start(current.response, current.commitment);

    expect(controller.snapshot()).toMatchObject({ busy: true, buttonLabel: '저장 중…' });
    await vi.waitFor(() => expect(controller.snapshot().phase).toBe('succeeded'));
    expect(request).toHaveBeenCalledTimes(1);
    expect(request.mock.calls[0]![0].saveProof).toBe(current.response.saveProof);
    expect(request.mock.calls[0]![0]).toHaveProperty("selectedCandidateIds",
      current.commitment.selections.map(
        (selection) => `${selection.placeContextId}:kakao:${selection.providerPlaceId}`,
      ),
    );
    expect(controller.snapshot()).toMatchObject({
      buttonLabel: '저장 완료',
      message: expect.stringContaining('새 카드 1곳'),
      outcomeCounts: { total: 1, created: 1, sourceAttached: 0, alreadySaved: 0 },
    });
    expect(controller.snapshot().message).not.toContain('20000000');
  });

  it('retries outcome-unknown with the same frozen request and idempotency key', async () => {
    const request = vi
      .fn()
      .mockResolvedValueOnce({ kind: 'failure', completion: { kind: 'outcome-unknown' } })
      .mockResolvedValueOnce(success);
    const controller = new SavedPlaceSaveController({
      createIdempotencyKey: () => KEY,
      currentPrincipalEpoch: () => 1,
      now: () => 1_000,
      request,
    });
    const current = input();

    controller.start(current.response, current.commitment);
    await vi.waitFor(() => expect(controller.snapshot().action).toBe('retry'));
    expect(controller.snapshot().selectionFrozen).toBe(true);
    controller.cancel();
    expect(controller.snapshot()).toMatchObject({ phase: 'retryable-failed', selectionFrozen: true });
    controller.retry();
    await vi.waitFor(() => expect(controller.snapshot().phase).toBe('succeeded'));

    expect(request).toHaveBeenCalledTimes(2);
    expect(request.mock.calls[1]![0]).toBe(request.mock.calls[0]![0]);
    expect(request.mock.calls[1]![0].idempotencyKey).toBe(KEY);
  });

  it('requires one completed session reload before retrying the same frozen request', async () => {
    const request = vi
      .fn()
      .mockResolvedValueOnce({
        kind: 'failure',
        completion: {
          kind: 'auth-action',
          action: projectAuthProblemAction('AUTH_REFRESH_IN_PROGRESS', 'web'),
        },
      })
      .mockResolvedValueOnce(success);
    const controller = new SavedPlaceSaveController({
      createIdempotencyKey: () => KEY,
      currentPrincipalEpoch: () => 1,
      now: () => 1_000,
      request,
    });
    const current = input();

    controller.start(current.response, current.commitment);
    await vi.waitFor(() => expect(controller.snapshot().action).toBe('reload'));
    expect(controller.snapshot().message).toContain('로그인 상태를 확인');

    controller.retry();
    expect(request).toHaveBeenCalledTimes(1);
    const lease = controller.beginRequiredAuthStep('reload-session-once');
    expect(lease).not.toBeNull();
    controller.completeRequiredAuthStep(lease!);
    await vi.waitFor(() => expect(controller.snapshot().phase).toBe('succeeded'));

    expect(request).toHaveBeenCalledTimes(2);
    expect(request.mock.calls[1]![0]).toBe(request.mock.calls[0]![0]);
    expect(request.mock.calls[1]![0].idempotencyKey).toBe(KEY);
  });

  it('exhausts session reload after one started check for the same save attempt', async () => {
    const authFailure = {
      kind: 'failure',
      completion: {
        kind: 'auth-action',
        action: projectAuthProblemAction('AUTH_REFRESH_IN_PROGRESS', 'web'),
      },
    } as const;
    const request = vi.fn().mockResolvedValue(authFailure);
    const controller = new SavedPlaceSaveController({
      createIdempotencyKey: () => KEY,
      currentPrincipalEpoch: () => 1,
      now: () => 1_000,
      request,
    });
    const current = input();

    controller.start(current.response, current.commitment);
    await vi.waitFor(() => expect(controller.snapshot().action).toBe('reload'));
    const lease = controller.beginRequiredAuthStep('reload-session-once')!;
    controller.completeRequiredAuthStep(lease);
    await vi.waitFor(() => expect(request).toHaveBeenCalledTimes(2));
    await vi.waitFor(() => expect(controller.snapshot().action).toBe('recheck'));

    expect(controller.beginRequiredAuthStep('reload-session-once')).toBeNull();
    expect(controller.snapshot()).toMatchObject({
      phase: 'terminal-failed',
      message: expect.stringContaining('다시 확인'),
    });
    expect(request).toHaveBeenCalledTimes(2);
  });

  it('lets an auth check that never started release its lease without consuming the once budget', async () => {
    const request = vi.fn().mockResolvedValue({
      kind: 'failure',
      completion: {
        kind: 'auth-action',
        action: projectAuthProblemAction('AUTH_REFRESH_IN_PROGRESS', 'web'),
      },
    });
    const controller = new SavedPlaceSaveController({
      createIdempotencyKey: () => KEY,
      currentPrincipalEpoch: () => 1,
      now: () => 1_000,
      request,
    });
    const current = input();

    controller.start(current.response, current.commitment);
    await vi.waitFor(() => expect(controller.snapshot().action).toBe('reload'));
    const first = controller.beginRequiredAuthStep('reload-session-once')!;
    controller.cancelRequiredAuthStep(first);

    expect(controller.beginRequiredAuthStep('reload-session-once')).not.toBeNull();
    expect(request).toHaveBeenCalledTimes(1);
  });

  it('rejects a late auth-step lease after the failed attempt is replaced', async () => {
    const authFailure = {
      kind: 'failure',
      completion: {
        kind: 'auth-action',
        action: projectAuthProblemAction('AUTH_REFRESH_IN_PROGRESS', 'web'),
      },
    } as const;
    const request = vi
      .fn()
      .mockResolvedValueOnce(authFailure)
      .mockResolvedValueOnce(authFailure)
      .mockResolvedValueOnce(success);
    const keys = ['10000000-0000-4000-8000-000000000150', '20000000-0000-4000-8000-000000000150'];
    const controller = new SavedPlaceSaveController({
      createIdempotencyKey: () => keys.shift()!,
      currentPrincipalEpoch: () => 1,
      now: () => 1_000,
      request,
    });
    const current = input();

    controller.start(current.response, current.commitment);
    await vi.waitFor(() => expect(controller.snapshot().action).toBe('reload'));
    const staleLease = controller.beginRequiredAuthStep('reload-session-once')!;
    controller.cancel();

    controller.start(current.response, current.commitment);
    await vi.waitFor(() => expect(request).toHaveBeenCalledTimes(2));
    const currentLease = controller.beginRequiredAuthStep('reload-session-once')!;
    controller.completeRequiredAuthStep(staleLease);
    expect(request).toHaveBeenCalledTimes(2);

    controller.completeRequiredAuthStep(currentLease);
    await vi.waitFor(() => expect(controller.snapshot().phase).toBe('succeeded'));
    expect(request).toHaveBeenCalledTimes(3);
    expect(request.mock.calls[2]![0]).toBe(request.mock.calls[1]![0]);
    expect(request.mock.calls[2]![0]).not.toBe(request.mock.calls[0]![0]);
    expect(request.mock.calls[2]![0].idempotencyKey).toBe('20000000-0000-4000-8000-000000000150');
  });

  it('drops a stale completion after principal invalidation', async () => {
    let settle!: (value: typeof success) => void;
    const request = vi.fn(
      () =>
        new Promise<typeof success>((resolve) => {
          settle = resolve;
        }),
    );
    const controller = new SavedPlaceSaveController({
      createIdempotencyKey: () => KEY,
      currentPrincipalEpoch: () => 1,
      now: () => 1_000,
      request,
    });
    const current = input();

    controller.start(current.response, current.commitment);
    controller.invalidatePrincipal();
    settle(success);
    await Promise.resolve();

    expect(controller.snapshot()).toEqual({
      action: null,
      busy: false,
      buttonLabel: '선택 완료',
      message: null,
      outcomeCounts: null,
      phase: 'idle',
      tone: 'neutral',
    });
  });

  it('reads the auth-owned principal epoch synchronously before committing a completion', async () => {
    let principalEpoch = 1;
    let settle!: (value: typeof success) => void;
    const requester = vi.fn(
      () =>
        new Promise<typeof success>((resolve) => {
          settle = resolve;
        }),
    );
    const runtime = new SavedPlaceSaveRuntimeBridge(() => principalEpoch, requester);
    const controller = new SavedPlaceSaveController({
      createIdempotencyKey: () => KEY,
      currentPrincipalEpoch: runtime.currentPrincipalEpoch,
      now: () => 1_000,
      request: runtime.request,
    });
    const current = input();

    controller.start(current.response, current.commitment);
    principalEpoch = 2;
    settle(success);
    await vi.waitFor(() => expect(controller.snapshot().phase).toBe('idle'));

    expect(controller.snapshot().message).toBeNull();
  });

  it('fails locally with recheck and request zero when save proof is absent', () => {
    const request = vi.fn();
    const controller = new SavedPlaceSaveController({
      createIdempotencyKey: () => KEY,
      currentPrincipalEpoch: () => 1,
      now: () => 1_000,
      request,
    });
    const current = input();

    controller.start({ ...current.response, saveProof: null }, current.commitment);

    expect(controller.snapshot()).toMatchObject({
      action: 'recheck',
      phase: 'terminal-failed',
    });
    expect(request).not.toHaveBeenCalled();
  });

  it('fails POLICY_BLOCKED closed before the identity-preserving save seam', () => {
    const request = vi.fn();
    const controller = new SavedPlaceSaveController({
      createIdempotencyKey: () => KEY,
      currentPrincipalEpoch: () => 1,
      now: () => 1_000,
      request,
    });
    const current = input();

    controller.start({ ...current.response, status: 'POLICY_BLOCKED' }, current.commitment);

    expect(controller.snapshot()).toMatchObject({
      action: 'recheck',
      outcomeCounts: null,
      phase: 'terminal-failed',
    });
    expect(request).not.toHaveBeenCalled();
  });
});
