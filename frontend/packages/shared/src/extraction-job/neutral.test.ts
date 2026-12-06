import {describe,it,expect} from "vitest";
import {parseNeutralNotificationResolution,parseNeutralNotificationList,parseNeutralNotificationSummary} from "./neutral";
const low="11111111-1111-4111-8111-111111111111",high="22222222-2222-4222-8222-222222222222";
const epoch="eeeeeeee-eeee-7eee-8eee-eeeeeeeeeeee";
function item(jobId=low,occurredAt="2026-10-01T00:01:00.123456Z"){
 return {jobId,notificationRevision:2,kind:"READY",createdAt:"2026-10-01T00:00:00.123456Z",occurredAt,expiresAt:"2026-10-02T00:00:00.123456Z",unread:true,profile:"NAVER_V1",dataEpoch:epoch};
}
function page(items:unknown[],nextCursor:string|null=null){return {schemaVersion:"native-extraction-notification-list.v2",profile:"NAVER_V1",dataEpoch:epoch,items,nextCursor};}
function summary(highlight:unknown){return {schemaVersion:"native-extraction-notification-summary.v2",profile:"NAVER_V1",dataEpoch:epoch,processingCount:0,readyCount:1,attentionCount:0,unreadCount:1,highlight};}
describe("neutral notification locator and keyset contracts",()=>{
 it("requires a UUIDv4 job locator independently of the canonical epoch version",()=>{
  const value={schemaVersion:"native-notification-resolution.v2",profile:"NAVER_V1",dataEpoch:epoch,jobId:low};
  expect(parseNeutralNotificationResolution(value)).toEqual(value);
  for(const jobId of ["11111111-1111-1111-8111-111111111111","11111111-1111-3111-8111-111111111111","11111111-1111-5111-8111-111111111111","11111111-1111-7111-8111-111111111111","11111111-1111-4111-c111-111111111111","broken"])expect(()=>parseNeutralNotificationResolution({...value,jobId})).toThrow();
  expect(()=>parseNeutralNotificationResolution({...value,profile:"QUALITY_V2"})).toThrow();
 });
 it("requires descending exact occurrence time then UUID on every page",()=>{
  const newer=item(low,"2026-10-01T00:01:00.123456Z"),older=item(high,"2026-10-01T00:01:00.123455Z");
  for(const nextCursor of [null,"cursor.1"]){expect(parseNeutralNotificationList(page([newer,older],nextCursor)).items.map(i=>i.jobId)).toEqual([low,high]);expect(()=>parseNeutralNotificationList(page([older,newer],nextCursor))).toThrow();}
  const first=item(high,"2026-10-01T00:01:00.1Z"),second=item(low,"2026-10-01T00:01:00.100000Z");
  expect(parseNeutralNotificationList(page([first,second])).items.map(i=>i.jobId)).toEqual([high,low]);
  expect(()=>parseNeutralNotificationList(page([second,first]))).toThrow();
  expect(()=>parseNeutralNotificationList(page([first,first]))).toThrow();
 });
 it("preserves occurrence-after-creation down to microseconds in list and summary",()=>{
  const valid={...item(),createdAt:"2026-10-01T00:00:00.123456Z",occurredAt:"2026-10-01T00:00:00.123456Z"};
  expect(parseNeutralNotificationList(page([valid])).items).toHaveLength(1);expect(parseNeutralNotificationSummary(summary(valid)).highlight?.occurredAt).toBe(valid.occurredAt);
  const invalid={...valid,occurredAt:"2026-10-01T00:00:00.123455Z"};
  expect(()=>parseNeutralNotificationList(page([invalid]))).toThrow();expect(()=>parseNeutralNotificationSummary(summary(invalid))).toThrow();
  const equivalent={...valid,createdAt:"2026-10-01T00:00:00.1Z",occurredAt:"2026-10-01T00:00:00.100000Z"};
  expect(parseNeutralNotificationList(page([equivalent])).items).toHaveLength(1);expect(parseNeutralNotificationSummary(summary(equivalent)).highlight).not.toBeNull();
 });
 it("bounds notification pages before reading or mapping an item",()=>{
  const fifty=Array.from({length:50},(_,i)=>item((50-i).toString(16).padStart(8,"0")+"-1111-4111-8111-111111111111"));
  expect(parseNeutralNotificationList(page(fifty)).items).toHaveLength(50);
  let reads=0;const oversized=new Array(51);
  Object.defineProperty(oversized,0,{get(){reads++;throw new Error("item must not be read");}});
  expect(()=>parseNeutralNotificationList(page(oversized))).toThrow();expect(reads).toBe(0);
 });
 it("retains empty pages, expired-after-expiry projections and epoch isolation",()=>{
  expect(parseNeutralNotificationList(page([])).items).toEqual([]);
  const expired={...item(),kind:"EXPIRED",unread:false,occurredAt:"2026-10-03T00:00:00Z"};
  expect(parseNeutralNotificationList(page([expired])).items[0]?.kind).toBe("EXPIRED");expect(parseNeutralNotificationSummary(summary(expired)).highlight?.kind).toBe("EXPIRED");
  expect(()=>parseNeutralNotificationList(page([{...item(),dataEpoch:low}]))).toThrow();
  expect(()=>parseNeutralNotificationList(page([{...item(),profile:"QUALITY_V2"}]))).toThrow();
 });
});
