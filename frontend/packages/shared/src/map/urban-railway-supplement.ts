import urbanRailwayDataDocument from "./urban-railway-supplement-v2.json";
import urbanRailwayProvenanceDocument from "./urban-railway-supplement-v2.provenance.json";

export type MapThemeUrbanRailwayRouteKey =
  | "seoul-line-1"
  | "seoul-line-3-ilsan"
  | "seoul-line-4-korail"
  | "gyeongui-jungang"
  | "gyeongchun"
  | "suin-bundang"
  | "shinbundang"
  | "gyeonggang"
  | "seohae"
  | "arex"
  | "gtx-a";

export type MapThemeUrbanRailwayRoute = Readonly<{
  routeKey: MapThemeUrbanRailwayRouteKey;
  rootType: "route_master";
  rootRelationId: number;
  rootRelationVersion: number;
  rootRelationTimestamp: string;
  expectedRouteMaster: "subway" | "train";
  expectedRef: string | null;
  expectedNetwork: "수도권 전철";
  colour: `#${string}`;
  priority: number;
  childRelationCount: number;
  childRelationSetSha256: string;
  featureCount: number;
  coordinateCount: number;
  bbox: readonly [west: number, south: number, east: number, north: number];
  routeOutputSha256: string;
}>;

export type MapThemeUrbanRailwaySnapshotProvenance = Readonly<{
  source: "OpenStreetMap";
  licenseId: "ODbL-1.0";
  licenseUrl: "https://opendatacommons.org/licenses/odbl/1-0/";
  attributionText: "© OpenStreetMap contributors";
  attributionUrl: "https://www.openstreetmap.org/copyright";
  snapshotAt: "2026-09-08T03:15:28Z";
  querySha256: "047cacfd1036601ff7a0dbd2606dd23369730b8065195a534a9adbc9879ec14a";
  rawFormat: "overpass-json";
  rawByteLength: 13300062;
  rawSha256: "0d87537320cd8264e2d02cffc6b88fbd398623846c6c4532153bb0d3e9e32ffc";
  canonicalSnapshotByteLength: 1784845;
  canonicalSnapshotSha256: "1c1dec5bf19b96c1c1c000ba25f3aec38d2bfd8a56bd83eeb766af49ca66eb99";
  canonicalSnapshotGzipByteLength: 261845;
  canonicalSnapshotGzipSha256: "de87bf36e3ac57ebd422641639a526bdbb4c1d94aa9d64c632e0a6a81cff6326";
  generatorRevision: "pinpop-osm-route-snapshot-v1";
  outputByteLength: 1001267;
  outputSha256: "e445656ac06ba6afa7741a937f44320abf088ebc4c507d602883313e725d6dfb";
  featureCount: 2834;
  coordinateCount: 24111;
}>;

export type MapThemeUrbanRailwayPosition = readonly [
  longitude: number,
  latitude: number,
];

export type MapThemeUrbanRailwayFeature = Readonly<{
  type: "Feature";
  properties: Readonly<{
    routeKey: MapThemeUrbanRailwayRouteKey;
    colour: `#${string}`;
    priority: number;
  }>;
  geometry: Readonly<{
    type: "LineString";
    coordinates: readonly MapThemeUrbanRailwayPosition[];
  }>;
}>;

export type MapThemeUrbanRailwayFeatureCollection = Readonly<{
  type: "FeatureCollection";
  features: readonly MapThemeUrbanRailwayFeature[];
}>;

export type MapThemeUrbanRailwayPresentationV2 = Readonly<{
  revision: "kr-capital-urban-railway-route-relation-v2";
  source: Readonly<{
    id: "pinpop-urban-railway-routes-v2";
    type: "geojson";
    data: MapThemeUrbanRailwayFeatureCollection;
    attribution: "© OpenStreetMap contributors";
    maxzoom: 18;
    buffer: 128;
    tolerance: 0.375;
    lineMetrics: false;
    generateId: false;
  }>;
  geometry: "line";
  routes: readonly MapThemeUrbanRailwayRoute[];
  provenance: MapThemeUrbanRailwaySnapshotProvenance;
  visualRecipeRole: "subway-route";
  order: "before-subway";
}>;

const MAX_OUTPUT_BYTES = 3_145_728;
const MAX_OUTPUT_FEATURES = 8_192;
const MAX_OUTPUT_COORDINATES = 250_000;
const ROUTE_KEYS = Object.freeze([
  "seoul-line-1",
  "seoul-line-3-ilsan",
  "seoul-line-4-korail",
  "gyeongui-jungang",
  "gyeongchun",
  "suin-bundang",
  "shinbundang",
  "gyeonggang",
  "seohae",
  "arex",
  "gtx-a",
] as const satisfies readonly MapThemeUrbanRailwayRouteKey[]);

export const MAP_THEME_URBAN_RAILWAY_ROUTE_KEYS = ROUTE_KEYS;

const EXPECTED_ROUTES = [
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

const EXPECTED_PROVENANCE = {
  source: "OpenStreetMap",
  licenseId: "ODbL-1.0",
  licenseUrl: "https://opendatacommons.org/licenses/odbl/1-0/",
  attributionText: "© OpenStreetMap contributors",
  attributionUrl: "https://www.openstreetmap.org/copyright",
  snapshotAt: "2026-09-08T03:15:28Z",
  querySha256:
    "047cacfd1036601ff7a0dbd2606dd23369730b8065195a534a9adbc9879ec14a",
  rawFormat: "overpass-json",
  rawByteLength: 13_300_062,
  rawSha256: "0d87537320cd8264e2d02cffc6b88fbd398623846c6c4532153bb0d3e9e32ffc",
  canonicalSnapshotByteLength: 1_784_845,
  canonicalSnapshotSha256:
    "1c1dec5bf19b96c1c1c000ba25f3aec38d2bfd8a56bd83eeb766af49ca66eb99",
  canonicalSnapshotGzipByteLength: 261_845,
  canonicalSnapshotGzipSha256:
    "de87bf36e3ac57ebd422641639a526bdbb4c1d94aa9d64c632e0a6a81cff6326",
  generatorRevision: "pinpop-osm-route-snapshot-v1",
  outputByteLength: 1_001_267,
  outputSha256:
    "e445656ac06ba6afa7741a937f44320abf088ebc4c507d602883313e725d6dfb",
  featureCount: 2_834,
  coordinateCount: 24_111,
} as const satisfies MapThemeUrbanRailwaySnapshotProvenance;

function invalid(): never {
  throw new Error("Invalid repository-owned urban railway supplement.");
}

function isRecord(value: unknown): value is Record<string, unknown> {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return false;
  }

  const prototype = Object.getPrototypeOf(value);
  return prototype === Object.prototype || prototype === null;
}

function exactKeys(value: Record<string, unknown>, keys: readonly string[]) {
  const actual = Object.keys(value).sort();
  const expected = [...keys].sort();

  if (
    actual.length !== expected.length ||
    actual.some((key, index) => key !== expected[index])
  ) {
    invalid();
  }
}

function samePlainData(left: unknown, right: unknown): boolean {
  if (Object.is(left, right)) return true;

  if (Array.isArray(left) || Array.isArray(right)) {
    return (
      Array.isArray(left) &&
      Array.isArray(right) &&
      left.length === right.length &&
      left.every((entry, index) => samePlainData(entry, right[index]))
    );
  }

  if (!isRecord(left) || !isRecord(right)) return false;
  const leftKeys = Object.keys(left).sort();
  const rightKeys = Object.keys(right).sort();

  return (
    leftKeys.length === rightKeys.length &&
    leftKeys.every(
      (key, index) =>
        key === rightKeys[index] && samePlainData(left[key], right[key]),
    )
  );
}

function deepFreezePlainData<T>(value: T): T {
  if (Array.isArray(value)) {
    for (const entry of value) deepFreezePlainData(entry);
    return Object.freeze(value) as T;
  }

  if (isRecord(value)) {
    for (const entry of Object.values(value)) deepFreezePlainData(entry);
    return Object.freeze(value) as T;
  }

  return value;
}

function expectedRoute(
  tuple: (typeof EXPECTED_ROUTES)[number],
): MapThemeUrbanRailwayRoute {
  return {
    routeKey: tuple[0],
    rootType: "route_master",
    rootRelationId: tuple[1],
    rootRelationVersion: tuple[2],
    rootRelationTimestamp: tuple[3],
    expectedRouteMaster: tuple[4],
    expectedRef: tuple[5],
    expectedNetwork: "수도권 전철",
    colour: tuple[6],
    priority: tuple[7],
    childRelationCount: tuple[8],
    childRelationSetSha256: tuple[9],
    featureCount: tuple[10],
    coordinateCount: tuple[11],
    bbox: tuple[12],
    routeOutputSha256: tuple[13],
  };
}

function validateProvenanceDocument(value: unknown): Readonly<{
  routes: readonly MapThemeUrbanRailwayRoute[];
  provenance: MapThemeUrbanRailwaySnapshotProvenance;
}> {
  if (!isRecord(value)) invalid();
  exactKeys(value, ["schema", "routes", "provenance"]);
  const rawRoutes = value.routes;

  if (
    value.schema !== "pinpop-urban-railway-supplement-provenance-v2" ||
    !Array.isArray(rawRoutes) ||
    rawRoutes.length !== EXPECTED_ROUTES.length ||
    !isRecord(value.provenance) ||
    !samePlainData(value.provenance, EXPECTED_PROVENANCE)
  ) {
    invalid();
  }

  const routes = EXPECTED_ROUTES.map(expectedRoute);

  if (routes.some((route, index) => !samePlainData(rawRoutes[index], route))) {
    invalid();
  }

  return { routes, provenance: EXPECTED_PROVENANCE };
}

function validateGeoJson(
  value: unknown,
  routes: readonly MapThemeUrbanRailwayRoute[],
): MapThemeUrbanRailwayFeatureCollection {
  if (!isRecord(value)) invalid();
  exactKeys(value, ["type", "features"]);

  if (
    value.type !== "FeatureCollection" ||
    !Array.isArray(value.features) ||
    value.features.length !== EXPECTED_PROVENANCE.featureCount ||
    value.features.length > MAX_OUTPUT_FEATURES ||
    EXPECTED_PROVENANCE.outputByteLength > MAX_OUTPUT_BYTES
  ) {
    invalid();
  }

  const routeByKey = new Map(routes.map((route) => [route.routeKey, route]));
  const routeMetrics = new Map(
    routes.map((route) => [
      route.routeKey,
      {
        features: 0,
        coordinates: 0,
        west: Infinity,
        south: Infinity,
        east: -Infinity,
        north: -Infinity,
      },
    ]),
  );
  const features: MapThemeUrbanRailwayFeature[] = [];
  let coordinateCount = 0;
  let priorPriority = -Infinity;

  for (const rawFeature of value.features) {
    if (!isRecord(rawFeature)) invalid();
    exactKeys(rawFeature, ["type", "properties", "geometry"]);

    if (
      rawFeature.type !== "Feature" ||
      !isRecord(rawFeature.properties) ||
      !isRecord(rawFeature.geometry)
    ) {
      invalid();
    }

    exactKeys(rawFeature.properties, ["routeKey", "colour", "priority"]);
    exactKeys(rawFeature.geometry, ["type", "coordinates"]);
    const route = routeByKey.get(
      rawFeature.properties.routeKey as MapThemeUrbanRailwayRouteKey,
    );

    if (
      route === undefined ||
      rawFeature.properties.colour !== route.colour ||
      rawFeature.properties.priority !== route.priority ||
      route.priority < priorPriority ||
      rawFeature.geometry.type !== "LineString" ||
      !Array.isArray(rawFeature.geometry.coordinates) ||
      rawFeature.geometry.coordinates.length < 2
    ) {
      invalid();
    }

    priorPriority = route.priority;
    const coordinates: MapThemeUrbanRailwayPosition[] = [];
    const metrics = routeMetrics.get(route.routeKey)!;

    for (const rawPosition of rawFeature.geometry.coordinates) {
      if (
        !Array.isArray(rawPosition) ||
        rawPosition.length !== 2 ||
        !Number.isFinite(rawPosition[0]) ||
        !Number.isFinite(rawPosition[1]) ||
        rawPosition[0] < -180 ||
        rawPosition[0] > 180 ||
        rawPosition[1] < -90 ||
        rawPosition[1] > 90
      ) {
        invalid();
      }

      const previous = coordinates.at(-1);
      if (
        previous !== undefined &&
        previous[0] === rawPosition[0] &&
        previous[1] === rawPosition[1]
      ) {
        invalid();
      }

      const position: MapThemeUrbanRailwayPosition = [
        rawPosition[0],
        rawPosition[1],
      ];
      coordinates.push(position);
      coordinateCount += 1;
      metrics.coordinates += 1;
      metrics.west = Math.min(metrics.west, position[0]);
      metrics.south = Math.min(metrics.south, position[1]);
      metrics.east = Math.max(metrics.east, position[0]);
      metrics.north = Math.max(metrics.north, position[1]);
    }

    metrics.features += 1;
    features.push({
      type: "Feature",
      properties: {
        routeKey: route.routeKey,
        colour: route.colour,
        priority: route.priority,
      },
      geometry: { type: "LineString", coordinates },
    });
  }

  if (
    coordinateCount !== EXPECTED_PROVENANCE.coordinateCount ||
    coordinateCount > MAX_OUTPUT_COORDINATES
  ) {
    invalid();
  }

  for (const route of routes) {
    const metrics = routeMetrics.get(route.routeKey)!;
    const bbox = [metrics.west, metrics.south, metrics.east, metrics.north];

    if (
      metrics.features !== route.featureCount ||
      metrics.coordinates !== route.coordinateCount ||
      !samePlainData(bbox, route.bbox)
    ) {
      invalid();
    }
  }

  return { type: "FeatureCollection", features };
}

const validatedProvenance = validateProvenanceDocument(
  urbanRailwayProvenanceDocument as unknown,
);
const validatedData = validateGeoJson(
  urbanRailwayDataDocument as unknown,
  validatedProvenance.routes,
);

export const MAP_THEME_URBAN_RAILWAY_PRESENTATION_V2 = deepFreezePlainData({
  revision: "kr-capital-urban-railway-route-relation-v2",
  source: {
    id: "pinpop-urban-railway-routes-v2",
    type: "geojson",
    data: validatedData,
    attribution: "© OpenStreetMap contributors",
    maxzoom: 18,
    buffer: 128,
    tolerance: 0.375,
    lineMetrics: false,
    generateId: false,
  },
  geometry: "line",
  routes: validatedProvenance.routes,
  provenance: validatedProvenance.provenance,
  visualRecipeRole: "subway-route",
  order: "before-subway",
}) satisfies MapThemeUrbanRailwayPresentationV2;
