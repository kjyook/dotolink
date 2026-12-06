import {
  SAVED_PLACE_CARD_DETAIL_SCHEMA_VERSION,
  SAVED_PLACE_CARD_LIST_SCHEMA_VERSION,
  SAVED_PLACE_CARD_QUERY_CURSOR_MAX_BYTES,
  SAVED_PLACE_CARD_QUERY_DEFAULT_LIMIT,
  SAVED_PLACE_CARD_QUERY_MAX_LIMIT,
  SAVED_PLACE_CARD_QUERY_MAX_REVISION,
  SAVED_PLACE_CARD_QUERY_PROBLEM_CODES,
  SAVED_PLACE_CARD_QUERY_PROBLEM_RETRYABLE,
  SAVED_PLACE_CARD_QUERY_PROBLEM_STATUS,
  SAVED_PLACE_CARD_QUERY_PROBLEM_TITLE,
  SAVED_PLACE_CARD_QUERY_PROBLEM_TYPE,
  SAVED_PLACE_CARD_REGION_CODES,
  type SavedPlaceCardDetailResponse,
  type SavedPlaceCardListItem,
  type SavedPlaceCardListResponse,
  type SavedPlaceCardQueryProblem,
  type SavedPlaceCardQueryProblemCode,
  type SavedPlaceCardQuerySource,
  type SavedPlaceCardRegion,
  type SavedPlaceCardRegionCode,
  type SavedPlaceCardUnavailable,
  type ValidatedSavedPlaceCardListQuery,
} from "./types";

export class SavedPlaceCardQueryContractViolation extends Error {
  constructor(message: string) {
    super(message);
    this.name = "SavedPlaceCardQueryContractViolation";
  }
}

const fail = (message: string): never => {
  throw new SavedPlaceCardQueryContractViolation(message);
};

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const TIMESTAMP = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})\.(\d{6})Z$/;
const COORDINATE = /^-?(?:0|[1-9][0-9]*)\.[0-9]{15}$/;
const KID = /^[A-Za-z0-9_-]{1,32}$/;
const BASE64URL = /^[A-Za-z0-9_-]+$/;
const BASE64URL_ALPHABET =
  "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
const REGION_LABELS: Readonly<Record<SavedPlaceCardRegionCode, string>> = {
  SEOUL: "서울", BUSAN: "부산", DAEGU: "대구", INCHEON: "인천",
  GWANGJU: "광주", DAEJEON: "대전", ULSAN: "울산", SEJONG: "세종",
  GYEONGGI: "경기", GANGWON: "강원", CHUNGBUK: "충북", CHUNGNAM: "충남",
  JEONBUK: "전북", JEONNAM: "전남", GYEONGBUK: "경북", GYEONGNAM: "경남",
  JEJU: "제주",
};

const object = (
  value: unknown,
  label: string,
  keys: readonly string[],
  ordered = true,
): Record<string, unknown> => {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return fail(`${label} must be an object`);
  }
  const record = value as Record<string, unknown>;
  const actual = Object.keys(record);
  if (
    actual.length !== keys.length ||
    keys.some((key) => !Object.hasOwn(record, key)) ||
    actual.some((key) => !keys.includes(key)) ||
    (ordered && actual.some((key, index) => key !== keys[index]))
  ) {
    return fail(`${label} must contain the exact ordered contract fields`);
  }
  return record;
};

const string = (value: unknown, label: string): string => {
  if (typeof value !== "string") return fail(`${label} must be a string`);
  for (let index = 0; index < value.length; index += 1) {
    const code = value.charCodeAt(index);
    if (code >= 0xd800 && code <= 0xdbff) {
      const next = value.charCodeAt(index + 1);
      if (!(next >= 0xdc00 && next <= 0xdfff)) {
        return fail(`${label} must be well-formed Unicode`);
      }
      index += 1;
    } else if (code >= 0xdc00 && code <= 0xdfff) {
      return fail(`${label} must be well-formed Unicode`);
    }
  }
  return value;
};

const nullableString = (value: unknown, label: string): string | null =>
  value === null ? null : string(value, label);

const literal = <T extends string | number | boolean | null>(
  value: unknown,
  expected: T,
  label: string,
): T => {
  if (value !== expected) return fail(`${label} is outside the closed contract`);
  return expected;
};

const enumValue = <T extends string>(
  value: unknown,
  allowed: readonly T[],
  label: string,
): T => {
  if (typeof value !== "string" || !allowed.includes(value as T)) {
    return fail(`${label} is outside the closed set`);
  }
  return value as T;
};

const uuid = (value: unknown, label: string): string => {
  const candidate = string(value, label);
  if (!UUID.test(candidate)) return fail(`${label} must be a canonical lowercase UUID`);
  return candidate;
};

const timestamp = (value: unknown, label: string): string => {
  const candidate = string(value, label);
  const match = TIMESTAMP.exec(candidate);
  if (match === null) return fail(`${label} must be a canonical microsecond UTC instant`);
  const millis = `${candidate.slice(0, 23)}Z`;
  const parsed = new Date(millis);
  if (!Number.isFinite(parsed.valueOf()) || parsed.toISOString() !== millis) {
    return fail(`${label} must be a valid canonical instant`);
  }
  return candidate;
};

const url = (value: unknown, label: string): string => {
  const candidate = string(value, label);
  if (/[\u0000-\u001f\u007f-\u009f\p{Z}"<>\\^\x60{|}\[\]]/u.test(candidate) ||
    /%(?![0-9A-Fa-f]{2})/u.test(candidate)) {
    return fail(`${label} contains a noncanonical URI character`);
  }
  const match = /^https?:\/\/([^/?#]+)(?:[/?#]|$)/i.exec(candidate);
  if (match === null || (match[1] ?? "").length === 0 || match[1]?.includes("@")) {
    return fail(`${label} must be an absolute HTTP(S) URL`);
  }
  return candidate;
};

const instagramUrl = (value: unknown, label: string): string => {
  const candidate = url(value, label);
  const match = /^https:\/\/([^/?#:]+)\/(?:p|reel|reels)\/[A-Za-z0-9_-]{5,64}\/$/.exec(candidate);
  const host = (match?.[1] ?? "").toLowerCase();
  if (match === null ||
    !(host === "instagram.com" || host === "www.instagram.com" ||
      host === "m.instagram.com")) {
    return fail(`${label} must be a canonical normalized Instagram URL`);
  }
  return candidate;
};

const previewUrl = (value: unknown, label: string): string => {
  const candidate = url(value, label);
  const match = /^https:\/\/([^/?#:]+)(?::443)?\/[^#]*(?:\?[^#]*)?$/i.exec(candidate);
  const host = (match?.[1] ?? "").toLowerCase();
  if (
    match === null ||
    !(host === "cdninstagram.com" || host.endsWith(".cdninstagram.com") ||
      host === "fbcdn.net" || host.endsWith(".fbcdn.net"))
  ) return fail(`${label} must be a persisted Meta CDN preview URL`);
  return candidate;
};

const kakaoUrl = (value: unknown, label: string): string => {
  const candidate = url(value, label);
  if (!/^https:\/\/place\.map\.kakao\.com\/[0-9]+$/.test(candidate)) {
    return fail(`${label} must be a canonical Kakao place URL`);
  }
  return candidate;
};

const coordinate = (
  value: unknown,
  minimum: number,
  maximum: number,
  label: string,
): string => {
  const candidate = string(value, label);
  if (!COORDINATE.test(candidate) || /^-0\.0{15}$/.test(candidate)) {
    return fail(`${label} must be an in-range exact scale-15 decimal`);
  }
  const scaled = BigInt(candidate.replace(".", ""));
  const scale = BigInt("1000000000000000");
  if (scaled < BigInt(minimum) * scale || scaled > BigInt(maximum) * scale) {
    return fail(`${label} must be an in-range exact scale-15 decimal`);
  }
  return candidate;
};

const region = (value: unknown, label: string): SavedPlaceCardRegion => {
  const record = object(value, label, ["status", "code", "label", "reason"]);
  if (record["status"] === "AVAILABLE") {
    const code = enumValue(record["code"], SAVED_PLACE_CARD_REGION_CODES, `${label}.code`);
    const regionLabel = string(record["label"], `${label}.label`);
    if (regionLabel !== REGION_LABELS[code]) {
      return fail(`${label} code and label are inconsistent`);
    }
    return {
      status: "AVAILABLE",
      code,
      label: regionLabel,
      reason: literal(record["reason"], null, `${label}.reason`),
    };
  }
  literal(record["status"], "NOT_AVAILABLE", `${label}.status`);
  const reason = enumValue(
    record["reason"],
    ["ADDRESS_REGION_CONFLICT", "ADDRESS_REGION_UNRECOGNIZED"] as const,
    `${label}.reason`,
  );
  return {
    status: "NOT_AVAILABLE",
    code: literal(record["code"], null, `${label}.code`),
    label: literal(record["label"], null, `${label}.label`),
    reason,
  };
};

const preview = (value: unknown, label: string) => {
  if (value === null) return null;
  const record = object(value, label, ["url", "observedAt", "retentionClass"]);
  return {
    url: previewUrl(record["url"], `${label}.url`),
    observedAt: timestamp(record["observedAt"], `${label}.observedAt`),
    retentionClass: literal(
      record["retentionClass"],
      "PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1",
      `${label}.retentionClass`,
    ),
  } as const;
};

const source = (value: unknown, label: string, mapAware = false): SavedPlaceCardQuerySource => {
  const record = object(value, label, [
    "id", "platform", "resolvedContentType", "openUrl", "preview", "linkedAt",
    "isRepresentative",
  ]);
  if (typeof record["isRepresentative"] !== "boolean") {
    return fail(`${label}.isRepresentative must be boolean`);
  }
  if (mapAware && record.platform === "KAKAO_MAP") {
    if (record.resolvedContentType !== "PLACE" || record.preview !== null || typeof record.openUrl !== "string"
      || !/^https:\/\/place[.]map[.]kakao[.]com\/[1-9][0-9]{0,31}$/u.test(record.openUrl)) return fail("Invalid map source");
    return { id: uuid(record.id, `${label}.id`), platform: "KAKAO_MAP", resolvedContentType: "PLACE", openUrl: record.openUrl,
      preview: null, linkedAt: timestamp(record.linkedAt, `${label}.linkedAt`), isRepresentative: record.isRepresentative };
  }
  return {
    id: uuid(record["id"], `${label}.id`),
    platform: literal(record["platform"], "INSTAGRAM", `${label}.platform`),
    resolvedContentType: enumValue(
      record["resolvedContentType"],
      ["POST", "REEL", "UNKNOWN"] as const,
      `${label}.resolvedContentType`,
    ),
    openUrl: instagramUrl(record["openUrl"], `${label}.openUrl`),
    preview: preview(record["preview"], `${label}.preview`),
    linkedAt: timestamp(record["linkedAt"], `${label}.linkedAt`),
    isRepresentative: record["isRepresentative"],
  };
};

const unavailable = (value: unknown, label: string): SavedPlaceCardUnavailable => {
  const record = object(value, label, ["status", "reason"]);
  return {
    status: literal(record["status"], "NOT_AVAILABLE", `${label}.status`),
    reason: literal(record["reason"], "NOT_STORED", `${label}.reason`),
  };
};

export function parseSavedPlaceCardIdentity(value: unknown): SavedPlaceCardDetailResponse["card"] {
  const cardValue = object(value, "detail.card", [
    "id", "relationship", "storageState", "savedAt", "lastSavedAt", "updatedAt", "revision",
  ]);
  const revision = cardValue["revision"];
  if (
    typeof revision !== "number" || !Number.isSafeInteger(revision) || revision < 1 ||
    revision > SAVED_PLACE_CARD_QUERY_MAX_REVISION
  ) return fail("detail.card.revision is outside the safe contract");
  const card = {
    id: uuid(cardValue["id"], "detail.card.id"),
    relationship: literal(cardValue["relationship"], "OWNED", "detail.card.relationship"),
    storageState: literal(cardValue["storageState"], "ACTIVE", "detail.card.storageState"),
    savedAt: timestamp(cardValue["savedAt"], "detail.card.savedAt"),
    lastSavedAt: timestamp(cardValue["lastSavedAt"], "detail.card.lastSavedAt"),
    updatedAt: timestamp(cardValue["updatedAt"], "detail.card.updatedAt"),
    revision,
  } as const;
  return card;
}

export const parseSavedPlaceCardDetailResponse = (
  value: unknown, mapAware = false,
): SavedPlaceCardDetailResponse => {
  const root = object(value, "detail", [
    "schemaVersion", "card", "presentation", "representativeSource", "sources",
    "place", "contentAvailability", "facts", "summary", "capabilities",
  ]);
  literal(root["schemaVersion"], SAVED_PLACE_CARD_DETAIL_SCHEMA_VERSION, "detail.schemaVersion");

  const card = parseSavedPlaceCardIdentity(root["card"]);

  const representativeSource = source(root["representativeSource"], "detail.representativeSource", mapAware);
  if (!representativeSource.isRepresentative) {
    return fail("detail representative source must be representative");
  }
  const sourcesValue = object(root["sources"], "detail.sources", ["items", "truncated"]);
  if (!Array.isArray(sourcesValue["items"]) || typeof sourcesValue["truncated"] !== "boolean") {
    return fail("detail.sources shape is invalid");
  }
  if (sourcesValue["items"].length < 1 || sourcesValue["items"].length > 20) {
    return fail("detail.sources.items is outside the bound");
  }
  const sourceItems = sourcesValue["items"].map((entry, index) =>
    source(entry, `detail.sources.items[${String(index)}]`, mapAware),
  );
  if (
    JSON.stringify(sourceItems[0]) !== JSON.stringify(representativeSource) ||
    sourceItems.some((entry, index) => entry.isRepresentative !== (index === 0)) ||
    new Set(sourceItems.map((entry) => entry.id)).size !== sourceItems.length
  ) return fail("detail sources must be representative-first and unique by role");
  for (let index = 2; index < sourceItems.length; index += 1) {
    const previous = sourceItems[index - 1];
    const current = sourceItems[index];
    if (previous === undefined || current === undefined ||
      previous.linkedAt < current.linkedAt ||
      (previous.linkedAt === current.linkedAt && previous.id < current.id)) {
      return fail("detail non-representative sources must be descending");
    }
  }

  const presentationValue = object(root["presentation"], "detail.presentation", [
    "displayTitle", "shortDescription", "sourcePlatform", "categoryLabel", "region", "thumbnail",
  ]);
  const presentationRegion = region(presentationValue["region"], "detail.presentation.region");
  let thumbnail: { readonly kind: "SOURCE_PREVIEW"; readonly url: string; readonly clickUrl: string } | null;
  if (presentationValue["thumbnail"] === null) thumbnail = null;
  else {
    const thumbnailValue = object(presentationValue["thumbnail"], "detail.presentation.thumbnail", [
      "kind", "url", "clickUrl",
    ]);
    thumbnail = {
      kind: literal(thumbnailValue["kind"], "SOURCE_PREVIEW", "detail.presentation.thumbnail.kind"),
      url: previewUrl(thumbnailValue["url"], "detail.presentation.thumbnail.url"),
      clickUrl: instagramUrl(thumbnailValue["clickUrl"], "detail.presentation.thumbnail.clickUrl"),
    };
  }
  if (
    (representativeSource.preview === null && thumbnail !== null) ||
    (representativeSource.preview !== null &&
      (thumbnail === null || thumbnail.url !== representativeSource.preview.url ||
        thumbnail.clickUrl !== representativeSource.openUrl))
  ) return fail("detail thumbnail must derive from the representative source");
  const presentation = {
    displayTitle: string(presentationValue["displayTitle"], "detail.presentation.displayTitle"),
    shortDescription: literal(presentationValue["shortDescription"], null, "detail.presentation.shortDescription"),
    sourcePlatform: literal(presentationValue["sourcePlatform"], mapAware ? representativeSource.platform : "INSTAGRAM", "detail.presentation.sourcePlatform"),
    categoryLabel: nullableString(presentationValue["categoryLabel"], "detail.presentation.categoryLabel"),
    region: presentationRegion,
    thumbnail,
  } as const;

  const placeValue = object(root["place"], "detail.place", [
    "provider", "name", "category", "phone", "address", "location", "externalUrl", "provenance",
  ]);
  const categoryValue = object(placeValue["category"], "detail.place.category", ["name", "groupCode", "groupName"]);
  const category = {
    name: nullableString(categoryValue["name"], "detail.place.category.name"),
    groupCode: nullableString(categoryValue["groupCode"], "detail.place.category.groupCode"),
    groupName: nullableString(categoryValue["groupName"], "detail.place.category.groupName"),
  };
  const expectedCategoryLabel = category.groupName ?? category.name;
  if (presentation.categoryLabel !== expectedCategoryLabel) {
    return fail("detail presentation category fallback is inconsistent");
  }
  const addressValue = object(placeValue["address"], "detail.place.address", ["lot", "road"]);
  const locationValue = object(placeValue["location"], "detail.place.location", ["longitude", "latitude"]);
  const provenanceValue = object(placeValue["provenance"], "detail.place.provenance", [
    "observedAt", "snapshotRevision", "freshness",
  ]);
  const freshness = unavailable(provenanceValue["freshness"], "detail.place.provenance.freshness");
  const place = {
    provider: literal(placeValue["provider"], "KAKAO", "detail.place.provider"),
    name: string(placeValue["name"], "detail.place.name"),
    category,
    phone: nullableString(placeValue["phone"], "detail.place.phone"),
    address: {
      lot: nullableString(addressValue["lot"], "detail.place.address.lot"),
      road: nullableString(addressValue["road"], "detail.place.address.road"),
    },
    location: {
      longitude: coordinate(locationValue["longitude"], -180, 180, "detail.place.location.longitude"),
      latitude: coordinate(locationValue["latitude"], -90, 90, "detail.place.location.latitude"),
    },
    externalUrl: kakaoUrl(placeValue["externalUrl"], "detail.place.externalUrl"),
    provenance: {
      observedAt: timestamp(provenanceValue["observedAt"], "detail.place.provenance.observedAt"),
      snapshotRevision: literal(provenanceValue["snapshotRevision"], 1, "detail.place.provenance.snapshotRevision"),
      freshness,
    },
  } as const;
  if (presentation.displayTitle !== place.name) {
    return fail("detail presentation title must equal the current place name");
  }

  const availabilityValue = object(root["contentAvailability"], "detail.contentAvailability", [
    "originalDescription", "caption", "businessHours", "priceRange", "eventDeadline",
  ]);
  const contentAvailability = {
    originalDescription: literal(availabilityValue["originalDescription"], "NOT_RETAINED", "detail.contentAvailability.originalDescription"),
    caption: literal(availabilityValue["caption"], "NOT_RETAINED", "detail.contentAvailability.caption"),
    businessHours: literal(availabilityValue["businessHours"], "NOT_RETAINED", "detail.contentAvailability.businessHours"),
    priceRange: literal(availabilityValue["priceRange"], "NOT_COLLECTED", "detail.contentAvailability.priceRange"),
    eventDeadline: literal(availabilityValue["eventDeadline"], "NOT_COLLECTED", "detail.contentAvailability.eventDeadline"),
  } as const;

  return {
    schemaVersion: SAVED_PLACE_CARD_DETAIL_SCHEMA_VERSION,
    card,
    presentation,
    representativeSource,
    sources: { items: sourceItems, truncated: sourcesValue["truncated"] },
    place,
    contentAvailability,
    facts: unavailable(root["facts"], "detail.facts"),
    summary: unavailable(root["summary"], "detail.summary"),
    capabilities: unavailable(root["capabilities"], "detail.capabilities"),
  };
};

export const parseSavedPlaceCardListItem = (value: unknown, index: number, includeUserConfirmed = false, includeMapSaved = false): SavedPlaceCardListItem => {
  const label = `list.items[${String(index)}]`;
  const record = object(value, label, [
    "cardId", "displayName", "region", "address", "category", "lastSavedAt", "thumbnail",
  ]);
  const addressRaw = record["address"];
  const taggedAddress = includeUserConfirmed || includeMapSaved;
  const privateAddress = includeUserConfirmed && typeof addressRaw === "object" && addressRaw !== null && "kind" in addressRaw && addressRaw.kind === "USER_CONFIRMED";
  const addressValue = object(addressRaw, `${label}.address`, privateAddress ? ["kind", "displayLabel"] : taggedAddress ? ["kind", "displayLabel", "road", "lot"] : ["displayLabel", "road", "lot"]);
  if (taggedAddress && addressValue["kind"] !== (privateAddress ? "USER_CONFIRMED" : "KAKAO")) return fail("Invalid address kind");
  const road = privateAddress ? null : nullableString(addressValue["road"], `${label}.address.road`);
  const lot = privateAddress ? null : nullableString(addressValue["lot"], `${label}.address.lot`);
  const displayLabel = nullableString(addressValue["displayLabel"], `${label}.address.displayLabel`);
  if (privateAddress ? displayLabel === null || displayLabel.length === 0 : displayLabel !== (road ?? lot)) return fail(`${label}.address fallback is inconsistent`);
  const categoryValue = object(record["category"], `${label}.category`, [
    "displayLabel", "name", "groupCode", "groupName",
  ]);
  const name = nullableString(categoryValue["name"], `${label}.category.name`);
  const groupCode = nullableString(categoryValue["groupCode"], `${label}.category.groupCode`);
  const groupName = nullableString(categoryValue["groupName"], `${label}.category.groupName`);
  const categoryLabel = nullableString(categoryValue["displayLabel"], `${label}.category.displayLabel`);
  if (categoryLabel !== (groupName ?? name)) return fail(`${label}.category fallback is inconsistent`);
  let thumbnail: { readonly kind: "SOURCE_PREVIEW"; readonly url: string } | null;
  if (record["thumbnail"] === null) thumbnail = null;
  else {
    const thumbnailValue = object(record["thumbnail"], `${label}.thumbnail`, ["kind", "url"]);
    thumbnail = {
      kind: literal(thumbnailValue["kind"], "SOURCE_PREVIEW", `${label}.thumbnail.kind`),
      url: previewUrl(thumbnailValue["url"], `${label}.thumbnail.url`),
    };
  }
  if (privateAddress && (thumbnail !== null || name !== null || groupCode !== null || groupName !== null)) return fail("Personal place contains provider projection");
  return {
    cardId: uuid(record["cardId"], `${label}.cardId`),
    displayName: string(record["displayName"], `${label}.displayName`),
    region: region(record["region"], `${label}.region`),
    address: privateAddress ? { kind: "USER_CONFIRMED", displayLabel: displayLabel! } : taggedAddress ? { kind: "KAKAO", displayLabel, road, lot } : { displayLabel, road, lot },
    category: { displayLabel: categoryLabel, name, groupCode, groupName },
    lastSavedAt: timestamp(record["lastSavedAt"], `${label}.lastSavedAt`),
    thumbnail,
  };
};

export const parseSavedPlaceCardListResponse = (
  value: unknown,
): SavedPlaceCardListResponse => {
  const root = object(value, "list", ["schemaVersion", "items", "page"]);
  literal(root["schemaVersion"], SAVED_PLACE_CARD_LIST_SCHEMA_VERSION, "list.schemaVersion");
  if (!Array.isArray(root["items"])) return fail("list.items must be an array");
  const pageValue = object(root["page"], "list.page", ["limit", "nextCursor"]);
  const limit = pageValue["limit"];
  if (
    typeof limit !== "number" || !Number.isInteger(limit) || limit < 1 ||
    limit > SAVED_PLACE_CARD_QUERY_MAX_LIMIT
  ) return fail("list.page.limit is outside the contract");
  const items = root["items"].map((item, index) => parseSavedPlaceCardListItem(item, index));
  if (items.length > limit) return fail("list.items exceeds the page limit");
  if (new Set(items.map((item) => item.cardId)).size !== items.length) {
    return fail("list.items contains duplicate cards");
  }
  for (let index = 1; index < items.length; index += 1) {
    const previous = items[index - 1];
    const current = items[index];
    if (previous === undefined || current === undefined ||
      previous.lastSavedAt < current.lastSavedAt ||
      (previous.lastSavedAt === current.lastSavedAt && previous.cardId < current.cardId)) {
      return fail("list.items is not in descending keyset order");
    }
  }
  const nextCursor = pageValue["nextCursor"] === null
    ? null
    : cursor(pageValue["nextCursor"], "list.page.nextCursor");
  return {
    schemaVersion: SAVED_PLACE_CARD_LIST_SCHEMA_VERSION,
    items,
    page: { limit, nextCursor },
  };
};

export const parseSavedPlaceCardQueryProblem = (
  value: unknown,
  observedStatus: number,
): SavedPlaceCardQueryProblem => {
  const record = object(value, "problem", ["type", "title", "status", "code", "retryable"]);
  const code = enumValue<SavedPlaceCardQueryProblemCode>(
    record["code"], SAVED_PLACE_CARD_QUERY_PROBLEM_CODES, "problem.code",
  );
  const status = record["status"];
  if (
    typeof status !== "number" || !Number.isInteger(status) ||
    status !== observedStatus || status !== SAVED_PLACE_CARD_QUERY_PROBLEM_STATUS[code] ||
    record["retryable"] !== SAVED_PLACE_CARD_QUERY_PROBLEM_RETRYABLE[code]
  ) return fail("problem status/code/retryable tuple is invalid");
  return {
    type: literal(record["type"], SAVED_PLACE_CARD_QUERY_PROBLEM_TYPE, "problem.type"),
    title: literal(record["title"], SAVED_PLACE_CARD_QUERY_PROBLEM_TITLE, "problem.title"),
    status,
    code,
    retryable: SAVED_PLACE_CARD_QUERY_PROBLEM_RETRYABLE[code],
  };
};

const whitespace = (codePoint: number): boolean =>
  (codePoint >= 0x0009 && codePoint <= 0x000d) ||
  (codePoint >= 0x001c && codePoint <= 0x0020) ||
  codePoint === 0x0085 || codePoint === 0x00a0 || codePoint === 0x1680 ||
  (codePoint >= 0x2000 && codePoint <= 0x200a) ||
  codePoint === 0x2028 || codePoint === 0x2029 || codePoint === 0x202f ||
  codePoint === 0x205f || codePoint === 0x3000 || codePoint === 0xfeff;

const utf8Length = (value: string): number => {
  let count = 0;
  for (let index = 0; index < value.length; index += 1) {
    const code = value.charCodeAt(index);
    if (code <= 0x7f) count += 1;
    else if (code <= 0x7ff) count += 2;
    else if (code >= 0xd800 && code <= 0xdbff) {
      const next = value.charCodeAt(index + 1);
      if (!(next >= 0xdc00 && next <= 0xdfff)) {
        return fail("query string is not well-formed Unicode");
      }
      count += 4;
      index += 1;
    } else if (code >= 0xdc00 && code <= 0xdfff) {
      return fail("query string is not well-formed Unicode");
    } else count += 3;
  }
  return count;
};

const decodedLength = (value: string): number | null => {
  if (!BASE64URL.test(value) || value.length % 4 === 1) return null;
  const remainder = value.length % 4;
  const last = BASE64URL_ALPHABET.indexOf(value.at(-1) ?? "");
  if (last < 0 || (remainder === 2 && (last & 0x0f) !== 0) ||
    (remainder === 3 && (last & 0x03) !== 0)) return null;
  return Math.floor((value.length * 6) / 8);
};

const cursor = (value: unknown, label: string): string => {
  const candidate = string(value, label);
  if (
    candidate.length < 1 || candidate.length > SAVED_PLACE_CARD_QUERY_CURSOR_MAX_BYTES ||
    [...candidate].some((character) => (character.codePointAt(0) ?? 0x80) > 0x7f)
  ) return fail(`${label} exceeds the ASCII cursor envelope`);
  const segments = candidate.split(".");
  if (
    segments.length !== 4 || segments[0] !== "ppcq1" ||
    !KID.test(segments[1] ?? "") || decodedLength(segments[2] ?? "") !== 41 ||
    decodedLength(segments[3] ?? "") !== 32
  ) return fail(`${label} has invalid outer cursor grammar`);
  return candidate;
};

export const validateSavedPlaceCardDetailCardId = (value: unknown): string =>
  uuid(value, "cardId");

export const validateSavedPlaceCardListQuery = (
  value: unknown,
): ValidatedSavedPlaceCardListQuery => {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return fail("query must be an object");
  }
  const record = value as Record<string, unknown>;
  const allowed = ["categoryGroupCode", "regionCode", "cursor", "limit"] as const;
  if (Object.keys(record).some((key) => !allowed.includes(key as (typeof allowed)[number]))) {
    return fail("query contains an unknown field");
  }
  let categoryGroupCode: string | null = null;
  if (Object.hasOwn(record, "categoryGroupCode")) {
    categoryGroupCode = string(record["categoryGroupCode"], "query.categoryGroupCode");
    if (
      categoryGroupCode.includes("\0") || utf8Length(categoryGroupCode) < 1 ||
      utf8Length(categoryGroupCode) > 64 ||
      [...categoryGroupCode].every((character) => whitespace(character.codePointAt(0) ?? -1))
    ) return fail("query.categoryGroupCode is outside the contract");
  }
  const regionCode = Object.hasOwn(record, "regionCode")
    ? enumValue<SavedPlaceCardRegionCode>(record["regionCode"], SAVED_PLACE_CARD_REGION_CODES, "query.regionCode")
    : null;
  const validatedCursor = Object.hasOwn(record, "cursor")
    ? cursor(record["cursor"], "query.cursor") : null;
  const limitValue = Object.hasOwn(record, "limit")
    ? record["limit"] : SAVED_PLACE_CARD_QUERY_DEFAULT_LIMIT;
  if (
    typeof limitValue !== "number" || !Number.isInteger(limitValue) || limitValue < 1 ||
    limitValue > SAVED_PLACE_CARD_QUERY_MAX_LIMIT
  ) return fail("query.limit is outside the contract");
  return { categoryGroupCode, regionCode, cursor: validatedCursor, limit: limitValue };
};

const decodeUtf8Fatal = (bytes: Uint8Array): string => {
  if (bytes.length >= 3 && bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf) {
    return fail("query JSON must not contain a UTF-8 BOM");
  }
  let text = "";
  let index = 0;
  const continuation = (offset: number): number => {
    const byte = bytes[index + offset];
    if (byte === undefined || byte < 0x80 || byte > 0xbf) {
      return fail("query JSON is not valid UTF-8");
    }
    return byte;
  };
  while (index < bytes.length) {
    const first = bytes[index];
    if (first === undefined) return fail("query JSON is not valid UTF-8");
    if (first <= 0x7f) {
      text += String.fromCharCode(first);
      index += 1;
    } else if (first >= 0xc2 && first <= 0xdf) {
      const second = continuation(1);
      text += String.fromCodePoint(((first & 0x1f) << 6) | (second & 0x3f));
      index += 2;
    } else if (first >= 0xe0 && first <= 0xef) {
      const second = continuation(1);
      const third = continuation(2);
      if ((first === 0xe0 && second < 0xa0) || (first === 0xed && second > 0x9f)) {
        return fail("query JSON is not valid UTF-8");
      }
      text += String.fromCodePoint(
        ((first & 0x0f) << 12) | ((second & 0x3f) << 6) | (third & 0x3f),
      );
      index += 3;
    } else if (first >= 0xf0 && first <= 0xf4) {
      const second = continuation(1);
      const third = continuation(2);
      const fourth = continuation(3);
      if ((first === 0xf0 && second < 0x90) || (first === 0xf4 && second > 0x8f)) {
        return fail("query JSON is not valid UTF-8");
      }
      text += String.fromCodePoint(
        ((first & 0x07) << 18) | ((second & 0x3f) << 12) |
          ((third & 0x3f) << 6) | (fourth & 0x3f),
      );
      index += 4;
    } else return fail("query JSON is not valid UTF-8");
  }
  return text;
};

const jsonString = (text: string, open: number): { readonly value: string; readonly next: number } => {
  let index = open + 1;
  while (index < text.length) {
    if (text[index] === '"') {
      const token = text.slice(open, index + 1);
      try {
        return { value: JSON.parse(token) as string, next: index + 1 };
      } catch {
        return fail("query JSON contains an invalid string");
      }
    }
    if (text[index] === "\\") index += 1;
    index += 1;
  }
  return fail("query JSON contains an unterminated string");
};

const uniqueMembers = (text: string): void => {
  interface Frame { readonly object: boolean; readonly members: Set<string>; expectMember: boolean }
  const stack: Frame[] = [];
  let index = 0;
  while (index < text.length) {
    const character = text[index];
    if (character === '"') {
      const parsed = jsonString(text, index);
      const frame = stack.at(-1);
      if (frame?.object === true && frame.expectMember) {
        if (frame.members.has(parsed.value)) return fail("query JSON contains a duplicate member");
        frame.members.add(parsed.value);
      }
      index = parsed.next;
      continue;
    }
    if (character === "{" || character === "[") {
      stack.push({ object: character === "{", members: new Set(), expectMember: character === "{" });
    } else if (character === "}" || character === "]") stack.pop();
    else if (character === ":") {
      const frame = stack.at(-1); if (frame !== undefined) frame.expectMember = false;
    } else if (character === ",") {
      const frame = stack.at(-1); if (frame !== undefined) frame.expectMember = frame.object;
    }
    index += 1;
  }
};

export const decodeSavedPlaceCardQueryJson = (bytes: Uint8Array): unknown => {
  const text = decodeUtf8Fatal(bytes);
  let parsed: unknown;
  try {
    parsed = JSON.parse(text) as unknown;
  } catch {
    return fail("query body is not one JSON document");
  }
  uniqueMembers(text);
  return parsed;
};
