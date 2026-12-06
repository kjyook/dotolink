import {describe,it,expect} from "vitest";
import {parseTikTokExtractionSelection} from "./tiktok-selection";
import {parseNeutralExtractionSelection} from "./neutral-selection";
import {readFileSync} from "node:fs";
import {parseExtractionCompletion,parseHybridExtractionJob,parseHybridNotificationList,parseHybridNotificationSummary,
  parseHybridNotificationResolution,parseHybridExtractionSelection,parseHybridNativeExtractionPushPayload,automaticSaveMessage,actionableBannerMessage,
  completionPushTarget,type ExtractionCompletion} from "./completion";
import { completionClientExtractionProgress, decideCompletionClientExtractionPoll } from "../index";
import {parseNativeExtractionPushPayload} from "./parse";
import {parseNeutralExtractionJob,parseNeutralNotificationList} from "./neutral";
const id="11111111-1111-4111-8111-111111111111",epoch="eeeeeeee-eeee-7eee-8eee-eeeeeeeeeeee";
const saved:ExtractionCompletion={schemaVersion:"extraction-completion.v1",mode:"HYBRID",outcome:"AUTO_SAVED",reason:null,savedPlaceCount:2,createdPlaceCount:1,newlyLinkedPlaceCount:1};
const action:ExtractionCompletion={...saved,outcome:"ACTION_REQUIRED",reason:"PARTIAL_RESULT",savedPlaceCount:0,createdPlaceCount:0,newlyLinkedPlaceCount:0};
const job={schemaVersion:"extraction-job.v3",profile:"NAVER_V1",dataEpoch:epoch,jobId:id,status:"READY",revision:3,notificationRevision:2,
 createdAt:"2026-11-06T00:00:00Z",processingDeadlineAt:"2026-11-06T00:15:00Z",expiresAt:"2026-11-07T00:00:00Z",completedAt:"2026-11-06T00:01:00Z",
 failureCode:null,failureDiagnostic:null,retryable:false,candidateCount:2,dismissed:false,completion:saved};
const item=(completion:ExtractionCompletion=saved)=>({jobId:id,notificationRevision:2 as const,kind:"READY" as const,profile:"NAVER_V1" as const,dataEpoch:epoch,
 createdAt:job.createdAt,occurredAt:job.completedAt,expiresAt:job.expiresAt,unread:true,completion});
const page=(items:unknown[])=>({schemaVersion:"native-extraction-notification-list.v3",profile:"NAVER_V1",dataEpoch:epoch,items,nextCursor:null});
describe("hybrid completion contract",()=>{
 it("keeps V3 progress and terminal polling separate from legacy decoders",()=>{
  const parsed=parseHybridExtractionJob(job);
  expect(completionClientExtractionProgress(parsed)).toMatchObject({schemaVersion:"extraction-job-progress.v3",job:parsed,stage:"COMPLETE"});
  expect(decideCompletionClientExtractionPoll(parsed,Date.parse(job.completedAt),false)).toEqual({kind:"STOP_TERMINAL"});
  const pending=parseHybridExtractionJob({...job,status:"PROCESSING",candidateCount:null,completedAt:null,notificationRevision:1,revision:2,
   completion:{...action,outcome:"PENDING",reason:null}});
  expect(decideCompletionClientExtractionPoll(pending,Date.parse(job.createdAt)+1000,false)).toEqual({kind:"WAIT",delayMs:5000});
  expect(decideCompletionClientExtractionPoll(pending,Date.parse(job.processingDeadlineAt),false)).toEqual({kind:"FINAL_READ_NOW"});
 });
 it("counts distinct cards and rejects inconsistent or expanded completion data",()=>{
  expect(parseExtractionCompletion(saved)).toEqual(saved);expect(parseExtractionCompletion(action)).toEqual(action);
  for(const bad of [{...saved,mode:"MANUAL"},{...saved,reason:"MANUAL_SELECTION"},{...saved,savedPlaceCount:0},{...saved,newlyLinkedPlaceCount:2},
   {...saved,savedPlaceCount:11},{...saved,createdPlaceCount:NaN},{...saved,receiptKey:"private"},{...action,savedPlaceCount:1},
   {...action,outcome:"PENDING"},{...action,outcome:"UNAVAILABLE"},{...action,reason:null}])expect(()=>parseExtractionCompletion(bad)).toThrow();
 });
 it("preserves the exact old job/item decoders and rejects contradictory status",()=>{
  expect(parseHybridExtractionJob(job)).toEqual(job);expect(()=>parseNeutralExtractionJob(job)).toThrow();
  expect(parseHybridNotificationList(page([item()])).items[0]?.completion).toEqual(saved);
  expect(()=>parseNeutralNotificationList(page([item()]))).toThrow();
  expect(()=>parseHybridExtractionJob({...job,candidateCount:1})).toThrow();
  expect(()=>parseHybridNotificationList(page([{...item(),kind:"PROCESSING"}]))).toThrow();
  let reads=0;const oversized=new Array(51);Object.defineProperty(oversized,0,{get(){reads++;throw Error();}});
  expect(()=>parseHybridNotificationList(page(oversized))).toThrow();expect(reads).toBe(0);
 });
 it("accepts exact outer V5 with inner V4 and rejects nested schema and epoch drift",()=>{
  const field=(value:string|null)=>({value,warningCodes:[]});
  const diagnostic={schemaVersion:"place-provider-diagnostic.v1",stage:"NAVER_LOCAL",code:"AUTHENTICATION_FAILED",retryable:false};
  const recovery={reason:"NONE",nextAction:"NONE"};
  const lookup={status:"FAILED",reasonCode:"PLACE_PROVIDER_FAILED",warningCodes:[],retryable:false,observedCount:0,retainedCount:0,rejectedCount:0,regionPolicyVersion:"korean-admin-region-v2",rejectionReasonCounts:{regionAddressConflict:0,regionMismatch:0,regionUnverifiable:0,malformedDocument:0,duplicateIdentity:0,invalidPlaceUrl:0,candidateLimit:0},requiresSelection:false,candidates:[],diagnostic};
  const result={schemaVersion:"extraction-job-selection.v4",jobId:id,resultRevision:1,expiresAt:job.expiresAt,source:{platform:"INSTAGRAM",normalizedUrl:"https://www.instagram.com/p/DemoPlace0X/",resolvedContentType:"POST",previewImageUrl:null,title:"게시글",tags:[]},places:[{placeContextId:"pc-1",placeName:field("합성 카페"),branchHint:field(null),regionHint:field("대구 중구"),addressHint:field(null),contextHint:field(null),effectiveRegion:null,regionStatus:"MISSING",lookup,identityKind:"NAMED",sourceInformation:null,recovery}],lookupDiagnostic:diagnostic,saveProof:null,saveProofExpiresAt:null,recovery};
  const failed={...job,status:"FAILED",candidateCount:null,failureCode:"PLACE_PROVIDER_UNAVAILABLE",failureDiagnostic:diagnostic,completion:{...action,reason:"RECOVERY_REQUIRED"}};
  const wrapper={schemaVersion:"extraction-job-selection.v5",profile:"NAVER_V1",dataEpoch:epoch,job:failed,result};
  expect(parseHybridExtractionSelection(wrapper).places).toHaveLength(1);
  const tiktokSource={platform:"TIKTOK",postId:"12345",canonicalUrl:"https://www.tiktok.com/@fixture/video/12345",
    contentType:"PHOTO",previewUrl:null,observedAt:job.completedAt};
  const tiktok={...wrapper,schemaVersion:"extraction-job-selection.tiktok.v1",
    result:{...result,schemaVersion:"extraction-job-result.tiktok.v1",source:tiktokSource}};
  expect(parseTikTokExtractionSelection(tiktok)).toMatchObject({source:tiktokSource,job:failed});
  expect(()=>parseHybridExtractionSelection(tiktok)).toThrow();
  expect(()=>parseTikTokExtractionSelection(wrapper)).toThrow();
  const {completion:discarded,...fields}=failed;
  const v2={...tiktok,job:{...fields,schemaVersion:"extraction-job.v2"}};
  expect(parseTikTokExtractionSelection(v2).job).toMatchObject({schemaVersion:"extraction-job.v2",jobId:id});
  expect(()=>parseNeutralExtractionSelection(v2)).toThrow();
  expect(()=>parseTikTokExtractionSelection({...v2,result:{...v2.result,jobId:epoch}})).toThrow();
  for(const bad of [{...wrapper,dataEpoch:id},{...wrapper,job:{...failed,dataEpoch:id}},
   {...wrapper,result:{...result,schemaVersion:"extraction-job-selection.v5"}},
   {...wrapper,result:{...result,schemaVersion:"extraction-job-selection.v3"}},
   {...wrapper,result:{...result,completion:action}}])expect(()=>parseHybridExtractionSelection(bad)).toThrow();
 });
 it("keeps the latest saved highlight separate from an older actionable highlight",()=>{
  const actionable={...item(action),jobId:"22222222-2222-4222-8222-222222222222"};
  const summary={schemaVersion:"native-extraction-notification-summary.v3",profile:"NAVER_V1",dataEpoch:epoch,
   processingCount:0,readyCount:53,attentionCount:0,unreadCount:53,highlight:item(),unreadActionRequiredCount:1,actionRequiredHighlight:actionable};
  expect(parseHybridNotificationSummary(summary).actionRequiredHighlight?.jobId).toBe(actionable.jobId);
  for(const bad of [{...summary,actionRequiredHighlight:item()},{...summary,unreadActionRequiredCount:0},
   {...summary,actionRequiredHighlight:{...actionable,unread:false}},{...summary,unreadActionRequiredCount:54}])expect(()=>parseHybridNotificationSummary(bad)).toThrow();
 });
 it("keeps legacy resolver hints but routes only actual saved receipts to app entry",()=>{
  const resolution={schemaVersion:"native-notification-resolution.v3",profile:"NAVER_V1",dataEpoch:epoch,jobId:id,completion:saved,target:"APP_ENTRY"};
  expect(parseHybridNotificationResolution(resolution).target).toBe("APP_ENTRY");
  expect(parseHybridNotificationResolution({...resolution,completion:action}).target).toBe("APP_ENTRY");
  expect(()=>parseHybridNotificationResolution({...resolution,target:"INBOX"})).toThrow();
  expect(completionPushTarget({failureCode:null,status:"READY",completion:saved})).toBe("APP_ENTRY");
  expect(completionPushTarget({failureCode:null,status:"READY",completion:action})).toBe("RESULT");
  expect(completionPushTarget({failureCode:null,status:"READY",completion:{...action,outcome:"UNAVAILABLE",reason:"RESULT_UNAVAILABLE"}})).toBe("INBOX");
  expect(automaticSaveMessage(saved)).toBe("장소가 2곳 저장되었어요.");
  expect(automaticSaveMessage({...saved,createdPlaceCount:0,newlyLinkedPlaceCount:0})).toBe("이미 저장된 장소 2곳을 확인했어요.");
  expect(actionableBannerMessage(item())).toBeNull();expect(actionableBannerMessage(item(action))).toBe("장소 후보를 선택하고 저장하세요");
  expect(actionableBannerMessage({...item(action),unread:false})).toBeNull();
 });
 it("opens ordinary failure recovery even without a result and keeps expiry/retention unavailable",()=>{
  const unavailable:ExtractionCompletion={...action,outcome:"UNAVAILABLE",reason:"RESULT_UNAVAILABLE"};
  for(const status of ["FAILED","NO_CANDIDATE"] as const){
   expect(completionPushTarget({status,failureCode:status==="FAILED"?"EXTRACTION_UNAVAILABLE":null,completion:unavailable})).toBe("RESULT");
  }
  expect(completionPushTarget({status:"FAILED",failureCode:"RETENTION_NOT_AUTHORIZED",completion:unavailable})).toBe("INBOX");
  expect(completionPushTarget({status:"EXPIRED",failureCode:null,completion:unavailable})).toBe("INBOX");
  // Server v3 target remains an old-compatible hint, not the fresh Job destination.
  const resolution={schemaVersion:"native-notification-resolution.v3",profile:"NAVER_V1",dataEpoch:epoch,jobId:id,completion:action,target:"APP_ENTRY"};
  expect(parseHybridNotificationResolution(resolution).target).toBe("APP_ENTRY");
  expect(()=>parseHybridNotificationResolution({...resolution,target:"RESULT"})).toThrow();
 });
 it.each(["추출완료! 장소가 자동으로 저장되었어요!","추출완료! 이미 저장된 장소예요."])("strict saved push: %s",body=>{
  const wire={schemaVersion:"native-extraction-notification.v2",type:"EXTRACTION_SAVED",resumeId:"a".repeat(43),aps:{sound:"default",alert:{title:"도토링크",body}}};
  expect(parseHybridNativeExtractionPushPayload(wire)).toEqual(wire);expect(()=>parseNativeExtractionPushPayload(wire)).toThrow();
  for(const bad of [{...wire,jobId:id},{...wire,type:"EXTRACTION_READY"},{...wire,schemaVersion:"native-extraction-notification.v1"},
   {...wire,aps:{...wire.aps,alert:{title:"도토링크",body:"저장 예정"}}}])expect(()=>parseHybridNativeExtractionPushPayload(bad)).toThrow();
 });
 it("reads backend loopback saved payloads when the integration fixture has run",()=>{
  const fixtureDirectory=(process as typeof process & {readonly env:Readonly<Record<string,string|undefined>>}).env.PINPOP_EXTRACTION_COMPLETION_FIXTURE_DIR;
  for(const [file,parse] of [
   ["auto-save-push.json",parseHybridNativeExtractionPushPayload],
   ["auto-save-job.json",parseHybridExtractionJob],
  ] as const){
   let value:unknown;
   try{value=JSON.parse(readFileSync(fixtureDirectory ? fixtureDirectory+"/"+file : new URL("../../../../../backend/build/test-output/"+file,import.meta.url),{encoding:"utf8"}));}
   catch(error){if(error!==null&&typeof error==="object"&&"code" in error&&error.code==="ENOENT"&&!fixtureDirectory)continue;throw error;}
   expect(parse(value)).toBeDefined();
  }
 });
});
