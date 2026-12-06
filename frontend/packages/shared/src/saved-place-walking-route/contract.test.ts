import { describe, expect, it } from "vitest";

import {
  SAVED_PLACE_WALKING_ROUTE_ENDPOINT,
  SAVED_PLACE_WALKING_ROUTE_PROBLEM_CODES,
  SAVED_PLACE_WALKING_ROUTE_PROBLEM_RETRYABLE,
  SAVED_PLACE_WALKING_ROUTE_PROBLEM_STATUS,
  SAVED_PLACE_WALKING_ROUTE_PROBLEM_TITLE,
  SAVED_PLACE_WALKING_ROUTE_PROBLEM_TYPE,
  SAVED_PLACE_WALKING_ROUTE_REQUEST_SCHEMA_VERSION,
  SAVED_PLACE_WALKING_ROUTE_SCHEMA_VERSION,
  SavedPlaceWalkingRouteContractViolation,
  buildSavedPlaceWalkingRouteRequest,
  buildSavedPlaceWalkingRouteTransportRequest,
  parseSavedPlaceWalkingRouteProblem,
  parseSavedPlaceWalkingRouteRequest,
  parseSavedPlaceWalkingRouteResponse,
  projectSavedPlaceWalkingRouteGeoJson,
  resolveSavedPlaceWalkingRouteContractLimits,
  serializeSavedPlaceWalkingRouteRequest,
  validateSavedPlaceWalkingRouteLineString,
  validateSavedPlaceWalkingRouteResponse,
  type SavedPlaceWalkingRouteProblemCode,
  type SavedPlaceWalkingRouteResponse,
} from "./index";

const SYNTHETIC_NON_USER_CARD_ID = "a0000000-0000-4000-8000-000000000237";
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

const json = (value: unknown): string => JSON.stringify(value);
const clone = <T>(value: T): T => JSON.parse(JSON.stringify(value)) as T;

describe("saved-place walking route request wire", () => {
  it("builds the sole POST payload and bounded platform-neutral transport", () => {
    const request = buildSavedPlaceWalkingRouteRequest(
      SYNTHETIC_NON_USER_CARD_ID,
      SYNTHETIC_NON_USER_ORIGIN,
    );
    expect(request).toEqual({
      schemaVersion: SAVED_PLACE_WALKING_ROUTE_REQUEST_SCHEMA_VERSION,
      cardId: SYNTHETIC_NON_USER_CARD_ID,
      origin: SYNTHETIC_NON_USER_ORIGIN,
    });

    const transport = buildSavedPlaceWalkingRouteTransportRequest(
      SYNTHETIC_NON_USER_CARD_ID,
      SYNTHETIC_NON_USER_ORIGIN,
    );
    expect(transport).toMatchObject({
      method: "POST",
      path: SAVED_PLACE_WALKING_ROUTE_ENDPOINT,
      accept: "application/json, application/problem+json",
      contentType: "application/json",
      cache: "no-store",
      redirect: "error",
    });
    expect(parseSavedPlaceWalkingRouteRequest(transport.body)).toEqual(request);
    expect(Object.keys(JSON.parse(transport.body) as object)).toEqual([
      "schemaVersion",
      "cardId",
      "origin",
    ]);
  });

  it("accepts finite coordinate boundaries and rejects invalid coordinates", () => {
    for (const origin of [
      { longitude: -180, latitude: -90 },
      { longitude: 180, latitude: 90 },
      { longitude: 0, latitude: 0 },
    ]) {
      expect(
        buildSavedPlaceWalkingRouteRequest(SYNTHETIC_NON_USER_CARD_ID, origin)
          .origin,
      ).toEqual(origin);
    }
    for (const origin of [
      { longitude: Number.NaN, latitude: 0 },
      { longitude: Number.POSITIVE_INFINITY, latitude: 0 },
      { longitude: -0, latitude: 0 },
      { longitude: 180.000_001, latitude: 0 },
      { longitude: 0, latitude: -90.000_001 },
      { longitude: "126.978", latitude: 37.5665 },
    ]) {
      expect(() =>
        buildSavedPlaceWalkingRouteRequest(SYNTHETIC_NON_USER_CARD_ID, origin),
      ).toThrowError(SavedPlaceWalkingRouteContractViolation);
    }
  });

  it("rejects non-canonical IDs, destination/user fields and request drift", () => {
    for (const value of [
      {
        ...buildSavedPlaceWalkingRouteRequest(
          SYNTHETIC_NON_USER_CARD_ID,
          SYNTHETIC_NON_USER_ORIGIN,
        ),
        userId: "private",
      },
      {
        ...buildSavedPlaceWalkingRouteRequest(
          SYNTHETIC_NON_USER_CARD_ID,
          SYNTHETIC_NON_USER_ORIGIN,
        ),
        destination: SYNTHETIC_NON_USER_ORIGIN,
      },
      {
        schemaVersion: SAVED_PLACE_WALKING_ROUTE_REQUEST_SCHEMA_VERSION,
        cardId: SYNTHETIC_NON_USER_CARD_ID.toUpperCase(),
        origin: SYNTHETIC_NON_USER_ORIGIN,
      },
      {
        schemaVersion: "pinpop-saved-place-walking-route-request.v1",
        cardId: SYNTHETIC_NON_USER_CARD_ID,
        origin: SYNTHETIC_NON_USER_ORIGIN,
      },
    ]) {
      expect(() =>
        parseSavedPlaceWalkingRouteRequest(json(value)),
      ).toThrowError(SavedPlaceWalkingRouteContractViolation);
    }
  });

  it("enforces request media, byte and duplicate-member bounds", () => {
    const valid = serializeSavedPlaceWalkingRouteRequest(
      buildSavedPlaceWalkingRouteRequest(
        SYNTHETIC_NON_USER_CARD_ID,
        SYNTHETIC_NON_USER_ORIGIN,
      ),
    );
    expect(() =>
      parseSavedPlaceWalkingRouteRequest(valid, "text/plain"),
    ).toThrowError(SavedPlaceWalkingRouteContractViolation);
    expect(() =>
      parseSavedPlaceWalkingRouteRequest(valid, "application/json", {
        requestBodyMaxBytes: 10,
      }),
    ).toThrowError(/byte bound/u);
    expect(() =>
      parseSavedPlaceWalkingRouteRequest(
        `{"schemaVersion":"${SAVED_PLACE_WALKING_ROUTE_REQUEST_SCHEMA_VERSION}","cardId":"${SYNTHETIC_NON_USER_CARD_ID}","cardId":"${SYNTHETIC_NON_USER_CARD_ID}","origin":{"longitude":126.978,"latitude":37.5665}}`,
      ),
    ).toThrowError(/duplicate object member/u);
  });

  it("rejects malformed UTF-8, BOM and trailing JSON", () => {
    expect(() =>
      parseSavedPlaceWalkingRouteRequest(Uint8Array.of(0xc0, 0xaf)),
    ).toThrowError(/UTF-8/u);
    expect(() =>
      parseSavedPlaceWalkingRouteRequest(
        Uint8Array.of(0xef, 0xbb, 0xbf, 0x7b, 0x7d),
      ),
    ).toThrowError(/BOM/u);
    expect(() =>
      parseSavedPlaceWalkingRouteRequest("{} trailing"),
    ).toThrowError(/one JSON document/u);
  });
});

describe("saved-place walking route success wire and GeoJSON", () => {
  it("parses the exact bounded success and projects geometry without metadata", () => {
    const parsed = parseSavedPlaceWalkingRouteResponse(
      json(SYNTHETIC_NON_USER_RESPONSE),
    );
    expect(parsed).toEqual(SYNTHETIC_NON_USER_RESPONSE);
    const geoJson = projectSavedPlaceWalkingRouteGeoJson(parsed);
    expect(geoJson).toEqual({
      type: "FeatureCollection",
      features: [
        {
          type: "Feature",
          geometry: SYNTHETIC_NON_USER_RESPONSE.route.geometry,
          properties: {},
        },
      ],
    });
    expect(Object.keys(geoJson.features[0].properties)).toEqual([]);
    expect(JSON.stringify(geoJson)).not.toContain(SYNTHETIC_NON_USER_CARD_ID);
    expect(JSON.stringify(geoJson)).not.toContain("distanceMeters");
    expect(Object.isFrozen(geoJson.features[0].geometry.coordinates)).toBe(
      true,
    );
  });

  it("accepts non-negative safe metric boundaries", () => {
    const maximum = clone(SYNTHETIC_NON_USER_RESPONSE) as any;
    maximum.route.distanceMeters = Number.MAX_SAFE_INTEGER;
    maximum.route.durationSeconds = 0;
    expect(validateSavedPlaceWalkingRouteResponse(maximum).route).toMatchObject(
      {
        distanceMeters: Number.MAX_SAFE_INTEGER,
        durationSeconds: 0,
      },
    );
  });

  it("rejects missing/unknown fields, wrong literals and unsafe metrics", () => {
    const hostile: unknown[] = [];
    const extra = clone(SYNTHETIC_NON_USER_RESPONSE) as any;
    extra.route.privateGuide = "turn right";
    hostile.push(extra);
    const missing = clone(SYNTHETIC_NON_USER_RESPONSE) as any;
    delete missing.route.provider;
    hostile.push(missing);
    hostile.push({
      ...clone(SYNTHETIC_NON_USER_RESPONSE),
      schemaVersion: "pinpop-saved-place-walking-route.v1",
    });
    for (const metric of [-1, 1.5, Number.MAX_SAFE_INTEGER + 1]) {
      const value = clone(SYNTHETIC_NON_USER_RESPONSE) as any;
      value.route.distanceMeters = metric;
      hostile.push(value);
    }
    const provider = clone(SYNTHETIC_NON_USER_RESPONSE) as any;
    provider.route.provider = "KAKAO_MOBILITY";
    hostile.push(provider);
    const unknownProvider = clone(SYNTHETIC_NON_USER_RESPONSE) as any;
    unknownProvider.route.provider = "GOOGLE";
    hostile.push(unknownProvider);
    for (const value of hostile) {
      expect(() => validateSavedPlaceWalkingRouteResponse(value)).toThrowError(
        SavedPlaceWalkingRouteContractViolation,
      );
    }
  });

  it("enforces configurable LineString complexity and valid 2D positions", () => {
    expect(
      validateSavedPlaceWalkingRouteLineString(
        SYNTHETIC_NON_USER_RESPONSE.route.geometry,
        { geometryCoordinateMax: 2 },
      ).coordinates,
    ).toHaveLength(2);
    expect(() =>
      validateSavedPlaceWalkingRouteLineString(
        SYNTHETIC_NON_USER_RESPONSE.route.geometry,
        { geometryCoordinateMax: 1 },
      ),
    ).toThrowError(/at least two/u);
    const cases = [
      { type: "LineString", coordinates: [] },
      { type: "LineString", coordinates: [[126.978, 37.5665]] },
      {
        type: "Point",
        coordinates: [
          [126.978, 37.5665],
          [126.979, 37.567],
        ],
      },
      {
        type: "LineString",
        coordinates: [
          [126.978, 37.5665, 10],
          [126.979, 37.567],
        ],
      },
      {
        type: "LineString",
        coordinates: [
          [181, 37.5665],
          [126.979, 37.567],
        ],
      },
      {
        type: "LineString",
        coordinates: [
          [126.978, 37.5665],
          [126.979, Number.NaN],
        ],
      },
      {
        type: "LineString",
        coordinates: [
          [126.978, 37.5665],
          [126.979, 37.567],
        ],
        privateMetadata: "secret",
      },
    ];
    for (const value of cases) {
      expect(() =>
        validateSavedPlaceWalkingRouteLineString(value),
      ).toThrowError(SavedPlaceWalkingRouteContractViolation);
    }
    expect(() =>
      validateSavedPlaceWalkingRouteLineString(
        {
          type: "LineString",
          coordinates: [
            [126.978, 37.5665],
            [126.979, 37.567],
            [126.98, 37.568],
          ],
        },
        { geometryCoordinateMax: 2 },
      ),
    ).toThrowError(/configured bound/u);
  });

  it("requires bounded, trimmed, single-line safe attribution text", () => {
    for (const displayText of [
      "",
      " Kakao",
      "Kakao\nMobility",
      "Kakao\0Mobility",
    ]) {
      const value = clone(SYNTHETIC_NON_USER_RESPONSE) as any;
      value.route.attribution.displayText = displayText;
      expect(() => validateSavedPlaceWalkingRouteResponse(value)).toThrowError(
        /safe plain text/u,
      );
    }
    const oversized = clone(SYNTHETIC_NON_USER_RESPONSE) as any;
    oversized.route.attribution.displayText = "가".repeat(4);
    expect(() =>
      validateSavedPlaceWalkingRouteResponse(oversized, {
        attributionDisplayTextMaxBytes: 11,
      }),
    ).toThrowError(/safe plain text/u);
  });

  it("enforces success status, media type and byte bounds", () => {
    const body = json(SYNTHETIC_NON_USER_RESPONSE);
    expect(() => parseSavedPlaceWalkingRouteResponse(body, 201)).toThrowError(
      SavedPlaceWalkingRouteContractViolation,
    );
    expect(() =>
      parseSavedPlaceWalkingRouteResponse(
        body,
        200,
        "application/problem+json",
      ),
    ).toThrowError(SavedPlaceWalkingRouteContractViolation);
    expect(() =>
      parseSavedPlaceWalkingRouteResponse(body, 200, "application/json", {
        successBodyMaxBytes: 10,
      }),
    ).toThrowError(/byte bound/u);
  });
});

describe("saved-place walking route feature problems", () => {
  it("accepts the exact code/status/retryable matrix", () => {
    for (const code of SAVED_PLACE_WALKING_ROUTE_PROBLEM_CODES) {
      const status = SAVED_PLACE_WALKING_ROUTE_PROBLEM_STATUS[code];
      const problem = {
        type: SAVED_PLACE_WALKING_ROUTE_PROBLEM_TYPE,
        title: SAVED_PLACE_WALKING_ROUTE_PROBLEM_TITLE,
        status,
        code,
        retryable: SAVED_PLACE_WALKING_ROUTE_PROBLEM_RETRYABLE[code],
      };
      expect(parseSavedPlaceWalkingRouteProblem(json(problem), status)).toEqual(
        problem,
      );
    }
  });

  it("rejects metadata drift, unknown codes and Auth problems for handoff", () => {
    const base = {
      type: SAVED_PLACE_WALKING_ROUTE_PROBLEM_TYPE,
      title: SAVED_PLACE_WALKING_ROUTE_PROBLEM_TITLE,
      status: 400,
      code: "WALKING_ROUTE_REQUEST_INVALID" as SavedPlaceWalkingRouteProblemCode,
      retryable: false,
    };
    for (const value of [
      { ...base, status: 500 },
      { ...base, retryable: true },
      { ...base, code: "UNKNOWN" },
      { ...base, detail: "private" },
      {
        type: "https://pinpop.example/problems/auth",
        title: "Authentication request failed",
        status: 401,
        code: "AUTH_REQUIRED",
        retryable: false,
      },
    ]) {
      expect(() =>
        parseSavedPlaceWalkingRouteProblem(
          json(value),
          Number((value as { status: number }).status),
        ),
      ).toThrowError(SavedPlaceWalkingRouteContractViolation);
    }
    expect(() =>
      parseSavedPlaceWalkingRouteProblem(json(base), 500),
    ).toThrowError(SavedPlaceWalkingRouteContractViolation);
  });
});

describe("saved-place walking route configurable bounds", () => {
  it("rejects unknown, unsafe and geometry-impossible limit values", () => {
    for (const limits of [
      { requestBodyMaxBytes: 0 },
      { successBodyMaxBytes: Number.MAX_SAFE_INTEGER + 1 },
      { geometryCoordinateMax: 1 },
      { unknown: 1 },
    ]) {
      expect(() =>
        resolveSavedPlaceWalkingRouteContractLimits(limits as never),
      ).toThrowError(SavedPlaceWalkingRouteContractViolation);
    }
  });
});
