import {parseCanonicalSaveProof} from "../saved-place-card/parse";
import {mapUuid,mapNumber,invalidMapPlace,mapCap} from "../map-place-search/wire";
import {placeResolutionFieldReaders as read} from "./parse";
import {sourcePresentationFieldReaders as sourceRead,parsePlaceCandidateResolutionResponseV3} from "./v3-parse";
import {PLACE_RESOLUTION_V3_SCHEMA_VERSION,PLACE_RESOLUTION_V3_PROCESSING_POLICY,PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION} from "./v3-types";
import {RESOLUTION_STATUSES,RESOLUTION_WARNING_CODES,RESOLUTION_REASON_CODES,PLACE_RESOLUTION_SOURCE_PREVIEW_PROFILE_VERSION} from "./types";
import {parsePlaceRecovery,parseQualityRegion,type PlaceRecovery,type QualityPlace,type PlaceCandidateResolutionResponseV4} from "./quality";
import {parsePlaceSourceInformation} from "./source-information";
import {codePointSlice} from "../extraction/code-points";
import {parseNaverPublicPlaceLookup,parseNaverLookupDiagnosticSummary,type NaverPublicPlaceLookup} from "./neutral-lookup";
import type {PublicNeutralCandidate} from "./neutral";
import type {PlaceProviderDiagnostic} from "../extraction-job/neutral";
export const NAVER_RESOLUTION_SCHEMA_V6="instagram-place-candidate-resolution.v6" as const;
export const NAVER_PROCESSING_POLICY_V6="PUBLIC_URL_SOURCE_ENTRY_ADDRESS_RECOVERY_V1" as const;
export interface NaverQualityPlaceV6 extends Omit<QualityPlace,"lookup">{readonly lookup:NaverFullLookupV6;}
export interface NaverFullLookupV6 extends NaverPublicPlaceLookup {
 readonly warningCodes:readonly "CANDIDATE_LIMIT_REACHED"[];readonly observedCount:number;readonly retainedCount:number;readonly rejectedCount:number;
 readonly regionPolicyVersion:"korean-admin-region-v2"|"korean-first-level-region-v1";readonly rejectionReasonCounts:Readonly<Record<"regionAddressConflict"|"regionMismatch"|"regionUnverifiable"|"malformedDocument"|"duplicateIdentity"|"invalidPlaceUrl"|"candidateLimit",number>>;readonly requiresSelection:boolean;
}
export interface NaverPlaceCandidateResolutionV6 extends Omit<PlaceCandidateResolutionResponseV4,"schemaVersion"|"places"|"reasonCode"> {
 readonly schemaVersion:typeof NAVER_RESOLUTION_SCHEMA_V6;readonly profile:"NAVER_V1";readonly dataEpoch:string;readonly places:readonly NaverQualityPlaceV6[];readonly lookupDiagnostic:PlaceProviderDiagnostic|null;
 readonly reasonCode:Exclude<PlaceCandidateResolutionResponseV4["reasonCode"],`KAKAO_${string}`>|"PLACE_PROVIDER_TIMEOUT"|"PLACE_PROVIDER_RATE_LIMITED"|"PLACE_PROVIDER_FAILED";
}
function fail(path:string):never{throw new Error(`Invalid Naver resolution contract at ${path}`);}
export function parseNaverFullLookupV6(value:unknown,identityKind:"NAMED"|"ADDRESS_ONLY"="NAMED"):NaverFullLookupV6 {
 const r=read.exact(value,"$.lookup",["status","reasonCode","warningCodes","retryable","observedCount","retainedCount","rejectedCount","regionPolicyVersion","rejectionReasonCounts","requiresSelection","candidates","diagnostic"]);
 const core=parseNaverPublicPlaceLookup({status:r.status,reasonCode:r.reasonCode,retryable:r.retryable,candidates:r.candidates,diagnostic:r.diagnostic});
 if(!Array.isArray(r.warningCodes)||r.warningCodes.length>1||r.warningCodes.some(w=>w!=="CANDIDATE_LIMIT_REACHED")||!["korean-admin-region-v2","korean-first-level-region-v1"].includes(r.regionPolicyVersion as string))return invalidMapPlace();
 const count=(v:unknown)=>{const n=mapNumber(v,0,15);return Number.isSafeInteger(n)?n:invalidMapPlace();};const observedCount=count(r.observedCount),retainedCount=count(r.retainedCount),rejectedCount=count(r.rejectedCount);
 const reasons=read.exact(r.rejectionReasonCounts,"$.lookup.rejectionReasonCounts",["regionAddressConflict","regionMismatch","regionUnverifiable","malformedDocument","duplicateIdentity","invalidPlaceUrl","candidateLimit"]);
 const rejectionReasonCounts=Object.fromEntries(Object.entries(reasons).map(([k,v])=>[k,count(v)])) as NaverFullLookupV6["rejectionReasonCounts"];
 if(retainedCount!==core.candidates.length||observedCount!==retainedCount+rejectedCount||Object.values(rejectionReasonCounts).reduce((a,b)=>a+b,0)!==rejectedCount||r.requiresSelection!==(retainedCount>0))return invalidMapPlace();
 // R2 keeps otherwise valid candidates with insufficient region evidence selectable.
 if(retainedCount>5||rejectionReasonCounts.invalidPlaceUrl!==0||identityKind==="NAMED"&&(observedCount>5||rejectionReasonCounts.regionUnverifiable!==0))return invalidMapPlace();
 const confirmations=core.candidates.filter(c=>c.candidateId.includes(":naver:confirmation:"));
 if(confirmations.length>0&&(identityKind!=="NAMED"||core.status!=="SINGLE_CANDIDATE"||confirmations.length!==1||core.candidates.length!==1||
    confirmations[0]!.candidateId!==`${confirmations[0]!.sourceEntryId}:naver:confirmation:1`||confirmations[0]!.regionMatch!=="UNVERIFIABLE"||core.diagnostic!==null))return invalidMapPlace();
 const regionRejected=rejectionReasonCounts.regionAddressConflict+rejectionReasonCounts.regionMismatch+rejectionReasonCounts.regionUnverifiable;
 const documentRejected=rejectionReasonCounts.malformedDocument+rejectionReasonCounts.duplicateIdentity+rejectionReasonCounts.invalidPlaceUrl+rejectionReasonCounts.candidateLimit;
 if(["NOT_STARTED","SOURCE_INCOMPLETE"].includes(core.status)&&observedCount!==0)return invalidMapPlace();
 if(core.reasonCode==="PROVIDER_ZERO_RESULTS"&&observedCount!==0)return invalidMapPlace();
 if(core.reasonCode==="NO_REGION_MATCH"&&(observedCount===0||regionRejected===0))return invalidMapPlace();
 if(core.reasonCode==="ALL_DOCUMENTS_INVALID"&&(observedCount===0||regionRejected!==0||documentRejected===0))return invalidMapPlace();
 return {...core,warningCodes:r.warningCodes as NaverFullLookupV6["warningCodes"],observedCount,retainedCount,rejectedCount,regionPolicyVersion:r.regionPolicyVersion as NaverFullLookupV6["regionPolicyVersion"],rejectionReasonCounts,requiresSelection:r.requiresSelection};
}
export function parseNaverPlaceCandidateResolutionV6(
  value: unknown,
): NaverPlaceCandidateResolutionV6 {
  mapCap(value,262144);
  const r = read.exact(value, "$", [
    "schemaVersion",
    "profile",
    "dataEpoch",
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
    "lookupDiagnostic",
    "saveProof",
    "status",
    "reasonCode",
    "warningCodes",
    "retryable",
    "recovery",
  ]);
  if (
    r.schemaVersion !== NAVER_RESOLUTION_SCHEMA_V6 || r.profile!=="NAVER_V1" ||
    r.processingPolicy !== NAVER_PROCESSING_POLICY_V6 ||
    typeof r.requestId !== "string" ||
    !/^[\x21-\x7e]{1,64}$/.test(r.requestId) ||
    typeof r.retryable !== "boolean" ||
    ![...RESOLUTION_STATUSES, "POLICY_BLOCKED"].includes(r.status as never)
  )
    fail("$");
  const dataEpoch=mapUuid(r.dataEpoch);
  const context = sourceRead.context(r.contextExtraction);
  const carrying = ["SUCCEEDED", "PARTIAL", "NO_CANDIDATE"].includes(
    context.status,
  );
  const recovery = parsePlaceRecovery(r.recovery);
  if (!carrying) {
    // These terminal tuples are identical across versions. Validate the inherited envelope explicitly.
    const { recovery: ignored,profile: ignoredProfile,dataEpoch: ignoredEpoch,lookupDiagnostic: ignoredDiagnostic, ...terminal } = r;
    const lookupDiagnostic=parseNaverLookupDiagnosticSummary(r.lookupDiagnostic,[]);
    const legacy = parsePlaceCandidateResolutionResponseV3({
      ...terminal,
      schemaVersion: PLACE_RESOLUTION_V3_SCHEMA_VERSION,
      processingPolicy: PLACE_RESOLUTION_V3_PROCESSING_POLICY,
    });
    const expected =
      legacy.status === "SOURCE_INCOMPLETE" ? "SOURCE_INCOMPLETE" : "NONE";
    if (recovery.reason !== expected) fail("$.recovery");
    if(legacy.reasonCode?.startsWith("KAKAO_"))fail("$.reasonCode");
    return {
      ...legacy,
      reasonCode:legacy.reasonCode as NaverPlaceCandidateResolutionV6["reasonCode"],
      schemaVersion: NAVER_RESOLUTION_SCHEMA_V6,
      profile:"NAVER_V1",dataEpoch,
      processingPolicy: NAVER_PROCESSING_POLICY_V6,
      places: [],
      lookupDiagnostic,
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
  const places = r.places.map((v, index): NaverQualityPlaceV6 => {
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
    const lookup = parseNaverFullLookupV6(p.lookup,p.identityKind as "NAMED"|"ADDRESS_ONLY");
    if(lookup.candidates.some(c=>c.dataEpoch!==dataEpoch||c.sourceEntryId!==p.placeContextId))fail(path);
    const recovery = parsePlaceRecovery(p.recovery);
    if(lookup.candidates.some(c=>c.candidateId.endsWith(":naver:confirmation:1"))&&
       (recovery.reason!=="NEEDS_USER_INPUT"||recovery.nextAction!=="SELECT"))fail(path);
    if (
      lookup.candidates.some(
        (c) => c.sourceEntryId!==`pc-${index + 1}`,
      )
    )
      fail(path);
    // CHOOSE requires identity input; other candidates may still require source/region confirmation.
    const expected =
      lookup.status === "SOURCE_INCOMPLETE"
          ? "SOURCE_INCOMPLETE"
          : lookup.candidates.length > 0
            ? p.identityKind === "ADDRESS_ONLY" ||
              lookup.candidates.length > 1 ||
              (recovery.reason === "NEEDS_USER_INPUT")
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
      regionStatus: p.regionStatus as NaverQualityPlaceV6["regionStatus"],
      lookup,
      identityKind: p.identityKind as NaverQualityPlaceV6["identityKind"],
      sourceInformation: parsePlaceSourceInformation(p.sourceInformation, path + ".sourceInformation"),
      recovery,
    };
  });
  const lookupDiagnostic=parseNaverLookupDiagnosticSummary(r.lookupDiagnostic,places.map(place=>place.lookup));
  const candidateIds=places.flatMap(p=>p.lookup.candidates.map(c=>c.candidateId));
  if(new Set(candidateIds).size!==candidateIds.length)fail("$.places");
  const saveProof = r.saveProof===null?null:parseCanonicalSaveProof(r.saveProof);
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
    ![...RESOLUTION_REASON_CODES.filter(c=>!c.startsWith("KAKAO_")), "SOURCE_REGION_CONFLICT","PLACE_PROVIDER_TIMEOUT","PLACE_PROVIDER_RATE_LIMITED","PLACE_PROVIDER_FAILED"].includes(
      r.reasonCode as never,
    )
  )
    fail("$.reasonCode");
  const hasCandidates = places.some((p) => p.lookup.candidates.length > 0);
  const proofEligible=hasCandidates&&(r.status==="READY"||r.status==="PARTIAL");
  const proofUnavailable=r.warningCodes.includes("SAVE_PROOF_UNAVAILABLE");
  if(!proofEligible?(saveProof!==null||proofUnavailable):saveProof===null?(!proofUnavailable||r.warningCodes.at(-1)!=="SAVE_PROOF_UNAVAILABLE"):proofUnavailable)
    fail("$.saveProof");
  const warnings=r.warningCodes as readonly string[];
  let previousWarning=-1;
  for(const warning of warnings){const rank=(RESOLUTION_WARNING_CODES as readonly string[]).indexOf(warning);if(rank<=previousWarning)fail("$.warningCodes");previousWarning=rank;}
  const hasWarning=(warning:string)=>warnings.includes(warning);
  if(hasWarning("CAPTION_TRUNCATED")||
     hasWarning("SOME_CANDIDATES_UNVERIFIED")!==places.some(p=>p.lookup.candidates.some(c=>c.regionMatch!=="MATCHED"))||
     hasWarning("SOME_LOOKUPS_FAILED")!==places.some(p=>["TIMED_OUT","RATE_LIMITED","FAILED"].includes(p.lookup.status)||p.lookup.diagnostic!==null)||
     hasWarning("CANDIDATE_LIMIT_REACHED")!==places.some(p=>p.lookup.warningCodes.includes("CANDIDATE_LIMIT_REACHED"))||
     hasWarning("SOME_PLACE_NAMES_MISSING")&&context.status!=="PARTIAL")fail("$.warningCodes");
  const declaredCount=collectionContext?.declaredPlaceCount.value;
  if(!validNaverRecoverySummaryV6(recovery,places,places.length===0||declaredCount!==null&&declaredCount!==undefined&&declaredCount>places.length,context.status!=="SUCCEEDED"))fail("$.recovery");
  validateNaverRootAggregate(r,context,collectionContext,places);
  return {
    schemaVersion: NAVER_RESOLUTION_SCHEMA_V6,
      profile:"NAVER_V1",dataEpoch,
    processingPolicy: NAVER_PROCESSING_POLICY_V6,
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
    lookupDiagnostic,
    saveProof,
    status: r.status as NaverPlaceCandidateResolutionV6["status"],
    reasonCode:
      r.reasonCode as NaverPlaceCandidateResolutionV6["reasonCode"],
    warningCodes:
      r.warningCodes as NaverPlaceCandidateResolutionV6["warningCodes"],
    retryable: r.retryable,
    recovery,
  };
}

/** Sync needs incomplete context/coverage evidence; async may explicitly retain omitted coverage. */
export function validNaverRecoverySummaryV6(
  root:PlaceRecovery,places:readonly {readonly recovery:PlaceRecovery}[],knownSourceIncomplete=false,allowUnrepresentedIncomplete=false,
):boolean {
  if(knownSourceIncomplete||places.some(p=>p.recovery.reason==="SOURCE_INCOMPLETE"))
    return root.reason==="SOURCE_INCOMPLETE";
  if(root.reason==="SOURCE_INCOMPLETE")return allowUnrepresentedIncomplete;
  if(places.some(p=>p.recovery.reason==="NEEDS_USER_INPUT"))
    return root.reason==="NEEDS_USER_INPUT"&&root.nextAction===(places.some(p=>p.recovery.nextAction==="SEARCH")?"SEARCH":"SELECT");
  const allNormalEmpty=places.length>0&&places.every(p=>p.recovery.reason==="NO_CANDIDATE_FOUND");
  if(allNormalEmpty||root.reason==="NO_CANDIDATE_FOUND")return allNormalEmpty&&root.reason==="NO_CANDIDATE_FOUND";
  return root.reason==="NONE";
}

/** Preserve the inherited context/count/partial-result precedence with neutral provider failure tuples. */
function validateNaverRootAggregate(
  root:Record<string,unknown>,context:NaverPlaceCandidateResolutionV6["contextExtraction"],
  collection:NaverPlaceCandidateResolutionV6["collectionContext"],places:readonly NaverQualityPlaceV6[],
):void {
  if(root.status==="TIMED_OUT"&&root.reasonCode==="REQUEST_DEADLINE_EXCEEDED"&&root.retryable===true&&places.every(p=>p.lookup.retainedCount===0))return;
  if(collection===null)fail("$.collectionContext");
  const declared=collection.declaredPlaceCount.value, actual=places.length;
  const anyRetryable=places.some(p=>p.lookup.retryable);
  const allStatus=(status:string)=>places.length>0&&places.every(p=>p.lookup.status===status);
  if(actual>0){
    const reason=declared===null||declared===actual?null:declared<actual?"DECLARED_COUNT_CONFLICT":"DECLARED_COUNT_SHORTFALL";
    if(reason!==null&&context.status!=="PARTIAL")fail("$.contextExtraction");
    if(["DECLARED_COUNT_CONFLICT","DECLARED_COUNT_SHORTFALL"].includes(context.reasonCode??"")&&context.reasonCode!==reason)fail("$.contextExtraction.reasonCode");
  }
  // The request deadline may retain a completed child whose own retryable flag is false.
  if(root.status==="PARTIAL"&&root.reasonCode==="MIXED_PLACE_RESULTS"&&root.retryable===true&&places.some(p=>p.lookup.retainedCount>0))return;
  let expected:readonly [NaverPlaceCandidateResolutionV6["status"],NaverPlaceCandidateResolutionV6["reasonCode"],boolean];
  if(actual===0)expected=declared!==null&&declared>=2?["SOURCE_INCOMPLETE","PLACE_NAMES_MISSING",false]:["NO_CANDIDATE","NO_PLACE_EVIDENCE",false];
  else if(allStatus("SOURCE_INCOMPLETE"))expected=["SOURCE_INCOMPLETE","QUERY_TOO_LONG",false];
  else if(declared!==null&&declared<actual)expected=["PARTIAL","DECLARED_COUNT_CONFLICT",anyRetryable];
  else if(declared!==null&&declared>actual)expected=["PARTIAL","DECLARED_COUNT_SHORTFALL",anyRetryable];
  else if(context.status==="PARTIAL"||places.some(p=>p.lookup.status==="SOURCE_INCOMPLETE")||places.some(p=>p.lookup.retainedCount>0)&&places.some(p=>p.lookup.diagnostic!==null))expected=["PARTIAL","MIXED_PLACE_RESULTS",anyRetryable];
  else if(places.some(p=>p.lookup.retainedCount>0))expected=places.every(p=>p.lookup.retainedCount>0)?["READY",null,false]:["PARTIAL","MIXED_PLACE_RESULTS",anyRetryable];
  else if(allStatus("TIMED_OUT"))expected=["TIMED_OUT","PLACE_PROVIDER_TIMEOUT",true];
  else if(allStatus("RATE_LIMITED"))expected=["RATE_LIMITED","PLACE_PROVIDER_RATE_LIMITED",true];
  else if(allStatus("FAILED"))expected=["FAILED","PLACE_PROVIDER_FAILED",places.every(p=>p.lookup.retryable)];
  else if(allStatus("NO_CANDIDATE"))expected=["NO_CANDIDATE","NO_MATCHING_CANDIDATE",false];
  else expected=["PARTIAL","MIXED_PLACE_RESULTS",anyRetryable];
  if(root.status!==expected[0]||root.reasonCode!==expected[1]||root.retryable!==expected[2])fail("$.aggregate");
}
