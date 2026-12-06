import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import {
  parseSavedPlaceCardDetailV2Response,
  type SavedPlaceCardDetailV2Response,
} from "../saved-place-card-query";
import {
  applySavedPlaceCardDetailAuth,
  cleanupSavedPlaceCardDetail,
  completeSavedPlaceCardDetail,
  createSavedPlaceCardDetailClientState,
  reachSavedPlaceCardDetailPollBoundary,
  reachSavedPlaceCardDetailPollSlot,
  selectSavedPlaceCardDetailConfirmationSchedule,
  selectSavedPlaceCardDetailNextPollSchedule,
  selectSavedPlaceCardDetailPollBoundarySchedule,
  startSavedPlaceCardDetail,
  tickSavedPlaceCardDetailConfirmation,
  toggleSavedPlaceCardDetail,
} from "./state";
import { projectSavedPlaceCardDetailPresentation } from "./presentation";
import type { SavedPlaceCardDetailClientState } from "./types";

const CARD_ID = "10000000-0000-4000-8000-000000000149";
const rawReady = () => JSON.parse(readFileSync(
  new URL("../saved-place-card-query/fixtures/detail-v2-ready.json", import.meta.url), { encoding: "utf8" },
));
const response = (status = "PREPARING", caption = false): SavedPlaceCardDetailV2Response => {
  const raw = rawReady();
  if (caption) raw.sourceContexts[0].businessHours.push({
    text: "토요일 11:00 - 18:00", provenance: "CAPTION_MENTION",
  });
  if (!caption) raw.sourceContexts.forEach((context: { businessHours: unknown[] }) => {
    context.businessHours = [];
  });
  if (status === "PREPARING" || status === "FAILED") raw.placeEnrichment = {
    status, researchedAt: null, facts: [], citations: [], summaryItems: [], keywords: [],
    businessHours: { status: status === "PREPARING" ? "NOT_READY" : "FAILED" },
  };
  else if (status === "ABSENT") raw.placeEnrichment = null;
  else raw.placeEnrichment.status = status;
  return parseSavedPlaceCardDetailV2Response(raw);
};
const complete = (state: SavedPlaceCardDetailClientState, at: number,
  value = response()) => completeSavedPlaceCardDetail(state, {
    fence: state.activeRequest!.fence,
    result: { kind: "DETAIL_RESPONSE", response: value },
    completedAtEpochMs: at,
  });
const opened = (at = 100, caption = false) => complete(
  startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(7), {
    cardId: CARD_ID, principalEpoch: 7,
  }).state, at, response("PREPARING", caption),
).state;
const tick = (state: SavedPlaceCardDetailClientState, at: number) =>
  tickSavedPlaceCardDetailConfirmation(state, selectSavedPlaceCardDetailConfirmationSchedule(state)!, at);
const progress = (state: SavedPlaceCardDetailClientState) =>
  state.presentation!.infoGrid.filter(cell => cell.confirmationProgress !== null);
const poll = (state: SavedPlaceCardDetailClientState, at: number) =>
  reachSavedPlaceCardDetailPollSlot(state, selectSavedPlaceCardDetailNextPollSchedule(state)!, at);

describe("detail confirmation elapsed seconds", () => {
  it.each([false, true])("selects typed unknown cells independently of reduced motion: %s", reduceMotion => {
    const body = projectSavedPlaceCardDetailPresentation(response(), { reduceMotion });
    expect(body.infoGrid.filter(cell => cell.confirmationProgress !== null).map(cell => cell.id))
      .toEqual(["BUSINESS_HOURS", "PRICE_RANGE", "PARKING", "REPRESENTATIVE_MENU"]);
    expect(body.infoGrid[1].value).toBe("영업시간 확인 중");
    expect(body.infoGrid[2].value).toBe("확인 중…");
    expect(body.infoGrid[0].confirmationProgress).toBeNull();
    expect(body.infoGrid[5].confirmationProgress).toBeNull();
    expect(progress(opened()).map(cell => cell.confirmationProgress?.label))
      .toEqual(["0초", "0초", "0초", "0초"]);
  });

  it("leaves Caption hours and their disclosure unchanged on a numeric update", () => {
    const state = toggleSavedPlaceCardDetail(opened(100, true), "BUSINESS_HOURS").state;
    const next = tick(state, 1_100);
    const before = state.presentation!;
    const after = next.state.presentation!;
    expect(after.infoGrid[1]).toBe(before.infoGrid[1]);
    expect(after.infoGrid[1].confirmationProgress).toBeNull();
    expect(after.expandedDetail).toBe("BUSINESS_HOURS");
    expect(after.businessHours).toBe(before.businessHours);
    expect(after.webInformation).toBe(before.webInformation);
    expect(after.statusMessage).toBe(before.statusMessage);
    expect(next.state.notice).toBe(state.notice);
    expect(next.state.activeRequest).toBe(state.activeRequest);
    expect(next.state.poll).toMatchObject({
      t0EpochMs: 100, boundaryEpochMs: 12_100, nextAnchoredSlotIndex: 1, logicalDispatchCount: 1,
    });
    expect(next).toMatchObject({ dispatch: null, effect: null, rootIntent: null, authRuntime: null, transportRuntime: null });
  });

  it("uses 0/999/1000ms, skips delayed ticks, and never decreases on clock rollback", () => {
    const state = opened();
    expect(tick(state, 1_099).state).toBe(state);
    const one = tick(state, 1_100).state;
    expect(progress(one).every(cell => cell.confirmationProgress?.elapsedSeconds === 1)).toBe(true);
    const delayed = tick(one, 4_950).state;
    expect(progress(delayed).every(cell => cell.confirmationProgress?.elapsedSeconds === 4)).toBe(true);
    expect(selectSavedPlaceCardDetailConfirmationSchedule(delayed)?.epochMs).toBe(5_100);
    expect(tick(delayed, 1_000).state).toBe(delayed);
    expect(tick(delayed, 0).state).toBe(delayed);
  });

  it.each([NaN, Infinity, -1, 0.1, Number.MAX_SAFE_INTEGER + 1])("ignores invalid tick time %s", at => {
    const state = opened();
    expect(tick(state, at).state).toBe(state);
  });

  it("retains t0 and the monotonic value across poll replacement and retryable failure", () => {
    const state = tick(opened(), 3_850).state;
    const firstPoll = poll(state, 2_100).state;
    const replaced = complete(firstPoll, 2_500).state;
    expect(replaced.poll.t0EpochMs).toBe(100);
    expect(progress(replaced).every(cell => cell.confirmationProgress?.elapsedSeconds === 3)).toBe(true);
    const secondPoll = poll(replaced, 4_100);
    const failure = completeSavedPlaceCardDetail(secondPoll.state, {
      fence: secondPoll.dispatch!.fence,
      result: { kind: "DETAIL_REQUEST_FAILURE", failure: { kind: "HTTP", status: 503, retryable: true } },
      completedAtEpochMs: 4_700,
    }).state;
    expect(failure.poll.t0EpochMs).toBe(100);
    expect(progress(failure).every(cell => cell.confirmationProgress?.label === "4초")).toBe(true);
    expect(selectSavedPlaceCardDetailNextPollSchedule(failure)?.epochMs).toBe(6_100);
  });

  it.each(["PREPARING", "RETRYABLE", "READY"])("settles sixth %s at 10400ms before budget exhaustion", outcome => {
    let state = opened(0);
    for (let slot = 1; slot <= 5; slot++) {
      const next = poll(state, slot * 2_000);
      if (slot < 5) state = complete(next.state, slot * 2_000 + 100).state;
      else if (outcome === "RETRYABLE") state = completeSavedPlaceCardDetail(next.state, {
        fence: next.dispatch!.fence,
        result: { kind: "DETAIL_REQUEST_FAILURE", failure: { kind: "TRANSPORT", retryable: true } },
        completedAtEpochMs: 10_400,
      }).state;
      else state = complete(next.state, 10_400, response(outcome)).state;
    }
    expect(selectSavedPlaceCardDetailConfirmationSchedule(state)).toBeNull();
    if (outcome === "READY") {
      expect(state.phase).toBe("READY");
      expect(progress(state)).toHaveLength(0);
    } else {
      expect(state.phase).toBe("PREPARING_DELAYED");
      expect(progress(state)).toHaveLength(4);
      for (const cell of progress(state)) {
        expect(cell).toMatchObject({ value: "확인 지연", activity: "STATIC_HIGHLIGHT",
          confirmationProgress: { kind: "STOPPED", elapsedSeconds: 10, label: "10초 경과" } });
      }
      const staleSchedule = selectSavedPlaceCardDetailConfirmationSchedule(opened(0))!;
      expect(tickSavedPlaceCardDetailConfirmation(state, staleSchedule, 11_999).state).toBe(state);
    }
  });

  it.each(["TICK", "BOUNDARY", "COMPLETION"])("freezes at 12 seconds with a delayed %s and aborts the request", cause => {
    const started = opened(100);
    const active = poll(started, 2_100);
    const schedule = selectSavedPlaceCardDetailConfirmationSchedule(active.state)!;
    const boundary = selectSavedPlaceCardDetailPollBoundarySchedule(active.state)!;
    const result = cause === "TICK" ? tickSavedPlaceCardDetailConfirmation(active.state, schedule, 20_100)
      : cause === "BOUNDARY" ? reachSavedPlaceCardDetailPollBoundary(active.state, boundary, 20_100)
      : complete(active.state, 20_100, response("READY"));
    expect(result.state.phase).toBe("PREPARING_DELAYED");
    expect(progress(result.state).every(cell => cell.confirmationProgress?.label === "12초 경과")).toBe(true);
    expect(progress(result.state).every(cell => cell.activity === "STATIC_HIGHLIGHT")).toBe(true);
    expect(result.transportRuntime?.fence).toEqual(active.dispatch?.fence);
    expect(completeSavedPlaceCardDetail(result.state, {
      fence: active.dispatch!.fence, result: { kind: "DETAIL_RESPONSE", response: response("READY") },
      completedAtEpochMs: 20_101,
    }).state).toBe(result.state);
  });

  it.each(["cardId", "principalEpoch", "detailGeneration", "t0EpochMs"] as const)("rejects a stale %s fence", key => {
    const state = opened();
    const schedule = selectSavedPlaceCardDetailConfirmationSchedule(state)!;
    const fence = { ...schedule.fence, [key]: key === "cardId" ? "10000000-0000-4000-8000-000000000150"
      : (schedule.fence[key] as number) + 1 };
    expect(tickSavedPlaceCardDetailConfirmation(state, { ...schedule, fence }, 1_100).state).toBe(state);
  });

  it.each(["BACK", "CARD_ID_CHANGE", "PRINCIPAL_CHANGE", "UNMOUNT", "NATIVE_BACKGROUND"] as const)(
    "clears progress at %s and starts a new session at zero", reason => {
      const state = tick(opened(), 5_100).state;
      const schedule = selectSavedPlaceCardDetailConfirmationSchedule(state)!;
      const cleaned = cleanupSavedPlaceCardDetail(state, reason).state;
      expect(cleaned.presentation).toBeNull();
      expect(cleaned.poll.confirmationElapsedSeconds).toBe(0);
      expect(selectSavedPlaceCardDetailConfirmationSchedule(cleaned)).toBeNull();
      const reopened = startSavedPlaceCardDetail(cleaned, {
        cardId: CARD_ID, principalEpoch: 7,
        ...(reason === "NATIVE_BACKGROUND" ? { cause: "FOREGROUND_RESUME" as const } : {}),
      });
      const fresh = complete(reopened.state, 60_000).state;
      expect(progress(fresh).every(cell => cell.confirmationProgress?.label === "0초")).toBe(true);
      expect(tickSavedPlaceCardDetailConfirmation(fresh, schedule, 61_000).state).toBe(fresh);
    },
  );

  it.each(["READY", "PARTIAL", "FAILED", "ABSENT"])("removes progress on terminal %s", status => {
    const state = complete(poll(opened(), 2_100).state, 2_200, response(status)).state;
    expect(progress(state)).toHaveLength(0);
    expect(state.poll.confirmationElapsedSeconds).toBe(0);
    expect(selectSavedPlaceCardDetailConfirmationSchedule(state)).toBeNull();
  });

  it("clears progress on detail/Auth failure", () => {
    const active = poll(opened(), 2_100);
    const failure = completeSavedPlaceCardDetail(active.state, {
      fence: active.dispatch!.fence,
      result: { kind: "DETAIL_REQUEST_FAILURE", failure: { kind: "INVALID_RESPONSE", retryable: false } },
      completedAtEpochMs: 2_200,
    }).state;
    const auth = applySavedPlaceCardDetailAuth(active.state, {
      fence: active.dispatch!.fence, code: "AUTH_REFRESH_INVALID", channel: "web", principalEpochAfterCleanup: 8,
    }).state;
    for (const state of [failure, auth]) {
      expect(state.presentation).toBeNull();
      expect(state.poll.confirmationElapsedSeconds).toBe(0);
      expect(selectSavedPlaceCardDetailConfirmationSchedule(state)).toBeNull();
    }
  });
});
