import {mapExact,mapCap,invalidMapPlace} from "../map-place-search/wire";
import {parseNeutralExtractionJob,parseNeutralExtractionJobList,parseNeutralExtractionJobProgress,
  parseNeutralNotificationList,parseNeutralNotificationSummary,parseNeutralNotificationResolution,type NeutralExtractionJob} from "./neutral";
import {parseNeutralExtractionSelection,type NeutralExtractionSelection} from "./neutral-selection";
import {parseNativeExtractionPushPayload} from "./parse";

export const EXTRACTION_COMPLETION_HEADER = {"X-PinPop-Extraction-Completion":"hybrid-v1"} as const;
const REASONS = ["MANUAL_SELECTION","PARTIAL_RESULT","MULTIPLE_CANDIDATES","NO_CANDIDATE","IDENTITY_REVIEW",
  "SOURCE_INFORMATION_REVIEW","SAVE_REJECTED","RECOVERY_REQUIRED","RESULT_UNAVAILABLE"] as const;
export type ExtractionCompletionReason=typeof REASONS[number];
export interface ExtractionCompletion {
  readonly schemaVersion:"extraction-completion.v1";
  readonly mode:"MANUAL"|"HYBRID";
  readonly outcome:"PENDING"|"ACTION_REQUIRED"|"AUTO_SAVED"|"UNAVAILABLE";
  readonly reason:ExtractionCompletionReason|null;
  readonly savedPlaceCount:number;
  readonly createdPlaceCount:number;
  readonly newlyLinkedPlaceCount:number;
}
export function parseExtractionCompletion(value:unknown):ExtractionCompletion {
  const r=mapExact(value,["schemaVersion","mode","outcome","reason","savedPlaceCount","createdPlaceCount","newlyLinkedPlaceCount"]);
  if(r.schemaVersion!=="extraction-completion.v1" || !["MANUAL","HYBRID"].includes(r.mode as string)
    || !["PENDING","ACTION_REQUIRED","AUTO_SAVED","UNAVAILABLE"].includes(r.outcome as string)
    || r.reason!==null && !(REASONS as readonly unknown[]).includes(r.reason))return invalidMapPlace();
  const counts=[r.savedPlaceCount,r.createdPlaceCount,r.newlyLinkedPlaceCount];
  if(counts.some(n=>typeof n!=="number"||!Number.isSafeInteger(n)||n<0||n>10))return invalidMapPlace();
  const [saved,created,linked]=counts as [number,number,number];
  if(created+linked>saved)return invalidMapPlace();
  const valid=r.outcome==="AUTO_SAVED" ? r.mode==="HYBRID" && r.reason===null && saved>0
    : r.outcome==="PENDING" ? r.reason===null && saved===0
    : r.outcome==="UNAVAILABLE" ? r.reason==="RESULT_UNAVAILABLE" && saved===0
    : r.reason!==null && r.reason!=="RESULT_UNAVAILABLE" && saved===0;
  if(!valid)return invalidMapPlace();
  return r as unknown as ExtractionCompletion;
}
export interface HybridExtractionJob extends Omit<NeutralExtractionJob,"schemaVersion"> {
  readonly schemaVersion:"extraction-job.v3";readonly completion:ExtractionCompletion;
}
function object(value:unknown):Record<string,unknown>{
  if(value===null||typeof value!=="object"||Array.isArray(value))return invalidMapPlace();return value as Record<string,unknown>;
}
function splitJob(value:unknown){
  const r=object(value);if(r.schemaVersion!=="extraction-job.v3"||!Object.hasOwn(r,"completion"))return invalidMapPlace();
  const {completion,...rest}=r;return {legacy:{...rest,schemaVersion:"extraction-job.v2"},completion:parseExtractionCompletion(completion)};
}
function legacyJob(job:HybridExtractionJob):NeutralExtractionJob {const {completion,...rest}=job;return {...rest,schemaVersion:"extraction-job.v2"};}
export function parseHybridExtractionJob(value:unknown):HybridExtractionJob {
  mapCap(value,8192);const {legacy,completion}=splitJob(value);const job=parseNeutralExtractionJob(legacy);
  const pending=job.status==="QUEUED"||job.status==="PROCESSING";
  if(pending !== (completion.outcome==="PENDING") || completion.outcome==="AUTO_SAVED" &&
      (job.status!=="READY"||completion.savedPlaceCount>(job.candidateCount??0))
      || job.status==="EXPIRED"&&completion.outcome!=="UNAVAILABLE")return invalidMapPlace();
  return {...job,schemaVersion:"extraction-job.v3",completion};
}
export function parseHybridExtractionJobList(value:unknown){
  const r=mapExact(value,["schemaVersion","profile","dataEpoch","items","nextCursor"]);
  if(r.schemaVersion!=="extraction-job-list.v3"||(!Array.isArray(r.items)||r.items.length>50))return invalidMapPlace();
  const items=r.items.map(parseHybridExtractionJob);
  const old=parseNeutralExtractionJobList({...r,schemaVersion:"extraction-job-list.v2",items:items.map(legacyJob)});
  return {...old,schemaVersion:"extraction-job-list.v3" as const,items};
}
export function parseHybridExtractionJobProgress(value:unknown){
  const r=mapExact(value,["schemaVersion","profile","dataEpoch","job","stage"]);
  if(r.schemaVersion!=="extraction-job-progress.v3")return invalidMapPlace();const job=parseHybridExtractionJob(r.job);
  const old=parseNeutralExtractionJobProgress({...r,schemaVersion:"extraction-job-progress.v2",job:legacyJob(job)});
  return {...old,schemaVersion:"extraction-job-progress.v3" as const,job};
}
export interface HybridExtractionSelection extends Omit<NeutralExtractionSelection,"schemaVersion"|"job"> {
  readonly schemaVersion:"extraction-job-selection.v5";readonly job:HybridExtractionJob;
}
export function parseHybridExtractionSelection(value:unknown):HybridExtractionSelection {
  mapCap(value,262144);const r=mapExact(value,["schemaVersion","profile","dataEpoch","job","result"]);
  if(r.schemaVersion!=="extraction-job-selection.v5")return invalidMapPlace();const job=parseHybridExtractionJob(r.job);
  // The inner payload remains exact V4. Do not rewrite it to admit unknown/old nested schemas.
  const old=parseNeutralExtractionSelection({...r,schemaVersion:"extraction-job-selection.v4",job:legacyJob(job)});
  return {...old,schemaVersion:"extraction-job-selection.v5",job};
}
type NeutralNotificationItem=ReturnType<typeof parseNeutralNotificationList>["items"][number];
export interface HybridNotificationItem extends NeutralNotificationItem {readonly completion:ExtractionCompletion;}
function splitItem(value:unknown){
  const r=mapExact(value,["jobId","notificationRevision","kind","createdAt","occurredAt","expiresAt","unread","profile","dataEpoch","completion"]);
  const {completion,...legacy}=r;const c=parseExtractionCompletion(completion);
  if((r.kind==="PROCESSING")!==(c.outcome==="PENDING")||c.outcome==="AUTO_SAVED"&&r.kind!=="READY"
    ||r.kind==="EXPIRED"&&c.outcome!=="UNAVAILABLE")return invalidMapPlace();
  return {legacy,completion:c};
}
export function parseHybridNotificationList(value:unknown){
  const r=mapExact(value,["schemaVersion","profile","dataEpoch","items","nextCursor"]);
  if(r.schemaVersion!=="native-extraction-notification-list.v3"||(!Array.isArray(r.items)||r.items.length>50))return invalidMapPlace();
  const split=r.items.map(splitItem);const old=parseNeutralNotificationList({...r,schemaVersion:"native-extraction-notification-list.v2",items:split.map(i=>i.legacy)});
  return {...old,schemaVersion:"native-extraction-notification-list.v3" as const,items:old.items.map((i,n)=>({...i,completion:split[n]!.completion}))};
}
export function parseHybridNotificationSummary(value:unknown){
  const r=mapExact(value,["schemaVersion","profile","dataEpoch","processingCount","readyCount","attentionCount","unreadCount","highlight","unreadActionRequiredCount","actionRequiredHighlight"]);
  if(r.schemaVersion!=="native-extraction-notification-summary.v3")return invalidMapPlace();
  const {unreadActionRequiredCount:count,actionRequiredHighlight:action,...rest}=r;
  const h=r.highlight===null?null:splitItem(r.highlight);
  const old=parseNeutralNotificationSummary({...rest,schemaVersion:"native-extraction-notification-summary.v2",highlight:h?.legacy??null});
  if(typeof count!=="number"||!Number.isSafeInteger(count)||count<0||count>old.unreadCount||(count===0)!==(action===null))return invalidMapPlace();
  const actionItem=action===null?null:parseHybridNotificationList({schemaVersion:"native-extraction-notification-list.v3",profile:r.profile,dataEpoch:r.dataEpoch,items:[action],nextCursor:null}).items[0]!;
  if(actionItem!==null&&(!actionItem.unread||actionItem.completion.outcome!=="ACTION_REQUIRED"))return invalidMapPlace();
  return {...old,schemaVersion:"native-extraction-notification-summary.v3" as const,
    highlight:old.highlight===null?null:{...old.highlight,completion:h!.completion},unreadActionRequiredCount:count,actionRequiredHighlight:actionItem};
}
export function parseHybridNotificationResolution(value:unknown){
  const r=mapExact(value,["schemaVersion","profile","dataEpoch","jobId","completion","target"]);
  if(r.schemaVersion!=="native-notification-resolution.v3"||!["APP_ENTRY","INBOX","RESULT"].includes(r.target as string))return invalidMapPlace();
  const {completion,target,...rest}=r;const c=parseExtractionCompletion(completion);
  const old=parseNeutralNotificationResolution({...rest,schemaVersion:"native-notification-resolution.v2"});
  if(c.outcome==="AUTO_SAVED"&&target!=="APP_ENTRY" || c.reason==="PARTIAL_RESULT"&&target!=="APP_ENTRY"
    || c.outcome==="UNAVAILABLE"&&target!=="INBOX" || c.outcome==="PENDING"&&target!=="RESULT")return invalidMapPlace();
  return {...old,schemaVersion:"native-notification-resolution.v3" as const,completion:c,target:target as "APP_ENTRY"|"INBOX"|"RESULT"};
}
export function completionPushTarget(job:Pick<HybridExtractionJob,"status"|"failureCode"|"completion">):"APP_ENTRY"|"INBOX"|"RESULT" {
  if(job.status==="EXPIRED"||job.failureCode==="RETENTION_NOT_AUTHORIZED")return "INBOX";
  if(job.completion.outcome==="AUTO_SAVED")return "APP_ENTRY";
  // Ordinary failures may have no stored result; the result flow offers manual search.
  if(job.status==="FAILED"||job.status==="NO_CANDIDATE")return "RESULT";
  return job.completion.outcome==="UNAVAILABLE"?"INBOX":"RESULT";
}
export function automaticSaveMessage(c:ExtractionCompletion):string|null {
  if(c.outcome!=="AUTO_SAVED")return null;
  return c.createdPlaceCount===0&&c.newlyLinkedPlaceCount===0?`이미 저장된 장소 ${c.savedPlaceCount}곳을 확인했어요.`:`장소가 ${c.savedPlaceCount}곳 저장되었어요.`;
}
export function actionableBannerMessage(item:HybridNotificationItem):string|null {
  if(!item.unread||item.completion.outcome!=="ACTION_REQUIRED")return null;
  return item.completion.reason==="NO_CANDIDATE"?"장소를 직접 찾아 저장하세요":"장소 후보를 선택하고 저장하세요";
}
export function parseHybridNativeExtractionPushPayload(value:unknown){
  const r=mapExact(value,["aps","schemaVersion","type","resumeId"]);
  if(r.schemaVersion==="native-extraction-notification.v1")return parseNativeExtractionPushPayload(value);
  if(r.schemaVersion!=="native-extraction-notification.v2"||r.type!=="EXTRACTION_SAVED")return invalidMapPlace();
  const aps=mapExact(r.aps,["alert","sound"]),alert=mapExact(aps.alert,["title","body"]);
  if(alert.title!=="도토링크"||!["추출완료! 장소가 자동으로 저장되었어요!","추출완료! 이미 저장된 장소예요."].includes(alert.body as string))return invalidMapPlace();
  // Reuse the exact opaque resumeId and APS validation, never the old type/schema decoder itself.
  const old=parseNativeExtractionPushPayload({...r,schemaVersion:"native-extraction-notification.v1",type:"EXTRACTION_READY",aps:{...aps,alert:{...alert,body:"추출이 완료되었어요. 장소를 선택해 주세요!"}}});
  return {...old,schemaVersion:"native-extraction-notification.v2" as const,type:"EXTRACTION_SAVED" as const,aps:{...old.aps,alert:{title:"도토링크" as const,body:alert.body as string}}};
}
