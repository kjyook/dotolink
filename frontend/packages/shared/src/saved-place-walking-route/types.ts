export const SAVED_PLACE_WALKING_ROUTE_REQUEST_SCHEMA_VERSION =
  "pinpop-saved-place-walking-route-request.v2";
export const SAVED_PLACE_WALKING_ROUTE_SCHEMA_VERSION =
  "pinpop-saved-place-walking-route.v2";
export const SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION =
  "pinpop-saved-place-walking-route-disclosure.v2";

export const SAVED_PLACE_WALKING_ROUTE_ENDPOINT =
  "/api/v2/saved-place-walking-routes";
export const SAVED_PLACE_WALKING_ROUTE_METHOD = "POST";
export const SAVED_PLACE_WALKING_ROUTE_ACCEPT =
  "application/json, application/problem+json";
export const SAVED_PLACE_WALKING_ROUTE_CONTENT_TYPE = "application/json";
export const SAVED_PLACE_WALKING_ROUTE_REQUEST_CACHE = "no-store";
export const SAVED_PLACE_WALKING_ROUTE_REDIRECT = "error";
export const SAVED_PLACE_WALKING_ROUTE_DEFAULT_DEADLINE_MS = 10_000;

export interface SavedPlaceWalkingRouteContractLimits {
  readonly requestBodyMaxBytes: number;
  readonly successBodyMaxBytes: number;
  readonly problemBodyMaxBytes: number;
  readonly geometryCoordinateMax: number;
  readonly attributionDisplayTextMaxBytes: number;
}

export const SAVED_PLACE_WALKING_ROUTE_DEFAULT_LIMITS = Object.freeze({
  requestBodyMaxBytes: 512,
  successBodyMaxBytes: 1_048_576,
  problemBodyMaxBytes: 4_096,
  geometryCoordinateMax: 20_000,
  attributionDisplayTextMaxBytes: 256,
}) satisfies SavedPlaceWalkingRouteContractLimits;

export interface SavedPlaceWalkingRoutePosition {
  readonly longitude: number;
  readonly latitude: number;
}

export interface SavedPlaceWalkingRouteRequest {
  readonly schemaVersion: typeof SAVED_PLACE_WALKING_ROUTE_REQUEST_SCHEMA_VERSION;
  readonly cardId: string;
  readonly origin: SavedPlaceWalkingRoutePosition;
}

export interface SavedPlaceWalkingRouteTransportRequest {
  readonly method: typeof SAVED_PLACE_WALKING_ROUTE_METHOD;
  readonly path: typeof SAVED_PLACE_WALKING_ROUTE_ENDPOINT;
  readonly accept: typeof SAVED_PLACE_WALKING_ROUTE_ACCEPT;
  readonly contentType: typeof SAVED_PLACE_WALKING_ROUTE_CONTENT_TYPE;
  readonly cache: typeof SAVED_PLACE_WALKING_ROUTE_REQUEST_CACHE;
  readonly redirect: typeof SAVED_PLACE_WALKING_ROUTE_REDIRECT;
  readonly deadlineMs: number;
  readonly body: string;
}

export type SavedPlaceWalkingRouteCoordinate = readonly [number, number];

export interface SavedPlaceWalkingRouteLineString {
  readonly type: "LineString";
  readonly coordinates: readonly SavedPlaceWalkingRouteCoordinate[];
}

export interface SavedPlaceWalkingRouteAttribution {
  readonly displayText: string;
}

export interface SavedPlaceWalkingRouteResult {
  readonly mode: "WALK";
  readonly distanceMeters: number;
  readonly durationSeconds: number;
  readonly geometry: SavedPlaceWalkingRouteLineString;
  readonly provider: "KAKAO_MAP";
  readonly attribution: SavedPlaceWalkingRouteAttribution;
}

export interface SavedPlaceWalkingRouteResponse {
  readonly schemaVersion: typeof SAVED_PLACE_WALKING_ROUTE_SCHEMA_VERSION;
  readonly route: SavedPlaceWalkingRouteResult;
}

export const SAVED_PLACE_WALKING_ROUTE_PROBLEM_TYPE =
  "https://pinpop.example/problems/saved-place-walking-route";
export const SAVED_PLACE_WALKING_ROUTE_PROBLEM_TITLE =
  "Saved place walking route request failed";

export const SAVED_PLACE_WALKING_ROUTE_PROBLEM_CODES = [
  "WALKING_ROUTE_REQUEST_INVALID",
  "WALKING_ROUTE_NOT_FOUND",
  "WALKING_ROUTE_NO_PATH",
  "WALKING_ROUTE_RATE_LIMITED",
  "WALKING_ROUTE_PROVIDER_QUOTA_EXCEEDED",
  "WALKING_ROUTE_NOT_ENABLED",
  "WALKING_ROUTE_TEMPORARILY_UNAVAILABLE",
  "WALKING_ROUTE_INTERNAL_ERROR",
] as const;
export type SavedPlaceWalkingRouteProblemCode =
  (typeof SAVED_PLACE_WALKING_ROUTE_PROBLEM_CODES)[number];

export const SAVED_PLACE_WALKING_ROUTE_PROBLEM_STATUS: Readonly<
  Record<SavedPlaceWalkingRouteProblemCode, 400 | 404 | 422 | 429 | 500 | 503>
> = Object.freeze({
  WALKING_ROUTE_REQUEST_INVALID: 400,
  WALKING_ROUTE_NOT_FOUND: 404,
  WALKING_ROUTE_NO_PATH: 422,
  WALKING_ROUTE_RATE_LIMITED: 429,
  WALKING_ROUTE_PROVIDER_QUOTA_EXCEEDED: 429,
  WALKING_ROUTE_NOT_ENABLED: 503,
  WALKING_ROUTE_TEMPORARILY_UNAVAILABLE: 503,
  WALKING_ROUTE_INTERNAL_ERROR: 500,
});

export const SAVED_PLACE_WALKING_ROUTE_PROBLEM_RETRYABLE: Readonly<
  Record<SavedPlaceWalkingRouteProblemCode, boolean>
> = Object.freeze({
  WALKING_ROUTE_REQUEST_INVALID: false,
  WALKING_ROUTE_NOT_FOUND: false,
  WALKING_ROUTE_NO_PATH: false,
  WALKING_ROUTE_RATE_LIMITED: true,
  WALKING_ROUTE_PROVIDER_QUOTA_EXCEEDED: false,
  WALKING_ROUTE_NOT_ENABLED: false,
  WALKING_ROUTE_TEMPORARILY_UNAVAILABLE: true,
  WALKING_ROUTE_INTERNAL_ERROR: false,
});

export interface SavedPlaceWalkingRouteProblem {
  readonly type: typeof SAVED_PLACE_WALKING_ROUTE_PROBLEM_TYPE;
  readonly title: typeof SAVED_PLACE_WALKING_ROUTE_PROBLEM_TITLE;
  readonly status: 400 | 404 | 422 | 429 | 500 | 503;
  readonly code: SavedPlaceWalkingRouteProblemCode;
  readonly retryable: boolean;
}

export interface SavedPlaceWalkingRouteGeoJsonFeature {
  readonly type: "Feature";
  readonly geometry: SavedPlaceWalkingRouteLineString;
  readonly properties: Readonly<Record<never, never>>;
}

export interface SavedPlaceWalkingRouteGeoJsonFeatureCollection {
  readonly type: "FeatureCollection";
  readonly features: readonly [SavedPlaceWalkingRouteGeoJsonFeature];
}

export const SAVED_PLACE_WALKING_ROUTE_PHASES = [
  "IDLE",
  "ACQUIRING",
  "REQUESTING",
  "READY",
  "UNAVAILABLE",
  "LOCAL_FAILURE",
  "PROVIDER_FAILURE",
  "RENDER_FAILURE",
  "AUTH_HANDOFF",
] as const;
export type SavedPlaceWalkingRoutePhase =
  (typeof SAVED_PLACE_WALKING_ROUTE_PHASES)[number];

export const SAVED_PLACE_WALKING_ROUTE_LOCAL_FAILURE_REASONS = [
  "PERMISSION_DENIED",
  "POSITION_UNAVAILABLE",
  "POSITION_INVALID",
  "ACQUISITION_DEADLINE",
  "REQUEST_DEADLINE",
  "NETWORK",
  "INVALID_RESPONSE",
] as const;
export type SavedPlaceWalkingRouteLocalFailureReason =
  (typeof SAVED_PLACE_WALKING_ROUTE_LOCAL_FAILURE_REASONS)[number];

export type SavedPlaceWalkingRouteFailure =
  | Readonly<{
      kind: "UNAVAILABLE";
      code: "WALKING_ROUTE_NOT_ENABLED";
    }>
  | Readonly<{
      kind: "LOCAL";
      reason: SavedPlaceWalkingRouteLocalFailureReason;
    }>
  | Readonly<{
      kind: "PROVIDER";
      code: Exclude<
        SavedPlaceWalkingRouteProblemCode,
        "WALKING_ROUTE_NOT_ENABLED"
      >;
    }>
  | Readonly<{ kind: "RENDER" }>
  | Readonly<{ kind: "AUTH_HANDOFF" }>;

export interface SavedPlaceWalkingRouteState {
  readonly phase: SavedPlaceWalkingRoutePhase;
  readonly generation: number;
  readonly cardId: string | null;
  readonly origin: SavedPlaceWalkingRoutePosition | null;
  readonly response: SavedPlaceWalkingRouteResponse | null;
  readonly failure: SavedPlaceWalkingRouteFailure | null;
  readonly canRetry: boolean;
  readonly squirrelVisible: boolean;
  readonly routeVisible: boolean;
}

export type SavedPlaceWalkingRouteCleanupReason =
  | "destination-change"
  | "clear"
  | "logout"
  | "principal-change"
  | "unmount"
  | "native-background"
  | "web-hidden";

export type SavedPlaceWalkingRouteEvent =
  | Readonly<{ type: "START"; cardId: unknown }>
  | Readonly<{
      type: "ORIGIN_ACCEPTED";
      generation: number;
      origin: unknown;
    }>
  | Readonly<{
      type: "REQUEST_SUCCEEDED";
      generation: number;
      response: unknown;
    }>
  | Readonly<{
      type: "LOCAL_FAILED";
      generation: number;
      reason: SavedPlaceWalkingRouteLocalFailureReason;
      retryable: boolean;
    }>
  | Readonly<{
      type: "FEATURE_PROBLEM";
      generation: number;
      problem: SavedPlaceWalkingRouteProblem;
    }>
  | Readonly<{ type: "AUTH_HANDOFF"; generation: number }>
  | Readonly<{ type: "RENDER_FAILED"; generation: number }>
  | Readonly<{ type: "RETRY" }>
  | Readonly<{ type: "CLEAR"; reason: SavedPlaceWalkingRouteCleanupReason }>;

export interface SavedPlaceWalkingRouteRenderRecipe {
  readonly sourceCardinality: "ONE_ACTIVE_GEOJSON_SOURCE";
  readonly layerOrder: readonly [
    "BASE_CARTOGRAPHY",
    "ROUTE_CASING",
    "ROUTE_MAIN",
    "SAVED_PLACE_MARKERS_AND_LABELS",
    "CURRENT_LOCATION_SQUIRREL",
  ];
  readonly initialCamera: "FRAME_ROUTE_AND_ENDPOINTS_ONCE";
  readonly subsequentCamera: "PRESERVE_USER_CAMERA";
  readonly styleRecovery: "REATTACH_ACTIVE_SOURCE_AND_LAYERS";
  readonly straightLineFallback: false;
  readonly automaticReroute: false;
  readonly cameraFollow: false;
}

export interface SavedPlaceWalkingRouteDisclosureSemantics {
  readonly version: typeof SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION;
  readonly shownBeforeLocationRead: true;
  readonly routingCoordinateTransfer: readonly [
    "PINPOP_BACKEND",
    "ROUTE_PROVIDER",
  ];
  readonly remoteBasemapRouteDerivedResourceRequestsMayOccur: true;
  readonly rawCoordinateOrGeometryDirectBasemapTransfer: false;
  readonly pinpopRetention: "NO_NEW_RETENTION";
  readonly externalProviderRetention: "NOT_PROMISED";
  readonly confirmationStorage: "LOCAL_VERSION_MARKER_ONLY";
}

export const SAVED_PLACE_WALKING_ROUTE_RETENTION_DENYLIST = [
  "rawFix",
  "origin",
  "routingOnlyDestination",
  "routeGeometry",
  "requestSideCardIdCopy",
  "distanceMeters",
  "durationSeconds",
  "providerRawResponse",
  "credentialValue",
] as const;
export type SavedPlaceWalkingRouteRetentionDeniedField =
  (typeof SAVED_PLACE_WALKING_ROUTE_RETENTION_DENYLIST)[number];

export const SAVED_PLACE_WALKING_ROUTE_OBSERVATION_FIELDS = [
  "provider",
  "stage",
  "outcome",
  "reason",
  "latencyBucket",
  "aggregateCost",
  "aggregateQuota",
] as const;
export type SavedPlaceWalkingRouteObservationField =
  (typeof SAVED_PLACE_WALKING_ROUTE_OBSERVATION_FIELDS)[number];
