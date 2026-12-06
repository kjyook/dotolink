import { readFileSync, readdirSync } from "node:fs";
import { describe, expect, it } from "vitest";

import * as shared from "../index";
import {
  AUTH_PROBLEM_CODES,
  projectAuthProblemAction,
  type AuthChannel,
  type AuthClientAction,
  type AuthNextStep,
  type AuthProblemCode,
} from "../auth";
import {
  SAVED_PLACE_CARD_LIST_SCHEMA_VERSION,
  SAVED_PLACE_CARD_QUERY_PROBLEM_RETRYABLE,
  SAVED_PLACE_CARD_QUERY_PROBLEM_STATUS,
  SAVED_PLACE_CARD_QUERY_PROBLEM_TITLE,
  SAVED_PLACE_CARD_QUERY_PROBLEM_TYPE,
  type SavedPlaceCardListItem,
  type SavedPlaceCardListResponse,
  type SavedPlaceCardQueryProblem,
  type SavedPlaceCardQueryProblemCode,
} from "../saved-place-card-query";
import * as subpath from "@pinpop/shared/saved-place-card-library-list-client";
import {
  SAVED_PLACE_LIBRARY_COPY,
  classifySavedPlaceLibraryCategory,
  completeSavedPlaceLibraryListFailure,
  completeSavedPlaceLibraryListSuccess,
  completeSavedPlaceLibrarySessionConfirmation,
  completeSavedPlaceLibraryTransportRetirement,
  createSavedPlaceLibraryCacheKey,
  createSavedPlaceLibraryList,
  fallbackSavedPlaceLibraryThumbnail,
  loadNextSavedPlaceLibraryPageFallback,
  observeSavedPlaceLibrarySentinel,
  openSavedPlaceLibraryCard,
  projectSavedPlaceLibraryAuthAction,
  projectSavedPlaceLibraryCard,
  purgeSavedPlaceLibraryPrincipal,
  SAVED_PLACE_LIBRARY_LIST_ENDPOINT,
  SAVED_PLACE_LIBRARY_LIST_METHOD,
  SAVED_PLACE_LIBRARY_PROBLEM_BODY_CAP_BYTES,
  SAVED_PLACE_LIBRARY_QUERY_DEFAULTS,
  SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS,
  SAVED_PLACE_LIBRARY_SENTINEL_END_ZONE,
  SAVED_PLACE_LIBRARY_SUCCESS_BODY_CAP_BYTES,
  refreshSavedPlaceLibraryList,
  replaySavedPlaceLibraryListAfterAuth,
  retrySavedPlaceLibraryAppend,
  retrySavedPlaceLibraryInitial,
  reuseSavedPlaceLibraryList,
  setSavedPlaceLibrarySentinelAdapter,
  type SavedPlaceLibraryListState,
} from "./index";

const card = (
  cardId: string,
  category: Partial<SavedPlaceCardListItem["category"]> = {},
  thumbnail: SavedPlaceCardListItem["thumbnail"] = null,
): SavedPlaceCardListItem => ({
  cardId,
  displayName: `place-${cardId}`,
  region: { status: "AVAILABLE", code: "SEOUL", label: "서울", reason: null },
  address: { displayLabel: null, road: null, lot: null },
  category: {
    displayLabel: null,
    name: null,
    groupCode: null,
    groupName: null,
    ...category,
  },
  lastSavedAt: "2026-08-29T00:00:00.000000Z",
  thumbnail,
});

const page = (
  items: readonly SavedPlaceCardListItem[],
  nextCursor: string | null,
): SavedPlaceCardListResponse => ({
  schemaVersion: SAVED_PLACE_CARD_LIST_SCHEMA_VERSION,
  items,
  page: { limit: 20, nextCursor },
});

const complete = (
  state: SavedPlaceLibraryListState,
  response: SavedPlaceCardListResponse,
) => {
  if (state.activeRequest === null)
    throw new Error("fixture needs an active request");
  return completeSavedPlaceLibraryListSuccess(state, {
    fence: state.activeRequest.fence,
    response,
  });
};

const loaded = (nextCursor: string | null = "cursor-1") => {
  const started = createSavedPlaceLibraryList(7);
  return complete(started.state, page([card("card-1")], nextCursor)).state;
};

const queryProblem = (
  code: SavedPlaceCardQueryProblemCode,
): SavedPlaceCardQueryProblem => ({
  type: SAVED_PLACE_CARD_QUERY_PROBLEM_TYPE,
  title: SAVED_PLACE_CARD_QUERY_PROBLEM_TITLE,
  status: SAVED_PLACE_CARD_QUERY_PROBLEM_STATUS[code],
  code,
  retryable: SAVED_PLACE_CARD_QUERY_PROBLEM_RETRYABLE[code],
});

describe("saved place library presentation", () => {
  it("uses the closed CE7/FD6 precedence and exact null-code fallbacks", () => {
    const classify = (input: Partial<SavedPlaceCardListItem["category"]>) =>
      classifySavedPlaceLibraryCategory(card("x", input).category);

    expect(classify({ groupCode: "CE7", groupName: "음식점" })).toBe("cafe");
    expect(classify({ groupCode: "FD6", groupName: "카페" })).toBe("food");
    expect(
      classify({ groupCode: "ZZ9", groupName: "카페", name: "카페" }),
    ).toBe("neutral");
    expect(classify({ groupCode: null, groupName: "카페" })).toBe("cafe");
    expect(classify({ groupCode: null, groupName: "술집" })).toBe("food");
    expect(classify({ groupCode: null, groupName: "주점" })).toBe("food");
    expect(
      classify({ groupCode: null, groupName: null, name: "음식점 > 이자카야" }),
    ).toBe("food");
    expect(
      classify({ groupCode: null, groupName: null, name: "음식점 > 카페" }),
    ).toBe("cafe");
    expect(
      classify({ groupCode: null, groupName: " 카페 ", name: "카페" }),
    ).toBe("neutral");
    expect(
      classify({ groupCode: null, groupName: null, name: "대형카페" }),
    ).toBe("neutral");
    expect(
      classify({ groupCode: null, groupName: null, name: "음식점>술집" }),
    ).toBe("neutral");
  });

  it("projects UI-safe copy, source-opaque media, fallback, and one detail intent", () => {
    const remote = projectSavedPlaceLibraryCard(
      card(
        "private-card",
        { groupCode: "FD6", displayLabel: "일식" },
        { kind: "SOURCE_PREVIEW", url: "https://cdn.example.test/image.jpg" },
      ),
    );
    expect(remote).toEqual({
      cardId: "private-card",
      title: "place-private-card",
      address: "주소 정보 없음",
      category: {
        variant: "food",
        label: "맛집",
        cardBackgroundToken: "categoryFoodSoft",
        badgeBackgroundToken: "categoryFoodFill",
        badgeBorderToken: "transparent",
        badgeInkToken: "categoryFoodInk",
      },
      thumbnail: {
        kind: "remote",
        url: "https://cdn.example.test/image.jpg",
        decorative: true,
      },
    });
    expect(projectSavedPlaceLibraryCard(card("fallback")).thumbnail).toEqual(
      fallbackSavedPlaceLibraryThumbnail(),
    );
    expect(openSavedPlaceLibraryCard("private-card")).toEqual({
      type: "open-card-detail",
      cardId: "private-card",
    });
    expect(Object.keys(openSavedPlaceLibraryCard("private-card"))).toEqual([
      "type",
      "cardId",
    ]);
  });

  it("keeps every R16 copy literal closed", () => {
    expect(SAVED_PLACE_LIBRARY_COPY.initial.loading.body).toBe(
      "저장한 장소를 불러오는 중이에요.",
    );
    expect(SAVED_PLACE_LIBRARY_COPY.initial.empty).toEqual({
      title: "저장한 장소가 없어요",
      body: "마음에 드는 장소를 저장하면 여기에 모여요.",
      actionLabel: null,
    });
    expect(SAVED_PLACE_LIBRARY_COPY.initial.confirmation.actionLabel).toBe(
      "세션 확인",
    );
    expect(SAVED_PLACE_LIBRARY_COPY.initial.login.actionLabel).toBe("로그인");
    expect(SAVED_PLACE_LIBRARY_COPY.initial.policy.actionLabel).toBe(
      "약관 확인",
    );
    expect(SAVED_PLACE_LIBRARY_COPY.initial.terminal.body).toBe(
      "잠시 후 다시 이용해 주세요.",
    );
    expect(SAVED_PLACE_LIBRARY_COPY.append.loading.body).toBe(
      "장소를 더 불러오는 중이에요.",
    );
    expect(SAVED_PLACE_LIBRARY_COPY.append.refreshRequired.actionLabel).toBe(
      "목록 새로고침",
    );
    expect(SAVED_PLACE_LIBRARY_COPY.append.fallback.actionLabel).toBe(
      "다음 장소 불러오기",
    );
    expect(SAVED_PLACE_LIBRARY_COPY.append.end.body).toBe(
      "저장한 장소를 모두 불러왔어요.",
    );
  });
});

describe("saved place library traversal", () => {
  it("starts exact once with an empty initial query and reuses same-principal memory", () => {
    const started = createSavedPlaceLibraryList(7);
    expect(started.dispatch).toEqual({
      kind: "initial",
      cause: "initial-mount",
      fence: {
        principalEpoch: 7,
        traversalRevision: 1,
        cursor: null,
        attempt: 1,
      },
      query: {},
    });
    expect(Object.keys(started.dispatch?.query ?? { bad: true })).toEqual([]);
    const reused = reuseSavedPlaceLibraryList(started.state, 7);
    expect(reused.dispatch).toBeNull();
    expect(reused.transportRuntime).toBeNull();

    const changed = reuseSavedPlaceLibraryList(started.state, 8);
    expect(changed.dispatch?.fence.principalEpoch).toBe(8);
    expect(changed.transportRuntime).toEqual({
      type: "abort-request",
      fence: started.state.activeRequest!.fence,
    });

    const timedOut = completeSavedPlaceLibraryListFailure(
      started.state,
      started.state.activeRequest!.fence,
      { kind: "transport", reason: "timeout" },
    );
    const purged = purgeSavedPlaceLibraryPrincipal(timedOut.state, 9);
    expect(purged.dispatch).toBeNull();
    expect(purged.transportRuntime).toEqual(timedOut.transportRuntime);
    expect(purged.state.pendingTransportRetirement).toBeNull();
    expect(purged.state.initial.phase).toBe("auth-required");
    expect(() => createSavedPlaceLibraryList(-1)).toThrow();
  });

  it("treats the first inside sample as one entry and requires exit/re-entry", () => {
    let state = loaded("cursor-1");
    const first = observeSavedPlaceLibrarySentinel(state, true);
    expect(first.dispatch?.query).toEqual({ cursor: "cursor-1" });
    expect(
      observeSavedPlaceLibrarySentinel(first.state, true).dispatch,
    ).toBeNull();

    const appended = complete(first.state, page([card("card-2")], "cursor-2"));
    state = appended.state;
    expect(state.sentinel.armed).toBe(false);
    expect(observeSavedPlaceLibrarySentinel(state, true).dispatch).toBeNull();
    state = observeSavedPlaceLibrarySentinel(state, false).state;
    expect(state.sentinel.armed).toBe(true);
    const second = observeSavedPlaceLibrarySentinel(state, true);
    expect(second.dispatch?.query).toEqual({ cursor: "cursor-2" });
    expect(second.state.activeRequest?.fence.cursor).toBe("cursor-2");
  });

  it("rearms only when an in-flight append exits and stays outside", () => {
    const appending = observeSavedPlaceLibrarySentinel(loaded(), true);
    const outside = observeSavedPlaceLibrarySentinel(appending.state, false);
    expect(outside.state.sentinel.exitedDuringFlight).toBe(true);
    const done = complete(outside.state, page([card("card-2")], "cursor-2"));
    expect(done.state.sentinel.armed).toBe(true);

    const appendingAgain = observeSavedPlaceLibrarySentinel(done.state, true);
    const left = observeSavedPlaceLibrarySentinel(appendingAgain.state, false);
    const reentered = observeSavedPlaceLibrarySentinel(left.state, true);
    const completedInside = complete(
      reentered.state,
      page([card("card-3")], "cursor-3"),
    );
    expect(completedInside.state.sentinel.armed).toBe(false);
  });

  it("provides manual append only when the observer adapter is unavailable", () => {
    let state = loaded();
    expect(state.append.action).toBeNull();
    state = setSavedPlaceLibrarySentinelAdapter(state, false).state;
    expect(state.append.action).toEqual({ type: "load-next-page" });
    expect(state.append.copy.actionLabel).toBe("다음 장소 불러오기");
    expect(loadNextSavedPlaceLibraryPageFallback(state).dispatch?.cause).toBe(
      "adapter-fallback",
    );
    expect(loadNextSavedPlaceLibraryPageFallback(loaded()).dispatch).toBeNull();

    const started = createSavedPlaceLibraryList(7);
    const empty = complete(started.state, page([], "cursor-after-empty"));
    const unavailableEmpty = setSavedPlaceLibrarySentinelAdapter(
      empty.state,
      false,
    );
    expect(unavailableEmpty.state.initial.phase).toBe("empty");
    expect(unavailableEmpty.state.append.action).toBeNull();
    expect(
      loadNextSavedPlaceLibraryPageFallback({
        ...unavailableEmpty.state,
        append: {
          ...unavailableEmpty.state.append,
          action: { type: "load-next-page" },
        },
      }).dispatch,
    ).toBeNull();

    const appendedInside = complete(
      observeSavedPlaceLibrarySentinel(loaded(), true).state,
      page([card("card-2")], "cursor-2"),
    );
    expect(appendedInside.state.sentinel.armed).toBe(false);
    const unavailableInside = setSavedPlaceLibrarySentinelAdapter(
      appendedInside.state,
      false,
    );
    expect(unavailableInside.state.append.action).toBeNull();
    expect(
      loadNextSavedPlaceLibraryPageFallback({
        ...unavailableInside.state,
        append: {
          ...unavailableInside.state.append,
          action: { type: "load-next-page" },
        },
      }).dispatch,
    ).toBeNull();

    const exited = observeSavedPlaceLibrarySentinel(
      appendedInside.state,
      false,
    );
    const unavailableOutside = setSavedPlaceLibrarySentinelAdapter(
      exited.state,
      false,
    );
    expect(unavailableOutside.state.append.action).toEqual({
      type: "load-next-page",
    });
  });

  it("treats each unavailable-adapter fallback click as one explicit entry", () => {
    const started = createSavedPlaceLibraryList(7);
    const unavailable = setSavedPlaceLibrarySentinelAdapter(
      started.state,
      false,
    );
    const firstPage = complete(
      unavailable.state,
      page([card("card-1")], "cursor-1"),
    );
    expect(firstPage.state.append.action).toEqual({
      type: "load-next-page",
    });

    const firstFallback = loadNextSavedPlaceLibraryPageFallback(
      firstPage.state,
    );
    expect(firstFallback.dispatch?.query).toEqual({ cursor: "cursor-1" });
    const secondPage = complete(
      firstFallback.state,
      page([card("card-2")], "cursor-2"),
    );
    expect(secondPage.state.sentinel).toMatchObject({
      inside: null,
      armed: true,
    });
    expect(secondPage.state.append.action).toEqual({
      type: "load-next-page",
    });

    const secondFallback = loadNextSavedPlaceLibraryPageFallback(
      secondPage.state,
    );
    expect(secondFallback.dispatch?.query).toEqual({ cursor: "cursor-2" });
    const finalPage = complete(
      secondFallback.state,
      page([card("card-3")], null),
    );
    expect(finalPage.state.items.map((item) => item.cardId)).toEqual([
      "card-1",
      "card-2",
      "card-3",
    ]);
    expect(finalPage.state.append.phase).toBe("end");
    expect(finalPage.state.append.action).toBeNull();
  });

  it("preserves a fallback entry across timeout retirement and explicit retry", () => {
    const started = createSavedPlaceLibraryList(7);
    const unavailable = setSavedPlaceLibrarySentinelAdapter(
      started.state,
      false,
    );
    const firstPage = complete(
      unavailable.state,
      page([card("card-1")], "cursor-1"),
    );
    const fallback = loadNextSavedPlaceLibraryPageFallback(firstPage.state);
    const fallbackFence = fallback.state.activeRequest!.fence;
    const failed = completeSavedPlaceLibraryListFailure(
      fallback.state,
      fallbackFence,
      { kind: "transport", reason: "timeout" },
    );
    expect(failed.state.appendRetryOrigin).toBe("adapter-fallback");
    expect(retrySavedPlaceLibraryAppend(failed.state, 100).dispatch).toBeNull();

    const retired = completeSavedPlaceLibraryTransportRetirement(
      failed.state,
      fallbackFence,
    );
    const retry = retrySavedPlaceLibraryAppend(retired.state, 100);
    expect(retry.dispatch?.cause).toBe("append-retry");
    const recovered = complete(
      retry.state,
      page([card("card-2")], "cursor-2"),
    );
    expect(recovered.state.appendRetryOrigin).toBeNull();
    expect(recovered.state.sentinel).toMatchObject({
      inside: null,
      armed: true,
    });
    expect(recovered.state.append.action).toEqual({
      type: "load-next-page",
    });
    expect(
      loadNextSavedPlaceLibraryPageFallback(recovered.state).dispatch?.query,
    ).toEqual({ cursor: "cursor-2" });
  });

  it("rearms an eligible initial-inside sample when the observer adapter recovers", () => {
    const appending = observeSavedPlaceLibrarySentinel(loaded(), true);
    const unavailable = setSavedPlaceLibrarySentinelAdapter(
      appending.state,
      false,
    );
    const completed = complete(
      unavailable.state,
      page([card("card-2")], "cursor-2"),
    );
    expect(completed.state.append.action).toBeNull();

    const recovered = setSavedPlaceLibrarySentinelAdapter(
      completed.state,
      true,
    );
    expect(recovered.state.sentinel).toMatchObject({
      adapter: "available",
      inside: null,
      armed: true,
    });
    expect(recovered.state.append.action).toBeNull();
    expect(
      observeSavedPlaceLibrarySentinel(recovered.state, true).dispatch?.query,
    ).toEqual({ cursor: "cursor-2" });

    const secondAppend = observeSavedPlaceLibrarySentinel(loaded(), true);
    const secondUnavailable = setSavedPlaceLibrarySentinelAdapter(
      secondAppend.state,
      false,
    );
    const recoveredInFlight = setSavedPlaceLibrarySentinelAdapter(
      secondUnavailable.state,
      true,
    );
    expect(recoveredInFlight.state.sentinel).toMatchObject({
      adapter: "available",
      inside: null,
      armed: false,
      rearmOnCompletion: true,
    });
    const recoveredCompletion = complete(
      recoveredInFlight.state,
      page([card("card-2")], "cursor-2"),
    );
    expect(recoveredCompletion.state.sentinel).toMatchObject({
      inside: null,
      armed: true,
      rearmOnCompletion: false,
    });
    expect(
      observeSavedPlaceLibrarySentinel(
        recoveredCompletion.state,
        true,
      ).dispatch?.query,
    ).toEqual({ cursor: "cursor-2" });
  });

  it("preserves order, rejects duplicates/same cursors, and discards stale completions", () => {
    const appending = observeSavedPlaceLibrarySentinel(loaded(), true);
    const staleFence = {
      ...appending.state.activeRequest!.fence,
      principalEpoch: 99,
    };
    expect(
      completeSavedPlaceLibraryListSuccess(appending.state, {
        fence: staleFence,
        response: page([card("stale")], null),
      }).state,
    ).toBe(appending.state);

    const duplicate = complete(
      appending.state,
      page([card("card-1")], "cursor-2"),
    );
    expect(duplicate.state.items.map((item) => item.cardId)).toEqual([
      "card-1",
    ]);
    expect(duplicate.state.append.phase).toBe("refresh-required");

    const sameCursor = complete(
      observeSavedPlaceLibrarySentinel(loaded(), true).state,
      page([card("card-2")], "cursor-1"),
    );
    expect(sameCursor.state.append.phase).toBe("refresh-required");

    const initial = createSavedPlaceLibraryList(7);
    const initialDuplicate = complete(
      initial.state,
      page([card("same"), card("same")], null),
    );
    expect(initialDuplicate.state.items).toEqual([]);
    expect(initialDuplicate.state.initial.phase).toBe("terminal-failed");
  });

  it("rejects a superseded attempt that completes after an explicit retry", () => {
    const started = createSavedPlaceLibraryList(7);
    const firstFence = started.state.activeRequest!.fence;
    const failed = completeSavedPlaceLibraryListFailure(
      started.state,
      firstFence,
      { kind: "transport", reason: "timeout" },
    );
    expect(failed.transportRuntime).toEqual({
      type: "abort-request",
      fence: firstFence,
    });
    expect(retrySavedPlaceLibraryInitial(failed.state, 100).dispatch).toBeNull();
    const retired = completeSavedPlaceLibraryTransportRetirement(
      failed.state,
      firstFence,
    );
    const retry = retrySavedPlaceLibraryInitial(retired.state, 100);
    expect(retry.dispatch?.fence.attempt).toBe(firstFence.attempt + 1);

    const late = completeSavedPlaceLibraryListSuccess(retry.state, {
      fence: firstFence,
      response: page([card("late")], null),
    });
    expect(late.state).toBe(retry.state);
    expect(late.state.activeRequest).toBe(retry.dispatch);

    const current = completeSavedPlaceLibraryListSuccess(retry.state, {
      fence: retry.dispatch!.fence,
      response: page([card("current")], null),
    });
    expect(current.state.items.map((item) => item.cardId)).toEqual([
      "current",
    ]);
  });

  it("keeps items across append retry/terminal and refresh retry, with explicit-only actions", () => {
    const appending = observeSavedPlaceLibrarySentinel(loaded(), true);
    const retryable = completeSavedPlaceLibraryListFailure(
      appending.state,
      appending.state.activeRequest!.fence,
      { kind: "transport", reason: "timeout" },
    );
    expect(retryable.state.items).toHaveLength(1);
    expect(retryable.state.append.action).toEqual({ type: "retry-append" });
    expect(retrySavedPlaceLibraryAppend(retryable.state, 100).dispatch).toBeNull();
    const retired = completeSavedPlaceLibraryTransportRetirement(
      retryable.state,
      appending.state.activeRequest!.fence,
    );
    const retry = retrySavedPlaceLibraryAppend(retired.state, 100);
    expect(retry.dispatch?.cause).toBe("append-retry");
    const retrySuccess = complete(retry.state, page([card("card-2")], null));
    expect(retrySuccess.state.focusTarget).toEqual({
      type: "first-appended-card",
      cardId: "card-2",
    });

    const terminalStart = observeSavedPlaceLibrarySentinel(loaded(), true);
    const terminal = completeSavedPlaceLibraryListFailure(
      terminalStart.state,
      terminalStart.state.activeRequest!.fence,
      { kind: "transport", reason: "wrong-media-type" },
    );
    expect(terminal.state.items).toHaveLength(1);
    expect(terminal.state.append.phase).toBe("terminal-failed");

    const duplicate = complete(
      observeSavedPlaceLibrarySentinel(loaded(), true).state,
      page([card("card-1")], "cursor-2"),
    );
    const refreshing = refreshSavedPlaceLibraryList(duplicate.state, 100);
    expect(refreshing.dispatch?.query).toEqual({});
    const failedRefresh = completeSavedPlaceLibraryListFailure(
      refreshing.state,
      refreshing.state.activeRequest!.fence,
      { kind: "transport", reason: "network" },
    );
    expect(failedRefresh.state.items).toHaveLength(1);
    expect(failedRefresh.state.append.action).toEqual({ type: "refresh-list" });
  });

  it("makes initial retry explicit and maps cursor-invalid to refresh", () => {
    const started = createSavedPlaceLibraryList(7);
    const failed = completeSavedPlaceLibraryListFailure(
      started.state,
      started.state.activeRequest!.fence,
      { kind: "transport", reason: "network" },
    );
    expect(failed.state.initial.action).toEqual({ type: "retry-initial" });
    expect(
      retrySavedPlaceLibraryInitial(failed.state, 100).dispatch?.cause,
    ).toBe("initial-retry");

    const appending = observeSavedPlaceLibrarySentinel(loaded(), true);
    const invalid = completeSavedPlaceLibraryListFailure(
      appending.state,
      appending.state.activeRequest!.fence,
      {
        kind: "query-problem",
        problem: queryProblem("PLACE_CARD_CURSOR_INVALID"),
      },
    );
    expect(invalid.state.append.action).toEqual({ type: "refresh-list" });
  });
});

describe("saved place library auth projection", () => {
  const fakeAction = (
    next: AuthNextStep,
    channel: AuthChannel,
  ): AuthClientAction => ({
    code: "AUTH_INTERNAL_RETRYABLE",
    channel,
    retryable: true,
    cleanup: "none",
    next,
    consentReload: null,
  });

  it("consumes every current Auth code/channel into the closed list outcomes", () => {
    const observed = new Set<string>();
    for (const code of AUTH_PROBLEM_CODES) {
      for (const channel of ["web", "native"] as const) {
        const action = projectAuthProblemAction(code, channel);
        const result = projectSavedPlaceLibraryAuthAction(action, {
          channel,
          alreadyRanAutomaticAuth: false,
          retryNotBeforeEpochMs: 42,
        });
        observed.add(result.result);
        expect([
          "auto-auth-once",
          "retryable",
          "auth-required",
          "terminal",
        ]).toContain(result.result);
      }
    }
    expect(observed).toEqual(
      new Set(["auto-auth-once", "retryable", "auth-required", "terminal"]),
    );
  });

  it("closes automatic, confirmation, backoff, policy, login, none, and impossible steps", () => {
    expect(
      projectSavedPlaceLibraryAuthAction(
        projectAuthProblemAction("AUTH_ACCESS_EXPIRED", "web"),
        {
          channel: "web",
          alreadyRanAutomaticAuth: false,
        },
      ),
    ).toMatchObject({
      result: "auto-auth-once",
      operation: "refresh",
      maxAttempts: 1,
    });
    expect(
      projectSavedPlaceLibraryAuthAction(
        projectAuthProblemAction("AUTH_REFRESH_IN_PROGRESS", "web"),
        {
          channel: "web",
          alreadyRanAutomaticAuth: true,
        },
      ),
    ).toMatchObject({ result: "auth-required", action: "login" });
    expect(
      projectSavedPlaceLibraryAuthAction(
        projectAuthProblemAction(
          "AUTH_SESSION_CONFIRMATION_REQUIRED",
          "native",
        ),
        {
          channel: "native",
          alreadyRanAutomaticAuth: false,
        },
      ),
    ).toMatchObject({ result: "retryable", action: "confirm-session" });
    expect(
      projectSavedPlaceLibraryAuthAction(fakeAction("confirm-session", "web"), {
        channel: "web",
        alreadyRanAutomaticAuth: false,
      }).result,
    ).toBe("terminal");
    expect(
      projectSavedPlaceLibraryAuthAction(
        projectAuthProblemAction("AUTH_RATE_LIMITED", "web"),
        {
          channel: "web",
          alreadyRanAutomaticAuth: false,
          retryNotBeforeEpochMs: 42,
        },
      ),
    ).toMatchObject({
      result: "retryable",
      action: "retry",
      retryNotBeforeEpochMs: 42,
    });
    expect(
      projectSavedPlaceLibraryAuthAction(
        projectAuthProblemAction("AUTH_POLICY_ACCEPTANCE_REQUIRED", "web"),
        {
          channel: "web",
          alreadyRanAutomaticAuth: false,
        },
      ),
    ).toMatchObject({ result: "auth-required", action: "show-policy-consent" });
    expect(
      projectSavedPlaceLibraryAuthAction(
        projectAuthProblemAction("AUTH_LOGIN_STATE_INVALID", "web"),
        {
          channel: "web",
          alreadyRanAutomaticAuth: false,
        },
      ),
    ).toMatchObject({ result: "auth-required", action: "login" });
    for (const action of [
      projectAuthProblemAction("AUTH_REQUEST_INVALID", "web"),
      projectAuthProblemAction("AUTH_SIGNUP_POLICY_REQUIRED", "web"),
      projectAuthProblemAction("AUTH_POLICY_VERSION_STALE", "web"),
      projectAuthProblemAction("AUTH_CSRF_INVALID", "web"),
      fakeAction("replay-signup-completion", "web"),
      fakeAction("prepare-anonymous-csrf-once", "web"),
    ] as const) {
      expect(
        projectSavedPlaceLibraryAuthAction(action, {
          channel: "web",
          alreadyRanAutomaticAuth: false,
        }).result,
      ).toBe("terminal");
    }
    expect(
      projectSavedPlaceLibraryAuthAction(
        projectAuthProblemAction("AUTH_DISABLED", "web"),
        {
          channel: "native",
          alreadyRanAutomaticAuth: false,
        },
      ).result,
    ).toBe("terminal");
  });

  it("never lets an explicit backoff retry run before server not-before", () => {
    const started = createSavedPlaceLibraryList(7);
    const projection = projectSavedPlaceLibraryAuthAction(
      projectAuthProblemAction("AUTH_RATE_LIMITED", "web"),
      {
        channel: "web",
        alreadyRanAutomaticAuth: false,
        retryNotBeforeEpochMs: 500,
      },
    );
    const failed = completeSavedPlaceLibraryListFailure(
      started.state,
      started.state.activeRequest!.fence,
      { kind: "auth", projection },
    );
    expect(
      retrySavedPlaceLibraryInitial(failed.state, 499).dispatch,
    ).toBeNull();
    expect(
      retrySavedPlaceLibraryInitial(failed.state, Number.NaN).dispatch,
    ).toBeNull();
    expect(
      retrySavedPlaceLibraryInitial(failed.state, 500).dispatch?.cause,
    ).toBe("initial-retry");

    for (const invalid of [undefined, null, Number.NaN, -1] as const) {
      expect(
        projectSavedPlaceLibraryAuthAction(
          projectAuthProblemAction("AUTH_RATE_LIMITED", "web"),
          {
            channel: "web",
            alreadyRanAutomaticAuth: false,
            retryNotBeforeEpochMs: invalid,
          },
        ).result,
      ).toBe("terminal");
    }
  });

  it("fails closed when any canonical auth action field is malformed", () => {
    const canonical = projectAuthProblemAction("AUTH_ACCESS_EXPIRED", "web");
    const malformed = [
      { ...canonical, code: "AUTH_NOT_REAL" },
      { ...canonical, retryable: false },
      { ...canonical, cleanup: "web-all-five-cookies" },
      { ...canonical, next: "reload-session-once" },
      { ...canonical, consentReload: "public-bootstrap" },
    ] as const;
    for (const action of malformed) {
      expect(
        projectSavedPlaceLibraryAuthAction(
          action as unknown as AuthClientAction,
          { channel: "web", alreadyRanAutomaticAuth: false },
        ),
      ).toEqual({ result: "terminal", cleanup: "none" });
    }
  });

  it("emits one exact replay after automatic auth and no replay on failure/staleness", () => {
    const started = createSavedPlaceLibraryList(7);
    const projection = projectSavedPlaceLibraryAuthAction(
      projectAuthProblemAction("AUTH_ACCESS_EXPIRED", "web"),
      { channel: "web", alreadyRanAutomaticAuth: false },
    );
    expect(projection.result).toBe("auto-auth-once");
    const failed = completeSavedPlaceLibraryListFailure(
      started.state,
      started.state.activeRequest!.fence,
      { kind: "auth", projection },
    );
    expect(failed.authRuntime?.replay.query).toEqual({});
    const replayed = replaySavedPlaceLibraryListAfterAuth(
      failed.state,
      failed.authRuntime!,
      true,
    );
    expect(replayed.dispatch).toMatchObject({
      kind: failed.authRuntime?.replay.kind,
      cause: failed.authRuntime?.replay.cause,
      query: failed.authRuntime?.replay.query,
    });
    expect(replayed.dispatch!.fence.attempt).toBe(
      failed.authRuntime!.replay.fence.attempt + 1,
    );

    const authFailed = replaySavedPlaceLibraryListAfterAuth(
      failed.state,
      failed.authRuntime!,
      false,
    );
    expect(authFailed.dispatch).toBeNull();
    expect(authFailed.state.initial.phase).toBe("auth-required");
    const lateSuccess = replaySavedPlaceLibraryListAfterAuth(
      authFailed.state,
      failed.authRuntime!,
      true,
    );
    expect(lateSuccess.dispatch).toBeNull();
    expect(lateSuccess.state).toBe(authFailed.state);
  });

  it("changes Native confirmation to explicit retry without automatic query", () => {
    const started = createSavedPlaceLibraryList(7);
    const projection = projectSavedPlaceLibraryAuthAction(
      projectAuthProblemAction("AUTH_SESSION_CONFIRMATION_REQUIRED", "native"),
      { channel: "native", alreadyRanAutomaticAuth: false },
    );
    const failed = completeSavedPlaceLibraryListFailure(
      started.state,
      started.state.activeRequest!.fence,
      { kind: "auth", projection },
    );
    expect(failed.dispatch).toBeNull();
    expect(failed.state.initial.action).toEqual({ type: "confirm-session" });
    const confirmed = completeSavedPlaceLibrarySessionConfirmation(
      failed.state,
    );
    expect(confirmed.dispatch).toBeNull();
    expect(confirmed.state.initial.action).toEqual({ type: "retry-initial" });
    expect(confirmed.state.initial.copy.actionLabel).toBe("다시 시도");
  });

  it("preserves Native confirmation across initial, append, and refresh requests", () => {
    const projection = projectSavedPlaceLibraryAuthAction(
      projectAuthProblemAction("AUTH_SESSION_CONFIRMATION_REQUIRED", "native"),
      { channel: "native", alreadyRanAutomaticAuth: false },
    );

    const appending = observeSavedPlaceLibrarySentinel(loaded(), true);
    const appendFailed = completeSavedPlaceLibraryListFailure(
      appending.state,
      appending.state.activeRequest!.fence,
      { kind: "auth", projection },
    );
    expect(appendFailed.state.append.action).toEqual({
      type: "confirm-session",
    });
    const appendConfirmed = completeSavedPlaceLibrarySessionConfirmation(
      appendFailed.state,
    );
    expect(appendConfirmed.state.append.action).toEqual({
      type: "retry-append",
    });

    const duplicate = complete(
      observeSavedPlaceLibrarySentinel(loaded(), true).state,
      page([card("card-1")], "cursor-2"),
    );
    const refreshing = refreshSavedPlaceLibraryList(duplicate.state, 100);
    const refreshFailed = completeSavedPlaceLibraryListFailure(
      refreshing.state,
      refreshing.state.activeRequest!.fence,
      { kind: "auth", projection },
    );
    expect(refreshFailed.state.append.phase).toBe("refresh-required");
    expect(refreshFailed.state.append.action).toEqual({
      type: "confirm-session",
    });
    expect(refreshFailed.state.append.copy.actionLabel).toBe("세션 확인");
    expect(
      refreshSavedPlaceLibraryList(refreshFailed.state, 100).dispatch,
    ).toBeNull();
    const refreshConfirmed = completeSavedPlaceLibrarySessionConfirmation(
      refreshFailed.state,
    );
    expect(refreshConfirmed.state.append.phase).toBe("refresh-required");
    expect(refreshConfirmed.state.append.action).toEqual({
      type: "refresh-list",
    });
    expect(refreshConfirmed.state.append.copy.actionLabel).toBe("다시 시도");
    expect(
      refreshSavedPlaceLibraryList(refreshConfirmed.state, 100).dispatch?.kind,
    ).toBe("refresh");
  });
});

describe("saved place library package and privacy boundary", () => {
  it("fixes the bounded no-store request and process-memory cache policy", () => {
    expect(SAVED_PLACE_LIBRARY_LIST_ENDPOINT).toBe("/api/v1/saved-place-cards");
    expect(SAVED_PLACE_LIBRARY_LIST_METHOD).toBe("GET");
    expect(SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS).toBe(8_000);
    expect(SAVED_PLACE_LIBRARY_SUCCESS_BODY_CAP_BYTES).toBe(256 * 1024);
    expect(SAVED_PLACE_LIBRARY_PROBLEM_BODY_CAP_BYTES).toBe(8 * 1024);
    expect(SAVED_PLACE_LIBRARY_SENTINEL_END_ZONE).toBe(240);
    expect(SAVED_PLACE_LIBRARY_QUERY_DEFAULTS).toEqual({
      retry: false,
      refetchOnWindowFocus: false,
      refetchOnReconnect: false,
      refetchOnMount: false,
      refetchInterval: false,
      cache: "process-memory-only",
      requestCache: "no-store",
    });
    expect(createSavedPlaceLibraryCacheKey(7)).toEqual([
      "saved-place-card-library-list",
      7,
    ]);
    expect(createSavedPlaceLibraryCacheKey(7)).toHaveLength(2);
    expect(JSON.stringify(createSavedPlaceLibraryCacheKey(7))).not.toMatch(
      /cursor|thumbnail|https:/,
    );
  });

  it("publishes the additive root namespace and exact subpath", () => {
    expect(
      shared.placeCardLibraryListClientContract.createSavedPlaceLibraryList,
    ).toBe(createSavedPlaceLibraryList);
    expect(subpath.openSavedPlaceLibraryCard).toBe(openSavedPlaceLibraryCard);
  });

  it("contains no React, transport, storage, platform, detail API, or external opener dependency", () => {
    const directory = new URL("./", import.meta.url);
    const modules = readdirSync(directory)
      .filter((name) => name.endsWith(".ts") && !name.endsWith(".test.ts"))
      .map((name) => [name, readFileSync(new URL(name, directory), { encoding: "utf8" })] as const);
    const source = modules.map(([, contents]) => contents).join("\n");
    const legacyModules = modules.filter(([name]) => name !== "neutral.ts");
    expect(source).not.toMatch(/from ["'](?:react|react-native|next)/);
    expect(source).not.toMatch(
      /\b(?:fetch|localStorage|sessionStorage|AsyncStorage|Linking|openURL)\b/,
    );
    expect(source).not.toMatch(/saved-place-card-client/);
    expect(source).not.toMatch(
      /representativeSource|clickUrl|externalUrl/i,
    );
    expect(legacyModules.map(([, contents]) => contents).join("\n")).not.toMatch(/instagram|tiktok|primarySource/i);
    expect(source).not.toMatch(/console\.|analytics|metric|notification/i);
  });

  it("keeps the Figma category variables additive and exact", () => {
    const tokens = readFileSync(
      new URL("../../../design-system/src/tokens.ts", import.meta.url),
      { encoding: "utf8" },
    );
    const css = readFileSync(
      new URL("../../../design-system/src/web.css", import.meta.url),
      { encoding: "utf8" },
    );
    expect(tokens).toContain('categoryCafeSoft: "#F3E9E0"');
    expect(tokens).toContain('categoryFoodSoft: "#FFE9E9"');
    expect(tokens).toContain('categoryCafeFill: "#DCC0A6"');
    expect(tokens).toContain('categoryFoodFill: "#F8B4B4"');
    expect(tokens).toContain('categoryCafeInk: "#6E2020"');
    expect(tokens).toContain('categoryFoodInk: "#6E2020"');
    expect(css).toContain("--pp-category-cafe-soft: #F3E9E0");
    expect(css).toContain("--pp-category-food-ink: #6E2020");
  });
});

// Compile-time assertion that this test keeps using the closed upstream unions.
const _authCodes: readonly AuthProblemCode[] = AUTH_PROBLEM_CODES;
void _authCodes;
