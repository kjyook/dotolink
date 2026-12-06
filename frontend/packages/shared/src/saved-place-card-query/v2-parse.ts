import {
  SavedPlaceCardQueryContractViolation,
  parseSavedPlaceCardDetailResponse,
} from "./parse";
import { SAVED_PLACE_CARD_DETAIL_SCHEMA_VERSION } from "./types";
import {
  SAVED_PLACE_CARD_BUSINESS_DAYS,
  SAVED_PLACE_CARD_BUSINESS_HOURS_ABSENCE_STATUSES,
  SAVED_PLACE_CARD_BUSINESS_HOURS_DAY_STATUSES,
  SAVED_PLACE_CARD_BUSINESS_HOURS_EXCEPTION_KINDS,
  SAVED_PLACE_CARD_DETAIL_V2_SCHEMA_VERSION,
  SAVED_PLACE_CARD_ENRICHMENT_STATUSES,
  SAVED_PLACE_CARD_MENTIONED_ITEM_TYPES,
  SAVED_PLACE_CARD_SHARED_CLAIM_TYPES,
  SAVED_PLACE_CARD_SOURCE_CONTEXT_STATUSES,
  SAVED_PLACE_CARD_SUMMARY_TOPICS,
  type SavedPlaceCardBusinessHoursDayEntry,
  type SavedPlaceCardBusinessHoursException,
  type SavedPlaceCardBusinessHoursInterval,
  type SavedPlaceCardBusinessHoursValue,
  type SavedPlaceCardDetailV2Response,
  type SavedPlaceCardEnrichment,
  type SavedPlaceCardEnrichmentBusinessHours,
  type SavedPlaceCardEnrichmentCitation,
  type SavedPlaceCardEnrichmentFact,
  type SavedPlaceCardEnrichmentSummaryItem,
  type SavedPlaceCardSharedPlaceClaim,
  type SavedPlaceCardSourceContext,
  type SavedPlaceCardSummaryTopic,
} from "./v2-types";

const fail = (message: string): never => {
  throw new SavedPlaceCardQueryContractViolation(message);
};

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const SECOND_TIMESTAMP = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})Z$/;
const SOURCE_CONTEXT_ID = /^pc-(?:[1-9]|10)$/;
const ASCII_URI = /^[\x21-\x7e]+$/;
const UNRESERVED = /^[A-Za-z0-9._~-]$/;
const TOPIC_FACT_TYPE: Readonly<Record<SavedPlaceCardSummaryTopic, SavedPlaceCardEnrichmentFact["type"]>> = {
  SIGNATURE: "SIGNATURE_FEATURE",
  MENU: "REPRESENTATIVE_MENU",
  PARKING: "PARKING",
  PRICE: "PRICE_RANGE",
};

const exactObject = (
  value: unknown,
  label: string,
  keys: readonly string[],
): Record<string, unknown> => {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return fail(`${label} must be an object`);
  }
  const record = value as Record<string, unknown>;
  const actual = Object.keys(record);
  if (
    actual.length !== keys.length ||
    actual.some((key, index) => key !== keys[index]) ||
    keys.some((key) => !Object.hasOwn(record, key))
  ) return fail(`${label} must contain the exact ordered contract fields`);
  return record;
};

const text = (value: unknown, label: string): string => {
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
  if (value.includes("\0")) return fail(`${label} must not contain U+0000`);
  return value;
};

const utf8Length = (value: string): number => {
  let length = 0;
  for (const character of value) {
    const codePoint = character.codePointAt(0) ?? 0;
    if (codePoint <= 0x7f) length += 1;
    else if (codePoint <= 0x7ff) length += 2;
    else if (codePoint <= 0xffff) length += 3;
    else length += 4;
  }
  return length;
};

const boundedText = (
  value: unknown,
  minimum: number,
  maximum: number,
  label: string,
): string => {
  const candidate = text(value, label);
  const length = utf8Length(candidate);
  if (length < minimum || length > maximum) {
    return fail(`${label} is outside the UTF-8 byte bound`);
  }
  return candidate;
};

const normalizedText = (
  value: unknown,
  maximum: number,
  label: string,
): string => {
  const candidate = boundedText(value, 1, maximum, label);
  if (
    candidate !== candidate.trim() ||
    candidate !== candidate.normalize("NFC") ||
    /[\p{Cc}\p{Cf}\u2028\u2029]/u.test(candidate) ||
    candidate.includes("\r") || candidate.includes("\n")
  ) return fail(`${label} must be normalized one-line text`);
  return candidate;
};

const normalizedTitle = (value: unknown, label: string): string => {
  const candidate = normalizedText(value, 256, label);
  const normalizedWhitespace = candidate
    .replace(/\r\n|\r|\n/gu, " ")
    .replace(/\p{White_Space}+/gu, " ")
    .replace(/ +/gu, " ")
    .trim();
  if (normalizedWhitespace !== candidate) {
    return fail(`${label} must retain the canonical title normalization`);
  }
  return candidate;
};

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

const array = (
  value: unknown,
  minimum: number,
  maximum: number,
  label: string,
): unknown[] => {
  if (!Array.isArray(value) || value.length < minimum || value.length > maximum) {
    return fail(`${label} is outside the array bound`);
  }
  return value;
};

const uuid = (value: unknown, label: string): string => {
  const candidate = text(value, label);
  if (!UUID.test(candidate)) return fail(`${label} must be a canonical lowercase UUID`);
  return candidate;
};

const secondTimestamp = (value: unknown, label: string): string => {
  const candidate = text(value, label);
  if (!SECOND_TIMESTAMP.test(candidate)) {
    return fail(`${label} must be a canonical UTC-second instant`);
  }
  const parsed = new Date(candidate);
  if (!Number.isFinite(parsed.valueOf()) || parsed.toISOString() !== candidate.replace("Z", ".000Z")) {
    return fail(`${label} must be a valid canonical UTC-second instant`);
  }
  return candidate;
};

const integerOrNull = (value: unknown, label: string): number | null => {
  if (value === null) return null;
  if (typeof value !== "number" || !Number.isInteger(value) || value < 0 || value > 100_000_000) {
    return fail(`${label} must be a bounded integer or null`);
  }
  return value;
};

const sameValues = (left: readonly unknown[], right: readonly unknown[]): boolean =>
  left.length === right.length && left.every((entry, index) => entry === right[index]);

const requireUnique = (
  values: readonly string[],
  label: string,
): void => {
  if (new Set(values).size !== values.length) return fail(`${label} must be unique`);
};

const isContractWhitespace = (codePoint: number): boolean =>
  (codePoint >= 0x0009 && codePoint <= 0x000d) ||
  codePoint === 0x0020 || codePoint === 0x00a0 || codePoint === 0x1680 ||
  (codePoint >= 0x2000 && codePoint <= 0x200a) ||
  codePoint === 0x2028 || codePoint === 0x2029 || codePoint === 0x202f ||
  codePoint === 0x205f || codePoint === 0x3000 || codePoint === 0xfeff;

const sourceContextDuplicateKey = (value: string): string => {
  let compacted = "";
  let pendingSeparator = false;
  for (const character of value.normalize("NFKC")) {
    if (isContractWhitespace(character.codePointAt(0) ?? 0)) {
      pendingSeparator = compacted.length > 0;
      continue;
    }
    if (pendingSeparator) compacted += " ";
    compacted += character;
    pendingSeparator = false;
  }
  return compacted.toLowerCase();
};

const validatePercentEncoding = (value: string, label: string): void => {
  for (let index = 0; index < value.length; index += 1) {
    if (value[index] !== "%") continue;
    const triplet = value.slice(index + 1, index + 3);
    if (!/^[0-9A-F]{2}$/.test(triplet)) {
      return fail(`${label} must use canonical uppercase percent triplets`);
    }
    const decoded = String.fromCharCode(Number.parseInt(triplet, 16));
    if (UNRESERVED.test(decoded)) {
      return fail(`${label} must decode percent-encoded unreserved characters`);
    }
    index += 2;
  }
};

const validateUriCharacters = (
  value: string,
  allowed: RegExp,
  label: string,
): void => {
  for (let index = 0; index < value.length; index += 1) {
    if (value[index] === "%") {
      index += 2;
      continue;
    }
    if (!allowed.test(value[index] ?? "")) {
      return fail(`${label} contains a character outside RFC 3986`);
    }
  }
};

const deniedIpv4 = (parts: readonly number[]): boolean => {
  const [a = -1, b = -1, c = -1] = parts;
  return a === 0 || a === 10 || a === 127 || a >= 224 ||
    (a === 100 && b >= 64 && b <= 127) ||
    (a === 169 && b === 254) ||
    (a === 172 && b >= 16 && b <= 31) ||
    (a === 192 && b === 0 && (c === 0 || c === 2)) ||
    (a === 192 && b === 168) ||
    (a === 198 && (b === 18 || b === 19)) ||
    (a === 198 && b === 51 && c === 100) ||
    (a === 203 && b === 0 && c === 113);
};

const parseCanonicalIpv6 = (value: string, label: string): readonly number[] => {
  if ((value.match(/::/gu) ?? []).length > 1) {
    return fail(`${label} has an invalid IPv6 host`);
  }
  const sides = value.split("::");
  const left = (sides[0] ?? "").length === 0 ? [] : (sides[0] ?? "").split(":");
  const right = sides.length === 1 || (sides[1] ?? "").length === 0
    ? []
    : (sides[1] ?? "").split(":");
  const tokens = [...left, ...right];
  if (tokens.some((token) => !/^[0-9a-f]{1,4}$/.test(token))) {
    return fail(`${label} has an invalid IPv6 host`);
  }
  const omitted = sides.length === 2 ? 8 - tokens.length : 0;
  if ((sides.length === 1 && tokens.length !== 8) ||
    (sides.length === 2 && omitted < 1)) {
    return fail(`${label} has an invalid IPv6 host`);
  }
  const groups = [
    ...left.map((token) => Number.parseInt(token, 16)),
    ...Array.from({ length: omitted }, () => 0),
    ...right.map((token) => Number.parseInt(token, 16)),
  ];
  let bestStart = -1;
  let bestLength = 0;
  for (let start = 0; start < groups.length;) {
    if (groups[start] !== 0) {
      start += 1;
      continue;
    }
    let end = start;
    while (groups[end] === 0) end += 1;
    if (end - start > bestLength && end - start >= 2) {
      bestStart = start;
      bestLength = end - start;
    }
    start = end;
  }
  const rendered = groups.map((group) => group.toString(16));
  let canonical: string;
  if (bestStart < 0) canonical = rendered.join(":");
  else {
    const before = rendered.slice(0, bestStart).join(":");
    const after = rendered.slice(bestStart + bestLength).join(":");
    canonical = `${before}::${after}`;
  }
  if (canonical !== value) return fail(`${label} must use RFC 5952 IPv6 form`);
  return groups;
};

const deniedIpv6 = (groups: readonly number[]): boolean => {
  const [first = -1, second = -1, third = -1, fourth = -1] = groups;
  return groups.every((group) => group === 0) ||
    (groups.slice(0, 7).every((group) => group === 0) && groups[7] === 1) ||
    (groups.slice(0, 5).every((group) => group === 0) && groups[5] === 0xffff) ||
    (first === 0x0100 && second === 0 && third === 0 && fourth === 0) ||
    (first === 0x2001 && second === 0x0002 && third === 0) ||
    (first === 0x2001 && second === 0x0db8) ||
    (first & 0xfe00) === 0xfc00 ||
    (first & 0xffc0) === 0xfe80 ||
    (first & 0xff00) === 0xff00;
};

export const citationUrl = (value: unknown, label: string): string => {
  const candidate = boundedText(value, 1, 2_048, label);
  if (!ASCII_URI.test(candidate) || candidate.includes("\\") || candidate.includes("#")) {
    return fail(`${label} must be a fragmentless canonical ASCII URI`);
  }
  const match = /^(https?):\/\/([^/?#]+)(\/[^?#]*)(?:\?([^#]*))?$/.exec(candidate);
  if (match === null || (match[4] !== undefined && match[4].length === 0)) {
    return fail(`${label} must have canonical scheme, authority and path`);
  }
  const [, scheme = "", authority = "", path = "", query] = match;
  if (authority.includes("@")) return fail(`${label} must not contain userinfo`);
  if (scheme !== scheme.toLowerCase()) return fail(`${label} scheme must be lowercase`);
  let host = authority;
  let port: string | null = null;
  if (authority.startsWith("[")) {
    const close = authority.indexOf("]");
    if (close < 0) return fail(`${label} has an invalid IPv6 authority`);
    host = authority.slice(0, close + 1);
    if (authority.length > close + 1) {
      if (authority[close + 1] !== ":") return fail(`${label} has an invalid authority`);
      port = authority.slice(close + 2);
    }
    const address = host.slice(1, -1);
    if (address.includes("%") || address.includes(".")) {
      return fail(`${label} must use a canonical bracketed IPv6 host`);
    }
    if (deniedIpv6(parseCanonicalIpv6(address, label))) return fail(`${label} host is denied`);
  } else {
    const portMatch = /^(.*):([0-9]+)$/.exec(authority);
    if (portMatch !== null) {
      host = portMatch[1] ?? "";
      port = portMatch[2] ?? "";
    }
    if (host !== host.toLowerCase() || host.endsWith(".") || host.length === 0) {
      return fail(`${label} host must be canonical lowercase ASCII`);
    }
    if (/^[0-9.]+$/.test(host)) {
      const pieces = host.split(".");
      if (
        pieces.length !== 4 ||
        pieces.some((piece) => !/^(?:0|[1-9][0-9]{0,2})$/.test(piece))
      ) return fail(`${label} has a noncanonical IPv4 host`);
      const parts = pieces.map(Number);
      if (parts.some((part) => part > 255) || deniedIpv4(parts)) {
        return fail(`${label} host is denied`);
      }
    } else {
      if (host.length > 253) return fail(`${label} DNS host exceeds 253 bytes`);
      const labels = host.split(".");
      if (labels.some((entry) => !/^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/.test(entry))) {
        return fail(`${label} has a noncanonical DNS host`);
      }
      if (labels.every((entry) => /^(?:[0-9]+|0x[0-9a-f]+)$/.test(entry))) {
        return fail(`${label} has a forbidden numeric host spelling`);
      }
      if (
        ["localhost", "localhost.localdomain", "metadata", "metadata.google.internal", "instance-data"]
          .includes(host) ||
        [".localhost", ".local", ".internal", ".home", ".lan", ".test", ".example", ".invalid"]
          .some((suffix) => host.endsWith(suffix))
      ) return fail(`${label} host is denied`);
    }
  }
  if (port !== null) {
    if (!/^[1-9][0-9]{0,4}$/.test(port)) return fail(`${label} port is invalid`);
    const portNumber = Number(port);
    if (portNumber > 65_535 || (scheme === "http" && portNumber === 80) ||
      (scheme === "https" && portNumber === 443)) {
      return fail(`${label} port is noncanonical`);
    }
  }
  if (path.includes("/./") || path.includes("/../") || path.endsWith("/.") || path.endsWith("/..")) {
    return fail(`${label} path contains dot segments`);
  }
  validatePercentEncoding(path, label);
  validateUriCharacters(path, /^[A-Za-z0-9._~!$&'()*+,;=:@/-]$/, label);
  if (query !== undefined) {
    validatePercentEncoding(query, label);
    validateUriCharacters(query, /^[A-Za-z0-9._~!$&'()*+,;=:@/?-]$/, label);
  }
  return candidate;
};

const sourceContexts = (
  value: unknown,
  sourceIds: readonly string[],
): readonly SavedPlaceCardSourceContext[] => {
  const positions = new Map(sourceIds.map((sourceId, index) => [sourceId, index]));
  const seenSources = new Set<string>();
  let previousPosition = -1;
  return array(value, 0, 20, "detailV2.sourceContexts").map((entry, index) => {
    const label = `detailV2.sourceContexts[${String(index)}]`;
    const record = exactObject(entry, label, [
      "sourceId", "sourceContextId", "status", "summary", "keywords",
      "mentionedItems", "businessHours",
    ]);
    const sourceId = uuid(record["sourceId"], `${label}.sourceId`);
    const position = positions.get(sourceId);
    if (position === undefined || seenSources.has(sourceId) || position <= previousPosition) {
      return fail("detailV2.sourceContexts must be a unique ordered subset of sources.items");
    }
    seenSources.add(sourceId);
    previousPosition = position;
    const sourceContextId = text(record["sourceContextId"], `${label}.sourceContextId`);
    if (!SOURCE_CONTEXT_ID.test(sourceContextId)) {
      return fail(`${label}.sourceContextId must be pc-1..pc-10`);
    }
    const status = enumValue(
      record["status"], SAVED_PLACE_CARD_SOURCE_CONTEXT_STATUSES, `${label}.status`,
    );
    const summary = record["summary"] === null
      ? null
      : boundedText(record["summary"], 1, 600, `${label}.summary`);
    const keywords = array(record["keywords"], 0, 5, `${label}.keywords`)
      .map((item, itemIndex) => boundedText(item, 1, 64, `${label}.keywords[${String(itemIndex)}]`));
    requireUnique(keywords.map(sourceContextDuplicateKey), `${label}.keywords`);
    const mentionedItems = array(record["mentionedItems"], 0, 8, `${label}.mentionedItems`)
      .map((item, itemIndex) => {
        const itemLabel = `${label}.mentionedItems[${String(itemIndex)}]`;
        const itemRecord = exactObject(item, itemLabel, ["type", "text"]);
        return {
          type: enumValue(itemRecord["type"], SAVED_PLACE_CARD_MENTIONED_ITEM_TYPES, `${itemLabel}.type`),
          text: boundedText(itemRecord["text"], 1, 128, `${itemLabel}.text`),
        };
      });
    requireUnique(
      mentionedItems.map((item) => `${item.type}\0${sourceContextDuplicateKey(item.text)}`),
      `${label}.mentionedItems`,
    );
    const businessHours = array(record["businessHours"], 0, 4, `${label}.businessHours`)
      .map((item, itemIndex) => {
        const itemLabel = `${label}.businessHours[${String(itemIndex)}]`;
        const itemRecord = exactObject(item, itemLabel, ["text", "provenance"]);
        return {
          text: boundedText(itemRecord["text"], 1, 256, `${itemLabel}.text`),
          provenance: literal(
            itemRecord["provenance"], "CAPTION_MENTION", `${itemLabel}.provenance`,
          ),
        };
      });
    requireUnique(
      businessHours.map((item) => sourceContextDuplicateKey(item.text)),
      `${label}.businessHours`,
    );
    const descriptive = summary !== null || keywords.length > 0 || mentionedItems.length > 0;
    if ((status === "AVAILABLE") !== descriptive ||
      (status !== "AVAILABLE" && (summary !== null || keywords.length > 0 || mentionedItems.length > 0))) {
      return fail(`${label} descriptive status tuple is invalid`);
    }
    return {
      sourceId,
      sourceContextId,
      status,
      summary,
      keywords,
      mentionedItems,
      businessHours,
    };
  });
};

const sharedClaims = (
  value: unknown,
  contexts: readonly SavedPlaceCardSourceContext[],
): readonly SavedPlaceCardSharedPlaceClaim[] => {
  const positions = new Map(contexts.map((context, index) => [context.sourceId, index]));
  const counts = new Map<string, number>();
  const seen = new Set<string>();
  let previousPosition = -1;
  return array(value, 0, 60, "detailV2.sharedPlaceClaims").map((entry, index) => {
    const label = `detailV2.sharedPlaceClaims[${String(index)}]`;
    const record = exactObject(entry, label, ["sourceId", "attributeType", "text"]);
    const sourceId = uuid(record["sourceId"], `${label}.sourceId`);
    const position = positions.get(sourceId);
    if (position === undefined || position < previousPosition) {
      return fail("detailV2.sharedPlaceClaims must follow source-context group order");
    }
    previousPosition = position;
    const count = (counts.get(sourceId) ?? 0) + 1;
    if (count > 3) return fail(`${label} exceeds the per-source claim bound`);
    counts.set(sourceId, count);
    const attributeType = enumValue(
      record["attributeType"], SAVED_PLACE_CARD_SHARED_CLAIM_TYPES, `${label}.attributeType`,
    );
    const claimText = boundedText(record["text"], 1, 256, `${label}.text`);
    const identity = `${sourceId}\0${attributeType}\0${sourceContextDuplicateKey(claimText)}`;
    if (seen.has(identity)) return fail("detailV2.sharedPlaceClaims must not contain duplicates");
    seen.add(identity);
    return { sourceId, attributeType, text: claimText };
  });
};

const fact = (value: unknown, index: number): SavedPlaceCardEnrichmentFact => {
  const label = `detailV2.placeEnrichment.facts[${String(index)}]`;
  const record = exactObject(value, label, ["id", "type", "value", "citationIds"]);
  const id = uuid(record["id"], `${label}.id`);
  const citationIds = array(record["citationIds"], 1, 3, `${label}.citationIds`)
    .map((entry, citationIndex) => uuid(entry, `${label}.citationIds[${String(citationIndex)}]`));
  requireUnique(citationIds, `${label}.citationIds`);
  const type = enumValue(
    record["type"],
    ["SIGNATURE_FEATURE", "REPRESENTATIVE_MENU", "PARKING", "PRICE_RANGE"] as const,
    `${label}.type`,
  );
  if (type === "SIGNATURE_FEATURE") {
    const factValue = exactObject(record["value"], `${label}.value`, ["label", "predicate"]);
    return {
      id,
      type,
      value: {
        label: normalizedText(factValue["label"], 128, `${label}.value.label`),
        predicate: enumValue(
          factValue["predicate"], ["SELLS", "OFFERS", "HAS"] as const, `${label}.value.predicate`,
        ),
      },
      citationIds,
    };
  }
  if (type === "REPRESENTATIVE_MENU") {
    const factValue = exactObject(record["value"], `${label}.value`, ["name"]);
    return {
      id,
      type,
      value: { name: normalizedText(factValue["name"], 128, `${label}.value.name`) },
      citationIds,
    };
  }
  if (type === "PARKING") {
    const factValue = exactObject(record["value"], `${label}.value`, ["availability"]);
    return {
      id,
      type,
      value: {
        availability: enumValue(
          factValue["availability"], ["AVAILABLE", "UNAVAILABLE"] as const,
          `${label}.value.availability`,
        ),
      },
      citationIds,
    };
  }
  const factValue = exactObject(record["value"], `${label}.value`, [
    "currency", "minimumKrw", "maximumKrw", "basis", "subject",
  ]);
  const minimumKrw = integerOrNull(factValue["minimumKrw"], `${label}.value.minimumKrw`);
  const maximumKrw = integerOrNull(factValue["maximumKrw"], `${label}.value.maximumKrw`);
  if (minimumKrw === null && maximumKrw === null) {
    return fail(`${label}.value requires at least one price bound`);
  }
  if (minimumKrw !== null && maximumKrw !== null && minimumKrw > maximumKrw) {
    return fail(`${label}.value price bounds are reversed`);
  }
  return {
    id,
    type,
    value: {
      currency: literal(factValue["currency"], "KRW", `${label}.value.currency`),
      minimumKrw,
      maximumKrw,
      basis: enumValue(
        factValue["basis"], ["ITEM", "PERSON", "UNKNOWN"] as const, `${label}.value.basis`,
      ),
      subject: factValue["subject"] === null
        ? null
        : normalizedText(factValue["subject"], 128, `${label}.value.subject`),
    },
    citationIds,
  };
};

const citation = (value: unknown, index: number): SavedPlaceCardEnrichmentCitation => {
  const label = `detailV2.placeEnrichment.citations[${String(index)}]`;
  const record = exactObject(value, label, [
    "id", "sourceKind", "retrievalMethod", "sourceUrl", "sourceTitle",
    "publishedAt", "observedAt",
  ]);
  const sourceKind = enumValue(
    record["sourceKind"], ["GENERAL_WEB_PAGE", "KAKAO_MAP_PLACE_PAGE"] as const,
    `${label}.sourceKind`,
  );
  const retrievalMethod = enumValue(
    record["retrievalMethod"], ["TAVILY_SEARCH", "TAVILY_EXTRACT", "TAVILY_RESEARCH"] as const,
    `${label}.retrievalMethod`,
  );
  if ((sourceKind === "GENERAL_WEB_PAGE") !==
    (retrievalMethod === "TAVILY_SEARCH" || retrievalMethod === "TAVILY_RESEARCH")) {
    return fail(`${label} source kind and retrieval method are inconsistent`);
  }
  const sourceTitle = record["sourceTitle"] === null
    ? null
    : normalizedTitle(record["sourceTitle"], `${label}.sourceTitle`);
  if (sourceKind === "KAKAO_MAP_PLACE_PAGE" && sourceTitle !== null) {
    return fail(`${label} Kakao citation title must be null`);
  }
  const observedAt = secondTimestamp(record["observedAt"], `${label}.observedAt`);
  const publishedAt = record["publishedAt"] === null ? null
    : secondTimestamp(record["publishedAt"], `${label}.publishedAt`);
  if (publishedAt !== null && (retrievalMethod !== "TAVILY_RESEARCH" ||
    Date.parse(publishedAt) < 0 || publishedAt > observedAt)) {
    return fail(`${label} has an invalid Research publication date`);
  }
  return {
    id: uuid(record["id"], `${label}.id`),
    sourceKind,
    retrievalMethod,
    sourceUrl: citationUrl(record["sourceUrl"], `${label}.sourceUrl`),
    sourceTitle,
    publishedAt,
    observedAt,
  };
};

const timeMinutes = (value: unknown, allowTwentyFour: boolean, label: string): number => {
  const candidate = text(value, label);
  if (allowTwentyFour && candidate === "24:00") return 1_440;
  const match = /^(?:([01][0-9]|2[0-3]):([0-5][0-9]))$/.exec(candidate);
  if (match === null) return fail(`${label} must be canonical HH:mm`);
  return Number(match[1]) * 60 + Number(match[2]);
};

type ParsedInterval = Readonly<{
  interval: SavedPlaceCardBusinessHoursInterval;
  start: number;
  end: number;
}>;

const interval = (value: unknown, label: string): ParsedInterval => {
  const record = exactObject(value, label, ["start", "end", "endsNextDay"]);
  const startValue = text(record["start"], `${label}.start`);
  const endValue = text(record["end"], `${label}.end`);
  const start = timeMinutes(startValue, false, `${label}.start`);
  const rawEnd = timeMinutes(endValue, true, `${label}.end`);
  if (typeof record["endsNextDay"] !== "boolean") {
    return fail(`${label}.endsNextDay must be boolean`);
  }
  const expectedNextDay = rawEnd < start;
  if (rawEnd === start || record["endsNextDay"] !== expectedNextDay ||
    (rawEnd === 1_440 && record["endsNextDay"])) {
    return fail(`${label} has an invalid overnight tuple`);
  }
  return {
    interval: { start: startValue, end: endValue, endsNextDay: record["endsNextDay"] },
    start,
    end: expectedNextDay ? rawEnd + 1_440 : rawEnd,
  };
};

const intervals = (value: unknown, maximum: number, label: string): readonly ParsedInterval[] => {
  const parsed = array(value, 0, maximum, label)
    .map((entry, index) => interval(entry, `${label}[${String(index)}]`));
  for (let index = 1; index < parsed.length; index += 1) {
    const previous = parsed[index - 1];
    const current = parsed[index];
    if (previous === undefined || current === undefined || previous.end >= current.start) {
      return fail(`${label} must be sorted, disjoint and stable-unioned`);
    }
  }
  return parsed;
};

const validCalendarDate = (year: number, month: number, day: number): boolean => {
  const leap = year % 4 === 0 && (year % 100 !== 0 || year % 400 === 0);
  const lengths = [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31];
  return month >= 1 && month <= 12 && day >= 1 && day <= (lengths[month - 1] ?? 0);
};

const validateExceptionLabel = (kind: string, value: unknown, label: string): string => {
  const candidate = normalizedText(value, 128, label);
  const match = /^(공휴일|설날|추석|매월 (?:첫째|둘째|셋째|넷째|다섯째|마지막) [월화수목금토일]요일)(?: (.+))?$/
    .exec(candidate);
  if (match === null) return fail(`${label} must use the canonical exception grammar`);
  const base = match[1] ?? "";
  const matchesKind = (kind === "PUBLIC_HOLIDAY" && base === "공휴일") ||
    (kind === "LUNAR_NEW_YEAR" && base === "설날") ||
    (kind === "CHUSEOK" && base === "추석") ||
    (kind === "NTH_WEEKDAY" && base.startsWith("매월 "));
  if (!matchesKind) return fail(`${label} must match its exception kind`);

  const suffix = match[2];
  if (suffix === undefined) return candidate;
  const iso = /^(\d{4})-(\d{2})-(\d{2})(?:~(\d{4})-(\d{2})-(\d{2}))?$/.exec(suffix);
  if (iso !== null) {
    const start = [Number(iso[1]), Number(iso[2]), Number(iso[3])] as const;
    const end = iso[4] === undefined
      ? start
      : [Number(iso[4]), Number(iso[5]), Number(iso[6])] as const;
    if (!validCalendarDate(...start) || !validCalendarDate(...end) ||
      `${iso[1]}-${iso[2]}-${iso[3]}` > `${iso[4] ?? iso[1]}-${iso[5] ?? iso[2]}-${iso[6] ?? iso[3]}`) {
      return fail(`${label} has an invalid or reversed ISO date suffix`);
    }
    return candidate;
  }
  const korean = /^([1-9]|1[0-2])월 ([1-9]|[12]\d|3[01])일(?:~([1-9]|1[0-2])월 ([1-9]|[12]\d|3[01])일)?$/.exec(suffix);
  if (korean === null) return fail(`${label} has an invalid date suffix`);
  const startMonth = Number(korean[1]);
  const startDay = Number(korean[2]);
  const endMonth = Number(korean[3] ?? korean[1]);
  const endDay = Number(korean[4] ?? korean[2]);
  if (!validCalendarDate(2000, startMonth, startDay) ||
    !validCalendarDate(2000, endMonth, endDay) ||
    startMonth * 32 + startDay > endMonth * 32 + endDay) {
    return fail(`${label} has an invalid or reversed Korean date suffix`);
  }
  return candidate;
};

const scheduleEntry = <T extends "day" | "exception">(
  value: unknown,
  label: string,
  kind: T,
): T extends "day" ? SavedPlaceCardBusinessHoursDayEntry : SavedPlaceCardBusinessHoursException => {
  const isDay = kind === "day";
  const keys = isDay
    ? ["day", "status", "openIntervals", "breakIntervals"] as const
    : ["kind", "label", "status", "openIntervals", "breakIntervals"] as const;
  const record = exactObject(value, label, keys);
  const status = enumValue(
    record["status"],
    isDay
      ? SAVED_PLACE_CARD_BUSINESS_HOURS_DAY_STATUSES
      : ["OPEN", "CLOSED", "OPEN_24_HOURS"] as const,
    `${label}.status`,
  );
  const openIntervals = intervals(record["openIntervals"], 3, `${label}.openIntervals`);
  const breakIntervals = intervals(record["breakIntervals"], 3, `${label}.breakIntervals`);
  if (status === "OPEN") {
    if (openIntervals.length === 0) return fail(`${label} OPEN requires an interval`);
    for (const item of breakIntervals) {
      if (!openIntervals.some((open) =>
        (item.start >= open.start && item.end <= open.end) ||
        (open.end > 1_440 && item.start + 1_440 >= open.start &&
          item.end + 1_440 <= open.end))) {
        return fail(`${label} break interval must be contained in an open interval`);
      }
    }
    if (openIntervals.length === 1 && openIntervals[0]?.start === 0 &&
      openIntervals[0]?.end === 1_440 && breakIntervals.length === 0) {
      return fail(`${label} full-day break-free interval must be OPEN_24_HOURS`);
    }
  } else if (openIntervals.length !== 0 || breakIntervals.length !== 0) {
    return fail(`${label} non-OPEN status forbids intervals`);
  }
  const common = {
    status,
    openIntervals: openIntervals.map((item) => item.interval),
    breakIntervals: breakIntervals.map((item) => item.interval),
  };
  if (isDay) {
    return {
      day: enumValue(record["day"], SAVED_PLACE_CARD_BUSINESS_DAYS, `${label}.day`),
      ...common,
    } as unknown as T extends "day"
      ? SavedPlaceCardBusinessHoursDayEntry
      : SavedPlaceCardBusinessHoursException;
  }
  const exceptionKind = enumValue(
    record["kind"], SAVED_PLACE_CARD_BUSINESS_HOURS_EXCEPTION_KINDS, `${label}.kind`,
  );
  return {
    kind: exceptionKind,
    label: validateExceptionLabel(exceptionKind, record["label"], `${label}.label`),
    ...common,
  } as unknown as T extends "day"
    ? SavedPlaceCardBusinessHoursDayEntry
    : SavedPlaceCardBusinessHoursException;
};

const businessHoursValue = (value: unknown, label: string): SavedPlaceCardBusinessHoursValue => {
  const record = exactObject(value, label, ["timeZone", "days", "exceptions"]);
  const days = array(record["days"], 7, 7, `${label}.days`)
    .map((entry, index) => scheduleEntry(entry, `${label}.days[${String(index)}]`, "day"));
  days.forEach((entry, index) => {
    if (entry.day !== SAVED_PLACE_CARD_BUSINESS_DAYS[index]) {
      return fail(`${label}.days must be exact MON..SUN order`);
    }
  });
  const exceptions = array(record["exceptions"], 0, 8, `${label}.exceptions`)
    .map((entry, index) => scheduleEntry(entry, `${label}.exceptions[${String(index)}]`, "exception"));
  requireUnique(
    exceptions.map((entry) => `${entry.kind}\0${entry.label}`),
    `${label}.exceptions`,
  );
  if (!days.some((entry) => entry.status !== "NOT_STATED") && exceptions.length === 0) {
    return fail(`${label} requires at least one surviving schedule entry`);
  }
  return {
    timeZone: literal(record["timeZone"], "Asia/Seoul", `${label}.timeZone`),
    days,
    exceptions,
  };
};

const enrichmentBusinessHours = (
  value: unknown,
): SavedPlaceCardEnrichmentBusinessHours => {
  const label = "detailV2.placeEnrichment.businessHours";
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return fail(`${label} must be an object`);
  }
  const rawStatus = (value as Record<string, unknown>)["status"];
  if (rawStatus !== "AVAILABLE") {
    const record = exactObject(value, label, ["status"]);
    return {
      status: enumValue(
        record["status"], SAVED_PLACE_CARD_BUSINESS_HOURS_ABSENCE_STATUSES, `${label}.status`,
      ),
    };
  }
  const record = exactObject(value, label, [
    "status", "value", "provenance", "observedAt", "citationIds",
  ]);
  const citationIds = array(record["citationIds"], 1, 1, `${label}.citationIds`)
    .map((entry, index) => uuid(entry, `${label}.citationIds[${String(index)}]`));
  requireUnique(citationIds, `${label}.citationIds`);
  return {
    status: literal(record["status"], "AVAILABLE", `${label}.status`),
    value: businessHoursValue(record["value"], `${label}.value`),
    provenance: enumValue(
      record["provenance"], ["KAKAO_MAP_PLACE_PAGE", "GENERAL_WEB_PAGE"] as const, `${label}.provenance`,
    ),
    observedAt: secondTimestamp(record["observedAt"], `${label}.observedAt`),
    citationIds,
  };
};

const expectedSummaryGroups = (
  facts: readonly SavedPlaceCardEnrichmentFact[],
): readonly Readonly<{ topic: SavedPlaceCardSummaryTopic; factIds: readonly string[] }>[] => {
  const groups: { topic: SavedPlaceCardSummaryTopic; factIds: string[] }[] = [];
  const signatures = facts.filter((entry) => entry.type === "SIGNATURE_FEATURE");
  for (let index = 0; index < signatures.length; index += 3) {
    groups.push({
      topic: "SIGNATURE",
      factIds: signatures.slice(index, index + 3).map((entry) => entry.id),
    });
  }
  for (const [topic, type] of [
    ["MENU", "REPRESENTATIVE_MENU"],
    ["PARKING", "PARKING"],
    ["PRICE", "PRICE_RANGE"],
  ] as const) {
    facts.filter((entry) => entry.type === type)
      .forEach((entry) => groups.push({ topic, factIds: [entry.id] }));
  }
  return groups;
};

const enrichment = (
  value: unknown,
  placeExternalUrl: string,
): SavedPlaceCardEnrichment | null => {
  if (value === null) return null;
  const record = exactObject(value, "detailV2.placeEnrichment", [
    "status", "researchedAt", "facts", "citations", "summaryItems", "keywords",
    "businessHours",
  ]);
  const status = enumValue(
    record["status"], SAVED_PLACE_CARD_ENRICHMENT_STATUSES,
    "detailV2.placeEnrichment.status",
  );
  const researchedAt = record["researchedAt"] === null
    ? null
    : secondTimestamp(record["researchedAt"], "detailV2.placeEnrichment.researchedAt");
  const facts = array(record["facts"], 0, 20, "detailV2.placeEnrichment.facts").map(fact);
  requireUnique(facts.map((entry) => entry.id), "detailV2.placeEnrichment.facts.id");
  requireUnique(
    facts.map((entry) => JSON.stringify({ type: entry.type, value: entry.value })),
    "detailV2.placeEnrichment.facts.value",
  );
  const counts = new Map<string, number>();
  for (const entry of facts) counts.set(entry.type, (counts.get(entry.type) ?? 0) + 1);
  if ((counts.get("SIGNATURE_FEATURE") ?? 0) > 8 ||
    (counts.get("REPRESENTATIVE_MENU") ?? 0) > 8 ||
    (counts.get("PARKING") ?? 0) > 1 ||
    (counts.get("PRICE_RANGE") ?? 0) > 3) {
    return fail("detailV2.placeEnrichment.facts exceeds a per-type cap");
  }

  const citations = array(record["citations"], 0, 32, "detailV2.placeEnrichment.citations")
    .map(citation);
  requireUnique(citations.map((entry) => entry.id), "detailV2.placeEnrichment.citations.id");
  requireUnique(
    citations.map((entry) => JSON.stringify([
      entry.sourceKind,
      entry.retrievalMethod,
      entry.sourceUrl,
      entry.sourceTitle,
      entry.publishedAt,
      entry.observedAt,
    ])),
    "detailV2.placeEnrichment.citations.value",
  );
  const citationsById = new Map(citations.map((entry, index) => [entry.id, { entry, index }]));
  for (const entry of facts) {
    for (const citationId of entry.citationIds) {
      const cited = citationsById.get(citationId)?.entry;
      if (cited === undefined || cited.sourceKind !== "GENERAL_WEB_PAGE") {
        return fail("detailV2.placeEnrichment fact citations must be same-response general citations");
      }
    }
  }

  const businessHours = enrichmentBusinessHours(record["businessHours"]);
  if (businessHours.status === "AVAILABLE") {
    const origin = citationsById.get(businessHours.citationIds[0]!)?.entry;
    for (const citationId of businessHours.citationIds) {
      const cited = citationsById.get(citationId)?.entry;
      if (
        cited === undefined || cited.sourceKind !== businessHours.provenance ||
        cited.publishedAt !== origin?.publishedAt ||
        (businessHours.provenance === "KAKAO_MAP_PLACE_PAGE"
          ? cited.retrievalMethod !== "TAVILY_EXTRACT" || cited.sourceUrl !== placeExternalUrl
          : cited.retrievalMethod !== "TAVILY_RESEARCH")
      ) return fail("detailV2.placeEnrichment hours require matching source provenance");
    }
  }

  const summaryItems = array(
    record["summaryItems"], 0, 15, "detailV2.placeEnrichment.summaryItems",
  ).map((entry, index): SavedPlaceCardEnrichmentSummaryItem => {
    const label = `detailV2.placeEnrichment.summaryItems[${String(index)}]`;
    const item = exactObject(entry, label, ["topic", "text", "factIds", "citationIds"]);
    const topic = enumValue(item["topic"], SAVED_PLACE_CARD_SUMMARY_TOPICS, `${label}.topic`);
    const factIds = array(item["factIds"], 1, 3, `${label}.factIds`)
      .map((factId, factIndex) => uuid(factId, `${label}.factIds[${String(factIndex)}]`));
    const citationIds = array(item["citationIds"], 1, 9, `${label}.citationIds`)
      .map((citationId, citationIndex) => uuid(
        citationId, `${label}.citationIds[${String(citationIndex)}]`,
      ));
    requireUnique(factIds, `${label}.factIds`);
    requireUnique(citationIds, `${label}.citationIds`);
    return {
      topic,
      text: normalizedText(item["text"], 512, `${label}.text`),
      factIds,
      citationIds,
    };
  });

  const factsById = new Map(facts.map((entry) => [entry.id, entry]));
  const expectedGroups = expectedSummaryGroups(facts);
  if (summaryItems.length > 0) {
    if (summaryItems.length !== expectedGroups.length) {
      return fail("detailV2.placeEnrichment.summaryItems must cover every eligible fact");
    }
    summaryItems.forEach((item, index) => {
      const expected = expectedGroups[index];
      if (expected === undefined || item.topic !== expected.topic ||
        !sameValues(item.factIds, expected.factIds)) {
        return fail("detailV2.placeEnrichment.summaryItems has invalid topic/fact order");
      }
      const expectedCitationIds = [...new Set(item.factIds.flatMap((factId) => {
        const referencedFact = factsById.get(factId);
        if (referencedFact === undefined || referencedFact.type !== TOPIC_FACT_TYPE[item.topic]) {
          return fail("detailV2.placeEnrichment.summaryItems references an invalid fact");
        }
        return [...referencedFact.citationIds];
      }))].sort((left, right) =>
        (citationsById.get(left)?.index ?? Number.MAX_SAFE_INTEGER) -
        (citationsById.get(right)?.index ?? Number.MAX_SAFE_INTEGER));
      if (!sameValues(item.citationIds, expectedCitationIds)) {
        return fail("detailV2.placeEnrichment.summaryItems citation union is invalid");
      }
    });
  }

  const keywords = array(record["keywords"], 0, 45, "detailV2.placeEnrichment.keywords")
    .map((entry, index) => normalizedText(
      entry, 256, `detailV2.placeEnrichment.keywords[${String(index)}]`,
    ));
  requireUnique(keywords, "detailV2.placeEnrichment.keywords");
  if ((summaryItems.length === 0) !== (keywords.length === 0)) {
    return fail("detailV2.placeEnrichment summary and keyword projections must coexist");
  }

  const referencedCitations = new Set(facts.flatMap((entry) => [...entry.citationIds]));
  if (businessHours.status === "AVAILABLE") {
    businessHours.citationIds.forEach((citationId) => referencedCitations.add(citationId));
  }
  if (citations.some((entry) => !referencedCitations.has(entry.id))) {
    return fail("detailV2.placeEnrichment.citations contains an orphan citation");
  }

  if (status === "PREPARING" || status === "FAILED") {
    const expectedHours = status === "PREPARING" ? "NOT_READY" : "FAILED";
    if (
      researchedAt !== null || facts.length !== 0 || citations.length !== 0 ||
      summaryItems.length !== 0 || keywords.length !== 0 || businessHours.status !== expectedHours
    ) return fail(`detailV2.placeEnrichment ${status} tuple is invalid`);
  } else {
    if (researchedAt === null || businessHours.status === "NOT_READY") {
      return fail(`detailV2.placeEnrichment ${status} requires a terminal snapshot`);
    }
    if (citations.some((entry) => entry.observedAt !== researchedAt) ||
      (businessHours.status === "AVAILABLE" && businessHours.observedAt !== researchedAt)) {
      return fail("detailV2.placeEnrichment snapshot timestamps must be identical");
    }
    if (status === "READY" &&
      !(["AVAILABLE", "NOT_FOUND"] as const).includes(
        businessHours.status as "AVAILABLE" | "NOT_FOUND",
      )) return fail("detailV2.placeEnrichment READY hours tuple is invalid");
    if (status === "READY" && facts.length > 0 && summaryItems.length === 0) {
      return fail("detailV2.placeEnrichment READY facts require persisted summary items");
    }
    if (status === "PARTIAL" && businessHours.status === "FAILED" && facts.length === 0) {
      return fail("detailV2.placeEnrichment PARTIAL failed hours require usable facts");
    }
    if (facts.length === 0 && (summaryItems.length !== 0 || keywords.length !== 0)) {
      return fail("detailV2.placeEnrichment empty facts forbid summary projection");
    }
  }

  return { status, researchedAt, facts, citations, summaryItems, keywords, businessHours };
};

export const parseSavedPlaceCardDetailV2Response = (
  value: unknown, mapAware = false,
): SavedPlaceCardDetailV2Response => {
  const root = exactObject(value, "detailV2", [
    "schemaVersion", "card", "presentation", "representativeSource", "sources",
    "place", "contentAvailability", "facts", "summary", "capabilities",
    "sourceContexts", "sharedPlaceClaims", "placeEnrichment",
  ]);
  literal(
    root["schemaVersion"], mapAware ? "pinpop-saved-place-card-detail-map-aware.v1" : SAVED_PLACE_CARD_DETAIL_V2_SCHEMA_VERSION,
    "detailV2.schemaVersion",
  );
  const inherited = parseSavedPlaceCardDetailResponse({
    schemaVersion: SAVED_PLACE_CARD_DETAIL_SCHEMA_VERSION,
    card: root["card"],
    presentation: root["presentation"],
    representativeSource: root["representativeSource"],
    sources: root["sources"],
    place: root["place"],
    contentAvailability: root["contentAvailability"],
    facts: root["facts"],
    summary: root["summary"],
    capabilities: root["capabilities"],
  }, mapAware);
  const sourceIds = inherited.sources.items.filter(source => source.platform === "INSTAGRAM").map((source) => source.id);
  const contexts = sourceContexts(root["sourceContexts"], sourceIds);
  const claims = sharedClaims(root["sharedPlaceClaims"], contexts);
  return {
    schemaVersion: SAVED_PLACE_CARD_DETAIL_V2_SCHEMA_VERSION,
    card: inherited.card,
    presentation: inherited.presentation,
    representativeSource: inherited.representativeSource,
    sources: inherited.sources,
    place: inherited.place,
    contentAvailability: inherited.contentAvailability,
    facts: inherited.facts,
    summary: inherited.summary,
    capabilities: inherited.capabilities,
    sourceContexts: contexts,
    sharedPlaceClaims: claims,
    placeEnrichment: enrichment(root["placeEnrichment"], inherited.place.externalUrl),
  };
};
