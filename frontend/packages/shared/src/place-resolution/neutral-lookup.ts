import {mapExact,invalidMapPlace} from "../map-place-search/wire";
import {parsePlaceProviderDiagnostic,type PlaceProviderDiagnostic} from "../extraction-job/neutral";
import {parseNeutralCandidate,type NeutralCandidate,type NaverLookupReason,type NaverLookupStatus} from "./neutral";
export interface NaverPlaceLookup {readonly status:NaverLookupStatus;readonly reasonCode:NaverLookupReason|null;readonly retryable:boolean;readonly candidates:readonly NeutralCandidate[];readonly diagnostic:PlaceProviderDiagnostic|null;}
export function parseNaverPlaceLookup(value:unknown):NaverPlaceLookup {
 const r=mapExact(value,["status","reasonCode","retryable","candidates","diagnostic"]);
 if(!Array.isArray(r.candidates)||r.candidates.length>5||typeof r.retryable!=="boolean")return invalidMapPlace();
 const candidates=r.candidates.map(parseNeutralCandidate);if(new Set(candidates.map(c=>c.candidateId)).size!==candidates.length||candidates.some(c=>c.regionMatch==="CONFLICTED"))return invalidMapPlace();
 const d=r.diagnostic===null?null:parsePlaceProviderDiagnostic(r.diagnostic);let valid=false;
 switch(r.status){
  case "NOT_STARTED":valid=r.reasonCode===null&&!r.retryable&&candidates.length===0&&d===null;break;
  case "SOURCE_INCOMPLETE":valid=r.reasonCode==="QUERY_TOO_LONG"&&!r.retryable&&candidates.length===0&&d===null;break;
  case "SINGLE_CANDIDATE":case "AMBIGUOUS":valid=r.reasonCode===null&&!r.retryable&&(r.status==="SINGLE_CANDIDATE"?candidates.length===1:candidates.length>=2)&&(d===null||d.stage==="NAVER_GEOCODE");break;
  case "NO_CANDIDATE":valid=["PROVIDER_ZERO_RESULTS","NO_REGION_MATCH","ALL_DOCUMENTS_INVALID"].includes(r.reasonCode as string)&&!r.retryable&&candidates.length===0&&d===null;break;
  case "TIMED_OUT":valid=r.reasonCode==="PLACE_PROVIDER_TIMEOUT"&&r.retryable&&candidates.length===0&&d!==null&&["UPSTREAM_TIMEOUT","TRANSPORT_TIMEOUT"].includes(d.code);break;
  case "RATE_LIMITED":valid=r.reasonCode==="PLACE_PROVIDER_RATE_LIMITED"&&r.retryable&&candidates.length===0&&d!==null&&["THROTTLED","RATE_LIMITED"].includes(d.code);break;
  case "FAILED":valid=r.reasonCode==="PLACE_PROVIDER_FAILED"&&candidates.length===0&&d!==null&&r.retryable===d.retryable&&!["UPSTREAM_TIMEOUT","TRANSPORT_TIMEOUT","THROTTLED","RATE_LIMITED"].includes(d.code);break;
 }
 if(!valid)return invalidMapPlace();return {status:r.status as NaverLookupStatus,reasonCode:r.reasonCode as NaverLookupReason|null,retryable:r.retryable,candidates,diagnostic:d};
}

/** D8: source-order blocking failures take precedence over optional Geocode diagnostics. */
export function parseNaverLookupDiagnosticSummary(
 value:unknown,lookups:readonly NaverPlaceLookup[],
):PlaceProviderDiagnostic|null {
 const diagnostic=value===null?null:parsePlaceProviderDiagnostic(value);
 const expected=lookups.find(lookup=>["TIMED_OUT","RATE_LIMITED","FAILED"].includes(lookup.status))?.diagnostic
  ??lookups.find(lookup=>lookup.diagnostic!==null)?.diagnostic??null;
 if(diagnostic?.stage!==expected?.stage||diagnostic?.code!==expected?.code||diagnostic?.retryable!==expected?.retryable)return invalidMapPlace();
 return diagnostic;
}

import {parsePublicNeutralCandidate,type PublicNeutralCandidate} from "./neutral";
export interface NaverPublicPlaceLookup extends Omit<NaverPlaceLookup,"candidates"> {readonly candidates:readonly PublicNeutralCandidate[];}
export function parseNaverPublicPlaceLookup(value:unknown):NaverPublicPlaceLookup {
 const r=mapExact(value,["status","reasonCode","retryable","candidates","diagnostic"]);
 if(!Array.isArray(r.candidates)||r.candidates.length>5||typeof r.retryable!=="boolean")return invalidMapPlace();
 const candidates=r.candidates.map(parsePublicNeutralCandidate);if(new Set(candidates.map(c=>c.candidateId)).size!==candidates.length||candidates.some(c=>c.regionMatch==="CONFLICTED"))return invalidMapPlace();
 const d=r.diagnostic===null?null:parsePlaceProviderDiagnostic(r.diagnostic);let valid=false;
 switch(r.status){
  case "NOT_STARTED":valid=r.reasonCode===null&&!r.retryable&&candidates.length===0&&d===null;break;
  case "SOURCE_INCOMPLETE":valid=r.reasonCode==="QUERY_TOO_LONG"&&!r.retryable&&candidates.length===0&&d===null;break;
  case "SINGLE_CANDIDATE":case "AMBIGUOUS":valid=r.reasonCode===null&&(r.status==="SINGLE_CANDIDATE"?candidates.length===1:candidates.length>=2)&&(d===null?!r.retryable:d.stage==="NAVER_LOCAL"&&r.retryable===d.retryable);break;
  case "NO_CANDIDATE":valid=["PROVIDER_ZERO_RESULTS","NO_REGION_MATCH","ALL_DOCUMENTS_INVALID"].includes(r.reasonCode as string)&&!r.retryable&&candidates.length===0&&d===null;break;
  case "TIMED_OUT":valid=r.reasonCode==="PLACE_PROVIDER_TIMEOUT"&&r.retryable&&candidates.length===0&&d!==null&&["UPSTREAM_TIMEOUT","TRANSPORT_TIMEOUT"].includes(d.code);break;
  case "RATE_LIMITED":valid=r.reasonCode==="PLACE_PROVIDER_RATE_LIMITED"&&r.retryable&&candidates.length===0&&d!==null&&["THROTTLED","RATE_LIMITED"].includes(d.code);break;
  case "FAILED":valid=r.reasonCode==="PLACE_PROVIDER_FAILED"&&candidates.length===0&&d!==null&&r.retryable===d.retryable&&!["UPSTREAM_TIMEOUT","TRANSPORT_TIMEOUT","THROTTLED","RATE_LIMITED"].includes(d.code);break;
 }
 if(!valid)return invalidMapPlace();return {status:r.status as NaverLookupStatus,reasonCode:r.reasonCode as NaverLookupReason|null,retryable:r.retryable,candidates,diagnostic:d};
}
