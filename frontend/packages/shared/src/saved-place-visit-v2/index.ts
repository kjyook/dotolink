import { frameSavedPlaceVisitDigestSlots } from "../saved-place-visit/digest";
import { encodeSavedPlaceVisitRecordResponse, encodeSavedPlaceVisitStateResponse, parseSavedPlaceVisitRecordResponse,
  parseSavedPlaceVisitStateResponse, parseSavedPlaceVisitIdempotencyKey, encodeSavedPlaceVisitPlanResponse, parseSavedPlaceVisitPlanResponse } from "../saved-place-visit/contract";
import { SAVED_PLACE_VISIT_PROBLEM_STATUS, SAVED_PLACE_VISIT_PROBLEM_RETRYABLE, SAVED_PLACE_VISIT_PROBLEM_TITLE,
  SAVED_PLACE_VISIT_PROBLEM_TYPE, type SavedPlaceVisitRecord, type SavedPlaceVisitStateResponse, type SavedPlaceVisitPlanResponse } from "../saved-place-visit/types";
import { invalidMapPlace, mapBytes, mapCap, mapExact, mapNumber, mapTimestamp, mapUuid } from "../map-place-search/wire";

export const SAVED_PLACE_VISIT_RECORD_V2_SCHEMA_VERSION="pinpop-saved-place-visit-record.v2" as const;
export const SAVED_PLACE_VISIT_STATE_V2_SCHEMA_VERSION="pinpop-saved-place-visit-state.v2" as const;
export const SAVED_PLACE_LOCATION_VISIT_REQUEST_MAX_BYTES=1024;
export type SavedPlaceVisitLocation=Readonly<{latitude:number;longitude:number;accuracyMeters:number;capturedAt:string}>;
export type SavedPlaceLocationVisitRequest=Readonly<{completionMethod:"LOCATION";location:SavedPlaceVisitLocation}>;
export type SavedPlaceLocationVisitResponse=Readonly<{schemaVersion:typeof SAVED_PLACE_VISIT_RECORD_V2_SCHEMA_VERSION;
  visit:SavedPlaceVisitRecord;visitDay:string;nextEligibleAt:string}>;
export type SavedPlaceVisitStateV2Response=Readonly<Omit<SavedPlaceVisitStateResponse,"schemaVersion">&{
  schemaVersion:typeof SAVED_PLACE_VISIT_STATE_V2_SCHEMA_VERSION;visitDay:string;todayRecorded:boolean;
  nextEligibleAt:string|null;canRequestLocationVisit:boolean}>;
export const parseSavedPlaceLocationVisitIdempotencyKey=parseSavedPlaceVisitIdempotencyKey;

export function parseSavedPlaceLocationVisitRequest(value:unknown):SavedPlaceLocationVisitRequest {
  const root=mapExact(value,["completionMethod","location"]); mapCap(value,1024);
  if(root.completionMethod!=="LOCATION") return invalidMapPlace();
  const row=mapExact(root.location,["latitude","longitude","accuracyMeters","capturedAt"]);
  if(typeof row.capturedAt!=="string"||!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z$/u.test(row.capturedAt)
    ||!Number.isFinite(Date.parse(row.capturedAt))||new Date(row.capturedAt).toISOString()!==row.capturedAt) return invalidMapPlace();
  return {completionMethod:"LOCATION",location:{latitude:mapNumber(row.latitude,-90,90),longitude:mapNumber(row.longitude,-180,180),
    accuracyMeters:mapNumber(row.accuracyMeters,0,Number.MAX_VALUE),capturedAt:row.capturedAt}};
}
export function decodeSavedPlaceLocationVisitRequest(bytes:Uint8Array){return parseSavedPlaceLocationVisitRequest(mapBytes(bytes,1024));}
function visitDay(value:unknown):string {
  if(typeof value!=="string"||!/^\d{4}-\d{2}-\d{2}$/u.test(value)) return invalidMapPlace();
  const date=new Date(`${value}T00:00:00.000Z`);
  if(!Number.isFinite(date.valueOf())||date.toISOString().slice(0,10)!==value) return invalidMapPlace();
  return value;
}
export function savedPlaceVisitKstDay(instant:string):string {
  mapTimestamp(instant);
  return new Date(Date.parse(instant)+9*60*60*1000).toISOString().slice(0,10);
}
export function savedPlaceVisitNextEligibleAt(day:string):string {
  visitDay(day);
  return new Date(Date.parse(`${day}T00:00:00.000Z`)+15*60*60*1000).toISOString().replace(".000Z",".000000Z");
}
export function parseSavedPlaceLocationVisitResponse(value:unknown):SavedPlaceLocationVisitResponse {
  const row=mapExact(value,["schemaVersion","visit","visitDay","nextEligibleAt"]); mapCap(value,4096);
  if(row.schemaVersion!==SAVED_PLACE_VISIT_RECORD_V2_SCHEMA_VERSION) return invalidMapPlace();
  const core=parseSavedPlaceVisitRecordResponse(encodeSavedPlaceVisitRecordResponse({schemaVersion:"pinpop-saved-place-visit-record.v1",visit:row.visit as SavedPlaceVisitRecord}),[]);
  const day=visitDay(row.visitDay),nextEligibleAt=mapTimestamp(row.nextEligibleAt);
  // Receipt day comes from result.created_at; the inherited maximum lastVisitedAt may differ.
  if(Date.parse(nextEligibleAt)!==Date.parse(savedPlaceVisitNextEligibleAt(day))) return invalidMapPlace();
  return {schemaVersion:SAVED_PLACE_VISIT_RECORD_V2_SCHEMA_VERSION,visit:core.visit,visitDay:day,nextEligibleAt};
}
export function decodeSavedPlaceLocationVisitResponse(bytes:Uint8Array){return parseSavedPlaceLocationVisitResponse(mapBytes(bytes,4096));}
export function parseSavedPlaceVisitStateV2Response(value:unknown):SavedPlaceVisitStateV2Response {
  const row=mapExact(value,["schemaVersion","executionStatus","visitCount","lastVisitedAt","nextPlannedForDate","activePlan","visitDay","todayRecorded","nextEligibleAt","canRequestLocationVisit"]);
  mapCap(value,4096);
  if(row.schemaVersion!==SAVED_PLACE_VISIT_STATE_V2_SCHEMA_VERSION||typeof row.todayRecorded!=="boolean"||typeof row.canRequestLocationVisit!=="boolean") return invalidMapPlace();
  const legacy={schemaVersion:"pinpop-saved-place-visit-state.v1",executionStatus:row.executionStatus,visitCount:row.visitCount,
    lastVisitedAt:row.lastVisitedAt,nextPlannedForDate:row.nextPlannedForDate,activePlan:row.activePlan} as SavedPlaceVisitStateResponse;
  const core=parseSavedPlaceVisitStateResponse(encodeSavedPlaceVisitStateResponse(legacy),[]);
  const day=visitDay(row.visitDay),nextEligibleAt=row.nextEligibleAt===null?null:mapTimestamp(row.nextEligibleAt);
  if(row.todayRecorded?(core.visitCount===0||row.canRequestLocationVisit||nextEligibleAt===null
      ||Date.parse(nextEligibleAt)!==Date.parse(savedPlaceVisitNextEligibleAt(day))):nextEligibleAt!==null) return invalidMapPlace();
  return {...core,schemaVersion:SAVED_PLACE_VISIT_STATE_V2_SCHEMA_VERSION,visitDay:day,todayRecorded:row.todayRecorded,nextEligibleAt,canRequestLocationVisit:row.canRequestLocationVisit};
}
export function decodeSavedPlaceVisitStateV2Response(bytes:Uint8Array){return parseSavedPlaceVisitStateV2Response(mapBytes(bytes,4096));}
export const SAVED_PLACE_LOCATION_VISIT_PROBLEMS={...SAVED_PLACE_VISIT_PROBLEM_STATUS,VISIT_ALREADY_RECORDED_TODAY:409,
  VISIT_OUTSIDE_RADIUS:422,VISIT_LOCATION_STALE:422,VISIT_LOCATION_INACCURATE:422,VISIT_DESTINATION_UNAVAILABLE:409} as const;
export type SavedPlaceLocationVisitProblemCode=keyof typeof SAVED_PLACE_LOCATION_VISIT_PROBLEMS;
export function parseSavedPlaceLocationVisitProblem(value:unknown){
  const row=mapExact(value,["type","title","status","code","retryable"]); mapCap(value,4096);
  const code=row.code as SavedPlaceLocationVisitProblemCode;
  if (typeof code !== "string" || !Object.hasOwn(SAVED_PLACE_LOCATION_VISIT_PROBLEMS,code)) return invalidMapPlace();
  const expectedStatus=SAVED_PLACE_LOCATION_VISIT_PROBLEMS[code];
  const expectedRetryable=code in SAVED_PLACE_VISIT_PROBLEM_RETRYABLE
    ?SAVED_PLACE_VISIT_PROBLEM_RETRYABLE[code as keyof typeof SAVED_PLACE_VISIT_PROBLEM_RETRYABLE]:false;
  if(!expectedStatus||row.type!==SAVED_PLACE_VISIT_PROBLEM_TYPE||row.title!==SAVED_PLACE_VISIT_PROBLEM_TITLE
    ||row.status!==expectedStatus||row.retryable!==expectedRetryable) return invalidMapPlace();
  return {type:SAVED_PLACE_VISIT_PROBLEM_TYPE,title:SAVED_PLACE_VISIT_PROBLEM_TITLE,status:expectedStatus,code,retryable:expectedRetryable};
}
export function decodeSavedPlaceLocationVisitProblem(bytes:Uint8Array){return parseSavedPlaceLocationVisitProblem(mapBytes(bytes,4096));}
/** Canonical plain decimal for finite JSON numbers: -0 and trailing zeroes have one identity. */
export function savedPlaceVisitPlainDecimal(value:number):string {
  if(!Number.isFinite(value)) return invalidMapPlace();
  if(value===0) return "0";
  const raw=String(value); if(!raw.includes("e")) return raw;
  const negative=value<0, [mantissa,exponent]=raw.replace(/^-/u,"").split("e");
  const digits=mantissa!.replace(".",""),point=(mantissa!.split(".")[0]!.length)+Number(exponent);
  const decimal=point<=0?`0.${"0".repeat(-point)}${digits}`:point>=digits.length?`${digits}${"0".repeat(point-digits.length)}`:`${digits.slice(0,point)}.${digits.slice(point)}`;
  return `${negative?"-":""}${decimal}`;
}
export function savedPlaceLocationVisitDigestFrame(ownerId:string,cardId:string,request:SavedPlaceLocationVisitRequest):Uint8Array {
  mapUuid(ownerId);mapUuid(cardId);const {location}=parseSavedPlaceLocationVisitRequest(request);
  return frameSavedPlaceVisitDigestSlots(["pinpop.saved-place-visit.location.v1",ownerId,cardId,"LOCATION",
    savedPlaceVisitPlainDecimal(location.latitude),savedPlaceVisitPlainDecimal(location.longitude),savedPlaceVisitPlainDecimal(location.accuracyMeters),location.capturedAt]);
}

export const NEUTRAL_SAVED_PLACE_VISIT_SCHEMA="saved-place-visit.neutral.v2" as const;
export const NEUTRAL_SAVED_PLACE_VISIT_HEADERS={"X-PinPop-Place-Contract":"neutral-v2"} as const;
function neutralVisitEpoch(value:unknown,expected?:string):string {
  const epoch=mapUuid(value);if(expected!==undefined&&epoch!==mapUuid(expected))return invalidMapPlace();return epoch;
}
export function parseNeutralLocationVisitResponse(value:unknown,expectedEpoch?:string){
  const row=mapExact(value,["schemaVersion","dataEpoch","visit","visitDay","nextEligibleAt"]);mapCap(value,4096);
  if(row.schemaVersion!==NEUTRAL_SAVED_PLACE_VISIT_SCHEMA)return invalidMapPlace();
  const dataEpoch=neutralVisitEpoch(row.dataEpoch,expectedEpoch),core=parseSavedPlaceLocationVisitResponse({schemaVersion:SAVED_PLACE_VISIT_RECORD_V2_SCHEMA_VERSION,visit:row.visit,visitDay:row.visitDay,nextEligibleAt:row.nextEligibleAt});
  return {...core,schemaVersion:NEUTRAL_SAVED_PLACE_VISIT_SCHEMA,dataEpoch};
}
export function parseNeutralVisitStateResponse(value:unknown,expectedEpoch?:string){
  const row=mapExact(value,["schemaVersion","dataEpoch","executionStatus","visitCount","lastVisitedAt","nextPlannedForDate","activePlan","visitDay","todayRecorded","nextEligibleAt","canRequestLocationVisit"]);mapCap(value,4096);
  if(row.schemaVersion!==NEUTRAL_SAVED_PLACE_VISIT_SCHEMA)return invalidMapPlace();
  const dataEpoch=neutralVisitEpoch(row.dataEpoch,expectedEpoch),{schemaVersion:_,dataEpoch:__,...metadata}=row;
  const core=parseSavedPlaceVisitStateV2Response({...metadata,schemaVersion:SAVED_PLACE_VISIT_STATE_V2_SCHEMA_VERSION});
  return {...core,schemaVersion:NEUTRAL_SAVED_PLACE_VISIT_SCHEMA,dataEpoch};
}
export function decodeNeutralLocationVisitResponse(bytes:Uint8Array,epoch?:string){return parseNeutralLocationVisitResponse(mapBytes(bytes,4096),epoch);}
export function decodeNeutralVisitStateResponse(bytes:Uint8Array,epoch?:string){return parseNeutralVisitStateResponse(mapBytes(bytes,4096),epoch);}
export function buildNeutralLocationVisitTransportRequest(cardId:string,key:string,request:SavedPlaceLocationVisitRequest){
  mapUuid(cardId);const body=JSON.stringify(parseSavedPlaceLocationVisitRequest(request));mapCap(JSON.parse(body) as unknown,1024);
  return {path:`/api/v2/saved-place-cards/${cardId}/visits`,method:"POST" as const,headers:{...NEUTRAL_SAVED_PLACE_VISIT_HEADERS,"Idempotency-Key":parseSavedPlaceLocationVisitIdempotencyKey([key]),"Content-Type":"application/json"},body};
}
export function buildNeutralVisitStateTransportRequest(cardId:string){return {path:`/api/v2/saved-place-cards/${mapUuid(cardId)}/visit-state`,method:"GET" as const,headers:NEUTRAL_SAVED_PLACE_VISIT_HEADERS};}
const NEUTRAL_VISIT_PROBLEMS={PLACE_CONTRACT_REQUIRED:409,PLACE_DATA_EPOCH_EXPIRED:410,PLACE_CAPABILITY_UNAVAILABLE:503} as const;
export function parseNeutralVisitProblem(value:unknown){
  const row=mapExact(value,["type","title","status","code","retryable"]);mapCap(value,4096);
  if(typeof row.code!=="string"||!Object.hasOwn(NEUTRAL_VISIT_PROBLEMS,row.code))return parseSavedPlaceLocationVisitProblem(value);
  const code=row.code as keyof typeof NEUTRAL_VISIT_PROBLEMS;if(row.type!==SAVED_PLACE_VISIT_PROBLEM_TYPE||row.title!==SAVED_PLACE_VISIT_PROBLEM_TITLE||row.status!==NEUTRAL_VISIT_PROBLEMS[code]||row.retryable!==false)return invalidMapPlace();
  return {type:SAVED_PLACE_VISIT_PROBLEM_TYPE,title:SAVED_PLACE_VISIT_PROBLEM_TITLE,status:NEUTRAL_VISIT_PROBLEMS[code],code,retryable:false as const};
}

export function parseNeutralVisitPlanResponse(value:unknown,operation:"PUT"|"DELETE",observedEtags:readonly string[],expectedEpoch?:string){
  const row=mapExact(value,["schemaVersion","dataEpoch","plan"]);mapCap(value,4096);if(row.schemaVersion!==NEUTRAL_SAVED_PLACE_VISIT_SCHEMA)return invalidMapPlace();
  const dataEpoch=neutralVisitEpoch(row.dataEpoch,expectedEpoch);const legacy={schemaVersion:"pinpop-saved-place-visit-plan.v1",plan:row.plan} as SavedPlaceVisitPlanResponse;
  const core=parseSavedPlaceVisitPlanResponse(encodeSavedPlaceVisitPlanResponse(legacy),operation,observedEtags);return {...core,schemaVersion:NEUTRAL_SAVED_PLACE_VISIT_SCHEMA,dataEpoch};
}
