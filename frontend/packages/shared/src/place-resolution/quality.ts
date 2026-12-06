import { parsePlaceSourceInformation, type PlaceSourceInformation } from "./source-information";
import { codePointSlice, utf8ByteLength } from "../extraction/code-points";
import {
  PlaceResolutionContractViolation,
  placeResolutionFieldReaders as read,
} from "./parse";
import {
  sourcePresentationFieldReaders as sourceRead,
  parsePlaceCandidateResolutionResponseV3,
} from "./v3-parse";
import {
  PLACE_RESOLUTION_V3_SCHEMA_VERSION,
  PLACE_RESOLUTION_V3_PROCESSING_POLICY,
  PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION,
  type PlaceCandidateResolutionResponseV3,
} from "./v3-types";
import {
  RESOLUTION_REASON_CODES,
  RESOLUTION_STATUSES,
  RESOLUTION_WARNING_CODES,
  PLACE_RESOLUTION_SOURCE_PREVIEW_PROFILE_VERSION,
  type PlaceContextResolution,
  type PlaceResolutionLookup,
  type ResolutionEffectiveRegion,
} from "./types";
import {
  projectPlaceLookupStatus,
  projectResolutionStatus,
  type PlaceResolutionRowViewModel,
  type PlaceResolutionViewModel,
} from "./projection";
import type { PlaceSelectionState } from "./selection";

export const PLACE_RESOLUTION_V4_SCHEMA_VERSION =
  "instagram-place-candidate-resolution.v4" as const;
export const PLACE_RESOLUTION_V4_PROCESSING_POLICY =
  "PUBLIC_URL_SOURCE_ENTRY_ADDRESS_RECOVERY_V1" as const;
export interface PlaceRecovery {
  readonly reason:
    "NONE" | "SOURCE_INCOMPLETE" | "NO_CANDIDATE_FOUND" | "NEEDS_USER_INPUT";
  readonly nextAction: "NONE" | "SEARCH" | "SELECT";
}
export type QualityRegionPolicy = "korean-admin-region-v2" | "korean-first-level-region-v1";
function supportedRegionPolicy(value: unknown): value is QualityRegionPolicy {
  return value === "korean-admin-region-v2" || value === "korean-first-level-region-v1";
}

export interface QualityRegion extends Omit<
  ResolutionEffectiveRegion,
  "source" | "policyVersion"
> {
  readonly source:
    ResolutionEffectiveRegion["source"] | "ADDRESS" | "ADDRESS_AND_PLACE";
  readonly policyVersion: QualityRegionPolicy;
}
export interface QualityLookup extends Omit<
  PlaceResolutionLookup,
  "reasonCode" | "regionPolicyVersion"
> {
  readonly reasonCode:
    | PlaceResolutionLookup["reasonCode"]
    | "SOURCE_REGION_CONFLICT"
    | "SOURCE_INCOMPLETE";
  readonly regionPolicyVersion: QualityRegionPolicy;
}
export interface QualityPlace extends Omit<
  PlaceContextResolution,
  "effectiveRegion" | "lookup"
> {
  readonly identityKind: "NAMED" | "ADDRESS_ONLY";
  readonly sourceInformation: PlaceSourceInformation | null;
  readonly effectiveRegion: QualityRegion | null;
  readonly lookup: QualityLookup;
  readonly recovery: PlaceRecovery;
}
export interface PlaceCandidateResolutionResponseV4 extends Omit<
  PlaceCandidateResolutionResponseV3,
  "schemaVersion" | "processingPolicy" | "places" | "reasonCode"
> {
  readonly schemaVersion: typeof PLACE_RESOLUTION_V4_SCHEMA_VERSION;
  readonly processingPolicy: typeof PLACE_RESOLUTION_V4_PROCESSING_POLICY;
  readonly places: readonly QualityPlace[];
  readonly reasonCode:
    PlaceCandidateResolutionResponseV3["reasonCode"] | "SOURCE_REGION_CONFLICT";
  readonly recovery: PlaceRecovery;
}
export type SourceEntryResolutionResponse =
  PlaceCandidateResolutionResponseV3 | PlaceCandidateResolutionResponseV4;
function fail(path: string): never {
  throw new PlaceResolutionContractViolation(path, "invalid quality contract");
}
export function parsePlaceRecovery(value: unknown): PlaceRecovery {
  const r = read.exact(value, "$.recovery", ["reason", "nextAction"]);
  if (!(
    (r.reason === "NONE" && r.nextAction === "NONE") ||
    ((r.reason === "SOURCE_INCOMPLETE" || r.reason === "NO_CANDIDATE_FOUND") &&
      r.nextAction === "SEARCH") ||
    (r.reason === "NEEDS_USER_INPUT" &&
      (r.nextAction === "SEARCH" || r.nextAction === "SELECT"))
  ))
    fail("$.recovery");
  return r as unknown as PlaceRecovery;
}
export function parseQualityLookup(
  value: unknown,
  path: string,
): QualityLookup {
  const r = read.exact(value, path, [
    "status",
    "reasonCode",
    "warningCodes",
    "retryable",
    "observedCount",
    "retainedCount",
    "rejectedCount",
    "regionPolicyVersion",
    "rejectionReasonCounts",
    "requiresSelection",
    "candidates",
  ]);
  if (!supportedRegionPolicy(r.regionPolicyVersion)) fail(path);
  const successorReason =
    r.reasonCode === "SOURCE_REGION_CONFLICT" ||
    r.reasonCode === "SOURCE_INCOMPLETE";
  if (successorReason && r.status !== "SOURCE_INCOMPLETE") fail(path);
  const candidates = r.regionPolicyVersion === "korean-first-level-region-v1"
    ? (Array.isArray(r.candidates) ? r.candidates.map((c, i) => read.candidate(c, `${path}.candidates[${i}]`)) : fail(path))
    : null;
  const common = read.lookup(
    {
      ...r,
      regionPolicyVersion: "korean-admin-region-v1",
      // Keep every legacy partition/order check, while validating actual new-policy grades above.
      candidates: candidates?.map((c) => ({ ...c, regionMatch: "UNVERIFIED" })) ?? r.candidates,
      reasonCode: successorReason ? "QUERY_TOO_LONG" : r.reasonCode,
    },
    path,
  );
  return {
    ...common,
    candidates: candidates ?? common.candidates,
    reasonCode: r.reasonCode as QualityLookup["reasonCode"],
    regionPolicyVersion: r.regionPolicyVersion,
  };
}
export function parseQualityRegion(
  value: unknown,
  path: string,
): QualityRegion | null {
  if (value === null) return null;
  const r = read.exact(value, path, [
    "source",
    "displayText",
    "canonicalFirstLevel",
    "lowerLevelTokens",
    "canonicalProvenance",
    "policyVersion",
  ]);
  if (
    ![
      "PLACE",
      "COLLECTION",
      "COLLECTION_AND_PLACE",
      "ADDRESS",
      "ADDRESS_AND_PLACE",
    ].includes(String(r.source)) ||
    !supportedRegionPolicy(r.policyVersion) ||
    typeof r.displayText !== "string" ||
    !r.displayText.trim() ||
    utf8ByteLength(r.displayText) > 1025 ||
    !Array.isArray(r.lowerLevelTokens) ||
    r.lowerLevelTokens.length > 3 ||
    r.lowerLevelTokens.some((t) => typeof t !== "string" || !t.trim()) ||
    (r.canonicalFirstLevel === null
      ? r.canonicalProvenance !== null || r.lowerLevelTokens.length !== 0
      : typeof r.canonicalFirstLevel !== "string" ||
        r.canonicalProvenance !== "ALIAS_TABLE")
  )
    fail(path);
  return r as unknown as QualityRegion;
}
export function validateQualityRegionPolicy(
  region: QualityRegion | null,
  lookup: QualityLookup,
  identityKind: string,
  path: string,
): void {
  if (region !== null && region.policyVersion !== lookup.regionPolicyVersion) fail(path);
  if (identityKind === "NAMED" && lookup.regionPolicyVersion === "korean-first-level-region-v1" &&
    region !== null && (region.canonicalFirstLevel === null || region.lowerLevelTokens.length !== 0)) fail(path);
}
export function parsePlaceCandidateResolutionResponseV4(
  value: unknown,
): PlaceCandidateResolutionResponseV4 {
  const r = read.exact(value, "$", [
    "schemaVersion",
    "requestId",
    "processingPolicy",
    "input",
    "access",
    "document",
    "acquisition",
    "cleanup",
    "contextExtraction",
    "collectionContext",
    "sourcePresentation",
    "places",
    "saveProof",
    "status",
    "reasonCode",
    "warningCodes",
    "retryable",
    "recovery",
  ]);
  if (
    r.schemaVersion !== PLACE_RESOLUTION_V4_SCHEMA_VERSION ||
    r.processingPolicy !== PLACE_RESOLUTION_V4_PROCESSING_POLICY ||
    typeof r.requestId !== "string" ||
    !/^[\x21-\x7e]{1,64}$/.test(r.requestId) ||
    typeof r.retryable !== "boolean" ||
    ![...RESOLUTION_STATUSES, "POLICY_BLOCKED"].includes(r.status as never)
  )
    fail("$");
  const context = sourceRead.context(r.contextExtraction);
  const carrying = ["SUCCEEDED", "PARTIAL", "NO_CANDIDATE"].includes(
    context.status,
  );
  const recovery = parsePlaceRecovery(r.recovery);
  if (!carrying) {
    // These terminal tuples are identical across versions. Validate the inherited envelope explicitly.
    const { recovery: ignored, ...terminal } = r;
    const legacy = parsePlaceCandidateResolutionResponseV3({
      ...terminal,
      schemaVersion: PLACE_RESOLUTION_V3_SCHEMA_VERSION,
      processingPolicy: PLACE_RESOLUTION_V3_PROCESSING_POLICY,
    });
    const expected =
      legacy.status === "SOURCE_INCOMPLETE" ? "SOURCE_INCOMPLETE" : "NONE";
    if (recovery.reason !== expected) fail("$.recovery");
    return {
      ...legacy,
      schemaVersion: PLACE_RESOLUTION_V4_SCHEMA_VERSION,
      processingPolicy: PLACE_RESOLUTION_V4_PROCESSING_POLICY,
      places: [],
      recovery,
    };
  }
  const input = read.input(r.input, "$.input");
  const access = read.access(r.access, "$.access");
  const acquisition = read.acquisition(r.acquisition, "$.acquisition");
  const cleanup = read.cleanup(r.cleanup, "$.cleanup");
  const doc = read.exact(r.document, "$.document", [
    "sourceUrl",
    "shortcode",
    "resolvedContentType",
    "caption",
    "coverage",
    "provenance",
    "previewImageUrl",
  ]);
  const provenance = read.exact(doc.provenance, "$.document.provenance", [
    "method",
    "actorId",
    "configuredBuild",
    "returnedBuild",
    "profileVersion",
    "collectedAt",
  ]);
  if (provenance.profileVersion !== PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION)
    fail("$.document.provenance");
  const common = read.document(
    {
      ...doc,
      provenance: {
        ...provenance,
        profileVersion: PLACE_RESOLUTION_SOURCE_PREVIEW_PROFILE_VERSION,
      },
    },
    "$.document",
  );
  const document = {
    ...common,
    provenance: {
      ...common.provenance,
      profileVersion: PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION,
    },
  };
  if (
    document.sourceUrl !== input.normalizedUrl ||
    document.caption.status !== "COLLECTED" ||
    document.caption.text === null ||
    acquisition.status !== "SUCCEEDED" ||
    cleanup.status !== "SUCCEEDED" ||
    access.decision !== "PUBLIC_URL_TRANSIENT_PREVIEW"
  )
    fail("$");
  const collectionContext = read.collection(
    r.collectionContext,
    "$.collectionContext",
  );
  const sourcePresentation = sourceRead.presentation(r.sourcePresentation);
  if (!Array.isArray(r.places) || r.places.length > 10) fail("$.places");
  const places = r.places.map((v, index): QualityPlace => {
    const path = `$.places[${index}]`;
    const p = read.exact(v, path, [
      "placeContextId",
      "placeName",
      "branchHint",
      "regionHint",
      "addressHint",
      "contextHint",
      "effectiveRegion",
      "regionStatus",
      "lookup",
      "identityKind",
      "sourceInformation",
      "recovery",
    ]);
    if (
      p.placeContextId !== `pc-${index + 1}` ||
      !["NAMED", "ADDRESS_ONLY"].includes(String(p.identityKind))
    )
      fail(path);
    const fields = {
      placeName: read.field(p.placeName, path + ".placeName"),
      branchHint: read.field(p.branchHint, path + ".branchHint"),
      regionHint: read.field(p.regionHint, path + ".regionHint"),
      addressHint: read.field(p.addressHint, path + ".addressHint"),
      contextHint: read.field(p.contextHint, path + ".contextHint"),
    };
    if (
      (p.identityKind === "NAMED") !== (fields.placeName.value !== null) ||
      (p.identityKind === "ADDRESS_ONLY" &&
        fields.addressHint.value === null) ||
      fields.placeName.warningCodes.length > 0
    )
      fail(path);
    for (const f of Object.values(fields))
      if (
        f.evidence &&
        codePointSlice(
          document.caption.text!,
          f.evidence.startCodePoint,
          f.evidence.endCodePoint,
        ) !== f.evidence.quote
      )
        fail(path);
    const effectiveRegion = parseQualityRegion(
      p.effectiveRegion,
      path + ".effectiveRegion",
    );
    if (
      !["MISSING", "RAW", "CANONICAL"].includes(String(p.regionStatus)) ||
      (p.regionStatus === "MISSING") !== (effectiveRegion === null) ||
      (effectiveRegion !== null &&
        (p.regionStatus === "CANONICAL") !==
          (effectiveRegion.canonicalFirstLevel !== null))
    )
      fail(path);
    const lookup = parseQualityLookup(p.lookup, path + ".lookup");
    validateQualityRegionPolicy(effectiveRegion, lookup, String(p.identityKind), path);
    const recovery = parsePlaceRecovery(p.recovery);
    if (
      lookup.candidates.some(
        (c) => !c.candidateId.startsWith(`kc-${index + 1}-`),
      )
    )
      fail(path);
    const expected =
      lookup.reasonCode === "SOURCE_REGION_CONFLICT"
        ? "NEEDS_USER_INPUT"
        : lookup.status === "SOURCE_INCOMPLETE"
          ? "SOURCE_INCOMPLETE"
          : lookup.candidates.length > 0
            ? p.identityKind === "ADDRESS_ONLY" ||
              lookup.candidates.length > 1 ||
              recovery.reason === "NEEDS_USER_INPUT"
              ? "NEEDS_USER_INPUT"
              : "NONE"
            : lookup.status === "NO_CANDIDATE"
              ? "NO_CANDIDATE_FOUND"
              : "NONE";
    if (
      recovery.reason !== expected ||
      (lookup.candidates.length > 0 &&
        recovery.reason === "NEEDS_USER_INPUT" &&
        recovery.nextAction !== "SELECT")
    )
      fail(path);
    return {
      placeContextId: p.placeContextId as string,
      ...fields,
      effectiveRegion,
      regionStatus: p.regionStatus as QualityPlace["regionStatus"],
      lookup,
      identityKind: p.identityKind as QualityPlace["identityKind"],
      sourceInformation: parsePlaceSourceInformation(p.sourceInformation, path + ".sourceInformation"),
      recovery,
    };
  });
  const saveProof = read.proof(r.saveProof, "$.saveProof");
  if (
    !Array.isArray(r.warningCodes) ||
    r.warningCodes.some(
      (w) => !RESOLUTION_WARNING_CODES.includes(w as never),
    ) ||
    new Set(r.warningCodes).size !== r.warningCodes.length
  )
    fail("$.warningCodes");
  if (
    r.reasonCode !== null &&
    ![...RESOLUTION_REASON_CODES, "SOURCE_REGION_CONFLICT"].includes(
      r.reasonCode as never,
    )
  )
    fail("$.reasonCode");
  const hasCandidates = places.some((p) => p.lookup.candidates.length > 0);
  if (
    (saveProof !== null && !hasCandidates) ||
    (hasCandidates &&
      (saveProof === null) !==
        r.warningCodes.includes("SAVE_PROOF_UNAVAILABLE"))
  )
    fail("$.saveProof");
  return {
    schemaVersion: PLACE_RESOLUTION_V4_SCHEMA_VERSION,
    processingPolicy: PLACE_RESOLUTION_V4_PROCESSING_POLICY,
    requestId: r.requestId,
    input,
    access,
    document,
    acquisition,
    cleanup,
    contextExtraction: context,
    collectionContext,
    sourcePresentation,
    places,
    saveProof,
    status: r.status as PlaceCandidateResolutionResponseV4["status"],
    reasonCode:
      r.reasonCode as PlaceCandidateResolutionResponseV4["reasonCode"],
    warningCodes:
      r.warningCodes as PlaceCandidateResolutionResponseV4["warningCodes"],
    retryable: r.retryable,
    recovery,
  };
}
export function projectQualityPlace(
  place: Pick<
    QualityPlace,
    "placeContextId" | "lookup" | "identityKind" | "recovery"
  > & {
    readonly placeName: { readonly value: string | null };
    readonly addressHint: { readonly value: string | null };
  },
): PlaceResolutionRowViewModel {
  return {
    placeContextId: place.placeContextId,
    captionPlaceName: place.placeName.value ?? "상호명 없음",
    addressHint: place.addressHint.value,
    state:
      place.lookup.candidates.length > 0 &&
      (place.identityKind === "ADDRESS_ONLY" ||
        place.recovery.reason === "NEEDS_USER_INPUT")
        ? "NEEDS_CHOICE"
        : projectPlaceLookupStatus(place.lookup.status),
    retryable: place.lookup.retryable,
    candidates: place.lookup.candidates.map((c) => ({
      candidateId: c.candidateId,
      provider: c.provider,
      providerPlaceName: c.placeName,
      displayAddress: c.roadAddressName ?? c.addressName!,
      categoryName: c.categoryName,
      longitude: c.longitude,
      latitude: c.latitude,
      placeUrl: c.placeUrl,
      isRegionVerified: c.regionMatch === "VERIFIED",
    })),
  };
}
export function projectQualityPlaceResolution(
  response: PlaceCandidateResolutionResponseV4,
): PlaceResolutionViewModel {
  const declared = response.collectionContext?.declaredPlaceCount.value ?? null;
  return {
    state:
      response.status === "POLICY_BLOCKED"
        ? "FAILED"
        : projectResolutionStatus(response.status),
    retryable: response.retryable,
    countMismatch:
      declared !== null && declared !== response.places.length
        ? { declared, extracted: response.places.length }
        : null,
    rows: response.places.map(projectQualityPlace),
  };
}
export function selectedQualityCandidateIds(
  response: PlaceCandidateResolutionResponseV4,
  selections: PlaceSelectionState,
): readonly string[] {
  return response.places.flatMap((p) =>
    p.lookup.candidates
      .filter((c) => c.candidateId === selections[p.placeContextId])
      .map((c) => `${p.placeContextId}:kakao:${c.providerPlaceId}`),
  );
}

export function sourceCandidateProofIds(response: {
  readonly places: readonly {
    readonly placeContextId: string;
    readonly lookup: {
      readonly candidates: readonly {
        readonly candidateId: string;
        readonly providerPlaceId: string;
      }[];
    };
  }[];
}): Readonly<Record<string, string>> {
  return Object.fromEntries(
    response.places.flatMap((p) =>
      p.lookup.candidates.map((c) => [
        c.candidateId,
        `${p.placeContextId}:kakao:${c.providerPlaceId}`,
      ]),
    ),
  );
}
