import {describe,it,expect} from "vitest";
import {buildNeutralMapSaveRequest,parseNeutralComposedProof,parseNeutralMapSaveResponse,parseNeutralBatchSaveResponse,freezeNeutralBatchSaveAttempt,freezeNeutralMapSaveAttempt,neutralSaveCompletionIsCurrent} from "./neutral";
const epoch="10000000-0000-4000-8000-000000000001",card="20000000-0000-4000-8000-000000000001",key="30000000-0000-4000-8000-000000000001";
const proof="ppsp1.test.AAAAAAAAAAAAAAAA."+"A".repeat(24),expiresAt="2026-10-15T00:10:00Z";
const composition={selectionContext:{kind:"MAP_SEARCH",requestId:key},selections:[{candidateId:"candidate-1",identityChoice:{kind:"NEW"}}],mapSearchSelectionProof:proof};
const issued={saveProof:proof,selectedCandidateIds:["candidate-1"],expiresAt};
describe("Naver committed save transport",()=>{
 it("preserves the explicit identity confirmation and rejects a different proof selection order",()=>{
  const request=buildNeutralMapSaveRequest(composition,issued);expect(request.identityChoices).toEqual([{candidateId:"candidate-1",identityChoice:{kind:"NEW"}}]);expect(request.selectedCandidateIds).toEqual(["candidate-1"]);
  expect(()=>parseNeutralComposedProof({...issued,selectedCandidateIds:["other"]},["candidate-1"])).toThrow();expect(()=>parseNeutralComposedProof({...issued,extra:true},["candidate-1"])).toThrow();
 });
 it("freezes one exact body/key for an unknown-outcome retry and fences late account or epoch completions",()=>{
  const request=buildNeutralMapSaveRequest(composition,issued);const attempt=freezeNeutralMapSaveAttempt(request,key,epoch,4);expect(attempt.path).toBe("/api/v3/saved-place-cards/from-map");expect(attempt.headers["Idempotency-Key"]).toBe(key);
  expect(Object.isFrozen(attempt)).toBe(true);expect(neutralSaveCompletionIsCurrent(attempt,4,epoch)).toBe(true);expect(neutralSaveCompletionIsCurrent(attempt,5,epoch)).toBe(false);expect(neutralSaveCompletionIsCurrent(attempt,4,card)).toBe(false);
 });
 it("checks map replay epoch and revision without requiring a provider ID",()=>{
  const response={schemaVersion:"map-save.v3",dataEpoch:epoch,cardId:card,outcome:"CREATED",revision:1,placeId:"592e3147-99a1-5b88-bf1b-0fd02df7bdfc",identityScheme:"NAVER_LOCAL_PUBLIC_V1"};expect(parseNeutralMapSaveResponse(response,epoch).cardId).toBe(card);expect(()=>parseNeutralMapSaveResponse(response,card)).toThrow();expect(()=>parseNeutralMapSaveResponse({...response,revision:0},epoch)).toThrow();
 });
 it("preserves mixed order and permits two source entries to return the same UUID/card",()=>{
  const request={url:"https://www.instagram.com/p/ABCDE/",saveProof:proof,idempotencyKey:key,selections:[{origin:"NAVER_VERIFIED",candidateId:"one",sourceInformationChoice:{expectedCardId:null,expectedRevision:null,decision:"AUTO"}},{origin:"NAVER_VERIFIED",candidateId:"two",sourceInformationChoice:{expectedCardId:null,expectedRevision:null,decision:"AUTO"}}]};
  const attempt=freezeNeutralBatchSaveAttempt(request,epoch,0);request.selections.reverse();const original=JSON.parse(attempt.body);expect(original.selections[0].candidateId).toBe("one");
  const result={schemaVersion:"saved-place-card-batch.v4",dataEpoch:epoch,items:[{selectionIndex:0,cardId:card,outcome:"CREATED",revision:1,placeId:"592e3147-99a1-5b88-bf1b-0fd02df7bdfc",identityScheme:"NAVER_LOCAL_PUBLIC_V1"},{selectionIndex:1,cardId:card,outcome:"ALREADY_SAVED",revision:2,placeId:"592e3147-99a1-5b88-bf1b-0fd02df7bdfc",identityScheme:"NAVER_LOCAL_PUBLIC_V1"}]};expect(parseNeutralBatchSaveResponse(result,original,epoch).items).toHaveLength(2);
  expect(()=>parseNeutralBatchSaveResponse({...result,items:[result.items[1],result.items[0]]},original,epoch)).toThrow();expect(()=>parseNeutralBatchSaveResponse(result,original,card)).toThrow();
 });
 it("uses the legacy receipt for a genuine private-only request",()=>{
  const request={url:"https://www.instagram.com/p/ABCDE/",saveProof:null,idempotencyKey:key,selections:[{origin:"USER_CONFIRMED",draftId:key,name:"내 장소",address:"내 주소",longitude:"128.600000000000000",latitude:"35.870000000000000",note:null}]};const attempt=freezeNeutralBatchSaveAttempt(request,null,0);expect(attempt.dataEpoch).toBeNull();expect(neutralSaveCompletionIsCurrent(attempt,0,card)).toBe(true);expect(JSON.parse(attempt.body).saveProof).toBeNull();
  expect(parseNeutralBatchSaveResponse({schemaVersion:"saved-place-card-batch.v1",items:[{selectionIndex:0,cardId:card,outcome:"CREATED",revision:1}]},JSON.parse(attempt.body),epoch).schemaVersion).toBe("saved-place-card-batch.v1");
 });
});
