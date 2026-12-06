import {parseCanonicalSaveProof} from "../saved-place-card/parse";
import {mapUuid,mapCap} from "../map-place-search/wire";
import {extractionFieldReaders as read,parseExtractionSource} from "./parse";
import type {ExtractionSource} from "./types";
import {parseQualityRegion,parsePlaceRecovery,type PlaceRecovery} from "../place-resolution/quality";
import {parseNaverFullLookupV6,validNaverRecoverySummaryV6,type NaverQualityPlaceV6} from "../place-resolution/naver-v6";
import {parseNeutralExtractionJob,type NeutralExtractionJob,type PlaceProviderDiagnostic} from "./neutral";
import {parseNaverLookupDiagnosticSummary} from "../place-resolution/neutral-lookup";
import {parsePlaceSourceInformation} from "../place-resolution/source-information";
import {isWellFormedUnicode,utf8ByteLength} from "../extraction/code-points";
export interface NeutralExtractionField {readonly value:string|null;readonly warningCodes:readonly "EVIDENCE_MISMATCH"[];}
export interface NeutralExtractionPlace extends Omit<NaverQualityPlaceV6,"placeName"|"branchHint"|"regionHint"|"addressHint"|"contextHint">{
 readonly placeName:NeutralExtractionField;readonly branchHint:NeutralExtractionField;readonly regionHint:NeutralExtractionField;readonly addressHint:NeutralExtractionField;readonly contextHint:NeutralExtractionField;
}
export interface NeutralExtractionSelection {readonly schemaVersion:"extraction-job-selection.v4";readonly profile:"NAVER_V1";readonly dataEpoch:string;readonly job:NeutralExtractionJob;readonly lookupDiagnostic:PlaceProviderDiagnostic|null;readonly jobId:string;readonly resultRevision:number;readonly expiresAt:string;readonly source:ExtractionSource;readonly places:readonly NeutralExtractionPlace[];readonly saveProof:string|null;readonly saveProofExpiresAt:string|null;readonly recovery:PlaceRecovery;}
function fail(path:string):never{throw new Error(`Invalid neutral selection at ${path}`);}
/** Canonical wire timestamps preserve microseconds beyond JavaScript Date precision. */
function timestampOrderKey(value:string):string {
 const [seconds,fraction=""]=value.slice(0,-1).split(".");
 return seconds+"."+fraction.padEnd(6,"0");
}
function field(value:unknown,path:string):NeutralExtractionField{
 const f=read.exact(value,path,["value","warningCodes"]);if(!Array.isArray(f.warningCodes)||f.warningCodes.length>1||f.warningCodes.some(w=>w!=="EVIDENCE_MISMATCH")||(f.value!==null&&(typeof f.value!=="string"||!isWellFormedUnicode(f.value)||!f.value.trim()||utf8ByteLength(f.value)>512||f.warningCodes.length!==0)))fail(path);return f as unknown as NeutralExtractionField;
}
export function parseNeutralExtractionSelection(value: unknown): NeutralExtractionSelection {
  const parsed = readNaverSelection(value, {
    outerVersion: "extraction-job-selection.v4",
    resultVersion: "extraction-job-selection.v4",
    source: parseExtractionSource,
  });
  return { schemaVersion: "extraction-job-selection.v4", ...parsed };
}

export function readNaverSelection<Source>(
  value: unknown,
  format: {
    readonly outerVersion: string;
    readonly resultVersion: string;
    readonly source: (value: unknown) => Source;
  },
): Omit<NeutralExtractionSelection, "schemaVersion" | "source"> & { readonly source: Source } {
  mapCap(value,262144);
  const wrapper = read.exact(value, "$", [
    "schemaVersion",
    "profile",
    "dataEpoch",
    "job",
    "result",
  ]);
  if (wrapper.schemaVersion !== format.outerVersion) fail("$");
  if(wrapper.profile!=="NAVER_V1")fail("$.profile");
  const epoch=mapUuid(wrapper.dataEpoch);
  const job=parseNeutralExtractionJob(wrapper.job);
  if(job.dataEpoch!==epoch)fail("$.job.dataEpoch");
  const r = read.exact(wrapper.result, "$.result", [
    "schemaVersion",
    "jobId",
    "resultRevision",
    "expiresAt",
    "source",
    "places",
    "lookupDiagnostic",
    "saveProof",
    "saveProofExpiresAt",
    "recovery",
  ]);
  if (r.schemaVersion !== format.resultVersion)
    fail("$.result.schemaVersion");
  const jobId = read.uuid(r.jobId, "$.jobId"),
    resultRevision = read.safeInteger(r.resultRevision, "$.resultRevision", 1),
    expiresAt = read.timestamp(r.expiresAt, "$.expiresAt");
  const completedAt=job.completedAt;
  // The result row is created in the same terminal transaction as job completion.
  if(job.jobId!==jobId||!["READY","NO_CANDIDATE","FAILED"].includes(job.status)||completedAt===null||(timestampOrderKey(expiresAt)<=timestampOrderKey(completedAt)||timestampOrderKey(expiresAt)>timestampOrderKey(job.expiresAt)))fail("$.job");
  const source = format.source(r.source),
    recovery = parsePlaceRecovery(r.recovery);
  if (!Array.isArray(r.places) || r.places.length > 10) fail("$.places");
  const places = r.places.map((value, index): NeutralExtractionPlace => {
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
    const lookup = parseNaverFullLookupV6(p.lookup,p.identityKind as "NAMED"|"ADDRESS_ONLY"),
      recovery = parsePlaceRecovery(p.recovery);
    if(lookup.candidates.some(c=>c.candidateId.endsWith(":naver:confirmation:1"))&&
       (recovery.reason!=="NEEDS_USER_INPUT"||recovery.nextAction!=="SELECT"))fail(path);
    if(lookup.candidates.some(c=>c.dataEpoch!==epoch||c.sourceEntryId!==p.placeContextId))fail(path);
    if (
      lookup.candidates.some(
        (c) => c.sourceEntryId!==`pc-${index + 1}`,
      )
    )
      fail(path);
    // CHOOSE requires identity input; other candidates may still require source/region confirmation.
    const expected = lookup.status === "SOURCE_INCOMPLETE" ? "SOURCE_INCOMPLETE"
      : lookup.candidates.length > 0
        ? p.identityKind === "ADDRESS_ONLY" || lookup.candidates.length > 1 || (recovery.reason === "NEEDS_USER_INPUT") ? "NEEDS_USER_INPUT" : "NONE"
        : lookup.status === "NO_CANDIDATE" ? "NO_CANDIDATE_FOUND" : "NONE";
    if (recovery.reason !== expected || (lookup.candidates.length > 0 && recovery.reason === "NEEDS_USER_INPUT" && recovery.nextAction !== "SELECT")) fail(path);
    return {
      placeContextId: p.placeContextId as string,
      placeName,
      branchHint,
      regionHint,
      addressHint,
      contextHint,
      effectiveRegion,
      regionStatus: p.regionStatus as NeutralExtractionPlace["regionStatus"],
      lookup,
      identityKind: p.identityKind as NeutralExtractionPlace["identityKind"],
      sourceInformation: parsePlaceSourceInformation(p.sourceInformation, path + ".sourceInformation"),
      recovery,
    };
  });
  const lookupDiagnostic=parseNaverLookupDiagnosticSummary(r.lookupDiagnostic,places.map(place=>place.lookup));
  const blockingDiagnostic=places.find(place=>["TIMED_OUT","RATE_LIMITED","FAILED"].includes(place.lookup.status))?.lookup.diagnostic??null;
  // Nested lookups do not establish the terminal cause: inherited source/context
  // PARTIAL aggregation may persist NO_CANDIDATE with blocking rows and no job diagnostic.
  // Validate the stored causal tuple without inferring a different job outcome here.
  const providerFailure=job.status==="FAILED"&&job.failureCode==="PLACE_PROVIDER_UNAVAILABLE";
  if(providerFailure&&blockingDiagnostic===null)fail("$.job.failureDiagnostic");
  const expectedFailure=providerFailure?blockingDiagnostic:null;
  if(job.failureDiagnostic?.stage!==expectedFailure?.stage||job.failureDiagnostic?.code!==expectedFailure?.code||job.failureDiagnostic?.retryable!==expectedFailure?.retryable)fail("$.job.failureDiagnostic");
  const candidateIds=places.flatMap(p=>p.lookup.candidates.map(c=>c.candidateId));
  if(new Set(candidateIds).size!==candidateIds.length)fail("$.places");
  const candidates = candidateIds.length;
  if (
    (job.status === "READY" && job.candidateCount !== candidates) ||
    ((job.status === "NO_CANDIDATE" || job.status === "FAILED") && candidates !== 0)
  ) fail("$.job.candidateCount");
  const saveProof=r.saveProof===null?null:parseCanonicalSaveProof(r.saveProof);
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
    (saveProofExpiresAt !== null &&
      (timestampOrderKey(saveProofExpiresAt) <= timestampOrderKey(completedAt) ||
       timestampOrderKey(saveProofExpiresAt) > timestampOrderKey(expiresAt)))
  )
    fail("$.saveProof");
  if(!validNaverRecoverySummaryV6(recovery,places,false,true))fail("$.recovery");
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
    profile:"NAVER_V1",dataEpoch:epoch,job,lookupDiagnostic,
    jobId,
    resultRevision,
    expiresAt,
    source,
    places,
    saveProof,
    saveProofExpiresAt,
    recovery,
  };
}
