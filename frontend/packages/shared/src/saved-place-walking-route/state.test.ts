import { describe, expect, it } from "vitest";

import {
  SAVED_PLACE_WALKING_ROUTE_PROBLEM_RETRYABLE,
  SAVED_PLACE_WALKING_ROUTE_PROBLEM_STATUS,
  SAVED_PLACE_WALKING_ROUTE_PROBLEM_TITLE,
  SAVED_PLACE_WALKING_ROUTE_PROBLEM_TYPE,
  SAVED_PLACE_WALKING_ROUTE_RENDER_RECIPE,
  SAVED_PLACE_WALKING_ROUTE_SCHEMA_VERSION,
  createInitialSavedPlaceWalkingRouteState,
  reduceSavedPlaceWalkingRouteState,
  type SavedPlaceWalkingRouteProblemCode,
  type SavedPlaceWalkingRouteProblem,
  type SavedPlaceWalkingRouteResponse,
  type SavedPlaceWalkingRouteState,
} from "./index";

const SYNTHETIC_NON_USER_CARD_ID = "00000000-0000-4000-8000-000000000237";
const SYNTHETIC_NON_USER_ORIGIN = Object.freeze({
  longitude: 126.978,
  latitude: 37.5665,
});
const SYNTHETIC_NON_USER_RESPONSE: SavedPlaceWalkingRouteResponse = {
  schemaVersion: SAVED_PLACE_WALKING_ROUTE_SCHEMA_VERSION,
  route: {
    mode: "WALK",
    distanceMeters: 1_234,
    durationSeconds: 900,
    geometry: {
      type: "LineString",
      coordinates: [
        [126.978, 37.5665],
        [126.979, 37.567],
      ],
    },
    provider: "KAKAO_MAP",
    attribution: { displayText: "카카오맵 제공" },
  },
};

const start = (): SavedPlaceWalkingRouteState =>
  reduceSavedPlaceWalkingRouteState(
    createInitialSavedPlaceWalkingRouteState(),
    { type: "START", cardId: SYNTHETIC_NON_USER_CARD_ID },
  );

const requesting = (): SavedPlaceWalkingRouteState => {
  const acquiring = start();
  return reduceSavedPlaceWalkingRouteState(acquiring, {
    type: "ORIGIN_ACCEPTED",
    generation: acquiring.generation,
    origin: SYNTHETIC_NON_USER_ORIGIN,
  });
};

const problem = (
  code: SavedPlaceWalkingRouteProblemCode,
): SavedPlaceWalkingRouteProblem => ({
  type: SAVED_PLACE_WALKING_ROUTE_PROBLEM_TYPE,
  title: SAVED_PLACE_WALKING_ROUTE_PROBLEM_TITLE,
  status: SAVED_PLACE_WALKING_ROUTE_PROBLEM_STATUS[code],
  code,
  retryable: SAVED_PLACE_WALKING_ROUTE_PROBLEM_RETRYABLE[code],
});

const expectPurged = (state: SavedPlaceWalkingRouteState): void => {
  expect(state.origin).toBeNull();
  expect(state.response).toBeNull();
  expect(state.squirrelVisible).toBe(false);
  expect(state.routeVisible).toBe(false);
};

describe("saved-place walking route session reducer", () => {
  it("moves through acquiring, requesting and ready with one active generation", () => {
    const initial = createInitialSavedPlaceWalkingRouteState();
    expect(initial).toEqual({
      phase: "IDLE",
      generation: 0,
      cardId: null,
      origin: null,
      response: null,
      failure: null,
      canRetry: false,
      squirrelVisible: false,
      routeVisible: false,
    });

    const acquiring = reduceSavedPlaceWalkingRouteState(initial, {
      type: "START",
      cardId: SYNTHETIC_NON_USER_CARD_ID,
    });
    expect(acquiring).toMatchObject({
      phase: "ACQUIRING",
      generation: 1,
      cardId: SYNTHETIC_NON_USER_CARD_ID,
      squirrelVisible: false,
    });

    const inFlight = reduceSavedPlaceWalkingRouteState(acquiring, {
      type: "ORIGIN_ACCEPTED",
      generation: acquiring.generation,
      origin: SYNTHETIC_NON_USER_ORIGIN,
    });
    expect(inFlight).toMatchObject({
      phase: "REQUESTING",
      origin: SYNTHETIC_NON_USER_ORIGIN,
      squirrelVisible: true,
      routeVisible: false,
    });

    const ready = reduceSavedPlaceWalkingRouteState(inFlight, {
      type: "REQUEST_SUCCEEDED",
      generation: inFlight.generation,
      response: SYNTHETIC_NON_USER_RESPONSE,
    });
    expect(ready).toMatchObject({
      phase: "READY",
      origin: SYNTHETIC_NON_USER_ORIGIN,
      response: SYNTHETIC_NON_USER_RESPONSE,
      squirrelVisible: true,
      routeVisible: true,
    });
  });

  it("starts a new generation for a destination change and ignores late work", () => {
    const oldRequest = requesting();
    const next = reduceSavedPlaceWalkingRouteState(oldRequest, {
      type: "START",
      cardId: "00000000-0000-4000-8000-000000000238",
    });
    expect(next.generation).toBeGreaterThan(oldRequest.generation);
    expect(next.phase).toBe("ACQUIRING");
    expectPurged(next);

    const late = reduceSavedPlaceWalkingRouteState(next, {
      type: "REQUEST_SUCCEEDED",
      generation: oldRequest.generation,
      response: SYNTHETIC_NON_USER_RESPONSE,
    });
    expect(late).toBe(next);
  });

  it("maps not-enabled to non-retryable unavailable and purges the route session", () => {
    const inFlight = requesting();
    const unavailable = reduceSavedPlaceWalkingRouteState(inFlight, {
      type: "FEATURE_PROBLEM",
      generation: inFlight.generation,
      problem: problem("WALKING_ROUTE_NOT_ENABLED"),
    });
    expect(unavailable).toMatchObject({
      phase: "UNAVAILABLE",
      cardId: null,
      canRetry: false,
      failure: {
        kind: "UNAVAILABLE",
        code: "WALKING_ROUTE_NOT_ENABLED",
      },
    });
    expectPurged(unavailable);
    expect(
      reduceSavedPlaceWalkingRouteState(unavailable, { type: "RETRY" }),
    ).toBe(unavailable);
  });

  it.each([
    "WALKING_ROUTE_RATE_LIMITED",
    "WALKING_ROUTE_TEMPORARILY_UNAVAILABLE",
  ] as const)("allows only an explicit retry for %s", (code) => {
    const inFlight = requesting();
    const failed = reduceSavedPlaceWalkingRouteState(inFlight, {
      type: "FEATURE_PROBLEM",
      generation: inFlight.generation,
      problem: problem(code),
    });
    expect(failed).toMatchObject({
      phase: "PROVIDER_FAILURE",
      cardId: SYNTHETIC_NON_USER_CARD_ID,
      canRetry: true,
      failure: { kind: "PROVIDER", code },
    });
    expectPurged(failed);

    const retried = reduceSavedPlaceWalkingRouteState(failed, {
      type: "RETRY",
    });
    expect(retried).toMatchObject({
      phase: "ACQUIRING",
      cardId: SYNTHETIC_NON_USER_CARD_ID,
      origin: null,
      response: null,
      canRetry: false,
    });
    expect(retried.generation).toBeGreaterThan(failed.generation);
  });

  it.each([
    "WALKING_ROUTE_REQUEST_INVALID",
    "WALKING_ROUTE_NOT_FOUND",
    "WALKING_ROUTE_NO_PATH",
    "WALKING_ROUTE_PROVIDER_QUOTA_EXCEEDED",
    "WALKING_ROUTE_INTERNAL_ERROR",
  ] as const)("closes terminal %s without a retry", (code) => {
    const inFlight = requesting();
    const failed = reduceSavedPlaceWalkingRouteState(inFlight, {
      type: "FEATURE_PROBLEM",
      generation: inFlight.generation,
      problem: problem(code),
    });
    expect(failed).toMatchObject({
      phase: "PROVIDER_FAILURE",
      cardId: null,
      canRetry: false,
      failure: { kind: "PROVIDER", code },
    });
    expectPurged(failed);
  });

  it("purges local failures and retries only when the adapter allows it", () => {
    const acquiring = start();
    const denied = reduceSavedPlaceWalkingRouteState(acquiring, {
      type: "LOCAL_FAILED",
      generation: acquiring.generation,
      reason: "PERMISSION_DENIED",
      retryable: false,
    });
    expect(denied).toMatchObject({
      phase: "LOCAL_FAILURE",
      cardId: null,
      canRetry: false,
      failure: { kind: "LOCAL", reason: "PERMISSION_DENIED" },
    });
    expectPurged(denied);

    const inFlight = requesting();
    const timeout = reduceSavedPlaceWalkingRouteState(inFlight, {
      type: "LOCAL_FAILED",
      generation: inFlight.generation,
      reason: "REQUEST_DEADLINE",
      retryable: true,
    });
    expect(timeout).toMatchObject({
      phase: "LOCAL_FAILURE",
      cardId: SYNTHETIC_NON_USER_CARD_ID,
      canRetry: true,
    });
    expectPurged(timeout);
  });

  it("purges Auth handoff, render failure and every cleanup boundary", () => {
    const inFlight = requesting();
    const auth = reduceSavedPlaceWalkingRouteState(inFlight, {
      type: "AUTH_HANDOFF",
      generation: inFlight.generation,
    });
    expect(auth).toMatchObject({
      phase: "AUTH_HANDOFF",
      failure: { kind: "AUTH_HANDOFF" },
    });
    expectPurged(auth);

    const request = requesting();
    const ready = reduceSavedPlaceWalkingRouteState(request, {
      type: "REQUEST_SUCCEEDED",
      generation: request.generation,
      response: SYNTHETIC_NON_USER_RESPONSE,
    });
    const renderFailure = reduceSavedPlaceWalkingRouteState(ready, {
      type: "RENDER_FAILED",
      generation: ready.generation,
    });
    expect(renderFailure.phase).toBe("RENDER_FAILURE");
    expectPurged(renderFailure);

    for (const reason of [
      "destination-change",
      "clear",
      "logout",
      "principal-change",
      "unmount",
      "native-background",
      "web-hidden",
    ] as const) {
      const active = requesting();
      const cleared = reduceSavedPlaceWalkingRouteState(active, {
        type: "CLEAR",
        reason,
      });
      expect(cleared.phase).toBe("IDLE");
      expect(cleared.generation).toBeGreaterThan(active.generation);
      expectPurged(cleared);
      const late = reduceSavedPlaceWalkingRouteState(cleared, {
        type: "REQUEST_SUCCEEDED",
        generation: active.generation,
        response: SYNTHETIC_NON_USER_RESPONSE,
      });
      expect(late).toBe(cleared);
    }
  });
});

describe("saved-place walking route semantic render recipe", () => {
  it("uses one source, keeps the route below markers and preserves user camera", () => {
    expect(SAVED_PLACE_WALKING_ROUTE_RENDER_RECIPE).toEqual({
      sourceCardinality: "ONE_ACTIVE_GEOJSON_SOURCE",
      layerOrder: [
        "BASE_CARTOGRAPHY",
        "ROUTE_CASING",
        "ROUTE_MAIN",
        "SAVED_PLACE_MARKERS_AND_LABELS",
        "CURRENT_LOCATION_SQUIRREL",
      ],
      initialCamera: "FRAME_ROUTE_AND_ENDPOINTS_ONCE",
      subsequentCamera: "PRESERVE_USER_CAMERA",
      styleRecovery: "REATTACH_ACTIVE_SOURCE_AND_LAYERS",
      straightLineFallback: false,
      automaticReroute: false,
      cameraFollow: false,
    });
  });
});
