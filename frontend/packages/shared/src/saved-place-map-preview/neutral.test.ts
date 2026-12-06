import {describe,it,expect} from "vitest";
import {utf8Bytes} from "../saved-place-card-query-v2";
import wire from "./neutral-wire.fixture.json";
import {parseNeutralMapPreview,decodeNeutralMapPreview,buildNeutralMapPreviewRequest,buildNeutralMapPreviewCollection,parseNeutralMapPreviewProblem} from "./neutral";
const copy=()=>JSON.parse(JSON.stringify(wire)) as typeof wire;
const bytes=(value:string)=>Uint8Array.from(utf8Bytes(value,"map fixture"));
describe("neutral map actual Backend wire",()=>{
 it("reads original decimal coordinates/categories and builds MapLibre lng-lat markers",()=>{
  const page=parseNeutralMapPreview(wire,true,wire.dataEpoch);expect(page.items).toHaveLength(4);expect(page.items.map(v=>v.libraryCategory).sort()).toEqual(["CAFE","FOOD","OTHER","OTHER"]);
  const naver=page.items.find(v=>v.origin==="NAVER")!;expect(naver.providerCategoryRaw).toBe(naver.place?.providerCategoryRaw);expect(naver.category.groupCode).toBeNull();expect(naver.place?.location?.longitude).toBe("126.987388200000000");
  const collection=buildNeutralMapPreviewCollection(page);expect(collection.geoJson.features).toHaveLength(4);expect(collection.geoJson.features.find(v=>v.properties.cardId===naver.cardId)?.geometry.coordinates).toEqual([126.9873882,37.5666103]);expect(decodeNeutralMapPreview(bytes(JSON.stringify(wire)))).toEqual(page);
 });
 it("keeps personal cards distinct and does not invent a provider observation",()=>{
  const page=parseNeutralMapPreview(wire);const personal=page.items.find(v=>v.origin==="USER_CONFIRMED")!;expect(personal.place).toBeNull();expect(personal.providerCategoryRaw).toBeNull();expect(personal.libraryCategory).toBe("OTHER");expect(personal.displayAddress).toBe("서울 중구 개인 주소");
 });
 it("rejects stale epochs, coordinate/category branch mismatches and duplicate markers",()=>{
  expect(()=>parseNeutralMapPreview(wire,true,"00000000-0000-4000-8000-000000000001")).toThrow();
  for(const mutation of [(v:typeof wire)=>{v.items.find(i=>i.origin==="NAVER")!.longitude="1269873882";},(v:typeof wire)=>{v.items.find(i=>i.origin==="NAVER")!.place!.libraryCategory="POPUP";},(v:typeof wire)=>{v.items.find(i=>i.origin==="NAVER")!.place!.dataEpoch="00000000-0000-4000-8000-000000000001";},(v:typeof wire)=>{v.items.find(i=>i.origin==="NAVER")!.category.groupName="카페" as never;},(v:typeof wire)=>{v.items.push(v.items[0]!);},(v:typeof wire)=>{v.page.limit=50;}]){const invalid=copy();mutation(invalid);expect(()=>parseNeutralMapPreview(invalid)).toThrow();}
  expect(()=>parseNeutralMapPreview(wire,false)).toThrow();
 });
 it("retains the header at final transport and rejects duplicate JSON/false upstream authentication errors",()=>{
  const request=buildNeutralMapPreviewRequest();expect(request.path).toContain("includeMapSaved=true");expect(request.path).toContain("includeUserConfirmed=true");expect(request.headers).toEqual({"X-PinPop-Place-Contract":"neutral-v2"});expect(request.cache).toBe("no-store");
  const duplicate=JSON.stringify(wire).replace('"items":','"dataEpoch":"00000000-0000-4000-8000-000000000001","items":');expect(()=>decodeNeutralMapPreview(bytes(duplicate))).toThrow();
  const problem={type:"https://pinpop.example/problems/saved-place-map-preview",title:"Saved place map preview failed",status:503,code:"PLACE_CAPABILITY_UNAVAILABLE",retryable:false};expect(parseNeutralMapPreviewProblem(problem,503).code).toBe("PLACE_CAPABILITY_UNAVAILABLE");expect(()=>parseNeutralMapPreviewProblem({...problem,status:401},401)).toThrow();
 });
});
