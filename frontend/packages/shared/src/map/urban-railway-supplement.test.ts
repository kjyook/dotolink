import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { describe, expect, it, vi } from "vitest";

import {
  MAP_THEME_URBAN_RAILWAY_PRESENTATION_V2,
  MAP_THEME_URBAN_RAILWAY_ROUTE_KEYS,
} from "./urban-railway-supplement";

const QUERY = new URL(
  "../../data/urban-railway-supplement-v2.overpassql",
  import.meta.url,
);
const SNAPSHOT = new URL(
  "../../data/urban-railway-supplement-v2.snapshot.json.gz",
  import.meta.url,
);
const RUNTIME_DATA = new URL(
  "./urban-railway-supplement-v2.json",
  import.meta.url,
);
const PROVENANCE = new URL(
  "./urban-railway-supplement-v2.provenance.json",
  import.meta.url,
);
const RUNTIME_SOURCE = new URL(
  "./urban-railway-supplement.ts",
  import.meta.url,
);
const SHARED_INDEX = new URL("../index.ts", import.meta.url);
const GENERATOR = new URL(
  "../../scripts/build-urban-railway-supplement.mjs",
  import.meta.url,
);

const EXPECTED_ROUTE_TUPLES = [
  [
    "seoul-line-1",
    8_691_899,
    68,
    "2026-05-11T12:04:24Z",
    "subway",
    "1",
    "#004A85",
    10,
    93,
    "7f2bc55d6f0288142cb2223d0f4b47585288e8c4121ecbbd12af751a5ba97f2e",
    915,
    7_551,
    [126.6170183, 36.768316, 127.1504142, 38.1004613],
    "aad1f1c4bd491e4f14f7a17bdcfd4c7a3630d203696c9901e605c19ccb1e4acc",
  ],
  [
    "seoul-line-3-ilsan",
    7_879_839,
    12,
    "2026-07-05T03:08:10Z",
    "subway",
    "3",
    "#ED6C00",
    20,
    2,
    "56dbc6eadbe551780cf349144bd1ef34a9caca29095fb890eb46e48159ff63f2",
    62,
    1_109,
    [126.7474578, 37.4824873, 127.1283544, 37.6762005],
    "939982c7934532ae0e1c5aab9ef62bf88aeb0484ec6781ae29e7e1c35453c297",
  ],
  [
    "seoul-line-4-korail",
    7_625_893,
    25,
    "2026-02-19T05:26:42Z",
    "subway",
    "4",
    "#009BCE",
    30,
    27,
    "335bcc73b1df4157115d5478ad90084f076ed7202205fa8f7fef667241e0a81a",
    164,
    1_994,
    [126.7365925, 37.3023879, 127.2036538, 37.7212032],
    "672ca1896e24cbfdab83c5b8979796972fe897ddabd43dfd1501defa323a33d7",
  ],
  [
    "gyeongui-jungang",
    8_667_957,
    20,
    "2026-07-17T19:00:38Z",
    "train",
    "경의·중앙",
    "#6AC2B3",
    40,
    10,
    "1f0bcfb63d94d84528439c98b7c1496246393667ab639da8f0824b202d92d01a",
    628,
    4_549,
    [126.7084359, 37.4674107, 127.6288612, 37.8990505],
    "50c3230828f86ddb49975f6904d6f18606550ba9561d3ab3513431affa48bbe5",
  ],
  [
    "gyeongchun",
    8_656_365,
    17,
    "2026-07-17T19:00:38Z",
    "train",
    "경춘",
    "#007A62",
    50,
    6,
    "312a9fc07e179154c54fb2e7982a6491717a49cc6f2da6f35385287344ad6f36",
    365,
    2_249,
    [127.0480007, 37.5807488, 127.7340064, 37.8845276],
    "2ce8d85551be798187982c4c98bb39d8817092622b53ef5d01a294185f77b7ce",
  ],
  [
    "suin-bundang",
    11_619_514,
    26,
    "2026-05-17T05:53:31Z",
    "train",
    "수인·분당",
    "#ECA300",
    60,
    24,
    "cb50281808ec806f1f9203ad08de79a1ab45b8ada2509ebca51fefded6d9e4bf",
    299,
    2_684,
    [126.6173267, 37.2407824, 127.1294947, 37.5808603],
    "3e870afd3248fffdc5e352840b5d47b6859d70c774c43bedd44d4b56bf56639b",
  ],
  [
    "shinbundang",
    7_728_256,
    15,
    "2026-02-26T19:08:36Z",
    "subway",
    "326",
    "#B81B30",
    70,
    2,
    "727f9b268891c8d9f3faf283272ec9b480920eb89d1e1d4eda8949a0fd25474c",
    19,
    531,
    [127.0195885, 37.2858004, 127.1112779, 37.5157525],
    "db110ecbcc30a02174f6fd6a36c20c8b1c9913f4d15b11725299fbce742a6ce8",
  ],
  [
    "gyeonggang",
    8_735_483,
    15,
    "2026-05-13T11:31:52Z",
    "subway",
    "경강",
    "#0B318F",
    80,
    4,
    "3355554af3a6f9093595d8d39ed8e5d287044cd703e85d6ee8bcb22c32288520",
    143,
    764,
    [127.1115664, 37.2572018, 127.629459, 37.4134955],
    "f924b48860c4cb5a26829bbf98b3b3a93f09a094c4de5596bb20a4ae522e4491",
  ],
  [
    "seohae",
    8_725_316,
    18,
    "2026-05-15T07:34:23Z",
    "train",
    "서해",
    "#5EAC41",
    90,
    4,
    "feba024ab546aee4b0252f477f9ec4ddb2b124e994b061bc78b6dc227326bb21",
    58,
    669,
    [126.7698544, 37.3025413, 126.8308442, 37.6821094],
    "cf7bb619467bcf8c1c62ba3b796aa574e3ba37cdb3bfade2fa862f558ca2ac7e",
  ],
  [
    "arex",
    7_919_001,
    24,
    "2026-06-04T12:39:26Z",
    "train",
    "공항철도",
    "#0079AC",
    100,
    2,
    "ddfe14912f3ac11e1670a00373d92b2daf8e14956758eb06761cfac67819785f",
    161,
    1_572,
    [126.4216293, 37.4397369, 126.970981, 37.5952799],
    "cf8c90fa8eb04b0f966473e848e04c7b3e14e36ffbde4da50042a5d792b72484",
  ],
  [
    "gtx-a",
    17_443_066,
    5,
    "2026-05-17T11:25:14Z",
    "train",
    null,
    "#AB087D",
    110,
    4,
    "c2460ec5ae179e97c762ed1698f3fc47fcc39e4ad3ee40c50125dbddda3075cc",
    20,
    439,
    [126.7279557, 37.1984804, 127.1207928, 37.7161385],
    "c038d5a4286ad90a93e4f4f690f8ef234d067d05a2ee22d52c78735edd6eb398",
  ],
] as const;

function sha256(bytes: Uint8Array): string {
  return createHash("sha256").update(bytes).digest("hex");
}

function isDeeplyFrozen(value: unknown, seen = new Set<object>()): boolean {
  if (typeof value !== "object" || value === null || seen.has(value)) {
    return true;
  }

  if (!Object.isFrozen(value)) return false;
  seen.add(value);

  return Reflect.ownKeys(value).every((key) =>
    isDeeplyFrozen(Reflect.get(value, key), seen),
  );
}

function runNode(source: string): string {
  return execFileSync(
    process.execPath,
    ["--input-type=module", "--eval", source],
    { encoding: "utf8" },
  ).trim();
}

type HostileMode =
  | "root-version"
  | "child-route"
  | "excluded-child"
  | "way-tag"
  | "coordinate"
  | "missing-geometry"
  | "platform-role"
  | `extra-root:${string}`;

function generatorFailure(mode: HostileMode): string {
  return runNode(`
    import { readFileSync } from "node:fs";
    import { gunzipSync, gzipSync } from "node:zlib";
    const { buildUrbanRailwaySupplement } = await import(${JSON.stringify(GENERATOR.href)});
    const snapshot = JSON.parse(gunzipSync(readFileSync(new URL(${JSON.stringify(SNAPSHOT.href)}))).toString("utf8"));
    const mode = ${JSON.stringify(mode)};
    const find = (type, id) => {
      const element = snapshot.elements.find((candidate) => candidate.type === type && candidate.id === id);
      if (element === undefined) throw new Error("Missing hostile fixture element.");
      return element;
    };

    if (mode === "root-version") {
      find("relation", 8691899).version += 1;
    } else if (mode === "child-route") {
      find("relation", 16665711).tags.route = "bus";
    } else if (mode === "excluded-child") {
      find("relation", 16665711).tags.route = "railway";
    } else if (mode === "way-tag") {
      find("way", 941440390).tags.railway = "platform";
    } else if (mode === "coordinate") {
      find("way", 941440390).geometry[0] = [181, 37];
    } else if (mode === "missing-geometry") {
      delete find("way", 941440390).geometry;
    } else if (mode === "platform-role") {
      find("relation", 16665711).members.push({ type: "way", ref: 941440390, role: "platform" });
    } else if (mode.startsWith("extra-root:")) {
      const ref = mode.slice("extra-root:".length);
      snapshot.elements.push({
        type: "relation",
        id: 90000000 + ref.length,
        version: 1,
        timestamp: "2026-09-08T03:15:28Z",
        tags: {
          type: "route_master",
          route_master: "train",
          route: "train",
          network: "대한민국 일반철도",
          ref,
          colour: "#111111"
        },
        members: []
      });
    } else {
      throw new Error("Unknown hostile fixture mode.");
    }

    try {
      buildUrbanRailwaySupplement(gzipSync(Buffer.from(JSON.stringify(snapshot) + "\\n", "utf8"), { level: 9 }));
      console.log("UNEXPECTED_PASS");
    } catch (error) {
      console.log(error instanceof Error ? error.message : String(error));
    }
  `);
}

describe("urban railway route-relation supplement v2", () => {
  it("pins the exact 11-route contract, colours, geometry and recursive immutability", () => {
    const presentation = MAP_THEME_URBAN_RAILWAY_PRESENTATION_V2;

    expect(presentation).toMatchObject({
      revision: "kr-capital-urban-railway-route-relation-v2",
      geometry: "line",
      source: {
        id: "pinpop-urban-railway-routes-v2",
        type: "geojson",
        attribution: "© OpenStreetMap contributors",
        maxzoom: 18,
        buffer: 128,
        tolerance: 0.375,
        lineMetrics: false,
        generateId: false,
      },
      visualRecipeRole: "subway-route",
      order: "before-subway",
    });
    expect(MAP_THEME_URBAN_RAILWAY_ROUTE_KEYS).toEqual(
      EXPECTED_ROUTE_TUPLES.map(([routeKey]) => routeKey),
    );
    expect(
      presentation.routes.map((route) => [
        route.routeKey,
        route.rootRelationId,
        route.rootRelationVersion,
        route.rootRelationTimestamp,
        route.expectedRouteMaster,
        route.expectedRef,
        route.colour,
        route.priority,
        route.childRelationCount,
        route.childRelationSetSha256,
        route.featureCount,
        route.coordinateCount,
        route.bbox,
        route.routeOutputSha256,
      ]),
    ).toEqual(EXPECTED_ROUTE_TUPLES);
    expect(new Set(presentation.routes.map((route) => route.colour)).size).toBe(
      11,
    );
    expect(presentation.routes.map((route) => route.colour)).not.toContain(
      "#159BC6",
    );
    expect(isDeeplyFrozen(presentation)).toBe(true);
  });

  it("accepts only the exact LineString runtime schema and deterministic route order", () => {
    const { features } = MAP_THEME_URBAN_RAILWAY_PRESENTATION_V2.source.data;
    const featureCountByRoute = new Map<string, number>();
    const coordinateCountByRoute = new Map<string, number>();
    let previousPriority = 0;

    expect(features).toHaveLength(2_834);

    for (const feature of features) {
      expect(Object.keys(feature).sort()).toEqual([
        "geometry",
        "properties",
        "type",
      ]);
      expect(Object.keys(feature.properties).sort()).toEqual([
        "colour",
        "priority",
        "routeKey",
      ]);
      expect(Object.keys(feature.geometry).sort()).toEqual([
        "coordinates",
        "type",
      ]);
      expect(feature.type).toBe("Feature");
      expect(feature.geometry.type).toBe("LineString");
      expect(feature.geometry.coordinates.length).toBeGreaterThanOrEqual(2);
      expect(feature.properties.priority).toBeGreaterThanOrEqual(
        previousPriority,
      );
      previousPriority = feature.properties.priority;
      featureCountByRoute.set(
        feature.properties.routeKey,
        (featureCountByRoute.get(feature.properties.routeKey) ?? 0) + 1,
      );
      coordinateCountByRoute.set(
        feature.properties.routeKey,
        (coordinateCountByRoute.get(feature.properties.routeKey) ?? 0) +
          feature.geometry.coordinates.length,
      );

      for (const [index, position] of feature.geometry.coordinates.entries()) {
        expect(position).toHaveLength(2);
        expect(Number.isFinite(position[0])).toBe(true);
        expect(Number.isFinite(position[1])).toBe(true);

        if (index > 0) {
          expect(position).not.toEqual(feature.geometry.coordinates[index - 1]);
        }
      }
    }

    expect(
      MAP_THEME_URBAN_RAILWAY_PRESENTATION_V2.routes.map((route) => [
        route.routeKey,
        featureCountByRoute.get(route.routeKey),
        coordinateCountByRoute.get(route.routeKey),
      ]),
    ).toEqual(
      EXPECTED_ROUTE_TUPLES.map((tuple) => [tuple[0], tuple[10], tuple[11]]),
    );
    expect(
      features.reduce(
        (total, feature) => total + feature.geometry.coordinates.length,
        0,
      ),
    ).toBe(24_111);
  });

  it("pins query, canonical snapshot, runtime output and provenance identities", () => {
    const queryBytes = readFileSync(QUERY);
    const compressedSnapshotBytes = readFileSync(SNAPSHOT);
    const outputBytes = readFileSync(RUNTIME_DATA);
    const provenanceBytes = readFileSync(PROVENANCE);
    const provenance = MAP_THEME_URBAN_RAILWAY_PRESENTATION_V2.provenance;
    const snapshotIdentity = JSON.parse(
      runNode(`
        import { createHash } from "node:crypto";
        import { readFileSync } from "node:fs";
        import { gunzipSync } from "node:zlib";
        const snapshot = gunzipSync(readFileSync(new URL(${JSON.stringify(SNAPSHOT.href)})));
        console.log(JSON.stringify({
          byteLength: snapshot.length,
          sha256: createHash("sha256").update(snapshot).digest("hex")
        }));
      `),
    ) as { byteLength: number; sha256: string };

    expect(queryBytes).toHaveLength(306);
    expect(sha256(queryBytes)).toBe(
      "047cacfd1036601ff7a0dbd2606dd23369730b8065195a534a9adbc9879ec14a",
    );
    expect(compressedSnapshotBytes).toHaveLength(261_845);
    expect(sha256(compressedSnapshotBytes)).toBe(
      "de87bf36e3ac57ebd422641639a526bdbb4c1d94aa9d64c632e0a6a81cff6326",
    );
    expect(snapshotIdentity).toEqual({
      byteLength: 1_784_845,
      sha256:
        "1c1dec5bf19b96c1c1c000ba25f3aec38d2bfd8a56bd83eeb766af49ca66eb99",
    });
    expect(outputBytes).toHaveLength(1_001_267);
    expect(sha256(outputBytes)).toBe(
      "e445656ac06ba6afa7741a937f44320abf088ebc4c507d602883313e725d6dfb",
    );
    expect(sha256(provenanceBytes)).toBe(
      "390e3202b6cbfdacaf18416269d0bcc9d5fc0081038d10ae5ec225e3d63c4d38",
    );
    expect(provenance).toMatchObject({
      source: "OpenStreetMap",
      licenseId: "ODbL-1.0",
      attributionText: "© OpenStreetMap contributors",
      snapshotAt: "2026-09-08T03:15:28Z",
      querySha256: sha256(queryBytes),
      canonicalSnapshotSha256: snapshotIdentity.sha256,
      canonicalSnapshotGzipSha256: sha256(compressedSnapshotBytes),
      outputSha256: sha256(outputBytes),
      featureCount: 2_834,
      coordinateCount: 24_111,
    });
  });

  it("reproduces committed GeoJSON and provenance byte-for-byte with the offline generator", () => {
    const result = JSON.parse(
      runNode(`
        import { readFileSync } from "node:fs";
        const { buildUrbanRailwaySupplement } = await import(${JSON.stringify(GENERATOR.href)});
        const generated = buildUrbanRailwaySupplement(readFileSync(new URL(${JSON.stringify(SNAPSHOT.href)})));
        console.log(JSON.stringify({
          dataEqual: generated.geoJsonBytes.equals(readFileSync(new URL(${JSON.stringify(RUNTIME_DATA.href)}))),
          provenanceEqual: generated.provenanceBytes.equals(readFileSync(new URL(${JSON.stringify(PROVENANCE.href)})))
        }));
      `),
    ) as { dataEqual: boolean; provenanceEqual: boolean };

    expect(result).toEqual({ dataEqual: true, provenanceEqual: true });
  });

  it("fails closed on root, child-route, way and coordinate drift", () => {
    expect(generatorFailure("root-version")).toContain(
      "seoul-line-1 root relation does not match the approved tuple",
    );
    expect(generatorFailure("child-route")).toContain(
      "seoul-line-1 has an unapproved child route",
    );
    expect(generatorFailure("way-tag")).toContain(
      "seoul-line-1 has an unapproved railway way",
    );
    expect(generatorFailure("coordinate")).toContain(
      "is not a valid longitude/latitude position",
    );
    expect(generatorFailure("missing-geometry")).toContain(
      "has an unexpected shape",
    );
  });

  it("fails closed when repository runtime data contains an extra property", async () => {
    const hostileData = JSON.parse(
      JSON.stringify(MAP_THEME_URBAN_RAILWAY_PRESENTATION_V2.source.data),
    ) as {
      features: Array<{ properties: Record<string, unknown> }>;
    };
    hostileData.features[0]!.properties.unapproved = true;

    vi.resetModules();
    vi.doMock("./urban-railway-supplement-v2.json", () => ({
      default: hostileData,
    }));

    try {
      await expect(import("./urban-railway-supplement")).rejects.toThrow(
        "Invalid repository-owned urban railway supplement.",
      );
    } finally {
      vi.doUnmock("./urban-railway-supplement-v2.json");
      vi.resetModules();
    }
  });

  it("excludes route=railway, platform members and non-allowlisted service roots under the pinned identity", () => {
    expect(generatorFailure("excluded-child")).toContain(
      "seoul-line-1 child relation set drifted",
    );
    expect(generatorFailure("platform-role")).toContain(
      "canonical snapshot identity drifted",
    );

    for (const excludedRef of ["KTX", "SRT", "GENERAL", "FREIGHT", "YARD"]) {
      expect(generatorFailure(`extra-root:${excludedRef}`)).toContain(
        "canonical snapshot identity drifted",
      );
    }
  });

  it("keeps runtime code network-free and the generator off runtime/build hooks", () => {
    const runtimeSource = readFileSync(RUNTIME_SOURCE, { encoding: "utf8" });
    const generatorSource = readFileSync(GENERATOR, { encoding: "utf8" });
    const sharedIndex = readFileSync(SHARED_INDEX, { encoding: "utf8" });

    expect(runtimeSource).not.toMatch(
      /(?:node:|react|process\.env|globalThis|localStorage|sessionStorage|indexedDB|\bfetch\s*\(|XMLHttpRequest|WebSocket)/iu,
    );
    expect(generatorSource).not.toMatch(
      /from\s+["']node:(?:http|https|net|tls|dns|child_process)["']/u,
    );
    expect(generatorSource).not.toMatch(
      /(?:process\.env|\bfetch\s*\(|XMLHttpRequest|WebSocket|undici)/iu,
    );
    expect(sharedIndex).toContain(
      'export * from "./map/urban-railway-supplement";',
    );
  });
});
