import { createHash } from "node:crypto";
import { readFileSync, writeFileSync } from "node:fs";
import { resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { gunzipSync } from "node:zlib";

const SNAPSHOT_AT = "2026-09-08T03:15:28Z";
const NETWORK = "수도권 전철";
const QUERY_SHA256 =
  "047cacfd1036601ff7a0dbd2606dd23369730b8065195a534a9adbc9879ec14a";
const RAW_BYTE_LENGTH = 13_300_062;
const RAW_SHA256 =
  "0d87537320cd8264e2d02cffc6b88fbd398623846c6c4532153bb0d3e9e32ffc";
const SNAPSHOT_BYTE_LENGTH = 1_784_845;
const SNAPSHOT_SHA256 =
  "1c1dec5bf19b96c1c1c000ba25f3aec38d2bfd8a56bd83eeb766af49ca66eb99";
const SNAPSHOT_GZIP_BYTE_LENGTH = 261_845;
const SNAPSHOT_GZIP_SHA256 =
  "de87bf36e3ac57ebd422641639a526bdbb4c1d94aa9d64c632e0a6a81cff6326";
const OUTPUT_BYTE_LENGTH = 1_001_267;
const OUTPUT_SHA256 =
  "e445656ac06ba6afa7741a937f44320abf088ebc4c507d602883313e725d6dfb";
const OUTPUT_FEATURE_COUNT = 2_834;
const OUTPUT_COORDINATE_COUNT = 24_111;
const MAX_OUTPUT_BYTES = 3_145_728;
const MAX_OUTPUT_FEATURES = 8_192;
const MAX_OUTPUT_COORDINATES = 250_000;
const MAX_SNAPSHOT_ELEMENTS = 16_384;
const ALLOWED_CHILD_ROUTE_KINDS = new Set(["train", "subway", "light_rail"]);
const EXCLUDED_CHILD_ROUTE_KINDS = new Set(["railway", "tracks"]);
const ALLOWED_WAY_ROLES = new Set(["", "forward", "backward"]);
const ALLOWED_RAILWAY_TAGS = new Set(["rail", "subway", "light_rail"]);
const RELATION_TAG_KEYS = new Set([
  "type",
  "route_master",
  "route",
  "network",
  "ref",
  "colour",
]);
const WAY_TAG_KEYS = new Set(["railway", "service", "usage", "construction"]);

const ROUTE_DEFINITIONS = Object.freeze([
  {
    routeKey: "seoul-line-1",
    priority: 10,
    colour: "#004A85",
    rootRelationId: 8_691_899,
    rootRelationVersion: 68,
    rootRelationTimestamp: "2026-05-11T12:04:24Z",
    expectedRouteMaster: "subway",
    expectedRef: "1",
    childRelationCount: 93,
    childRelationSetSha256:
      "7f2bc55d6f0288142cb2223d0f4b47585288e8c4121ecbbd12af751a5ba97f2e",
    featureCount: 915,
    coordinateCount: 7_551,
    bbox: [126.6170183, 36.768316, 127.1504142, 38.1004613],
    routeOutputSha256:
      "aad1f1c4bd491e4f14f7a17bdcfd4c7a3630d203696c9901e605c19ccb1e4acc",
  },
  {
    routeKey: "seoul-line-3-ilsan",
    priority: 20,
    colour: "#ED6C00",
    rootRelationId: 7_879_839,
    rootRelationVersion: 12,
    rootRelationTimestamp: "2026-07-05T03:08:10Z",
    expectedRouteMaster: "subway",
    expectedRef: "3",
    childRelationCount: 2,
    childRelationSetSha256:
      "56dbc6eadbe551780cf349144bd1ef34a9caca29095fb890eb46e48159ff63f2",
    featureCount: 62,
    coordinateCount: 1_109,
    bbox: [126.7474578, 37.4824873, 127.1283544, 37.6762005],
    routeOutputSha256:
      "939982c7934532ae0e1c5aab9ef62bf88aeb0484ec6781ae29e7e1c35453c297",
  },
  {
    routeKey: "seoul-line-4-korail",
    priority: 30,
    colour: "#009BCE",
    rootRelationId: 7_625_893,
    rootRelationVersion: 25,
    rootRelationTimestamp: "2026-02-19T05:26:42Z",
    expectedRouteMaster: "subway",
    expectedRef: "4",
    childRelationCount: 27,
    childRelationSetSha256:
      "335bcc73b1df4157115d5478ad90084f076ed7202205fa8f7fef667241e0a81a",
    featureCount: 164,
    coordinateCount: 1_994,
    bbox: [126.7365925, 37.3023879, 127.2036538, 37.7212032],
    routeOutputSha256:
      "672ca1896e24cbfdab83c5b8979796972fe897ddabd43dfd1501defa323a33d7",
  },
  {
    routeKey: "gyeongui-jungang",
    priority: 40,
    colour: "#6AC2B3",
    rootRelationId: 8_667_957,
    rootRelationVersion: 20,
    rootRelationTimestamp: "2026-07-17T19:00:38Z",
    expectedRouteMaster: "train",
    expectedRef: "경의·중앙",
    childRelationCount: 10,
    childRelationSetSha256:
      "1f0bcfb63d94d84528439c98b7c1496246393667ab639da8f0824b202d92d01a",
    featureCount: 628,
    coordinateCount: 4_549,
    bbox: [126.7084359, 37.4674107, 127.6288612, 37.8990505],
    routeOutputSha256:
      "50c3230828f86ddb49975f6904d6f18606550ba9561d3ab3513431affa48bbe5",
  },
  {
    routeKey: "gyeongchun",
    priority: 50,
    colour: "#007A62",
    rootRelationId: 8_656_365,
    rootRelationVersion: 17,
    rootRelationTimestamp: "2026-07-17T19:00:38Z",
    expectedRouteMaster: "train",
    expectedRef: "경춘",
    childRelationCount: 6,
    childRelationSetSha256:
      "312a9fc07e179154c54fb2e7982a6491717a49cc6f2da6f35385287344ad6f36",
    featureCount: 365,
    coordinateCount: 2_249,
    bbox: [127.0480007, 37.5807488, 127.7340064, 37.8845276],
    routeOutputSha256:
      "2ce8d85551be798187982c4c98bb39d8817092622b53ef5d01a294185f77b7ce",
  },
  {
    routeKey: "suin-bundang",
    priority: 60,
    colour: "#ECA300",
    rootRelationId: 11_619_514,
    rootRelationVersion: 26,
    rootRelationTimestamp: "2026-05-17T05:53:31Z",
    expectedRouteMaster: "train",
    expectedRef: "수인·분당",
    childRelationCount: 24,
    childRelationSetSha256:
      "cb50281808ec806f1f9203ad08de79a1ab45b8ada2509ebca51fefded6d9e4bf",
    featureCount: 299,
    coordinateCount: 2_684,
    bbox: [126.6173267, 37.2407824, 127.1294947, 37.5808603],
    routeOutputSha256:
      "3e870afd3248fffdc5e352840b5d47b6859d70c774c43bedd44d4b56bf56639b",
  },
  {
    routeKey: "shinbundang",
    priority: 70,
    colour: "#B81B30",
    rootRelationId: 7_728_256,
    rootRelationVersion: 15,
    rootRelationTimestamp: "2026-02-26T19:08:36Z",
    expectedRouteMaster: "subway",
    expectedRef: "326",
    childRelationCount: 2,
    childRelationSetSha256:
      "727f9b268891c8d9f3faf283272ec9b480920eb89d1e1d4eda8949a0fd25474c",
    featureCount: 19,
    coordinateCount: 531,
    bbox: [127.0195885, 37.2858004, 127.1112779, 37.5157525],
    routeOutputSha256:
      "db110ecbcc30a02174f6fd6a36c20c8b1c9913f4d15b11725299fbce742a6ce8",
  },
  {
    routeKey: "gyeonggang",
    priority: 80,
    colour: "#0B318F",
    rootRelationId: 8_735_483,
    rootRelationVersion: 15,
    rootRelationTimestamp: "2026-05-13T11:31:52Z",
    expectedRouteMaster: "subway",
    expectedRef: "경강",
    childRelationCount: 4,
    childRelationSetSha256:
      "3355554af3a6f9093595d8d39ed8e5d287044cd703e85d6ee8bcb22c32288520",
    featureCount: 143,
    coordinateCount: 764,
    bbox: [127.1115664, 37.2572018, 127.629459, 37.4134955],
    routeOutputSha256:
      "f924b48860c4cb5a26829bbf98b3b3a93f09a094c4de5596bb20a4ae522e4491",
  },
  {
    routeKey: "seohae",
    priority: 90,
    colour: "#5EAC41",
    rootRelationId: 8_725_316,
    rootRelationVersion: 18,
    rootRelationTimestamp: "2026-05-15T07:34:23Z",
    expectedRouteMaster: "train",
    expectedRef: "서해",
    childRelationCount: 4,
    childRelationSetSha256:
      "feba024ab546aee4b0252f477f9ec4ddb2b124e994b061bc78b6dc227326bb21",
    featureCount: 58,
    coordinateCount: 669,
    bbox: [126.7698544, 37.3025413, 126.8308442, 37.6821094],
    routeOutputSha256:
      "cf7bb619467bcf8c1c62ba3b796aa574e3ba37cdb3bfade2fa862f558ca2ac7e",
  },
  {
    routeKey: "arex",
    priority: 100,
    colour: "#0079AC",
    rootRelationId: 7_919_001,
    rootRelationVersion: 24,
    rootRelationTimestamp: "2026-06-04T12:39:26Z",
    expectedRouteMaster: "train",
    expectedRef: "공항철도",
    childRelationCount: 2,
    childRelationSetSha256:
      "ddfe14912f3ac11e1670a00373d92b2daf8e14956758eb06761cfac67819785f",
    featureCount: 161,
    coordinateCount: 1_572,
    bbox: [126.4216293, 37.4397369, 126.970981, 37.5952799],
    routeOutputSha256:
      "cf8c90fa8eb04b0f966473e848e04c7b3e14e36ffbde4da50042a5d792b72484",
  },
  {
    routeKey: "gtx-a",
    priority: 110,
    colour: "#AB087D",
    rootRelationId: 17_443_066,
    rootRelationVersion: 5,
    rootRelationTimestamp: "2026-05-17T11:25:14Z",
    expectedRouteMaster: "train",
    expectedRef: null,
    childRelationCount: 4,
    childRelationSetSha256:
      "c2460ec5ae179e97c762ed1698f3fc47fcc39e4ad3ee40c50125dbddda3075cc",
    featureCount: 20,
    coordinateCount: 439,
    bbox: [126.7279557, 37.1984804, 127.1207928, 37.7161385],
    routeOutputSha256:
      "c038d5a4286ad90a93e4f4f690f8ef234d067d05a2ee22d52c78735edd6eb398",
  },
]);

function sha256(value) {
  return createHash("sha256").update(value).digest("hex");
}

function fail(message) {
  throw new Error(`Urban railway supplement generation failed: ${message}`);
}

function isPlainObject(value) {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return false;
  }

  const prototype = Object.getPrototypeOf(value);
  return prototype === Object.prototype || prototype === null;
}

function assertPlainObject(value, label) {
  if (!isPlainObject(value)) fail(`${label} must be a plain object.`);
  return value;
}

function assertExactKeys(value, expectedKeys, label) {
  const actualKeys = Object.keys(value).sort();
  const sortedExpectedKeys = [...expectedKeys].sort();

  if (
    actualKeys.length !== sortedExpectedKeys.length ||
    actualKeys.some((key, index) => key !== sortedExpectedKeys[index])
  ) {
    fail(`${label} has an unexpected shape.`);
  }
}

function assertSafePositiveInteger(value, label) {
  if (!Number.isSafeInteger(value) || value <= 0) {
    fail(`${label} must be a positive safe integer.`);
  }
}

function assertTimestamp(value, label) {
  if (
    typeof value !== "string" ||
    !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/u.test(value)
  ) {
    fail(`${label} must be a canonical UTC timestamp.`);
  }
}

function assertTagRecord(value, allowedKeys, label) {
  const tags = assertPlainObject(value, label);

  for (const [key, tagValue] of Object.entries(tags)) {
    if (!allowedKeys.has(key) || typeof tagValue !== "string") {
      fail(`${label} contains an unsupported tag.`);
    }
  }

  return tags;
}

function assertPosition(value, label) {
  if (
    !Array.isArray(value) ||
    value.length !== 2 ||
    !Number.isFinite(value[0]) ||
    !Number.isFinite(value[1]) ||
    value[0] < -180 ||
    value[0] > 180 ||
    value[1] < -90 ||
    value[1] > 90
  ) {
    fail(`${label} is not a valid longitude/latitude position.`);
  }

  return [value[0], value[1]];
}

function readSnapshot(snapshotBytes) {
  let parsed;

  try {
    parsed = JSON.parse(snapshotBytes.toString("utf8"));
  } catch {
    fail("canonical snapshot is not valid JSON.");
  }

  const snapshot = assertPlainObject(parsed, "snapshot");
  assertExactKeys(snapshot, ["schema", "snapshotAt", "elements"], "snapshot");

  if (
    snapshot.schema !== "pinpop-osm-route-snapshot-v1" ||
    snapshot.snapshotAt !== SNAPSHOT_AT ||
    !Array.isArray(snapshot.elements) ||
    snapshot.elements.length === 0 ||
    snapshot.elements.length > MAX_SNAPSHOT_ELEMENTS
  ) {
    fail("canonical snapshot header is invalid.");
  }

  const elements = [];
  const identities = new Set();

  for (const [index, rawElement] of snapshot.elements.entries()) {
    const element = assertPlainObject(rawElement, `element[${index}]`);
    const label = `element[${index}]`;

    if (element.type !== "relation" && element.type !== "way") {
      fail(`${label} has an unsupported type.`);
    }

    assertSafePositiveInteger(element.id, `${label}.id`);
    assertSafePositiveInteger(element.version, `${label}.version`);
    assertTimestamp(element.timestamp, `${label}.timestamp`);

    const identity = `${element.type}:${element.id}`;
    if (identities.has(identity)) fail(`${identity} is duplicated.`);
    identities.add(identity);

    if (element.type === "relation") {
      assertExactKeys(
        element,
        ["type", "id", "version", "timestamp", "tags", "members"],
        label,
      );
      const tags = assertTagRecord(
        element.tags,
        RELATION_TAG_KEYS,
        `${label}.tags`,
      );

      if (!Array.isArray(element.members)) {
        fail(`${label}.members must be an array.`);
      }

      const members = element.members.map((rawMember, memberIndex) => {
        const member = assertPlainObject(
          rawMember,
          `${label}.members[${memberIndex}]`,
        );
        assertExactKeys(
          member,
          ["type", "ref", "role"],
          `${label}.members[${memberIndex}]`,
        );

        if (
          !["node", "way", "relation"].includes(member.type) ||
          !Number.isSafeInteger(member.ref) ||
          member.ref <= 0 ||
          typeof member.role !== "string"
        ) {
          fail(`${label}.members[${memberIndex}] is invalid.`);
        }

        return member;
      });

      elements.push({ ...element, tags, members });
      continue;
    }

    assertExactKeys(
      element,
      ["type", "id", "version", "timestamp", "tags", "geometry"],
      label,
    );
    const tags = assertTagRecord(element.tags, WAY_TAG_KEYS, `${label}.tags`);

    if (!Array.isArray(element.geometry)) {
      fail(`${label}.geometry must be an array.`);
    }

    const geometry = element.geometry.map((position, positionIndex) =>
      assertPosition(position, `${label}.geometry[${positionIndex}]`),
    );
    elements.push({ ...element, tags, geometry });
  }

  return { schema: snapshot.schema, snapshotAt: snapshot.snapshotAt, elements };
}

function sameTuple(left, right) {
  return (
    left.length === right.length &&
    left.every((value, index) => Object.is(value, right[index]))
  );
}

function buildRoute(definition, elementByIdentity) {
  const root = elementByIdentity.get(`relation:${definition.rootRelationId}`);

  if (
    root === undefined ||
    root.type !== "relation" ||
    root.version !== definition.rootRelationVersion ||
    root.timestamp !== definition.rootRelationTimestamp ||
    root.tags.type !== "route_master" ||
    root.tags.route_master !== definition.expectedRouteMaster ||
    root.tags.network !== NETWORK ||
    root.tags.colour !== definition.colour ||
    (definition.expectedRef === null
      ? Object.hasOwn(root.tags, "ref")
      : root.tags.ref !== definition.expectedRef)
  ) {
    fail(
      `${definition.routeKey} root relation does not match the approved tuple.`,
    );
  }

  const children = [];
  const childIds = new Set();

  for (const member of root.members) {
    if (
      member.type !== "relation" ||
      (member.role !== "" && member.role !== "route")
    ) {
      continue;
    }

    const child = elementByIdentity.get(`relation:${member.ref}`);

    if (child === undefined || child.type !== "relation") {
      fail(`${definition.routeKey} has a missing child relation.`);
    }

    if (
      child.tags.type === "route" &&
      EXCLUDED_CHILD_ROUTE_KINDS.has(child.tags.route)
    ) {
      continue;
    }

    if (child.tags.type === "public_transport") {
      continue;
    }

    if (
      child.tags.type !== "route" ||
      !ALLOWED_CHILD_ROUTE_KINDS.has(child.tags.route) ||
      child.tags.network !== NETWORK ||
      child.tags.colour !== definition.colour
    ) {
      fail(`${definition.routeKey} has an unapproved child route.`);
    }

    if (childIds.has(child.id)) {
      fail(`${definition.routeKey} has a duplicate child relation.`);
    }

    childIds.add(child.id);
    children.push(child);
  }

  children.sort((left, right) => left.id - right.id);
  const childDigestInput = Buffer.from(
    `${children.map((child) => `${child.id}:${child.version}`).join("\n")}\n`,
    "utf8",
  );

  if (
    children.length !== definition.childRelationCount ||
    sha256(childDigestInput) !== definition.childRelationSetSha256
  ) {
    fail(`${definition.routeKey} child relation set drifted.`);
  }

  const wayIds = new Set();

  for (const child of children) {
    for (const member of child.members) {
      if (member.type !== "way" || !ALLOWED_WAY_ROLES.has(member.role)) {
        continue;
      }

      const way = elementByIdentity.get(`way:${member.ref}`);

      if (way === undefined || way.type !== "way") {
        fail(`${definition.routeKey} has a missing way member.`);
      }

      if (!ALLOWED_RAILWAY_TAGS.has(way.tags.railway)) {
        fail(`${definition.routeKey} has an unapproved railway way.`);
      }

      wayIds.add(way.id);
    }
  }

  const features = [];
  const allPositions = [];

  for (const wayId of [...wayIds].sort((left, right) => left - right)) {
    const way = elementByIdentity.get(`way:${wayId}`);
    const coordinates = [];

    for (const position of way.geometry) {
      const previous = coordinates.at(-1);

      if (
        previous === undefined ||
        previous[0] !== position[0] ||
        previous[1] !== position[1]
      ) {
        coordinates.push(position);
      }
    }

    if (coordinates.length < 2) {
      fail(
        `${definition.routeKey} contains a line with fewer than two positions.`,
      );
    }

    allPositions.push(...coordinates);
    features.push({
      type: "Feature",
      properties: {
        routeKey: definition.routeKey,
        colour: definition.colour,
        priority: definition.priority,
      },
      geometry: { type: "LineString", coordinates },
    });
  }

  const routeCollectionBytes = Buffer.from(
    `${JSON.stringify({ type: "FeatureCollection", features })}\n`,
    "utf8",
  );
  const bbox = [
    Math.min(...allPositions.map((position) => position[0])),
    Math.min(...allPositions.map((position) => position[1])),
    Math.max(...allPositions.map((position) => position[0])),
    Math.max(...allPositions.map((position) => position[1])),
  ];

  if (
    features.length !== definition.featureCount ||
    allPositions.length !== definition.coordinateCount ||
    !sameTuple(bbox, definition.bbox) ||
    sha256(routeCollectionBytes) !== definition.routeOutputSha256
  ) {
    fail(`${definition.routeKey} output metrics drifted.`);
  }

  return { features, bbox };
}

export function buildUrbanRailwaySupplement(compressedSnapshotBytes) {
  if (!Buffer.isBuffer(compressedSnapshotBytes)) {
    fail("snapshot input must be a Buffer.");
  }

  if (
    compressedSnapshotBytes.length === 0 ||
    compressedSnapshotBytes.length > MAX_OUTPUT_BYTES
  ) {
    fail("compressed snapshot size is outside the approved budget.");
  }

  let snapshotBytes;

  try {
    snapshotBytes = gunzipSync(compressedSnapshotBytes, {
      maxOutputLength: MAX_OUTPUT_BYTES,
    });
  } catch {
    fail("canonical snapshot gzip is invalid or exceeds its budget.");
  }

  const snapshot = readSnapshot(snapshotBytes);
  const elementByIdentity = new Map(
    snapshot.elements.map((element) => [
      `${element.type}:${element.id}`,
      element,
    ]),
  );
  const features = [];

  for (const definition of ROUTE_DEFINITIONS) {
    const route = buildRoute(definition, elementByIdentity);
    features.push(...route.features);
  }

  const coordinateCount = features.reduce(
    (total, feature) => total + feature.geometry.coordinates.length,
    0,
  );
  const geoJsonBytes = Buffer.from(
    `${JSON.stringify({ type: "FeatureCollection", features })}\n`,
    "utf8",
  );

  if (
    geoJsonBytes.length > MAX_OUTPUT_BYTES ||
    features.length > MAX_OUTPUT_FEATURES ||
    coordinateCount > MAX_OUTPUT_COORDINATES
  ) {
    fail("runtime GeoJSON exceeds the approved output budget.");
  }

  if (
    snapshotBytes.length !== SNAPSHOT_BYTE_LENGTH ||
    sha256(snapshotBytes) !== SNAPSHOT_SHA256 ||
    compressedSnapshotBytes.length !== SNAPSHOT_GZIP_BYTE_LENGTH ||
    sha256(compressedSnapshotBytes) !== SNAPSHOT_GZIP_SHA256
  ) {
    fail("canonical snapshot identity drifted.");
  }

  if (
    geoJsonBytes.length !== OUTPUT_BYTE_LENGTH ||
    sha256(geoJsonBytes) !== OUTPUT_SHA256 ||
    features.length !== OUTPUT_FEATURE_COUNT ||
    coordinateCount !== OUTPUT_COORDINATE_COUNT
  ) {
    fail("runtime GeoJSON identity drifted.");
  }

  const routes = ROUTE_DEFINITIONS.map((definition) => ({
    routeKey: definition.routeKey,
    rootType: "route_master",
    rootRelationId: definition.rootRelationId,
    rootRelationVersion: definition.rootRelationVersion,
    rootRelationTimestamp: definition.rootRelationTimestamp,
    expectedRouteMaster: definition.expectedRouteMaster,
    expectedRef: definition.expectedRef,
    expectedNetwork: NETWORK,
    colour: definition.colour,
    priority: definition.priority,
    childRelationCount: definition.childRelationCount,
    childRelationSetSha256: definition.childRelationSetSha256,
    featureCount: definition.featureCount,
    coordinateCount: definition.coordinateCount,
    bbox: definition.bbox,
    routeOutputSha256: definition.routeOutputSha256,
  }));
  const provenance = {
    source: "OpenStreetMap",
    licenseId: "ODbL-1.0",
    licenseUrl: "https://opendatacommons.org/licenses/odbl/1-0/",
    attributionText: "© OpenStreetMap contributors",
    attributionUrl: "https://www.openstreetmap.org/copyright",
    snapshotAt: SNAPSHOT_AT,
    querySha256: QUERY_SHA256,
    rawFormat: "overpass-json",
    rawByteLength: RAW_BYTE_LENGTH,
    rawSha256: RAW_SHA256,
    canonicalSnapshotByteLength: SNAPSHOT_BYTE_LENGTH,
    canonicalSnapshotSha256: SNAPSHOT_SHA256,
    canonicalSnapshotGzipByteLength: SNAPSHOT_GZIP_BYTE_LENGTH,
    canonicalSnapshotGzipSha256: SNAPSHOT_GZIP_SHA256,
    generatorRevision: "pinpop-osm-route-snapshot-v1",
    outputByteLength: OUTPUT_BYTE_LENGTH,
    outputSha256: OUTPUT_SHA256,
    featureCount: OUTPUT_FEATURE_COUNT,
    coordinateCount: OUTPUT_COORDINATE_COUNT,
  };
  const provenanceBytes = Buffer.from(
    `${JSON.stringify({
      schema: "pinpop-urban-railway-supplement-provenance-v2",
      routes,
      provenance,
    })}\n`,
    "utf8",
  );

  return { geoJsonBytes, provenanceBytes };
}

function main() {
  const [, , snapshotPath, geoJsonPath, provenancePath] = process.argv;

  if (
    snapshotPath === undefined ||
    geoJsonPath === undefined ||
    provenancePath === undefined ||
    process.argv.length !== 5
  ) {
    fail(
      "usage: node build-urban-railway-supplement.mjs <snapshot.json.gz> <output.json> <provenance.json>",
    );
  }

  const result = buildUrbanRailwaySupplement(readFileSync(snapshotPath));
  writeFileSync(geoJsonPath, result.geoJsonBytes, { flag: "w" });
  writeFileSync(provenancePath, result.provenanceBytes, { flag: "w" });
}

if (
  process.argv[1] !== undefined &&
  resolve(process.argv[1]) === fileURLToPath(import.meta.url)
) {
  main();
}
