import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

import {
  parseSavedPlaceCardDetailV2Response,
  type SavedPlaceCardDetailV2Response,
} from "../saved-place-card-query";
import {
  activateSavedPlaceCardDetailExternal,
  activateSavedPlaceCardDetailDirections,
  activateSavedPlaceCardDetailPlaceholderControl,
  applySavedPlaceCardDetailAuth,
  backFromSavedPlaceCardDetail,
  cleanupSavedPlaceCardDetail,
  completeSavedPlaceCardDetail,
  createSavedPlaceCardDetailClientState,
  expireSavedPlaceCardDetailNotice,
  reachSavedPlaceCardDetailPollBoundary,
  reachSavedPlaceCardDetailPollSlot,
  rejectSavedPlaceCardDetailNativeOpener,
  retrySavedPlaceCardDetail,
  selectSavedPlaceCardDetailPollBoundarySchedule,
  selectSavedPlaceCardDetailNextPollSchedule,
  settleSavedPlaceCardDetailTimestamp,
  startSavedPlaceCardDetail,
} from "./state";
import type {
  SavedPlaceCardDetailClientState,
  SavedPlaceCardDetailRequestFence,
} from "./types";

type JsonObject = Record<string, any>;
const CARD_ID = "10000000-0000-4000-8000-000000000149";
const FIXTURES = new URL("../saved-place-card-query/fixtures/", import.meta.url);
const fixture = (name: string): JsonObject =>
  JSON.parse(
    readFileSync(new URL(name, FIXTURES), { encoding: "utf8" }),
  ) as JsonObject;
const ready = (): SavedPlaceCardDetailV2Response =>
  parseSavedPlaceCardDetailV2Response(fixture("detail-v2-ready.json"));
const preparing = (): SavedPlaceCardDetailV2Response => {
  const value = fixture("detail-v2-ready.json");
  value["placeEnrichment"] = {
    status: "PREPARING",
    researchedAt: null,
    facts: [],
    citations: [],
    summaryItems: [],
    keywords: [],
    businessHours: { status: "NOT_READY" },
  };
  return parseSavedPlaceCardDetailV2Response(value);
};

const opened = () =>
  startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(7), {
    cardId: CARD_ID,
    principalEpoch: 7,
  });

const completeResponse = (
  state: SavedPlaceCardDetailClientState,
  response: SavedPlaceCardDetailV2Response,
  completedAtEpochMs: number,
) =>
  completeSavedPlaceCardDetail(state, {
    fence: state.activeRequest!.fence,
    result: { kind: "DETAIL_RESPONSE", response },
    completedAtEpochMs,
    presentation:
      response.placeEnrichment?.businessHours.status === "AVAILABLE"
        ? { currentEpochMs: completedAtEpochMs }
        : undefined,
  });

const reachNextSlot = (
  state: SavedPlaceCardDetailClientState,
  firedAtEpochMs: number,
) => {
  const schedule = selectSavedPlaceCardDetailNextPollSchedule(state);
  expect(schedule?.kind).toBe("SLOT");
  return reachSavedPlaceCardDetailPollSlot(
    state,
    schedule!,
    firedAtEpochMs,
  );
};

describe("saved place card detail request and polling state", () => {
  it("fails malformed targets locally and keeps retry local with zero budget", () => {
    const invalid = startSavedPlaceCardDetail(
      createSavedPlaceCardDetailClientState(1),
      { cardId: " NOT-A-CARD ", principalEpoch: 1 },
    );
    expect(invalid.state).toMatchObject({
      phase: "DETAIL_GET_FAILED",
      canonicalCardId: null,
      invalidTarget: true,
    });
    expect(invalid.dispatch).toBeNull();
    expect(invalid.state.poll.logicalDispatchCount).toBe(0);

    expect(invalid.state.invalidCardIdInput).toBe(" NOT-A-CARD ");
    const retried = retrySavedPlaceCardDetail(invalid.state);
    expect(retried.state.phase).toBe("DETAIL_GET_FAILED");
    expect(retried.dispatch).toBeNull();
    expect(retried.state.poll.logicalDispatchCount).toBe(0);

    const opaqueInvalid = Object.freeze({ cardId: CARD_ID });
    const invalidObject = startSavedPlaceCardDetail(
      createSavedPlaceCardDetailClientState(1),
      { cardId: opaqueInvalid, principalEpoch: 1 },
    );
    expect(invalidObject.state.invalidCardIdInput).toBe(opaqueInvalid);
    expect(retrySavedPlaceCardDetail(invalidObject.state).dispatch).toBeNull();
  });

  it("starts one canonical GET and rejects a mismatching response before presentation", () => {
    const start = opened();
    expect(start.dispatch).toMatchObject({
      cause: "INITIAL",
      path: `/api/v2/saved-place-cards/${CARD_ID}`,
      alreadyRanAutomaticAuth: false,
      anchoredSlotIndex: null,
    });
    const mismatching = {
      ...ready(),
      card: { ...ready().card, id: "10000000-0000-4000-8000-000000000150" },
    } as SavedPlaceCardDetailV2Response;
    const completed = completeResponse(start.state, mismatching, 100);
    expect(completed.state).toMatchObject({
      phase: "DETAIL_GET_FAILED",
      presentation: null,
      activeRequest: null,
    });
    expect(completed.dispatch).toBeNull();
    expect(selectSavedPlaceCardDetailNextPollSchedule(completed.state)).toBeNull();
    const retry = retrySavedPlaceCardDetail(completed.state);
    expect(retry.dispatch?.path).toBe(
      `/api/v2/saved-place-cards/${CARD_ID}`,
    );
  });

  it("keeps the first valid response collapsed even when completion input is forged", () => {
    const start = opened();
    const completedAtEpochMs = Date.parse("2026-09-06T15:00:00.001Z");
    const forgedPresentation = {
      currentEpochMs: Date.parse("2026-09-06T14:59:59.999Z"),
      expandedDetail: "BUSINESS_HOURS" as const,
    };
    const completed = completeSavedPlaceCardDetail(start.state, {
      fence: start.state.activeRequest!.fence,
      result: { kind: "DETAIL_RESPONSE", response: ready() },
      completedAtEpochMs,
      presentation: forgedPresentation,
    });

    expect(completed.state.presentation?.expandedDetail).toBeNull();
    expect(completed.state.presentation?.infoGrid[1].disclosure?.expanded)
      .toBe(false);
    expect(completed.state.presentation?.businessHours).toMatchObject({
      currentDay: "MON",
      nextSeoulMidnightEpochMs: Date.parse("2026-09-07T15:00:00.000Z"),
    });
  });

  it("purges instead of dispatching when public start observes a principal change", () => {
    const current = opened();
    const changed = startSavedPlaceCardDetail(current.state, {
      cardId: CARD_ID,
      principalEpoch: 8,
    });
    expect(changed.dispatch).toBeNull();
    expect(changed.transportRuntime?.fence).toEqual(current.dispatch?.fence);
    expect(changed.state).toMatchObject({
      phase: "INITIAL_LOADING",
      canonicalCardId: null,
      principalEpoch: 8,
      presentation: null,
      activeRequest: null,
    });
  });

  it("rejects a mismatching polling response before replacing the retained body", () => {
    const retained = completeResponse(opened().state, preparing(), 0).state;
    const poll = reachNextSlot(retained, 2_000);
    const mismatching = {
      ...ready(),
      card: { ...ready().card, id: "10000000-0000-4000-8000-000000000150" },
    } as SavedPlaceCardDetailV2Response;
    const completed = completeResponse(poll.state, mismatching, 2_001);
    expect(completed.state).toMatchObject({
      phase: "DETAIL_GET_FAILED",
      presentation: null,
      activeRequest: null,
    });
    expect(completed.dispatch).toBeNull();
    expect(selectSavedPlaceCardDetailNextPollSchedule(completed.state))
      .toBeNull();
  });

  it("anchors slots at t0, skips slow-flight slots, and never catches up", () => {
    const first = completeResponse(opened().state, preparing(), 1_000);
    expect(first.state.phase).toBe("PREPARING");
    expect(selectSavedPlaceCardDetailNextPollSchedule(first.state)).toMatchObject({
      kind: "SLOT",
      epochMs: 3_000,
      slotIndex: 1,
    });

    const pollOne = reachNextSlot(first.state, 3_000);
    expect(pollOne.dispatch?.fence.logicalDispatch).toBe(2);
    const skipped = reachNextSlot(pollOne.state, 5_000);
    expect(skipped.dispatch).toBeNull();
    expect(skipped.state.poll).toMatchObject({
      nextAnchoredSlotIndex: 3,
      logicalDispatchCount: 2,
    });

    const completion = completeResponse(skipped.state, preparing(), 5_500);
    expect(selectSavedPlaceCardDetailNextPollSchedule(completion.state)).toMatchObject({
      kind: "SLOT",
      epochMs: 7_000,
      slotIndex: 3,
    });
    expect(reachNextSlot(completion.state, 7_001).dispatch).toBeNull();
  });

  it("consumes a sixth terminal result before count exhaustion", () => {
    let state = completeResponse(opened().state, preparing(), 0).state;
    for (let slot = 1; slot <= 5; slot += 1) {
      const tick = reachNextSlot(state, slot * 2_000);
      expect(tick.dispatch?.fence.logicalDispatch).toBe(slot + 1);
      if (slot < 5) {
        state = completeResponse(
          tick.state,
          preparing(),
          slot * 2_000 + 1,
        ).state;
      } else {
        const terminal = completeResponse(tick.state, ready(), 10_001);
        expect(terminal.state.phase).toBe("READY");
        expect(terminal.state.presentation?.hero.title).toBe("핀팝 카페");
        expect(terminal.state.poll.logicalDispatchCount).toBe(0);
      }
    }
  });

  it("derives delayed only for sixth PREPARING/retryable or the 12s boundary", () => {
    let state = completeResponse(opened().state, preparing(), 0).state;
    let lastFence: SavedPlaceCardDetailRequestFence | null = null;
    for (let slot = 1; slot <= 5; slot += 1) {
      const tick = reachNextSlot(state, slot * 2_000);
      lastFence = tick.dispatch!.fence;
      state =
        slot === 5
          ? tick.state
          : completeResponse(
              tick.state,
              preparing(),
              slot * 2_000 + 1,
            ).state;
    }
    const sixthPreparing = completeResponse(state, preparing(), 10_001);
    expect(sixthPreparing.state.phase).toBe("PREPARING_DELAYED");
    expect(sixthPreparing.state.presentation?.statusMessage).toEqual({
      title: "정보 확인이 평소보다 오래 걸리고 있어요",
      body: "자동 확인은 멈췄어요. 잠시 후 다시 열어 주세요.",
    });
    expect(sixthPreparing.state.presentation?.webInformation.activity).toBe(
      "STATIC_HIGHLIGHT",
    );
    expect(
      sixthPreparing.state.presentation?.infoGrid.map(({ activity }) =>
        activity,
      ),
    ).toEqual([null, null, "STATIC_HIGHLIGHT", "STATIC_HIGHLIGHT", "STATIC_HIGHLIGHT", null]);

    const stale = completeSavedPlaceCardDetail(sixthPreparing.state, {
      fence: lastFence!,
      result: { kind: "DETAIL_RESPONSE", response: ready() },
      completedAtEpochMs: 10_002,
      presentation: { currentEpochMs: 10_002 },
    });
    expect(stale.state).toBe(sixthPreparing.state);

    const first = completeResponse(opened().state, preparing(), 100).state;
    const poll = reachNextSlot(first, 2_100);
    const boundarySchedule = selectSavedPlaceCardDetailPollBoundarySchedule(
      poll.state,
    )!;
    const timeout = reachSavedPlaceCardDetailPollBoundary(
      poll.state,
      boundarySchedule,
      12_100,
    );
    expect(timeout.state.phase).toBe("PREPARING_DELAYED");
    expect(timeout.transportRuntime?.fence).toEqual(poll.dispatch?.fence);
    const equalCompletion = completeResponse(poll.state, ready(), 12_100);
    expect(equalCompletion.state.phase).toBe("PREPARING_DELAYED");

    let retryableState = completeResponse(opened().state, preparing(), 0).state;
    for (let slot = 1; slot <= 5; slot += 1) {
      const tick = reachNextSlot(retryableState, slot * 2_000);
      if (slot < 5) {
        retryableState = completeResponse(
          tick.state,
          preparing(),
          slot * 2_000 + 1,
        ).state;
      } else {
        const retryableSixth = completeSavedPlaceCardDetail(tick.state, {
          fence: tick.dispatch!.fence,
          result: {
            kind: "DETAIL_REQUEST_FAILURE",
            failure: { kind: "HTTP", status: 503, retryable: true },
          },
          completedAtEpochMs: 10_001,
        });
        expect(retryableSixth.state.phase).toBe("PREPARING_DELAYED");
        expect(retryableSixth.state.presentation).not.toBeNull();
      }
    }
  });

  it("preserves the last PREPARING body only for retryable poll failure", () => {
    const first = completeResponse(opened().state, preparing(), 0).state;
    const poll = reachNextSlot(first, 2_000);
    const retryable = completeSavedPlaceCardDetail(poll.state, {
      fence: poll.dispatch!.fence,
      result: {
        kind: "DETAIL_REQUEST_FAILURE",
        failure: { kind: "HTTP", status: 503, retryable: true },
      },
      completedAtEpochMs: 2_001,
    });
    expect(retryable.state.phase).toBe("PREPARING");
    expect(retryable.state.presentation?.hero).toBe(first.presentation?.hero);
    expect(retryable.state.presentation?.businessHours).toBe(first.presentation?.businessHours);
    expect(retryable.state.presentation?.webInformation).toBe(first.presentation?.webInformation);
    expect(retryable.state.presentation?.infoGrid[2].confirmationProgress?.elapsedSeconds).toBe(2);
    expect(retryable.state.poll.t0EpochMs).toBe(first.poll.t0EpochMs);

    const next = reachNextSlot(retryable.state, 4_000);
    const terminal = completeSavedPlaceCardDetail(next.state, {
      fence: next.dispatch!.fence,
      result: {
        kind: "DETAIL_REQUEST_FAILURE",
        failure: { kind: "INVALID_RESPONSE", retryable: false },
      },
      completedAtEpochMs: 4_001,
    });
    expect(terminal.state.phase).toBe("DETAIL_GET_FAILED");
    expect(terminal.state.presentation).toBeNull();
  });

  it("reduces a same-timestamp completion before a non-boundary slot", () => {
    const first = completeResponse(opened().state, preparing(), 0).state;
    const poll = reachNextSlot(first, 2_000);
    const schedule = selectSavedPlaceCardDetailNextPollSchedule(poll.state)!;
    const settled = settleSavedPlaceCardDetailTimestamp(poll.state, {
      schedule,
      firedAtEpochMs: 4_000,
      completion: {
        fence: poll.dispatch!.fence,
        result: { kind: "DETAIL_RESPONSE", response: preparing() },
        completedAtEpochMs: 4_000,
      },
    });
    expect(settled.dispatch).toMatchObject({
      cause: "POLL",
      anchoredSlotIndex: 2,
    });
    expect(settled.dispatch?.fence.logicalDispatch).toBe(3);

    const terminalFirst = completeResponse(opened().state, preparing(), 0).state;
    const terminalPoll = reachNextSlot(terminalFirst, 2_000);
    const terminalSchedule = selectSavedPlaceCardDetailNextPollSchedule(
      terminalPoll.state,
    )!;
    const terminal = settleSavedPlaceCardDetailTimestamp(terminalPoll.state, {
      schedule: terminalSchedule,
      firedAtEpochMs: 4_000,
      completion: {
        fence: terminalPoll.dispatch!.fence,
        result: { kind: "DETAIL_RESPONSE", response: ready() },
        completedAtEpochMs: 4_000,
        presentation: { currentEpochMs: 4_000 },
      },
    });
    expect(terminal.state.phase).toBe("READY");
    expect(terminal.dispatch).toBeNull();
  });

  it("ignores a queued poll timer from an earlier detail generation", () => {
    const oldPreparing = completeResponse(opened().state, preparing(), 0).state;
    const oldSchedule = selectSavedPlaceCardDetailNextPollSchedule(oldPreparing)!;
    const cleaned = cleanupSavedPlaceCardDetail(oldPreparing, "CARD_ID_CHANGE");
    const reopened = startSavedPlaceCardDetail(cleaned.state, {
      cardId: CARD_ID,
      principalEpoch: cleaned.state.principalEpoch,
    });
    const current = completeResponse(reopened.state, preparing(), 0).state;
    const stale = reachSavedPlaceCardDetailPollSlot(
      current,
      oldSchedule,
      2_000,
    );
    expect(stale.state).toBe(current);
    expect(stale.dispatch).toBeNull();
  });

  it("admits foreground resume only for the retained background target", () => {
    const loaded = completeResponse(
      opened().state,
      ready(),
      Date.parse("2026-09-07T03:00Z"),
    );
    const background = cleanupSavedPlaceCardDetail(
      loaded.state,
      "NATIVE_BACKGROUND",
    );
    const resumed = startSavedPlaceCardDetail(background.state, {
      cardId: CARD_ID,
      principalEpoch: 7,
      cause: "FOREGROUND_RESUME",
    });
    expect(resumed.dispatch).toMatchObject({
      cause: "FOREGROUND_RESUME",
      alreadyRanAutomaticAuth: false,
    });
    const unbound = startSavedPlaceCardDetail(
      createSavedPlaceCardDetailClientState(7),
      {
        cardId: CARD_ID,
        principalEpoch: 7,
        cause: "FOREGROUND_RESUME",
      },
    );
    expect(unbound.dispatch).toBeNull();
  });
});

describe("saved place card detail local actions and cleanup", () => {
  const loaded = (): SavedPlaceCardDetailClientState =>
    completeResponse(opened().state, ready(), Date.parse("2026-09-07T03:00Z"))
      .state;

  it("admits canonical current directions without an external URL or effect", () => {
    const state = loaded();
    const action = state.presentation!.directionsAction;
    const next = activateSavedPlaceCardDetailDirections(state, action);
    expect(next.rootIntent).toEqual({
      type: "START_SAVED_PLACE_WALKING_ROUTE",
      cardId: CARD_ID,
    });
    expect(next.effect).toBeNull();
    expect(next.dispatch).toBeNull();
    expect(next.state).not.toBe(state);
    expect(
      activateSavedPlaceCardDetailExternal(state, action as any).effect,
    ).toBeNull();
    const mismatch = {
      id: "START_SAVED_PLACE_WALKING_ROUTE",
      label: "길찾기",
      cardId: "10000000-0000-4000-8000-000000000150",
    } as const;
    expect(
      activateSavedPlaceCardDetailDirections(state, mismatch).rootIntent,
    ).toBeNull();
    for (const unavailable of [
      opened().state,
      createSavedPlaceCardDetailClientState(7),
      cleanupSavedPlaceCardDetail(state, "UNMOUNT").state,
      cleanupSavedPlaceCardDetail(state, "PRINCIPAL_CHANGE", 8).state,
      { ...state, canonicalCardId: mismatch.cardId },
      { ...state, phase: "DETAIL_GET_FAILED" as const },
      { ...state, phase: "AUTH_LOGIN_REQUIRED" as const },
    ]) {
      expect(
        activateSavedPlaceCardDetailDirections(unavailable, action).rootIntent,
      ).toBeNull();
    }
  });

  it("keeps directions in valid pending, partial, failure and absence bodies", () => {
    for (const phase of ["PREPARING", "PARTIAL", "FAILED", "ABSENT"] as const) {
      const raw = fixture("detail-v2-ready.json");
      if (phase === "ABSENT") raw.placeEnrichment = null;
      else if (phase === "PARTIAL") raw.placeEnrichment.status = phase;
      else
        raw.placeEnrichment = {
          status: phase,
          researchedAt: null,
          facts: [],
          citations: [],
          summaryItems: [],
          keywords: [],
          businessHours: {
            status: phase === "FAILED" ? "FAILED" : "NOT_READY",
          },
        };
      const state = completeResponse(
        opened().state,
        parseSavedPlaceCardDetailV2Response(raw),
        1000,
      ).state;
      expect(
        activateSavedPlaceCardDetailDirections(
          state,
          state.presentation!.directionsAction,
        ).rootIntent,
      ).toEqual({ type: "START_SAVED_PLACE_WALKING_ROUTE", cardId: CARD_ID });
      if (phase === "PREPARING") {
        const boundary = selectSavedPlaceCardDetailPollBoundarySchedule(state)!;
        const delayed = reachSavedPlaceCardDetailPollBoundary(state, boundary, boundary.epochMs).state;
        expect(delayed.phase).toBe("PREPARING_DELAYED");
        expect(activateSavedPlaceCardDetailDirections(delayed, delayed.presentation!.directionsAction).rootIntent)
          .toEqual({ type: "START_SAVED_PLACE_WALKING_ROUTE", cardId: CARD_ID });
      }
    }
  });

  it("replaces one notice and ignores stale expiry", () => {
    for (const id of ["CALENDAR", "SHARE", "MORE"] as const) {
      expect(
        activateSavedPlaceCardDetailPlaceholderControl(loaded(), id).effect,
      ).toEqual({
        type: "SHOW_LOCAL_NOTICE",
        message: "개발 예정입니다.",
        durationMs: 2_000,
      });
    }
    const first = activateSavedPlaceCardDetailPlaceholderControl(
      loaded(),
      "CALENDAR",
    );
    expect(first.effect).toEqual({
      type: "SHOW_LOCAL_NOTICE",
      message: "개발 예정입니다.",
      durationMs: 2_000,
    });
    const second = activateSavedPlaceCardDetailPlaceholderControl(
      first.state,
      "SHARE",
    );
    expect(second.state.notice?.generation).toBe(
      (first.state.notice?.generation ?? 0) + 1,
    );
    expect(
      expireSavedPlaceCardDetailNotice(
        second.state,
        first.state.notice!.generation,
      ).state.notice,
    ).toEqual(second.state.notice);
    expect(
      expireSavedPlaceCardDetailNotice(
        second.state,
        second.state.notice!.generation,
      ).state.notice,
    ).toBeNull();
  });

  it("opens only actions from the current projection and fences Native rejection", () => {
    const state = loaded();
    const action = state.presentation!.webInformation.units[0]!.citations[0]!;
    expect(state.presentation!.representativeSourceAction).toMatchObject({
      id: "OPEN_REPRESENTATIVE_SOURCE",
      target: "REPRESENTATIVE_SOURCE",
      label: "원본 보기",
      url: "https://www.instagram.com/p/source-one/",
    });
    expect(state.presentation!.directionsAction).toEqual({
      id: "START_SAVED_PLACE_WALKING_ROUTE",
      label: "길찾기",
      cardId: CARD_ID,
    });
    for (const available of [
      state.presentation!.representativeSourceAction,
      action,
      state.presentation!.infoGrid.find((cell) => cell.id === "BUSINESS_HOURS")!.disclosure!.citations[0]!,
    ]) {
      expect(activateSavedPlaceCardDetailExternal(state, available).effect)
        .toMatchObject({
          type: "OPEN_VERIFIED_EXTERNAL_URL",
          target: available.target,
          url: available.url,
        });
    }
    const openedAction = activateSavedPlaceCardDetailExternal(state, action);
    expect(openedAction.effect).toEqual({
      type: "OPEN_VERIFIED_EXTERNAL_URL",
      target: "CITATION",
      url: "https://example.com/pinpop",
      openerAttemptGeneration: openedAction.state.openerAttemptGeneration,
    });
    const rejected = rejectSavedPlaceCardDetailNativeOpener(
      openedAction.state,
      openedAction.state.openerAttemptGeneration,
    );
    expect(rejected.effect).toEqual({
      type: "SHOW_LOCAL_NOTICE",
      message: "링크를 열지 못했어요.",
      durationMs: 2_000,
    });
    expect(
      activateSavedPlaceCardDetailExternal(state, {
        ...action,
        url: "https://attacker.invalid/",
      }).effect,
    ).toBeNull();

    const backed = backFromSavedPlaceCardDetail(openedAction.state);
    expect(backed.rootIntent).toEqual({ type: "BACK_TO_ARCHIVE" });
    expect(backed.state.presentation).toBeNull();
    expect(
      rejectSavedPlaceCardDetailNativeOpener(
        backed.state,
        openedAction.state.openerAttemptGeneration,
      ).effect,
    ).toBeNull();
  });

  it("purges private state and invalidates in-flight work on lifecycle cleanup", () => {
    const start = opened();
    const cleaned = cleanupSavedPlaceCardDetail(
      start.state,
      "PRINCIPAL_CHANGE",
      8,
    );
    expect(cleaned.transportRuntime?.fence).toEqual(start.dispatch?.fence);
    expect(cleaned.state).toMatchObject({
      canonicalCardId: null,
      principalEpoch: 8,
      presentation: null,
      activeRequest: null,
    });
    const background = cleanupSavedPlaceCardDetail(
      loaded(),
      "NATIVE_BACKGROUND",
      8,
    );
    expect(background.state.canonicalCardId).toBe(CARD_ID);
    expect(background.state.presentation).toBeNull();
  });

  it("fences every lifecycle cleanup against late request, poll, opener, and notice work", () => {
    for (const reason of [
      "UNMOUNT",
      "CARD_ID_CHANGE",
      "PRINCIPAL_CHANGE",
      "NATIVE_BACKGROUND",
      "BACK",
    ] as const) {
      const prepared = completeResponse(opened().state, preparing(), 0).state;
      const polling = reachNextSlot(prepared, 2_000);
      const noticed = activateSavedPlaceCardDetailPlaceholderControl(
        polling.state,
        "CALENDAR",
      );
      const external = activateSavedPlaceCardDetailExternal(
        noticed.state,
        noticed.state.presentation!.representativeSourceAction,
      );
      const requestFence = polling.dispatch!.fence;
      const pollSchedule = selectSavedPlaceCardDetailNextPollSchedule(
        external.state,
      )!;
      const noticeGeneration = external.state.notice!.generation;
      const openerGeneration = external.state.openerAttemptGeneration;
      const cleaned = reason === "BACK"
        ? backFromSavedPlaceCardDetail(external.state)
        : cleanupSavedPlaceCardDetail(
            external.state,
            reason,
            reason === "PRINCIPAL_CHANGE" ? 8 : 7,
          );

      expect(cleaned.transportRuntime?.fence).toEqual(requestFence);
      expect(cleaned.state).toMatchObject({
        phase: "INITIAL_LOADING",
        principalEpoch: reason === "PRINCIPAL_CHANGE" ? 8 : 7,
        presentation: null,
        auth: null,
        activeRequest: null,
        notice: null,
        focusTarget: null,
      });
      expect(cleaned.state.poll.t0EpochMs).toBeNull();
      expect(cleaned.state.canonicalCardId).toBe(
        reason === "NATIVE_BACKGROUND" ? CARD_ID : null,
      );
      expect(cleaned.rootIntent).toEqual(
        reason === "BACK" ? { type: "BACK_TO_ARCHIVE" } : null,
      );

      const lateCompletion = completeSavedPlaceCardDetail(cleaned.state, {
        fence: requestFence,
        result: { kind: "DETAIL_RESPONSE", response: ready() },
        completedAtEpochMs: 2_001,
        presentation: { currentEpochMs: 2_001 },
      });
      expect(lateCompletion.state).toBe(cleaned.state);
      expect(
        reachSavedPlaceCardDetailPollSlot(
          cleaned.state,
          pollSchedule,
          4_000,
        ).state,
      ).toBe(cleaned.state);
      expect(
        rejectSavedPlaceCardDetailNativeOpener(
          cleaned.state,
          openerGeneration,
        ).effect,
      ).toBeNull();
      expect(
        expireSavedPlaceCardDetailNotice(
          cleaned.state,
          noticeGeneration,
        ).state,
      ).toBe(cleaned.state);
    }
  });

  it("keeps the current Auth panel when that response cleanup changes the principal epoch", () => {
    const prepared = completeResponse(opened().state, preparing(), 0).state;
    const polling = reachNextSlot(prepared, 2_000);
    const noticed = activateSavedPlaceCardDetailPlaceholderControl(
      polling.state,
      "SHARE",
    );
    const external = activateSavedPlaceCardDetailExternal(
      noticed.state,
      noticed.state.presentation!.representativeSourceAction,
    );
    const pollSchedule = selectSavedPlaceCardDetailNextPollSchedule(
      external.state,
    )!;
    const noticeGeneration = external.state.notice!.generation;
    const openerGeneration = external.state.openerAttemptGeneration;
    const applied = applySavedPlaceCardDetailAuth(external.state, {
      fence: polling.dispatch!.fence,
      code: "AUTH_REFRESH_AMBIGUOUS_EXPIRED",
      channel: "native",
      principalEpochAfterCleanup: 8,
    });

    expect(applied.state).toMatchObject({
      phase: "AUTH_LOGIN_REQUIRED",
      canonicalCardId: CARD_ID,
      principalEpoch: 8,
      presentation: null,
      activeRequest: null,
      notice: null,
    });
    expect(applied.state.auth?.action).toEqual({ type: "LOGIN" });
    expect(
      completeSavedPlaceCardDetail(applied.state, {
        fence: polling.dispatch!.fence,
        result: { kind: "DETAIL_RESPONSE", response: ready() },
        completedAtEpochMs: 2_001,
        presentation: { currentEpochMs: 2_001 },
      }).state,
    ).toBe(applied.state);
    expect(
      reachSavedPlaceCardDetailPollSlot(applied.state, pollSchedule, 4_000)
        .state,
    ).toBe(applied.state);
    expect(
      rejectSavedPlaceCardDetailNativeOpener(applied.state, openerGeneration)
        .effect,
    ).toBeNull();
    expect(
      expireSavedPlaceCardDetailNotice(applied.state, noticeGeneration).state,
    ).toBe(applied.state);

    const fresh = opened();
    const outOfBand = applySavedPlaceCardDetailAuth(fresh.state, {
      fence: fresh.dispatch!.fence,
      code: "AUTH_POLICY_ACCEPTANCE_REQUIRED",
      channel: "native",
      principalEpochAfterCleanup: 8,
    });
    expect(outOfBand.state).toMatchObject({
      phase: "INITIAL_LOADING",
      canonicalCardId: null,
      principalEpoch: 8,
      presentation: null,
      auth: null,
      activeRequest: null,
    });
    expect(outOfBand.authRuntime).toBeNull();
  });

  it("keeps notice generations monotonic across cleanup and reopen", () => {
    const noticed = activateSavedPlaceCardDetailPlaceholderControl(
      loaded(),
      "MORE",
    );
    const oldGeneration = noticed.state.notice!.generation;
    const cleaned = cleanupSavedPlaceCardDetail(
      noticed.state,
      "CARD_ID_CHANGE",
    );
    const reopened = startSavedPlaceCardDetail(cleaned.state, {
      cardId: CARD_ID,
      principalEpoch: cleaned.state.principalEpoch,
    });
    const reloaded = completeResponse(
      reopened.state,
      ready(),
      Date.parse("2026-09-07T03:00Z"),
    );
    const next = activateSavedPlaceCardDetailPlaceholderControl(
      reloaded.state,
      "CALENDAR",
    );
    expect(next.state.notice!.generation).toBeGreaterThan(oldGeneration);
    expect(
      expireSavedPlaceCardDetailNotice(next.state, oldGeneration).state.notice,
    ).toEqual(next.state.notice);
  });
});
