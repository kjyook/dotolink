import {mapExact,mapUuid,mapText,mapTimestamp,mapNumber,mapCap,invalidMapPlace} from "../map-place-search/wire";
import {parseExtractionJob,parseExtractionJobList,parseExtractionNotificationList,parseExtractionNotificationSummary,parseExtractionNotificationResolution} from "./parse";
import type {ExtractionJob,ExtractionNotificationList,ExtractionNotificationSummary,ExtractionNotificationResolution} from "./types";
export {effectivePlaceProfile,NEUTRAL_PLACE_ROUTES,type PlaceEffectiveProfile} from "../place-resolution/neutral";
const DIAGNOSTIC_CODES = {"NAVER_LOCAL": ["TRANSPORT_TIMEOUT", "TRANSPORT_ERROR", "REDIRECT_BLOCKED", "RESPONSE_TOO_LARGE", "PROTOCOL_ERROR", "UNKNOWN_UPSTREAM_ERROR", "QUERY_REJECTED", "DISPLAY_REJECTED", "START_REJECTED", "SORT_REJECTED", "ENCODING_REJECTED", "ENDPOINT_INVALID", "REQUEST_REJECTED", "AUTHENTICATION_FAILED", "CALL_FORBIDDEN", "QUOTA_REJECTED", "UPSTREAM_SYSTEM_ERROR"], "NAVER_GEOCODE": ["TRANSPORT_TIMEOUT", "TRANSPORT_ERROR", "REDIRECT_BLOCKED", "RESPONSE_TOO_LARGE", "PROTOCOL_ERROR", "UNKNOWN_UPSTREAM_ERROR", "ENDPOINT_INVALID", "REQUEST_REJECTED", "REQUEST_TOO_LARGE", "AUTHENTICATION_FAILED", "PERMISSION_DENIED", "QUOTA_REJECTED", "UPSTREAM_SYSTEM_ERROR", "THROTTLED", "RATE_LIMITED", "ENDPOINT_UNAVAILABLE", "UPSTREAM_TIMEOUT", "GEOCODE_REQUEST_REJECTED", "GEOCODE_SYSTEM_ERROR"], "NAVER_SERP_DISCOVERY": ["TRANSPORT_TIMEOUT", "TRANSPORT_ERROR", "REDIRECT_BLOCKED", "RESPONSE_TOO_LARGE", "PROTOCOL_ERROR", "UNKNOWN_UPSTREAM_ERROR", "SERP_EXTRACT_FAILED", "SERP_ADDRESS_BLOCK_UNVERIFIABLE"]} as const;
const DIAGNOSTIC_RETRYABLE:ReadonlySet<string>=new Set(["UPSTREAM_SYSTEM_ERROR", "THROTTLED", "RATE_LIMITED", "ENDPOINT_UNAVAILABLE", "UPSTREAM_TIMEOUT", "GEOCODE_SYSTEM_ERROR", "TRANSPORT_TIMEOUT", "TRANSPORT_ERROR"]);
export type PlaceProviderDiagnosticStage=keyof typeof DIAGNOSTIC_CODES;
export type PlaceProviderDiagnosticCode=typeof DIAGNOSTIC_CODES[PlaceProviderDiagnosticStage][number];
export interface PlaceProviderDiagnostic {readonly schemaVersion:"place-provider-diagnostic.v1";readonly stage:PlaceProviderDiagnosticStage;readonly code:PlaceProviderDiagnosticCode;readonly retryable:boolean;}
export function parsePlaceProviderDiagnostic(value:unknown):PlaceProviderDiagnostic {
 const r=mapExact(value,["schemaVersion","stage","code","retryable"]);
 if(r.schemaVersion!=="place-provider-diagnostic.v1"||typeof r.stage!=="string"||!Object.hasOwn(DIAGNOSTIC_CODES,r.stage)||typeof r.code!=="string"||typeof r.retryable!=="boolean")return invalidMapPlace();
 const stage=r.stage as PlaceProviderDiagnosticStage;const allowed:readonly string[]=DIAGNOSTIC_CODES[stage];
 if(!allowed.includes(r.code)||(r.code!=="UNKNOWN_UPSTREAM_ERROR"&&r.code!=="SERP_EXTRACT_FAILED"&&r.retryable!==DIAGNOSTIC_RETRYABLE.has(r.code)))return invalidMapPlace();
 return {schemaVersion:"place-provider-diagnostic.v1",stage,code:r.code as PlaceProviderDiagnosticCode,retryable:r.retryable};
}
export interface NeutralExtractionJob extends Omit<ExtractionJob,"schemaVersion"> {readonly schemaVersion:"extraction-job.v2";readonly profile:"NAVER_V1";readonly dataEpoch:string;readonly failureDiagnostic:PlaceProviderDiagnostic|null;}
const JOB_RETRYABLE:ReadonlySet<string>=new Set(["EXTRACTION_UNAVAILABLE","PLACE_PROVIDER_UNAVAILABLE","PROCESSING_OUTCOME_UNKNOWN","PROCESSING_DEADLINE_EXCEEDED","INFRASTRUCTURE_UNAVAILABLE","PROVIDER_BUDGET_EXHAUSTED"]);
const JOB_KEYS=["schemaVersion","jobId","status","revision","notificationRevision","createdAt","processingDeadlineAt","expiresAt","completedAt","failureCode","retryable","candidateCount","dismissed","profile","dataEpoch","failureDiagnostic"] as const;
/** Legacy structural invariants are retained. v2 uses stored aggregate retryability, independently of the diagnostic. */
export function parseNeutralExtractionJob(value:unknown):NeutralExtractionJob {
 const r=mapExact(value,JOB_KEYS);if(r.schemaVersion!=="extraction-job.v2"||r.profile!=="NAVER_V1"||typeof r.retryable!=="boolean")return invalidMapPlace();
 const {profile,dataEpoch,failureDiagnostic,...core}=r;
 const legacyRetryable=JOB_RETRYABLE.has(r.failureCode as string);
 const structural=parseExtractionJob({...core,schemaVersion:"extraction-job.v1",retryable:legacyRetryable});
 // Whole-minute/day intervals retain the validated wire's full microsecond fraction.
 const fraction=(timestamp:string)=>(timestamp.split(".")[1]?.slice(0,-1)??"").padEnd(6,"0");
 if(fraction(structural.createdAt)!==fraction(structural.processingDeadlineAt)||fraction(structural.createdAt)!==fraction(structural.expiresAt))return invalidMapPlace();
 if(structural.completedAt!==null&&jobOrderTime(structural.completedAt)<jobOrderTime(structural.createdAt))return invalidMapPlace();
 if(r.retryable===true&&(structural.status!=="FAILED"||!legacyRetryable))return invalidMapPlace();
 const diagnostic=failureDiagnostic===null?null:parsePlaceProviderDiagnostic(failureDiagnostic);
 if(diagnostic!==null&&(structural.status!=="FAILED"||structural.failureCode!=="PLACE_PROVIDER_UNAVAILABLE"))return invalidMapPlace();
 return {...structural,schemaVersion:"extraction-job.v2",profile:"NAVER_V1",dataEpoch:mapUuid(dataEpoch),retryable:r.retryable,failureDiagnostic:diagnostic};
}
export interface NeutralExtractionJobList {readonly schemaVersion:"extraction-job-list.v2";readonly profile:"NAVER_V1";readonly dataEpoch:string;readonly items:readonly NeutralExtractionJob[];readonly nextCursor:string|null;}
function jobOrderTime(timestamp:string):string {
 const [seconds,fraction=""]=timestamp.slice(0,-1).split(".");return seconds+"."+fraction.padEnd(6,"0");
}
export function parseNeutralExtractionJobList(value:unknown):NeutralExtractionJobList {
 const r=mapExact(value,["schemaVersion","profile","dataEpoch","items","nextCursor"]);if(r.schemaVersion!=="extraction-job-list.v2"||r.profile!=="NAVER_V1"||!Array.isArray(r.items)||r.items.length>50)return invalidMapPlace();
 const epoch=mapUuid(r.dataEpoch);const items=r.items.map(parseNeutralExtractionJob);
 if(items.some(j=>j.dataEpoch!==epoch)||new Set(items.map(j=>j.jobId)).size!==items.length)return invalidMapPlace();
 const old=parseExtractionJobList({schemaVersion:"extraction-job-list.v1",items:items.map(({profile,dataEpoch,failureDiagnostic,...j})=>({...j,schemaVersion:"extraction-job.v1",retryable:JOB_RETRYABLE.has(j.failureCode as string)})),nextCursor:r.nextCursor});
 for(let index=1;index<items.length;index++){
  const previous=items[index-1]!,current=items[index]!,before=jobOrderTime(previous.createdAt),after=jobOrderTime(current.createdAt);
  if(before<after||(before===after&&previous.jobId<=current.jobId))return invalidMapPlace();
 }
 return {schemaVersion:"extraction-job-list.v2",profile:"NAVER_V1",dataEpoch:epoch,items,nextCursor:old.nextCursor};
}
export function parseNeutralExtractionJobProgress(value:unknown){
 const r=mapExact(value,["schemaVersion","profile","dataEpoch","job","stage"]);if(r.schemaVersion!=="extraction-job-progress.v2"||r.profile!=="NAVER_V1")return invalidMapPlace();
 const job=parseNeutralExtractionJob(r.job);const epoch=mapUuid(r.dataEpoch);
 const stages=["QUEUED","COLLECTING_SOURCE","ORGANIZING_PLACES","CHECKING_LOCATIONS","COMPLETE","UNKNOWN","TERMINAL"] as const;
 if(job.dataEpoch!==epoch||typeof r.stage!=="string"||!(stages as readonly string[]).includes(r.stage))return invalidMapPlace();
 const valid=job.status==="QUEUED"?r.stage==="QUEUED":job.status==="PROCESSING"?["COLLECTING_SOURCE","ORGANIZING_PLACES","CHECKING_LOCATIONS","UNKNOWN"].includes(r.stage):job.status==="READY"?r.stage==="COMPLETE":r.stage==="TERMINAL";
 if(!valid)return invalidMapPlace();return {schemaVersion:"extraction-job-progress.v2" as const,profile:"NAVER_V1" as const,dataEpoch:epoch,job,stage:r.stage as typeof stages[number]};
}
export function parseNeutralNotificationResolution(value:unknown) {
 const r=mapExact(value,["schemaVersion","profile","dataEpoch","jobId"]);if(r.schemaVersion!=="native-notification-resolution.v2"||r.profile!=="NAVER_V1")return invalidMapPlace();
 const legacy=parseExtractionNotificationResolution({schemaVersion:"native-notification-resolution.v1",jobId:r.jobId});
 return {schemaVersion:"native-notification-resolution.v2" as const,profile:"NAVER_V1" as const,dataEpoch:mapUuid(r.dataEpoch),jobId:legacy.jobId};
}
function validateNotificationOccurrence(item:{readonly createdAt:string;readonly occurredAt:string}):void {
 if(jobOrderTime(item.occurredAt)<jobOrderTime(item.createdAt))return invalidMapPlace();
}
export function parseNeutralNotificationList(value:unknown) {
 const r=mapExact(value,["schemaVersion","profile","dataEpoch","items","nextCursor"]);if(r.schemaVersion!=="native-extraction-notification-list.v2"||r.profile!=="NAVER_V1"||!Array.isArray(r.items)||r.items.length>50)return invalidMapPlace();
 const epoch=mapUuid(r.dataEpoch);const items=r.items.map(v=>{const i=mapExact(v,["jobId","notificationRevision","kind","createdAt","occurredAt","expiresAt","unread","profile","dataEpoch"]);if(i.profile!=="NAVER_V1"||mapUuid(i.dataEpoch)!==epoch)return invalidMapPlace();const {profile,dataEpoch,...core}=i;return core;});
 const old=parseExtractionNotificationList({schemaVersion:"native-extraction-notification-list.v1",items,nextCursor:r.nextCursor});
 old.items.forEach(validateNotificationOccurrence);
 for(let index=1;index<old.items.length;index++){
  const previous=old.items[index-1]!,current=old.items[index]!,before=jobOrderTime(previous.occurredAt),after=jobOrderTime(current.occurredAt);
  if(before<after||(before===after&&previous.jobId<=current.jobId))return invalidMapPlace();
 }
 return {...old,schemaVersion:"native-extraction-notification-list.v2" as const,profile:"NAVER_V1" as const,dataEpoch:epoch,items:old.items.map(i=>({...i,profile:"NAVER_V1" as const,dataEpoch:epoch}))};
}

export function parseNeutralNotificationSummary(value:unknown){
 const r=mapExact(value,["schemaVersion","profile","dataEpoch","processingCount","readyCount","attentionCount","unreadCount","highlight"]);
 if(r.schemaVersion!=="native-extraction-notification-summary.v2"||r.profile!=="NAVER_V1")return invalidMapPlace();const epoch=mapUuid(r.dataEpoch);
 let highlight:null|Record<string,unknown>=null;
 if(r.highlight!==null){const h=mapExact(r.highlight,["jobId","notificationRevision","kind","createdAt","occurredAt","expiresAt","unread","profile","dataEpoch"]);if(h.profile!=="NAVER_V1"||mapUuid(h.dataEpoch)!==epoch)return invalidMapPlace();const {profile,dataEpoch,...core}=h;highlight=core;}
 const old=parseExtractionNotificationSummary({schemaVersion:"native-extraction-notification-summary.v1",processingCount:r.processingCount,readyCount:r.readyCount,attentionCount:r.attentionCount,unreadCount:r.unreadCount,highlight});
 if(old.highlight!==null)validateNotificationOccurrence(old.highlight);
 return {...old,schemaVersion:"native-extraction-notification-summary.v2" as const,profile:"NAVER_V1" as const,dataEpoch:epoch,highlight:old.highlight===null?null:{...old.highlight,profile:"NAVER_V1" as const,dataEpoch:epoch}};
}

export function parseNaverProviderProblem(value:unknown,responseStatus:number,expectedType:string,expectedTitle:string){
 const r=mapExact(value,["type","title","status","code","retryable","diagnostic"]);mapCap(value,4096);
 if(r.type!==expectedType||r.title!==expectedTitle)return invalidMapPlace();const diagnostic=parsePlaceProviderDiagnostic(r.diagnostic);
 const requestCodes=["QUERY_REJECTED","DISPLAY_REJECTED","START_REJECTED","SORT_REJECTED","ENCODING_REJECTED","ENDPOINT_INVALID","REQUEST_REJECTED","REQUEST_TOO_LARGE","GEOCODE_REQUEST_REJECTED","REDIRECT_BLOCKED","RESPONSE_TOO_LARGE","PROTOCOL_ERROR","SERP_ADDRESS_BLOCK_UNVERIFIABLE"];
 const status=["TRANSPORT_TIMEOUT","UPSTREAM_TIMEOUT"].includes(diagnostic.code)?504:diagnostic.code==="UNKNOWN_UPSTREAM_ERROR"?(diagnostic.retryable?503:502):requestCodes.includes(diagnostic.code)?502:503;
 const code=status===504?"PLACE_PROVIDER_TIMEOUT":status===502?"PLACE_PROVIDER_REQUEST_FAILED":"PLACE_PROVIDER_UNAVAILABLE";
 if(responseStatus!==status||r.status!==status||r.code!==code||r.retryable!==diagnostic.retryable)return invalidMapPlace();return {type:expectedType,title:expectedTitle,status,code,retryable:diagnostic.retryable,diagnostic};
}
