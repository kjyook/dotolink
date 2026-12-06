import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

import * as shared from "../index";
import {
  PLACE_RESOLUTION_V3_PROCESSING_POLICY,
  PLACE_RESOLUTION_V3_SCHEMA_VERSION,
  PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION,
  buildPlaceCommitment,
  parsePlaceCandidateResolutionResponse,
  type PlaceCandidateResolutionResponse,
  type PlaceCandidateResolutionResponseV3,
  type PlaceSelectionCommitment,
} from "../place-resolution";
import {
  SAVED_PLACE_CARD_PROBLEM_CODES,
  SAVED_PLACE_CARD_PROBLEM_RETRYABLE,
  SAVED_PLACE_CARD_PROBLEM_STATUS,
  savedPlaceCardProblemTitle,
  SAVED_PLACE_CARD_PROBLEM_TYPE,
  SAVED_PLACE_CARD_SCHEMA_VERSION,
  type SavedPlaceCardBatchOutcome,
  type SavedPlaceCardBatchResponse,
  type SavedPlaceCardProblem,
  type SavedPlaceCardProblemCode,
} from "../saved-place-card";
import {
  projectAuthProblemAction,
  projectAuthTransportFailureAction,
} from "../auth";
import * as savedPlaceClientSubpath from "@pinpop/shared/saved-place-card-client";
import {
  SavedPlaceCardClientContractViolation,
  buildSavedPlaceCardRequest,
  cancelSavedPlaceCardSave,
  completeSavedPlaceCardSaveFailure,
  completeSavedPlaceCardSaveSuccess,
  createInitialSavedPlaceCardState,
  invalidateSavedPlaceCardPrincipal,
  projectSavedPlaceCardState,
  resetSavedPlaceCardSave,
  retrySavedPlaceCardSave,
  startSavedPlaceCardSave,
  type SavedPlaceCardClientState,
  type SavedPlaceCardCompletionFence,
  type SavedPlaceCardTransition,
} from "./index";

const IDEMPOTENCY_KEY = "01890f2e-b844-4e9f-a4d2-2f9a1a79c03b";
const NEXT_IDEMPOTENCY_KEY = "30000000-0000-4000-8000-000000000148";
const PLACE_FIXTURE = new URL(
  "../../../../../backend/src/test/resources/place-resolution/contract/place-resolution-ready-ambiguous-two-candidates.json",
  import.meta.url,
);

const baseResponse = (): PlaceCandidateResolutionResponse =>
  parsePlaceCandidateResolutionResponse(
    JSON.parse(readFileSync(PLACE_FIXTURE, { encoding: "utf8" })) as unknown,
  );

const selectionFixture = (
  count = 1,
): {
  readonly response: PlaceCandidateResolutionResponse;
  readonly commitment: PlaceSelectionCommitment;
} => {
  const source = baseResponse();
  const sourcePlace = source.places[0];
  const sourceCandidate = sourcePlace?.lookup.candidates[0];
  if (sourcePlace === undefined || sourceCandidate === undefined) {
    throw new Error("Canonical fixture must contain a candidate");
  }
  const places = Array.from({ length: count }, (_, index) => ({
    ...sourcePlace,
    placeContextId: `pc-${String(index + 1)}`,
    lookup: {
      ...sourcePlace.lookup,
      status: "SINGLE_CANDIDATE" as const,
      observedCount: 1,
      retainedCount: 1,
      requiresSelection: false,
      candidates: [
        {
          ...sourceCandidate,
          candidateId: `kc-${String(index + 1)}-1`,
          providerPlaceId: String(101 + index),
        },
      ],
    },
  }));
  const response: PlaceCandidateResolutionResponse = { ...source, places };
  const choices = Object.fromEntries(
    places.map((place, index) => [
      place.placeContextId,
      `kc-${String(index + 1)}-1`,
    ]),
  );
  return {
    response,
    commitment: buildPlaceCommitment(response, choices),
  };
};

const v3SelectionFixture = (
  count = 1,
): {
  readonly response: PlaceCandidateResolutionResponseV3;
  readonly commitment: PlaceSelectionCommitment;
} => {
  const fixture = selectionFixture(count);
  const response: PlaceCandidateResolutionResponseV3 = {
    ...fixture.response,
    schemaVersion: PLACE_RESOLUTION_V3_SCHEMA_VERSION,
    processingPolicy: PLACE_RESOLUTION_V3_PROCESSING_POLICY,
    document:
      fixture.response.document === null
        ? null
        : {
            ...fixture.response.document,
            provenance: {
              ...fixture.response.document.provenance,
              profileVersion: PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION,
            },
          },
    contextExtraction: {
      ...fixture.response.contextExtraction,
      origin: "GEMINI_CURRENT_REQUEST",
    },
    sourcePresentation: null,
  };
  return { response, commitment: fixture.commitment };
};

const start = (
  count = 1,
  state = createInitialSavedPlaceCardState(),
  idempotencyKey = IDEMPOTENCY_KEY,
  principalEpoch = 7,
): SavedPlaceCardTransition => {
  const fixture = selectionFixture(count);
  return startSavedPlaceCardSave(state, {
    ...fixture,
    createIdempotencyKey: () => idempotencyKey,
    principalEpoch,
  });
};

const problem = (code: SavedPlaceCardProblemCode): SavedPlaceCardProblem => ({
  type: SAVED_PLACE_CARD_PROBLEM_TYPE,
  title: savedPlaceCardProblemTitle(code),
  status: SAVED_PLACE_CARD_PROBLEM_STATUS[code],
  code,
  retryable: SAVED_PLACE_CARD_PROBLEM_RETRYABLE[code],
});

const successResponse = (
  outcomes: readonly SavedPlaceCardBatchOutcome[],
): SavedPlaceCardBatchResponse => ({
  schemaVersion: SAVED_PLACE_CARD_SCHEMA_VERSION,
  items: outcomes.map((outcome, selectionIndex) => ({
    selectionIndex,
    cardId: `${String(selectionIndex + 1)}0000000-0000-4000-8000-000000000148`,
    outcome,
    revision: selectionIndex + 1,
  })),
});

const expectSaving = (
  transition: SavedPlaceCardTransition,
): Extract<SavedPlaceCardClientState, { readonly phase: "saving" }> => {
  expect(transition.state.phase).toBe("saving");
  expect(transition.dispatch).not.toBeNull();
  return transition.state as Extract<
    SavedPlaceCardClientState,
    { readonly phase: "saving" }
  >;
};

describe("saved-place request attempt contract", () => {
  it("freezes only the opaque proof, ordered selection, and one canonical key", () => {
    const { response, commitment } = selectionFixture(3);
    const request = buildSavedPlaceCardRequest(
      response,
      commitment,
      IDEMPOTENCY_KEY,
    );

    expect(Object.keys(request)).toEqual([
      "saveProof",
      "selectedCandidateIds",
      "idempotencyKey",
    ]);
    expect(request).toEqual({
      saveProof: response.saveProof,
      selectedCandidateIds: ["kc-1-1", "kc-2-1", "kc-3-1"],
      idempotencyKey: IDEMPOTENCY_KEY,
    });
    expect(Object.isFrozen(request)).toBe(true);
    expect(Object.isFrozen(request.selectedCandidateIds)).toBe(true);
    expect(JSON.stringify(request)).not.toContain(response.requestId);
    expect(JSON.stringify(request)).not.toContain(response.input.normalizedUrl);
    expect(JSON.stringify(request)).not.toContain("providerPlaceId");
  });

  it("projects ordered v3 selections to context-bound Kakao identifiers", () => {
    const { response, commitment } = v3SelectionFixture(3);

    expect(
      buildSavedPlaceCardRequest(response, commitment, IDEMPOTENCY_KEY),
    ).toEqual({
      saveProof: response.saveProof,
      selectedCandidateIds: [
        "pc-1:kakao:101",
        "pc-2:kakao:102",
        "pc-3:kakao:103",
      ],
      idempotencyKey: IDEMPOTENCY_KEY,
    });
  });

  it("rejects a v3 selection whose provider identity is stale", () => {
    const { response, commitment } = v3SelectionFixture();
    const selection = commitment.selections[0]!;

    expect(() =>
      buildSavedPlaceCardRequest(
        response,
        {
          ...commitment,
          selections: [
            {
              ...selection,
              providerPlaceId: `${selection.providerPlaceId}-stale`,
            },
          ],
        },
        IDEMPOTENCY_KEY,
      ),
    ).toThrowError(SavedPlaceCardClientContractViolation);
  });

  it("rejects missing/stale proof, stale selections, duplicates, bounds, and bad keys", () => {
    const { response, commitment } = selectionFixture();
    expect(() =>
      buildSavedPlaceCardRequest(
        { ...response, saveProof: null },
        commitment,
        IDEMPOTENCY_KEY,
      ),
    ).toThrowError(SavedPlaceCardClientContractViolation);
    expect(() =>
      buildSavedPlaceCardRequest(
        response,
        { ...commitment, requestId: "stale-request" },
        IDEMPOTENCY_KEY,
      ),
    ).toThrowError(SavedPlaceCardClientContractViolation);
    expect(() =>
      buildSavedPlaceCardRequest(
        response,
        {
          ...commitment,
          selections: [
            { ...commitment.selections[0]!, candidateId: "not-current" },
          ],
        },
        IDEMPOTENCY_KEY,
      ),
    ).toThrowError(SavedPlaceCardClientContractViolation);
    expect(() =>
      buildSavedPlaceCardRequest(
        response,
        { ...commitment, selections: [] },
        IDEMPOTENCY_KEY,
      ),
    ).toThrow();
    expect(() =>
      buildSavedPlaceCardRequest(response, commitment, "NOT-A-UUID"),
    ).toThrow();

    const many = selectionFixture(11);
    expect(() =>
      buildSavedPlaceCardRequest(
        many.response,
        many.commitment,
        IDEMPOTENCY_KEY,
      ),
    ).toThrow();

    const duplicate = selectionFixture(2);
    const duplicatePlaces = duplicate.response.places.map((place, index) =>
      index === 1
        ? {
            ...place,
            lookup: {
              ...place.lookup,
              candidates: [
                { ...place.lookup.candidates[0]!, candidateId: "kc-1-1" },
              ],
            },
          }
        : place,
    );
    const duplicateResponse = {
      ...duplicate.response,
      places: duplicatePlaces,
    };
    const duplicateCommitment = buildPlaceCommitment(duplicateResponse, {
      "pc-1": "kc-1-1",
      "pc-2": "kc-1-1",
    });
    expect(() =>
      buildSavedPlaceCardRequest(
        duplicateResponse,
        duplicateCommitment,
        IDEMPOTENCY_KEY,
      ),
    ).toThrow();
  });
});

describe("saved-place five-phase state machine", () => {
  it("starts idle, emits one saving dispatch, and suppresses a double press", () => {
    const idle = createInitialSavedPlaceCardState();
    expect(idle).toEqual({ phase: "idle", generation: 0 });

    let keyFactoryCalls = 0;
    const fixture = selectionFixture();
    const first = startSavedPlaceCardSave(idle, {
      ...fixture,
      createIdempotencyKey: () => {
        keyFactoryCalls += 1;
        return IDEMPOTENCY_KEY;
      },
      principalEpoch: 7,
    });
    const saving = expectSaving(first);
    const doublePress = startSavedPlaceCardSave(saving, {
      ...fixture,
      createIdempotencyKey: () => {
        keyFactoryCalls += 1;
        return NEXT_IDEMPOTENCY_KEY;
      },
      principalEpoch: 7,
    });

    expect(first.dispatch?.request).toBe(saving.attempt.request);
    expect(doublePress).toEqual({ state: saving, dispatch: null });
    expect(keyFactoryCalls).toBe(1);
  });

  it("retries the same frozen body/key and makes changed input a new attempt", () => {
    const first = start();
    const saving = expectSaving(first);
    const failed = completeSavedPlaceCardSaveFailure(
      saving,
      first.dispatch!.fence,
      7,
      { kind: "outcome-unknown" },
    );
    expect(failed.phase).toBe("retryable-failed");

    let bypassFactoryCalls = 0;
    const bypass = startSavedPlaceCardSave(failed, {
      ...selectionFixture(),
      createIdempotencyKey: () => {
        bypassFactoryCalls += 1;
        return NEXT_IDEMPOTENCY_KEY;
      },
      principalEpoch: 7,
    });
    expect(bypass).toEqual({ state: failed, dispatch: null });
    expect(bypassFactoryCalls).toBe(0);

    const retry = retrySavedPlaceCardSave(failed, {
      currentPrincipalEpoch: 7,
      nowEpochMs: 1_000,
    });
    expect(retry.dispatch?.request).toBe(first.dispatch?.request);
    expect(retry.dispatch?.request.idempotencyKey).toBe(IDEMPOTENCY_KEY);
    expect(retry.dispatch?.fence.dispatchSequence).toBe(2);

    const cancelled = cancelSavedPlaceCardSave(retry.state);
    const changed = start(1, cancelled, NEXT_IDEMPOTENCY_KEY);
    expect(changed.dispatch?.request.idempotencyKey).toBe(NEXT_IDEMPOTENCY_KEY);
    expect(changed.dispatch?.fence.generation).toBe(2);
  });

  it("ignores stale/aborted completions and invalidates prior principals", () => {
    const first = start();
    const saving = expectSaving(first);
    const staleFence: SavedPlaceCardCompletionFence = {
      ...first.dispatch!.fence,
      dispatchSequence: 99,
    };
    expect(
      completeSavedPlaceCardSaveSuccess(
        saving,
        staleFence,
        7,
        successResponse(["CREATED"]),
      ),
    ).toBe(saving);

    const cancelled = cancelSavedPlaceCardSave(saving);
    expect(
      completeSavedPlaceCardSaveSuccess(
        cancelled,
        first.dispatch!.fence,
        7,
        successResponse(["CREATED"]),
      ),
    ).toBe(cancelled);
    expect(
      completeSavedPlaceCardSaveSuccess(
        saving,
        first.dispatch!.fence,
        8,
        successResponse(["CREATED"]),
      ),
    ).toEqual({ phase: "idle", generation: 1 });
    expect(invalidateSavedPlaceCardPrincipal(saving)).toEqual({
      phase: "idle",
      generation: 1,
    });
    expect(resetSavedPlaceCardSave(saving)).toEqual({
      phase: "idle",
      generation: 1,
    });
  });

  it("requires an explicit reset before a terminal or successful new attempt", () => {
    const terminalTransition = start();
    const terminal = completeSavedPlaceCardSaveFailure(
      expectSaving(terminalTransition),
      terminalTransition.dispatch!.fence,
      7,
      { kind: "proof-unavailable" },
    );
    const fixture = selectionFixture();
    let blockedFactoryCalls = 0;
    expect(
      startSavedPlaceCardSave(terminal, {
        ...fixture,
        createIdempotencyKey: () => {
          blockedFactoryCalls += 1;
          return NEXT_IDEMPOTENCY_KEY;
        },
        principalEpoch: 7,
      }).dispatch,
    ).toBeNull();
    expect(blockedFactoryCalls).toBe(0);
    expect(
      start(1, resetSavedPlaceCardSave(terminal), NEXT_IDEMPOTENCY_KEY).dispatch
        ?.request.idempotencyKey,
    ).toBe(NEXT_IDEMPOTENCY_KEY);

    const successTransition = start();
    const succeeded = completeSavedPlaceCardSaveSuccess(
      expectSaving(successTransition),
      successTransition.dispatch!.fence,
      7,
      successResponse(["CREATED"]),
    );
    expect(
      startSavedPlaceCardSave(succeeded, {
        ...fixture,
        createIdempotencyKey: () => {
          blockedFactoryCalls += 1;
          return NEXT_IDEMPOTENCY_KEY;
        },
        principalEpoch: 7,
      }).dispatch,
    ).toBeNull();
    expect(blockedFactoryCalls).toBe(0);
  });
});

describe("saved-place complete success and failure closure", () => {
  it("commits only a complete ordinal bijection and exposes truthful outcome order", () => {
    const transition = start(3);
    const saving = expectSaving(transition);
    const succeeded = completeSavedPlaceCardSaveSuccess(
      saving,
      transition.dispatch!.fence,
      7,
      successResponse(["SOURCE_ATTACHED", "CREATED", "ALREADY_SAVED"]),
    );

    expect(succeeded).toEqual({
      phase: "succeeded",
      generation: 1,
      summary: {
        total: 3,
        created: 1,
        sourceAttached: 1,
        alreadySaved: 1,
        outcomes: ["SOURCE_ATTACHED", "CREATED", "ALREADY_SAVED"],
      },
    });
    expect(JSON.stringify(succeeded)).not.toContain("cardId");
    expect(JSON.stringify(succeeded)).not.toContain("revision");
  });

  it("closes shorter, longer, duplicate, missing, and out-of-range ordinals terminally", () => {
    const cases: SavedPlaceCardBatchResponse[] = [
      successResponse(["CREATED"]),
      successResponse(["CREATED", "CREATED", "CREATED"]),
      {
        ...successResponse(["CREATED", "SOURCE_ATTACHED"]),
        items: [
          successResponse(["CREATED"]).items[0]!,
          {
            ...successResponse(["SOURCE_ATTACHED"]).items[0]!,
            selectionIndex: 0,
          },
        ],
      },
      {
        ...successResponse(["CREATED", "SOURCE_ATTACHED"]),
        items: [
          successResponse(["CREATED"]).items[0]!,
          {
            ...successResponse(["SOURCE_ATTACHED"]).items[0]!,
            selectionIndex: 2,
          },
        ],
      },
      {
        ...successResponse(["CREATED", "SOURCE_ATTACHED"]),
        items: [
          { ...successResponse(["CREATED"]).items[0]!, selectionIndex: -1 },
          {
            ...successResponse(["SOURCE_ATTACHED"]).items[0]!,
            selectionIndex: 1,
          },
        ],
      },
    ];

    for (const response of cases) {
      const transition = start(2);
      const state = completeSavedPlaceCardSaveSuccess(
        expectSaving(transition),
        transition.dispatch!.fence,
        7,
        response,
      );
      expect(state.phase).toBe("terminal-failed");
      if (state.phase === "terminal-failed") {
        expect(state.failure.reason).toBe("RESPONSE_INCOMPLETE");
      }
    }
  });

  it("keeps an observed 2xx parser failure retryable without committing it", () => {
    const transition = start();
    const malformed = {
      ...successResponse(["CREATED"]),
      items: [
        {
          ...successResponse(["CREATED"]).items[0]!,
          cardId: "not-a-canonical-card-id",
        },
      ],
    };
    const state = completeSavedPlaceCardSaveSuccess(
      expectSaving(transition),
      transition.dispatch!.fence,
      7,
      malformed,
    );

    expect(state.phase).toBe("retryable-failed");
    if (state.phase === "retryable-failed") {
      expect(state.failure.reason).toBe("OBSERVED_RESPONSE_INVALID");
    }
  });

  it("maps the complete saved-place problem matrix without retrying stale choices", () => {
    for (const code of SAVED_PLACE_CARD_PROBLEM_CODES) {
      const transition = start();
      const state = completeSavedPlaceCardSaveFailure(
        expectSaving(transition),
        transition.dispatch!.fence,
        7,
        { kind: "saved-place-problem", problem: problem(code) },
      );
      expect(state.phase).toBe(
        SAVED_PLACE_CARD_PROBLEM_RETRYABLE[code]
          ? "retryable-failed"
          : "terminal-failed",
      );
      if (
        state.phase === "retryable-failed" ||
        state.phase === "terminal-failed"
      ) {
        expect(state.failure.savedPlaceProblemCode).toBe(code);
      }
    }
  });

  it("classifies outcome/status/parser/proof failures without false success", () => {
    const cases = [
      [{ kind: "outcome-unknown" } as const, "retryable-failed"],
      [
        {
          kind: "observed-response-invalid",
          status: 200,
          nowEpochMs: 10_000,
        } as const,
        "retryable-failed",
      ],
      [
        {
          kind: "observed-response-invalid",
          status: 500,
          nowEpochMs: 10_000,
        } as const,
        "retryable-failed",
      ],
      [
        {
          kind: "observed-response-invalid",
          status: 404,
          nowEpochMs: 10_000,
        } as const,
        "terminal-failed",
      ],
      [{ kind: "proof-unavailable" } as const, "terminal-failed"],
    ] as const;
    for (const [completion, phase] of cases) {
      const transition = start();
      const state = completeSavedPlaceCardSaveFailure(
        expectSaving(transition),
        transition.dispatch!.fence,
        7,
        completion,
      );
      expect(state.phase).toBe(phase);
      expect(state.phase).not.toBe("succeeded");
    }

    const rateLimited = start();
    const rateLimitedState = completeSavedPlaceCardSaveFailure(
      expectSaving(rateLimited),
      rateLimited.dispatch!.fence,
      7,
      {
        kind: "observed-response-invalid",
        status: 429,
        nowEpochMs: 10_000,
      },
    );
    expect(rateLimitedState.phase).toBe("retryable-failed");
    expect(projectSavedPlaceCardState(rateLimitedState, 69_999).canRetry).toBe(
      false,
    );
    expect(projectSavedPlaceCardState(rateLimitedState, 70_000).canRetry).toBe(
      true,
    );
  });

  it("preserves Shared Auth actions and closes bounded-recovery repeats", () => {
    const policy = projectAuthProblemAction(
      "AUTH_POLICY_ACCEPTANCE_REQUIRED",
      "web",
    );
    const policyTransition = start();
    const policyState = completeSavedPlaceCardSaveFailure(
      expectSaving(policyTransition),
      policyTransition.dispatch!.fence,
      7,
      { kind: "auth-action", action: policy },
    );
    expect(policyState.phase).toBe("terminal-failed");
    if (policyState.phase === "terminal-failed") {
      expect(policyState.failure.authAction).toBe(policy);
      expect(policyState.failure.authAction?.next).toBe("show-policy-consent");
    }

    for (const action of [
      projectAuthProblemAction("AUTH_ACCESS_EXPIRED", "web"),
      projectAuthProblemAction("AUTH_CSRF_INVALID", "web"),
    ]) {
      const transition = start();
      expect(
        completeSavedPlaceCardSaveFailure(
          expectSaving(transition),
          transition.dispatch!.fence,
          7,
          { kind: "auth-action", action },
        ).phase,
      ).toBe("terminal-failed");
    }

    const confirmation = projectAuthProblemAction(
      "AUTH_SESSION_CONFIRMATION_REQUIRED",
      "native",
    );
    const confirmationTransition = start();
    const confirmationState = completeSavedPlaceCardSaveFailure(
      expectSaving(confirmationTransition),
      confirmationTransition.dispatch!.fence,
      7,
      { kind: "auth-action", action: confirmation },
    );
    expect(confirmationState.phase).toBe("retryable-failed");
    expect(
      retrySavedPlaceCardSave(confirmationState, {
        currentPrincipalEpoch: 7,
        nowEpochMs: 1,
      }).dispatch,
    ).toBeNull();
    expect(
      retrySavedPlaceCardSave(confirmationState, {
        currentPrincipalEpoch: 7,
        nowEpochMs: 1,
        completedAuthStep: "confirm-session",
      }).dispatch?.request,
    ).toBe(confirmationTransition.dispatch?.request);

    const transportTransition = start();
    const transportAction = projectAuthTransportFailureAction("native");
    const transportState = completeSavedPlaceCardSaveFailure(
      expectSaving(transportTransition),
      transportTransition.dispatch!.fence,
      7,
      {
        kind: "auth-transport-unavailable",
        action: transportAction,
        retryNotBeforeEpochMs: 500,
      },
    );
    expect(transportState.phase).toBe("retryable-failed");
    if (transportState.phase === "retryable-failed") {
      expect(transportState.failure.authAction).toBe(transportAction);
    }
    expect(projectSavedPlaceCardState(transportState, 499).canRetry).toBe(
      false,
    );
    expect(projectSavedPlaceCardState(transportState, 500).canRetry).toBe(true);
    expect(
      retrySavedPlaceCardSave(transportState, {
        currentPrincipalEpoch: 7,
        nowEpochMs: 499,
      }).dispatch,
    ).toBeNull();
    expect(
      retrySavedPlaceCardSave(transportState, {
        currentPrincipalEpoch: 7,
        nowEpochMs: 500,
      }).dispatch?.request,
    ).toBe(transportTransition.dispatch?.request);
  });

  it("fails retry-after-backoff closed when the required gate is absent", () => {
    const action = projectAuthProblemAction("AUTH_RATE_LIMITED", "web");
    const transition = start();
    const missingGate = completeSavedPlaceCardSaveFailure(
      expectSaving(transition),
      transition.dispatch!.fence,
      7,
      { kind: "auth-action", action },
    );

    expect(missingGate.phase).toBe("terminal-failed");
    expect(projectSavedPlaceCardState(missingGate, 0).canRetry).toBe(false);

    const gatedTransition = start();
    const gated = completeSavedPlaceCardSaveFailure(
      expectSaving(gatedTransition),
      gatedTransition.dispatch!.fence,
      7,
      { kind: "auth-action", action, retryNotBeforeEpochMs: 600 },
    );
    expect(gated.phase).toBe("retryable-failed");
    expect(projectSavedPlaceCardState(gated, 599).canRetry).toBe(false);
    expect(projectSavedPlaceCardState(gated, 600).canRetry).toBe(true);
    expect(
      retrySavedPlaceCardSave(gated, {
        currentPrincipalEpoch: 7,
        nowEpochMs: 599,
      }).dispatch,
    ).toBeNull();
    expect(
      retrySavedPlaceCardSave(gated, {
        currentPrincipalEpoch: 7,
        nowEpochMs: 600,
      }).dispatch?.request,
    ).toBe(gatedTransition.dispatch?.request);
  });
});

describe("saved-place public and package boundary", () => {
  it("projects no proof, key, private IDs, request, or response", () => {
    const transition = start();
    const savingProjection = projectSavedPlaceCardState(
      expectSaving(transition),
      1,
    );
    expect(savingProjection).toEqual({
      phase: "saving",
      busy: true,
      canRetry: false,
      summary: null,
      failure: null,
    });
    const serialized = JSON.stringify(savingProjection);
    for (const forbidden of [
      "saveProof",
      "idempotencyKey",
      "candidateId",
      "providerPlaceId",
      "cardId",
      "revision",
      IDEMPOTENCY_KEY,
    ]) {
      expect(serialized).not.toContain(forbidden);
    }

    const commitment = selectionFixture().commitment as unknown as Record<
      string,
      unknown
    >;
    expect(commitment).not.toHaveProperty("saveProof");
  });

  it("publishes only the exact additive subpath and root namespace", () => {
    expect(shared.placeCardSaveClientContract).toBe(savedPlaceClientSubpath);
    expect(savedPlaceClientSubpath.startSavedPlaceCardSave).toBe(
      startSavedPlaceCardSave,
    );

    const packageJson = JSON.parse(
      readFileSync(new URL("../../package.json", import.meta.url), {
        encoding: "utf8",
      }),
    ) as { readonly exports: Record<string, unknown> };
    expect(packageJson.exports["./saved-place-card-client"]).toEqual({
      types: "./src/saved-place-card-client/index.ts",
      default: "./src/saved-place-card-client/index.ts",
    });
  });

  it("keeps production helpers pure and platform-free", () => {
    const files = ["attempt.ts", "state.ts", "projection.ts", "types.ts"];
    const source = files
      .map((file) =>
        readFileSync(new URL(file, import.meta.url), { encoding: "utf8" }),
      )
      .join("\n");
    for (const forbidden of [
      'from "react"',
      "react-native",
      "fetch(",
      "localStorage",
      "sessionStorage",
      "SecureStore",
      "randomUUID",
      "Date.now(",
      "setTimeout(",
    ]) {
      expect(source).not.toContain(forbidden);
    }
  });
});
