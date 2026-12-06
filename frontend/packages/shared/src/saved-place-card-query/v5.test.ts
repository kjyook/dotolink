import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { parseSavedPlaceCardDetailV5Response, decodeSavedPlaceCardDetailV5Response } from "./v5";
import { parseSavedPlaceCardDetailV3Response } from "./v3";
import { parseSavedPlaceCardDetailV2Response } from "./v2-parse";
import { savedPlaceContractUtf8 } from "../saved-place-visit/contract";
import { projectSavedPlaceCardDetailPresentation } from "../saved-place-card-detail-client/presentation";
import { activateSavedPlaceCardDetailExternalAction, createSavedPlaceCardDetailOpenerFailureEffect } from "../saved-place-card-detail-client/actions";

const value = (): any => {
  const detail = JSON.parse(readFileSync(new URL("./fixtures/detail-v2-null.json", import.meta.url), { encoding: "utf8" }));
  detail.schemaVersion = "pinpop-saved-place-card-detail-map-aware.v1";
  const source = { ...detail.representativeSource, platform: "KAKAO_MAP", resolvedContentType: "PLACE", openUrl: "https://place.map.kakao.com/123", preview: null };
  detail.representativeSource = source; detail.sources = { items: [source], truncated: false };
  detail.presentation.sourcePlatform = "KAKAO_MAP"; detail.presentation.thumbnail = null;
  detail.sourceContexts = []; detail.sharedPlaceClaims = [];
  return { schemaVersion: "pinpop-saved-place-card-detail.v5", origin: "KAKAO_VERIFIED", detail, sourceInformation: null, mapFirstEnrichment: null };
};
describe("explicit map-aware detail v5", () => {
  it("normalizes honest map tags and reuses inherited presentation", () => {
    const wire = value(); const parsed = parseSavedPlaceCardDetailV5Response(wire);
    expect(parsed.origin).toBe("KAKAO_VERIFIED");
    if (parsed.origin === "KAKAO_VERIFIED") expect(parsed.detail.representativeSource).toMatchObject({ platform: "KAKAO_MAP", resolvedContentType: "PLACE", preview: null });
    expect(projectSavedPlaceCardDetailPresentation(parsed, { currentEpochMs: Date.parse("2026-10-05T02:00:00Z") }).hero.title).toBe(wire.detail.place.name);
    const action = projectSavedPlaceCardDetailPresentation(parsed, { currentEpochMs: Date.parse("2026-10-05T02:00:00Z") }).representativeSourceAction;
    expect(activateSavedPlaceCardDetailExternalAction(action, 1)).toEqual({type:"SHOW_LOCAL_NOTICE",message:"직접 저장한 카드라 원본이 없어요.",durationMs:2000});
    expect(() => parseSavedPlaceCardDetailV2Response(wire.detail)).toThrow();
    expect(() => parseSavedPlaceCardDetailV3Response(wire)).toThrow();
  });
  it("opens an existing SNS original in mixed cards and keeps opener failure separate", () => {
    const wire=value();
    const sns=JSON.parse(readFileSync(new URL("./fixtures/detail-v2-null.json",import.meta.url),{encoding:"utf8"})).representativeSource;
    wire.detail.sources.items.push({...sns,id:"70000000-0000-4000-8000-000000000149",isRepresentative:false});
    const action=projectSavedPlaceCardDetailPresentation(parseSavedPlaceCardDetailV5Response(wire),{currentEpochMs:Date.parse("2026-10-05T02:00:00Z")}).representativeSourceAction;
    expect(activateSavedPlaceCardDetailExternalAction(action,1)).toMatchObject({type:"OPEN_VERIFIED_EXTERNAL_URL",url:sns.openUrl});
    expect(createSavedPlaceCardDetailOpenerFailureEffect()).not.toMatchObject({message:"직접 저장한 카드라 원본이 없어요."});
  });
  it("retains stored map-first facts and citations with strict status and nested caps",()=>{
    const wire=value();
    wire.detail.placeEnrichment=JSON.parse(readFileSync(new URL("./fixtures/detail-v2-ready.json",import.meta.url),{encoding:"utf8"})).placeEnrichment;
    const citation="00000000-0000-4000-8000-000000000001";
    wire.mapFirstEnrichment={status:"READY",researchedAt:"2026-10-05T01:00:00Z",
      facts:["MENU","PRICE","PARKING","BUSINESS_HOURS"].map((field,i)=>({id:`00000000-0000-4000-8000-${String(i+10).padStart(12,"0")}`,field,value:"합성 정보",citationIds:[citation]})),
      citations:[{id:citation,sourceKind:"KAKAO_MAP_PLACE_PAGE",retrievalMethod:"TAVILY_EXTRACT",sourceUrl:"https://place.map.kakao.com/123",sourceTitle:null,publishedAt:null,observedAt:"2026-10-05T01:00:00Z"}],
      keywords:[{text:"혼밥",citationIds:[citation]}],conflicts:[],warnings:[]};
    expect(parseSavedPlaceCardDetailV5Response(wire).mapFirstEnrichment?.facts).toHaveLength(4);
    const malformed=JSON.parse(JSON.stringify(wire)); malformed.mapFirstEnrichment.facts[0].citationIds=["00000000-0000-4000-8000-000000000099"];
    expect(()=>parseSavedPlaceCardDetailV5Response(malformed)).toThrow();
    malformed.mapFirstEnrichment=null; malformed.detail=JSON.parse(readFileSync(new URL("./fixtures/detail-v2-ready.json",import.meta.url),{encoding:"utf8"}));
    malformed.detail.schemaVersion="pinpop-saved-place-card-detail-map-aware.v1";
    const preview="https://scontent.cdninstagram.com/"+"x".repeat(130000);
    malformed.detail.sources.items[0].preview.url=preview; malformed.detail.representativeSource.preview.url=preview; malformed.detail.presentation.thumbnail.url=preview;
    expect(()=>parseSavedPlaceCardDetailV5Response(malformed)).toThrow();
  });
  it("rejects spoofed source kinds, context links, status mismatch, duplicate JSON and oversize", () => {
    for (const mutate of [ (v: any) => v.detail.representativeSource.openUrl = "https://example.org/123",
      (v: any) => v.detail.representativeSource.preview = {}, (v: any) => v.detail.representativeSource.resolvedContentType = "POST",
      (v: any) => v.sourceInformation = { sourceUrl: "https://www.instagram.com/p/DemoPlace2X/", summary: "설명", displayTexts: [] },
      (v: any) => v.mapFirstEnrichment = { status: "FAILED" }, (v: any) => v.extra = true ]) {
      const wire = value(); mutate(wire); expect(() => parseSavedPlaceCardDetailV5Response(wire)).toThrow();
    }
    expect(() => decodeSavedPlaceCardDetailV5Response(savedPlaceContractUtf8('{"schemaVersion":"v5","schemaVersion":"v5"}'))).toThrow();
    expect(() => parseSavedPlaceCardDetailV5Response(value(), 2097153)).toThrow();
  });
});
