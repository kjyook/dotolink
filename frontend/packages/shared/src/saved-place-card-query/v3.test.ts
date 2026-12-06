import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { parseSavedPlaceCardDetailV3Response } from "./v3";
import { projectSavedPlaceCardDetailPresentation } from "../saved-place-card-detail-client/presentation";
import { admitSavedPlaceCardDetailResponseHead, admitSavedPlaceCardDetailStreamChunk } from "../saved-place-card-detail-client/policy";
const old = () => JSON.parse(readFileSync(new URL("./fixtures/detail-v2-ready.json",import.meta.url),{encoding:"utf8"}));
const personal = () => ({schemaVersion:"pinpop-saved-place-card-detail.v3",origin:"USER_CONFIRMED",sourceInformation:null,detail:{
  card:old().card,source:{url:"https://www.instagram.com/p/DemoPlace2X/",platform:"INSTAGRAM"},
  place:{kind:"USER_CONFIRMED",name:"느린꿈",address:"대구 남구",longitude:"128.000000000000000",latitude:"35.000000000000000",confirmedAt:old().card.savedAt},privateNote:"직접 확인한 소개\n작업하기 좋아요",
}});
describe("detail v3 truthful personal and selected information projection",()=>{
  it("retains every null-summary mixed text but selects chips only from the chosen source",()=>{
    const selected={sourceUrl:"https://www.instagram.com/p/DemoPlace2X/",summary:null,
      displayTexts:["길게 설명하는 실제 장소 정보입니다.","주차 불가","＂후기＂","조건부 주차 가능","주차　불가","혼밥","네 번째"]};
    const input={schemaVersion:"pinpop-saved-place-card-detail.v3",origin:"KAKAO_VERIFIED",detail:old(),sourceInformation:selected};
    const parsed=parseSavedPlaceCardDetailV3Response(input);
    const options={currentEpochMs:Date.parse("2026-09-07T03:00:00Z")};
    const body=projectSavedPlaceCardDetailPresentation(parsed,options);
    expect(body.sourceInformation).toEqual([{summary:null,keywordLine:selected.displayTexts.join(" · ")}]);
    expect(body.hero.keywords).toEqual(["주차 불가","조건부 주차 가능","혼밥"]);
    expect(body.representativeSourceAction.url).toBe(selected.sourceUrl);
    expect(parsed.sourceInformation).toEqual(selected);
    const rejected=projectSavedPlaceCardDetailPresentation(parseSavedPlaceCardDetailV3Response({...input,
      sourceInformation:{...selected,displayTexts:["후기．"]}}),options);
    expect(rejected.hero.keywords).toEqual([]);
    expect(rejected.sourceInformation[0]?.keywordLine).toBe("후기．");
  });
  it("retains the nested provider detail but replaces only selected source information",()=>{
    const detail=old();
    const selected={sourceUrl:"https://www.instagram.com/p/DemoPlace2X/",summary:"새로 선택한 설명",displayTexts:["작업하기 좋은 곳"]};
    const parsed=parseSavedPlaceCardDetailV3Response({schemaVersion:"pinpop-saved-place-card-detail.v3",origin:"KAKAO_VERIFIED",detail,sourceInformation:selected});
    expect(parsed.detail).toEqual(detail);
    const body=projectSavedPlaceCardDetailPresentation(parsed,{currentEpochMs:Date.parse("2026-09-07T03:00:00Z")});
    expect(body.sourceInformation).toEqual([{summary:selected.summary,keywordLine:null}]);
    expect(body.hero.keywords).toEqual(selected.displayTexts);
    expect(detail.representativeSource.openUrl).not.toBe(selected.sourceUrl);
    expect(body.representativeSourceAction.url).toBe(selected.sourceUrl);
    const absent=projectSavedPlaceCardDetailPresentation(parseSavedPlaceCardDetailV3Response({...parsed,sourceInformation:null}),{currentEpochMs:Date.parse("2026-09-07T03:00:00Z")});
    expect(absent.sourceInformation).toEqual([]);expect(absent.hero.keywords).toEqual([]);
    expect(absent.representativeSourceAction.url).toBe(detail.representativeSource.openUrl);
  });
  it("uses generic address and private note without invented provider data",()=>{
    const parsed=parseSavedPlaceCardDetailV3Response(personal());
    expect(parsed.origin).toBe("USER_CONFIRMED");
    const body=projectSavedPlaceCardDetailPresentation(parsed,{currentEpochMs:Date.parse("2026-09-07T03:00:00Z")});
    expect(body.origin).toBe("USER_CONFIRMED");expect(body.sourceInformationHeading).toBe("장소 메모");
    expect(body.sourceInformation[0]?.summary).toBe(personal().detail.privateNote);
    expect(body.hero.keywords).toEqual([]);expect(body.businessHours.kind).toBe("NONE");
    expect(body.directionsAction).toMatchObject({id:"OPEN_KAKAO_SEARCH",target:"KAKAO_SEARCH"});
    for(const change of [{providerPlaceId:"123"},{road:"대구 남구"},{confirmedAt:"2026-01-01T00:00:00Z"},{longitude:"128.0"}]) {
      const value=personal(); Object.assign(value.detail.place,change);expect(()=>parseSavedPlaceCardDetailV3Response(value)).toThrow();
    }
    expect(()=>parseSavedPlaceCardDetailV3Response({...personal(),sourceInformation:{}})).toThrow();
    expect(()=>parseSavedPlaceCardDetailV3Response({...personal(),origin:"KAKAO_VERIFIED"})).toThrow();
  });
  it("keeps the legacy 256 KiB cap while admitting exactly 1 MiB only for v3",()=>{
    const head={status:200,redirected:false,responseUrl:"",expectedResolvedUrl:"/detail",contentType:"application/json",contentLength:"1048576"};
    expect(admitSavedPlaceCardDetailResponseHead(head).kind).toBe("INVALID_RESPONSE");
    expect(admitSavedPlaceCardDetailResponseHead({...head,version:3})).toEqual({kind:"SUCCESS",bodyLimitBytes:1048576});
    expect(admitSavedPlaceCardDetailResponseHead({...head,version:3,contentLength:"1048577"}).kind).toBe("INVALID_RESPONSE");
    expect(admitSavedPlaceCardDetailStreamChunk({receivedBytesBefore:1048575,nextChunkBytes:1,bodyLimitBytes:1048576}).kind).toBe("ACCEPTED");
    expect(admitSavedPlaceCardDetailStreamChunk({receivedBytesBefore:1048576,nextChunkBytes:1,bodyLimitBytes:1048576}).kind).toBe("INVALID_RESPONSE");
  });
});
