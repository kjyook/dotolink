import type {
  MapBasemapConfigInput,
  MapBasemapConfigResolution,
  MapBasemapDefinition,
  MapBasemapDiagnostic,
  MapBasemapFailureCategory,
  MapBasemapFailureReason,
} from "./types";

const MAPTILER_STYLE_ENDPOINT =
  "https://api.maptiler.com/maps/streets-v4/style.json";

const MAPTILER_STYLE_KEY_PARAMETER = "key";

export const MAPTILER_BASEMAP_DEFINITION: MapBasemapDefinition = {
  providerId: "maptiler",
  styleId: "streets-v4",
  styleUrlTemplate:
    "https://api.maptiler.com/maps/{styleId}/style.json?key={apiKey}",
  resourceHosts: ["api.maptiler.com"],
  requiresPublicApiKey: true,
  attribution: {
    provider: {
      text: "© MapTiler",
      href: "https://www.maptiler.com/copyright/",
    },
    data: {
      text: "© OpenStreetMap contributors",
      href: "https://www.openstreetmap.org/copyright",
    },
    logo: {
      visibility: "always-when-provider-visible",
      href: "https://www.maptiler.com/",
      assetSource:
        "https://media.maptiler.com/old/mediakit/logo/maptiler-logo.png",
      assetSha256:
        "71c6ac61e6b2a15c993876840b5b079851d0b90aa6d63d38c739f5ad13da4cdc",
      pixelWidth: 812,
      pixelHeight: 212,
    },
  },
};

export const MAP_BASEMAP_FAILURE_COPY: Readonly<
  Record<MapBasemapFailureReason, string>
> = {
  UNCONFIGURED: "MapTiler 설정이 없어 로컬 지도를 표시합니다.",
  INVALID_CONFIG: "Basemap 설정을 확인해 주세요. 로컬 지도를 표시합니다.",
  UNSAFE_RUNTIME:
    "Native 실제 지도는 승인된 비디버그 Preview에서만 확인할 수 있습니다.",
  STYLE_LOAD_FAILED: "지도 배경을 불러오지 못해 로컬 지도로 전환했습니다.",
  RENDERER_FAILURE:
    "지도 렌더러를 다시 시작하거나 로컬 지도를 사용할 수 있습니다.",
  ATTEMPT_TIMEOUT: "지도 배경을 불러오지 못해 로컬 지도로 전환했습니다.",
};

/**
 * Stable `ops-observability` category per feature failure reason. The category
 * is carried next to the reason instead of replacing it so post-merge evidence
 * can distinguish a PinPop policy decision from an input validation failure or
 * a provider-side resource failure without reading the user-facing copy.
 */
export const MAP_BASEMAP_FAILURE_CATEGORY: Readonly<
  Record<MapBasemapFailureReason, MapBasemapFailureCategory>
> = {
  UNCONFIGURED: "DECISION",
  INVALID_CONFIG: "VALIDATION",
  UNSAFE_RUNTIME: "DECISION",
  STYLE_LOAD_FAILED: "RESOURCE",
  RENDERER_FAILURE: "RESOURCE",
  ATTEMPT_TIMEOUT: "RESOURCE",
};

export const MAP_BASEMAP_LIFECYCLE_COPY: Readonly<
  Record<
    "loading" | "ready" | "local-fallback" | "local-fallback-retry-exhausted",
    string
  >
> = {
  loading: "MapTiler 지도 배경을 불러오는 중입니다.",
  ready:
    "MapTiler 지도 배경을 표시하고 있습니다. 도입 검토용 임시 preview입니다.",
  "local-fallback":
    "로컬 지도로 전환했습니다. 지도 배경을 다시 시도할 수 있습니다.",
  "local-fallback-retry-exhausted":
    "로컬 지도로 전환했습니다. 이번 세션에서는 지도 배경을 다시 시도할 수 없습니다.",
};

export const MAP_BASEMAP_ACTION_LABEL: Readonly<{
  readonly providerRetry: string;
  readonly useLocal: string;
}> = {
  providerRetry: "지도 배경 다시 시도",
  useLocal: "로컬 지도 사용",
};

/**
 * Replacement copy used only while the remote basemap is actually visible
 * (`loading | ready`). Every other lifecycle keeps the existing local copy,
 * otherwise a provider phrase would be shown over a local-only canvas.
 */
export const MAP_BASEMAP_PROVIDER_SAFE_COPY: Readonly<
  Record<
    | "webChromeHeading"
    | "webChromeCaption"
    | "webChromeDescription"
    | "nativeChromeSubtitle"
    | "scenarioEmpty"
    | "syntheticErrorControl",
    string
  >
> = {
  webChromeHeading: "서울 POI 건물 미리보기",
  webChromeCaption: "MapTiler basemap preview",
  webChromeDescription:
    "MapTiler basemap 위에 PinPop overlay를 표시합니다. 도입 검토용 임시 preview입니다.",
  nativeChromeSubtitle:
    "MapTiler basemap 위에 PinPop overlay를 표시합니다. 도입 검토용 임시 preview입니다.",
  scenarioEmpty: "현재 scenario에는 표시할 POI가 없습니다.",
  syntheticErrorControl: "실패 상태 시뮬레이션과 재시도를 확인합니다.",
};

export const MAP_BASEMAP_ATTEMPT_TIMEOUT_MS = 15000;

export const MAX_PROVIDER_RETRIES_PER_SESSION = 1;

const LOCAL_RESOLUTION: MapBasemapConfigResolution = {
  kind: "local",
  mode: "local",
  lifecycle: "local",
};

export function resolveMapBasemapConfig(
  input: MapBasemapConfigInput,
): MapBasemapConfigResolution {
  const mode = (input.rawMode ?? "").trim();

  if (mode === "" || mode === "local") {
    return LOCAL_RESOLUTION;
  }

  if (mode !== "maptiler") {
    return {
      kind: "failure",
      mode: null,
      lifecycle: "unconfigured",
      reason: "INVALID_CONFIG",
    };
  }

  if ((input.publicApiKey ?? "").trim() === "") {
    return {
      kind: "failure",
      mode: "maptiler",
      lifecycle: "unconfigured",
      reason: "UNCONFIGURED",
    };
  }

  if (!input.providerRequestsAllowed) {
    return {
      kind: "failure",
      mode: "maptiler",
      lifecycle: "unconfigured",
      reason: "UNSAFE_RUNTIME",
    };
  }

  return {
    kind: "provider",
    mode: "maptiler",
    lifecycle: "loading",
    definition: MAPTILER_BASEMAP_DEFINITION,
  };
}

/**
 * Callable only after a `provider` resolution. A blank key returns `null` so a
 * missing, invalid or unsafe configuration can never produce a keyed URL.
 */
export function buildMapTilerStyleUrl(publicApiKey: string): string | null {
  const key = publicApiKey.trim();

  if (key === "") {
    return null;
  }

  const styleUrl = new URL(MAPTILER_STYLE_ENDPOINT);

  styleUrl.searchParams.set(MAPTILER_STYLE_KEY_PARAMETER, key);

  return styleUrl.toString();
}

/**
 * `rawCause` is accepted so platform adapters can funnel renderer exceptions
 * through a single boundary, but it is ignored rather than truncated or
 * reflected: only the closed failure code, its stable category and the fixed
 * copy leave this function.
 */
export function sanitizeMapBasemapDiagnostic(
  reason: MapBasemapFailureReason,
  rawCause: unknown,
): MapBasemapDiagnostic {
  void rawCause;

  return {
    category: MAP_BASEMAP_FAILURE_CATEGORY[reason],
    reason,
    message: MAP_BASEMAP_FAILURE_COPY[reason],
  };
}
