import {mapExact as exact,mapUuid as uuid,mapTimestamp as timestamp,invalidMapPlace as invalid,mapBytes,mapCap} from '../map-place-search/wire';
import {naverEnum as choice} from '../saved-place-card-query/naver-wire';
import {neutralUuidV4} from '../place-resolution/neutral';
export const ENRICHMENT_INTENT_QUERY_PATH='/api/v3/saved-place-cards/enrichment-intents/query';
export const INTENT_STATES=['NOT_REQUESTED','WAITING','ADMITTED','SATISFIED','NOT_QUEUED','EXPIRED','BLOCKED','FAILED','CANCELLED'] as const;
export const INTENT_REASONS=['BACKLOG_FULL','USER_ACTIVE_LIMIT','USER_HOURLY_LIMIT','USER_DAILY_LIMIT','GLOBAL_ACTIVE_LIMIT','GLOBAL_DAILY_LIMIT','READINESS_UNAVAILABLE','NEEDS_PLACE_RECONFIRMATION','ACCESS_DENIED','EPOCH_CHANGED','DEADLINE_EXCEEDED','PROVIDER_BLOCKED','JOB_FAILED','JOB_UNKNOWN','CARD_INACTIVE'] as const;
export function intentGeneration(value:unknown):string{
  if(typeof value!=='string'||!/^(?:0|[1-9][0-9]{0,18})$/u.test(value)||BigInt(value)>BigInt('9223372036854775807'))return invalid();return value;
}
const time=(v:unknown)=>v===null?null:timestamp(v);
export function parseEnrichmentIntentStatus(value:unknown,expectedCard?:string){
  const r=exact(value,['cardId','generation','state','jobState','textStatus','imageStatus','reason','expiresAt','nextCheckAt','retryAfter','canRetry','evaluatedAt']);mapCap(r,8192);
  const cardId=uuid(r.cardId),generation=intentGeneration(r.generation),state=choice(r.state,INTENT_STATES);
  const jobState=r.jobState===null?null:choice(r.jobState,['PENDING','RUNNING','SUCCEEDED','PARTIAL','FAILED','UNKNOWN']);
  const textStatus=r.textStatus===null?null:choice(r.textStatus,['PENDING','PROCESSING','RETRY_WAIT','READY','PARTIAL','EMPTY','FAILED','SKIPPED']);
  const imageStatus=r.imageStatus===null?null:choice(r.imageStatus,['PENDING','PROCESSING','READY','EMPTY','FAILED','SKIPPED']);
  const reason=r.reason===null?null:choice(r.reason,INTENT_REASONS),expiresAt=time(r.expiresAt),nextCheckAt=time(r.nextCheckAt),retryAfter=time(r.retryAfter),evaluatedAt=timestamp(r.evaluatedAt);
  if(expectedCard!==undefined&&cardId!==uuid(expectedCard)||typeof r.canRetry!=='boolean'||(state==='NOT_REQUESTED')!==(generation==='0'))return invalid();
  if(state==='NOT_REQUESTED'&&(jobState!==null||textStatus!==null||imageStatus!==null||reason!==null||expiresAt!==null||nextCheckAt!==null||retryAfter!==null||r.canRetry))return invalid();
  if(state!=='NOT_REQUESTED'&&expiresAt===null||reason==='JOB_UNKNOWN'&&(jobState!=='UNKNOWN'||r.canRetry)||jobState==='UNKNOWN'&&reason!=='JOB_UNKNOWN')return invalid();
  if(r.canRetry&&!['NOT_QUEUED','EXPIRED','FAILED'].includes(state))return invalid();
  return {cardId,generation,state,jobState,textStatus,imageStatus,reason,expiresAt,nextCheckAt,retryAfter,canRetry:r.canRetry,evaluatedAt};
}
export type EnrichmentIntentStatus=ReturnType<typeof parseEnrichmentIntentStatus>;
export function enrichmentIntentQueryBody(ids:readonly string[]):string{
  if(ids.length<1||ids.length>50||new Set(ids).size!==ids.length)return invalid();return JSON.stringify({cardIds:ids.map(uuid)});
}
export function parseEnrichmentIntentQuery(bytes:Uint8Array,ids:readonly string[]){
  enrichmentIntentQueryBody(ids);const r=exact(mapBytes(bytes,65536),['schemaVersion','items']);
  if(r.schemaVersion!=='enrichment-intent-status.v1'||!Array.isArray(r.items)||r.items.length!==ids.length)return invalid();
  return r.items.map((v,n)=>parseEnrichmentIntentStatus(v,ids[n]));
}
export function enrichmentIntentRetryRequest(cardId:string,generation:string,key:string){
  return Object.freeze({path:`/api/v3/saved-place-cards/${uuid(cardId)}/enrichment-intents/retry`,headers:Object.freeze({'Idempotency-Key':neutralUuidV4(key)}),body:JSON.stringify({expectedGeneration:intentGeneration(generation)})});
}
