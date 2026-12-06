import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

import {
  MAP_BASEMAP_ACTION_LABEL,
  MAP_BASEMAP_ATTEMPT_TIMEOUT_MS,
  MAP_BASEMAP_FAILURE_CATEGORY,
  MAP_BASEMAP_FAILURE_COPY,
  MAP_BASEMAP_LIFECYCLE_COPY,
  MAP_BASEMAP_PROVIDER_SAFE_COPY,
  MAPTILER_BASEMAP_DEFINITION,
  MAX_PROVIDER_RETRIES_PER_SESSION,
  buildMapTilerStyleUrl,
  resolveMapBasemapConfig,
  sanitizeMapBasemapDiagnostic,
} from "./basemap";
import type {
  MapBasemapConfigInput,
  MapBasemapFailureReason,
} from "./types";

const FAILURE_REASONS: readonly MapBasemapFailureReason[] = [
  "UNCONFIGURED",
  "INVALID_CONFIG",
  "UNSAFE_RUNTIME",
  "STYLE_LOAD_FAILED",
  "RENDERER_FAILURE",
  "ATTEMPT_TIMEOUT",
];

const SENTINEL_KEY = "pinpop-fake-sentinel-key-not-a-real-credential";

function resolve(
  overrides: Partial<MapBasemapConfigInput> = {},
): ReturnType<typeof resolveMapBasemapConfig> {
  return resolveMapBasemapConfig({
    rawMode: "maptiler",
    publicApiKey: SENTINEL_KEY,
    providerRequestsAllowed: true,
    ...overrides,
  });
}

function readMapSource(fileName: string): string {
  return readFileSync(new URL(fileName, import.meta.url), {
    encoding: "utf8",
  });
}

describe("MapTiler basemap definition", () => {
  it("fixes the provider, style, documented URL template and resource host", () => {
    expect(MAPTILER_BASEMAP_DEFINITION.providerId).toBe("maptiler");
    expect(MAPTILER_BASEMAP_DEFINITION.styleId).toBe("streets-v4");
    expect(MAPTILER_BASEMAP_DEFINITION.styleUrlTemplate).toBe(
      "https://api.maptiler.com/maps/{styleId}/style.json?key={apiKey}",
    );
    expect(MAPTILER_BASEMAP_DEFINITION.resourceHosts).toEqual([
      "api.maptiler.com",
    ]);
    expect(MAPTILER_BASEMAP_DEFINITION.requiresPublicApiKey).toBe(true);
  });

  it("fixes the attribution links and the always-visible official logo asset", () => {
    expect(MAPTILER_BASEMAP_DEFINITION.attribution).toEqual({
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
    });
  });
});

describe("map basemap config resolution", () => {
  it("resolves absent, blank and `local` modes to the repository default", () => {
    for (const rawMode of [undefined, "", "   ", "local", "  local  "]) {
      expect(resolve({ rawMode })).toEqual({
        kind: "local",
        mode: "local",
        lifecycle: "local",
      });
    }
  });

  it("keeps the local default even when a key and a safe runtime are present", () => {
    expect(
      resolve({
        rawMode: "local",
        publicApiKey: SENTINEL_KEY,
        providerRequestsAllowed: true,
      }),
    ).toEqual({ kind: "local", mode: "local", lifecycle: "local" });
  });

  it("reports UNCONFIGURED for `maptiler` without a usable key", () => {
    for (const publicApiKey of [undefined, "", "   "]) {
      expect(resolve({ publicApiKey })).toEqual({
        kind: "failure",
        mode: "maptiler",
        lifecycle: "unconfigured",
        reason: "UNCONFIGURED",
      });
    }
  });

  it("reports INVALID_CONFIG for any other mode and is the only null-mode case", () => {
    for (const rawMode of ["maptiler-preview", "remote", "MapTiler", "LOCAL"]) {
      const resolution = resolve({ rawMode });

      expect(resolution).toEqual({
        kind: "failure",
        mode: null,
        lifecycle: "unconfigured",
        reason: "INVALID_CONFIG",
      });
    }

    const nullModeReasons = [
      resolve({ rawMode: "unsupported" }),
      resolve({ publicApiKey: "" }),
      resolve({ providerRequestsAllowed: false }),
      resolve(),
      resolve({ rawMode: "local" }),
    ]
      .filter((resolution) => resolution.mode === null)
      .map((resolution) =>
        resolution.kind === "failure" ? resolution.reason : null,
      );

    expect(nullModeReasons).toEqual(["INVALID_CONFIG"]);
  });

  it("compares the trimmed mode case-sensitively", () => {
    expect(resolve({ rawMode: "  maptiler  " }).kind).toBe("provider");
    expect(resolve({ rawMode: "MAPTILER" }).kind).toBe("failure");
    expect(resolve({ rawMode: "Local" }).kind).toBe("failure");
  });

  it("reports UNSAFE_RUNTIME when a keyed config is not request-safe", () => {
    expect(resolve({ providerRequestsAllowed: false })).toEqual({
      kind: "failure",
      mode: "maptiler",
      lifecycle: "unconfigured",
      reason: "UNSAFE_RUNTIME",
    });
  });

  it("prefers UNCONFIGURED over UNSAFE_RUNTIME when both apply", () => {
    const resolution = resolve({
      publicApiKey: " ",
      providerRequestsAllowed: false,
    });

    expect(resolution).toEqual({
      kind: "failure",
      mode: "maptiler",
      lifecycle: "unconfigured",
      reason: "UNCONFIGURED",
    });
  });

  it("returns a provider candidate with the shared definition and loading lifecycle", () => {
    const resolution = resolve();

    expect(resolution.kind).toBe("provider");
    expect(resolution.mode).toBe("maptiler");
    expect(resolution.lifecycle).toBe("loading");
    expect(
      resolution.kind === "provider" ? resolution.definition : null,
    ).toBe(MAPTILER_BASEMAP_DEFINITION);
  });

  it("never returns the raw mode or the public key in any resolution", () => {
    const inputs: MapBasemapConfigInput[] = [
      { rawMode: "local", publicApiKey: SENTINEL_KEY, providerRequestsAllowed: true },
      { rawMode: "maptiler", publicApiKey: "  ", providerRequestsAllowed: true },
      {
        rawMode: "maptiler-preview",
        publicApiKey: SENTINEL_KEY,
        providerRequestsAllowed: true,
      },
      {
        rawMode: "maptiler",
        publicApiKey: SENTINEL_KEY,
        providerRequestsAllowed: false,
      },
      { rawMode: "maptiler", publicApiKey: SENTINEL_KEY, providerRequestsAllowed: true },
    ];

    for (const input of inputs) {
      const serialized = JSON.stringify(resolveMapBasemapConfig(input));

      expect(serialized).not.toContain(SENTINEL_KEY);
      expect(serialized).not.toContain("maptiler-preview");
      // The documented `?key={apiKey}` placeholder is the only allowed match.
      expect(serialized).not.toMatch(/key=[^{]/);
    }
  });
});

describe("MapTiler style URL builder", () => {
  it("builds the exact streets-v4 style URL with a percent-encoded key", () => {
    expect(buildMapTilerStyleUrl(SENTINEL_KEY)).toBe(
      `https://api.maptiler.com/maps/streets-v4/style.json?key=${SENTINEL_KEY}`,
    );
    expect(buildMapTilerStyleUrl("a b/c?d&e=f")).toBe(
      "https://api.maptiler.com/maps/streets-v4/style.json?key=a+b%2Fc%3Fd%26e%3Df",
    );
  });

  it("matches the documented template of the shared definition", () => {
    const expected = MAPTILER_BASEMAP_DEFINITION.styleUrlTemplate
      .replace("{styleId}", MAPTILER_BASEMAP_DEFINITION.styleId)
      .replace("{apiKey}", SENTINEL_KEY);

    expect(buildMapTilerStyleUrl(SENTINEL_KEY)).toBe(expected);
  });

  it("trims the key and refuses to build a URL for a blank key", () => {
    expect(buildMapTilerStyleUrl(`  ${SENTINEL_KEY}  `)).toBe(
      `https://api.maptiler.com/maps/streets-v4/style.json?key=${SENTINEL_KEY}`,
    );
    expect(buildMapTilerStyleUrl("")).toBeNull();
    expect(buildMapTilerStyleUrl("   ")).toBeNull();
  });

  it("produces no URL for the resolutions that must stay local", () => {
    const nonProviderKeys = [
      { rawMode: undefined, publicApiKey: undefined },
      { rawMode: "maptiler", publicApiKey: undefined },
      { rawMode: "unsupported", publicApiKey: undefined },
    ];

    for (const { rawMode, publicApiKey } of nonProviderKeys) {
      const resolution = resolve({
        rawMode,
        publicApiKey,
        providerRequestsAllowed: false,
      });

      expect(resolution.kind).not.toBe("provider");
      expect(buildMapTilerStyleUrl(publicApiKey ?? "")).toBeNull();
    }
  });
});

describe("map basemap fixed copy", () => {
  it("fixes one user-facing message per failure reason", () => {
    expect(MAP_BASEMAP_FAILURE_COPY).toEqual({
      UNCONFIGURED: "MapTiler 설정이 없어 로컬 지도를 표시합니다.",
      INVALID_CONFIG: "Basemap 설정을 확인해 주세요. 로컬 지도를 표시합니다.",
      UNSAFE_RUNTIME:
        "Native 실제 지도는 승인된 비디버그 Preview에서만 확인할 수 있습니다.",
      STYLE_LOAD_FAILED: "지도 배경을 불러오지 못해 로컬 지도로 전환했습니다.",
      RENDERER_FAILURE:
        "지도 렌더러를 다시 시작하거나 로컬 지도를 사용할 수 있습니다.",
      ATTEMPT_TIMEOUT: "지도 배경을 불러오지 못해 로컬 지도로 전환했습니다.",
    });
    expect(Object.keys(MAP_BASEMAP_FAILURE_COPY)).toEqual([...FAILURE_REASONS]);
  });

  it("keeps ATTEMPT_TIMEOUT a distinct reason code despite the shared copy", () => {
    expect(MAP_BASEMAP_FAILURE_COPY.ATTEMPT_TIMEOUT).toBe(
      MAP_BASEMAP_FAILURE_COPY.STYLE_LOAD_FAILED,
    );
    expect(sanitizeMapBasemapDiagnostic("ATTEMPT_TIMEOUT", null).reason).not.toBe(
      sanitizeMapBasemapDiagnostic("STYLE_LOAD_FAILED", null).reason,
    );
  });

  it("fixes the provider lifecycle copy shared by Web and Native", () => {
    expect(MAP_BASEMAP_LIFECYCLE_COPY).toEqual({
      loading: "MapTiler 지도 배경을 불러오는 중입니다.",
      ready:
        "MapTiler 지도 배경을 표시하고 있습니다. 도입 검토용 임시 preview입니다.",
      "local-fallback":
        "로컬 지도로 전환했습니다. 지도 배경을 다시 시도할 수 있습니다.",
      "local-fallback-retry-exhausted":
        "로컬 지도로 전환했습니다. 이번 세션에서는 지도 배경을 다시 시도할 수 없습니다.",
    });
  });

  it("fixes the provider action labels apart from the local renderer retry", () => {
    expect(MAP_BASEMAP_ACTION_LABEL).toEqual({
      providerRetry: "지도 배경 다시 시도",
      useLocal: "로컬 지도 사용",
    });
    expect(Object.values(MAP_BASEMAP_ACTION_LABEL)).not.toContain(
      "렌더러 다시 시작",
    );
  });

  it("fixes the provider-safe copy consumed while the remote basemap is visible", () => {
    expect(MAP_BASEMAP_PROVIDER_SAFE_COPY).toEqual({
      webChromeHeading: "서울 POI 건물 미리보기",
      webChromeCaption: "MapTiler basemap preview",
      webChromeDescription:
        "MapTiler basemap 위에 PinPop overlay를 표시합니다. 도입 검토용 임시 preview입니다.",
      nativeChromeSubtitle:
        "MapTiler basemap 위에 PinPop overlay를 표시합니다. 도입 검토용 임시 preview입니다.",
      scenarioEmpty: "현재 scenario에는 표시할 POI가 없습니다.",
      syntheticErrorControl: "실패 상태 시뮬레이션과 재시도를 확인합니다.",
    });
  });

  it("keeps every fixed string free of local-only claims and provider secrets", () => {
    const serialized = JSON.stringify([
      MAP_BASEMAP_FAILURE_COPY,
      MAP_BASEMAP_LIFECYCLE_COPY,
      MAP_BASEMAP_ACTION_LABEL,
      MAP_BASEMAP_PROVIDER_SAFE_COPY,
    ]);

    expect(serialized).not.toMatch(/key=/);
    expect(serialized).not.toMatch(/api\.maptiler\.com/);
  });
});

describe("map basemap attempt bound and retry budget", () => {
  it("fixes the shared bound and the single manual retry per provider session", () => {
    expect(MAP_BASEMAP_ATTEMPT_TIMEOUT_MS).toBe(15000);
    expect(MAX_PROVIDER_RETRIES_PER_SESSION).toBe(1);
  });
});

describe("map basemap diagnostics", () => {
  it("maps every failure reason to its stable ops-observability category", () => {
    expect(MAP_BASEMAP_FAILURE_CATEGORY).toEqual({
      UNCONFIGURED: "DECISION",
      INVALID_CONFIG: "VALIDATION",
      UNSAFE_RUNTIME: "DECISION",
      STYLE_LOAD_FAILED: "RESOURCE",
      RENDERER_FAILURE: "RESOURCE",
      ATTEMPT_TIMEOUT: "RESOURCE",
    });
    expect(Object.keys(MAP_BASEMAP_FAILURE_CATEGORY)).toEqual([
      ...FAILURE_REASONS,
    ]);
  });

  it("returns the category, the reason and the fixed copy together", () => {
    for (const reason of FAILURE_REASONS) {
      expect(sanitizeMapBasemapDiagnostic(reason, undefined)).toEqual({
        category: MAP_BASEMAP_FAILURE_CATEGORY[reason],
        reason,
        message: MAP_BASEMAP_FAILURE_COPY[reason],
      });
    }
  });

  it("ignores the raw cause instead of truncating or reflecting it", () => {
    const rawCauses: unknown[] = [
      new Error(`style load failed for key=${SENTINEL_KEY}`),
      `https://api.maptiler.com/maps/streets-v4/style.json?key=${SENTINEL_KEY}`,
      { url: buildMapTilerStyleUrl(SENTINEL_KEY), status: 403 },
      [SENTINEL_KEY],
    ];

    for (const rawCause of rawCauses) {
      const diagnostic = sanitizeMapBasemapDiagnostic(
        "STYLE_LOAD_FAILED",
        rawCause,
      );

      expect(diagnostic).toEqual({
        category: "RESOURCE",
        reason: "STYLE_LOAD_FAILED",
        message: MAP_BASEMAP_FAILURE_COPY.STYLE_LOAD_FAILED,
      });

      const serialized = JSON.stringify(diagnostic);

      expect(serialized).not.toContain(SENTINEL_KEY);
      expect(serialized).not.toContain("api.maptiler.com");
      expect(serialized).not.toMatch(/key=/);
      expect(serialized).not.toMatch(/403/);
    }
  });
});

describe("shared basemap contract boundaries", () => {
  it("adds no SDK, React, environment or network access to the shared source", () => {
    for (const fileName of ["./basemap.ts", "./types.ts"]) {
      const source = readMapSource(fileName);

      expect(source).not.toMatch(/from\s+"(?:react|react-native)/);
      expect(source).not.toMatch(/maplibre|maptiler-sdk|@maplibre/i);
      expect(source).not.toMatch(/process\s*\.\s*env|process\[/);
      expect(source).not.toMatch(
        /\bfetch\s*\(|XMLHttpRequest|navigator\b|window\b|document\b|localStorage|AsyncStorage/,
      );
      expect(source).not.toMatch(/__DEV__/);
    }
  });

  it("carries no real provider key and no keyed URL literal in the source", () => {
    const source = readMapSource("./basemap.ts");

    // `key={apiKey}` is the documented placeholder; any other value is a leak.
    expect(source).not.toMatch(/key=[^{]/);
    expect(source).toContain(
      "https://api.maptiler.com/maps/streets-v4/style.json",
    );
  });

  it("stays a pure contract module across repeated resolutions", () => {
    const before = JSON.stringify(MAPTILER_BASEMAP_DEFINITION);

    resolve();
    buildMapTilerStyleUrl(SENTINEL_KEY);
    sanitizeMapBasemapDiagnostic("RENDERER_FAILURE", new Error(SENTINEL_KEY));

    expect(JSON.stringify(MAPTILER_BASEMAP_DEFINITION)).toBe(before);
    expect(resolve()).toEqual(resolve());
    expect(buildMapTilerStyleUrl(SENTINEL_KEY)).toBe(
      buildMapTilerStyleUrl(SENTINEL_KEY),
    );
  });
});
