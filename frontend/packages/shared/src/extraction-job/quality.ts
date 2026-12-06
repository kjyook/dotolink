import { parsePlaceSourceInformation } from "../place-resolution/source-information";
import { utf8ByteLength, isWellFormedUnicode } from "../extraction/code-points";
import {
  parseQualityLookup,
  validateQualityRegionPolicy,
  parseQualityRegion,
  parsePlaceRecovery,
  projectQualityPlace,
  type QualityPlace,
  type PlaceRecovery,
} from "../place-resolution/quality";
import {
  extractionFieldReaders as read,
  parseExtractionJobSelection,
  parseExtractionSource,
} from "./parse";
import {
  ExtractionJobContractViolation,
  type ExtractionJobSelection,
  type ExtractionSource,
} from "./types";
import type { PlaceSelectionState } from "../place-resolution/selection";
export interface QualityExtractionField {
  readonly value: string | null;
  readonly warningCodes: readonly "EVIDENCE_MISMATCH"[];
}
export interface QualityExtractionPlace extends Omit<
  QualityPlace,
  "placeName" | "branchHint" | "regionHint" | "addressHint" | "contextHint"
> {
  readonly placeName: QualityExtractionField;
  readonly branchHint: QualityExtractionField;
  readonly regionHint: QualityExtractionField;
  readonly addressHint: QualityExtractionField;
  readonly contextHint: QualityExtractionField;
}
export interface QualityExtractionJobSelection {
  readonly schemaVersion: "extraction-job-selection.v2";
  readonly jobId: string;
  readonly resultRevision: number;
  readonly expiresAt: string;
  readonly source: ExtractionSource;
  readonly places: readonly QualityExtractionPlace[];
  readonly saveProof: string | null;
  readonly saveProofExpiresAt: string | null;
  readonly recovery: PlaceRecovery;
}
export type AnyExtractionJobSelection =
  ExtractionJobSelection | QualityExtractionJobSelection;
function fail(path: string): never {
  throw new ExtractionJobContractViolation(path, "invalid quality selection");
}
function field(value: unknown, path: string): QualityExtractionField {
  const f = read.exact(value, path, ["value", "warningCodes"]);
  if (
    !Array.isArray(f.warningCodes) ||
    f.warningCodes.length > 1 ||
    f.warningCodes.some((w) => w !== "EVIDENCE_MISMATCH") ||
    (f.value !== null &&
      (typeof f.value !== "string" ||
        !isWellFormedUnicode(f.value) ||
        !f.value.trim() ||
        utf8ByteLength(f.value) > 512 ||
        f.warningCodes.length !== 0))
  )
    fail(path);
  return f as unknown as QualityExtractionField;
}
/** v2 is an explicitly tagged union. Legacy payloads are still parsed by the frozen v1 reader. */
export function parseExtractionJobSelectionV2(
  value: unknown,
): AnyExtractionJobSelection {
  const wrapper = read.exact(value, "$", [
    "schemaVersion",
    "profile",
    "result",
  ]);
  if (wrapper.schemaVersion !== "extraction-job-selection.v2") fail("$");
  if (wrapper.profile === "LEGACY_V1")
    return parseExtractionJobSelection(wrapper.result);
  if (wrapper.profile !== "QUALITY_V2") fail("$.profile");
  const r = read.exact(wrapper.result, "$.result", [
    "schemaVersion",
    "jobId",
    "resultRevision",
    "expiresAt",
    "source",
    "places",
    "saveProof",
    "saveProofExpiresAt",
    "recovery",
  ]);
  if (r.schemaVersion !== "extraction-job-selection.v2")
    fail("$.result.schemaVersion");
  const jobId = read.uuid(r.jobId, "$.jobId"),
    resultRevision = read.safeInteger(r.resultRevision, "$.resultRevision", 1),
    expiresAt = read.timestamp(r.expiresAt, "$.expiresAt");
  const source = parseExtractionSource(r.source),
    recovery = parsePlaceRecovery(r.recovery);
  if (!Array.isArray(r.places) || r.places.length > 10) fail("$.places");
  const places = r.places.map((value, index): QualityExtractionPlace => {
    const path = `$.places[${index}]`,
      p = read.exact(value, path, [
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
    const placeName = field(p.placeName, path + ".placeName"),
      branchHint = field(p.branchHint, path + ".branchHint"),
      regionHint = field(p.regionHint, path + ".regionHint"),
      addressHint = field(p.addressHint, path + ".addressHint"),
      contextHint = field(p.contextHint, path + ".contextHint");
    if (
      (p.identityKind === "NAMED") !== (placeName.value !== null) ||
      placeName.warningCodes.length !== 0 ||
      (p.identityKind === "ADDRESS_ONLY" && addressHint.value === null)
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
    const lookup = parseQualityLookup(p.lookup, path + ".lookup"),
      recovery = parsePlaceRecovery(p.recovery);
    validateQualityRegionPolicy(effectiveRegion, lookup, String(p.identityKind), path);
    if (
      lookup.candidates.some(
        (c) => !c.candidateId.startsWith(`kc-${index + 1}-`),
      )
    )
      fail(path);
    if (
      lookup.candidates.length > 0 &&
      (p.identityKind === "ADDRESS_ONLY" || lookup.candidates.length > 1) &&
      (recovery.reason !== "NEEDS_USER_INPUT" ||
        recovery.nextAction !== "SELECT")
    )
      fail(path);
    if (lookup.candidates.length === 0 && recovery.nextAction === "SELECT")
      fail(path);
    return {
      placeContextId: p.placeContextId as string,
      placeName,
      branchHint,
      regionHint,
      addressHint,
      contextHint,
      effectiveRegion,
      regionStatus: p.regionStatus as QualityExtractionPlace["regionStatus"],
      lookup,
      identityKind: p.identityKind as QualityExtractionPlace["identityKind"],
      sourceInformation: parsePlaceSourceInformation(p.sourceInformation, path + ".sourceInformation"),
      recovery,
    };
  });
  const candidates = places.reduce((n, p) => n + p.lookup.candidates.length, 0);
  if (
    (candidates === 0) !== (r.saveProof === null) ||
    (r.saveProof === null) !== (r.saveProofExpiresAt === null)
  )
    fail("$.saveProof");
  const saveProofExpiresAt =
    r.saveProofExpiresAt === null
      ? null
      : read.timestamp(r.saveProofExpiresAt, "$.saveProofExpiresAt");
  if (
    (r.saveProof !== null &&
      (typeof r.saveProof !== "string" ||
        !/^ppsp1\.[A-Za-z0-9_.-]+$/.test(r.saveProof) ||
        r.saveProof.length > 135168)) ||
    (saveProofExpiresAt !== null &&
      Date.parse(saveProofExpiresAt) > Date.parse(expiresAt))
  )
    fail("$.saveProof");
  // A retained provider-failure result has accepted rows but no candidates.
  // Its job status carries the failure; this selection payload retains NONE/NONE.
  // A request deadline can leave a row NOT_STARTED before any provider response.
  const failedLookup = (status: string) =>
    ["NOT_STARTED", "FAILED", "TIMED_OUT", "RATE_LIMITED"].includes(status);
  const retainedProviderFailure =
    places.some((place) => failedLookup(place.lookup.status)) &&
    places.every((place) =>
      failedLookup(place.lookup.status)
        ? place.recovery.reason === "NONE"
        : place.lookup.status === "NO_CANDIDATE" &&
          place.recovery.reason === "NO_CANDIDATE_FOUND",
    );
  if (
    candidates === 0 &&
    recovery.nextAction !== "SEARCH" &&
    !(
      retainedProviderFailure &&
      recovery.reason === "NONE" &&
      recovery.nextAction === "NONE"
    )
  )
    fail("$.recovery");
  return {
    schemaVersion: "extraction-job-selection.v2",
    jobId,
    resultRevision,
    expiresAt,
    source,
    places,
    saveProof: r.saveProof as string | null,
    saveProofExpiresAt,
    recovery,
  };
}
export function projectQualityExtractionRow(place: QualityExtractionPlace) {
  // The row projector consumes values only. No evidence is reconstructed for durable selections.
  return projectQualityPlace(place);
}
export function extractionCandidateProofIds(
  response: AnyExtractionJobSelection,
): Readonly<Record<string, string>> {
  if (response.schemaVersion === "extraction-job-selection.v1")
    return Object.fromEntries(
      response.places.flatMap((p) =>
        p.candidates.map((c) => [c.candidateId, c.candidateId]),
      ),
    );
  return Object.fromEntries(
    response.places.flatMap((p) =>
      p.lookup.candidates.map((c) => [
        c.candidateId,
        `${p.placeContextId}:kakao:${c.providerPlaceId}`,
      ]),
    ),
  );
}
export function selectedExtractionCandidateIds(
  response: AnyExtractionJobSelection,
  selections: PlaceSelectionState,
): readonly string[] {
  const ids = extractionCandidateProofIds(response);
  return response.places.flatMap((p) => {
    const id = selections[p.placeContextId];
    return id && ids[id] ? [ids[id]] : [];
  });
}
