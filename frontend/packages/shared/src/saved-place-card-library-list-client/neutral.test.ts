import {describe,it,expect} from "vitest";
import {utf8Bytes} from "../saved-place-card-query-v2";
import wire from "./neutral-wire.fixture.json";
import {buildNeutralLibraryRequest,parseNeutralLibraryPage,decodeNeutralLibraryPage,appendNeutralLibraryPage,buildTikTokLibraryRequest,decodeTikTokCompatibleLibraryPage,parseTikTokLibraryPage} from "./neutral";
import {buildNeutralLibraryUxRequest,parseNeutralLibraryUxPage} from "../saved-place-library-ux/neutral";

const bytes=(value:string)=>Uint8Array.from(utf8Bytes(value,"wire fixture"));
const copy=()=>JSON.parse(JSON.stringify(wire)) as typeof wire;
describe("neutral library actual Backend wire and requester",()=>{
 it("reads the exact actual min-privilege SQL/HTTP export, including OTHER in ALL and provider raw text",()=>{
  const page=parseNeutralLibraryUxPage(wire);expect(page.counts.total).toBe(3);expect(page.items.map(v=>v.libraryCategory).sort()).toEqual(["CAFE","FOOD","OTHER"]);
  for(const row of page.items){expect(row.category.groupCode).toBeNull();expect(row.place?.category.groupName).toBeNull();expect(row.place?.dataEpoch).toBe(page.dataEpoch);expect(row.place?.location?.longitude).toBe("126.987388200000000");expect(row.place?.mapAction.url).toContain("map.naver.com");}
  for(const family of ["CARD_LIST_V1","CARD_LIST_V2","LIBRARY_UX"] as const)expect(decodeNeutralLibraryPage(bytes(JSON.stringify(wire)),family,wire.dataEpoch).items).toHaveLength(3);
 });
 it("builds family-specific category queries and carries the header to the final transport descriptor",()=>{
  const card=buildNeutralLibraryRequest("CARD_LIST_V2",{category:"OTHER",q:"대구 카페",includeMapSaved:true,includeUserConfirmed:true});expect(card.path).toContain("libraryCategory=OTHER");expect(card.path).not.toContain("+");expect(card.path).not.toContain("categoryGroupCode");expect(card.headers).toEqual({"X-PinPop-Place-Contract":"neutral-v2"});
  expect(buildNeutralLibraryUxRequest({category:"CAFE",sort:"NAME"}).path).toContain("category=CAFE");expect(buildNeutralLibraryUxRequest().path).not.toContain("libraryCategory");
  expect(()=>buildNeutralLibraryRequest("LIBRARY_UX",{category:"OTHER"})).toThrow();expect(()=>buildNeutralLibraryRequest("CARD_LIST_V2",{sort:"NAME"})).toThrow();expect(()=>buildNeutralLibraryRequest("CARD_LIST_V1",{q:"주소"})).toThrow();expect(()=>buildNeutralLibraryRequest("CARD_LIST_V2",{categoryGroupCode:"CE7"} as never)).toThrow();
 });
 it("does not reclassify persisted raw text while requiring closed categories and matching nested authority",()=>{
  const valid=copy();valid.items[0]!.libraryCategory="FOOD";valid.items[0]!.place.libraryCategory="FOOD";expect(parseNeutralLibraryUxPage(valid).items[0]!.libraryCategory).toBe("FOOD");
  for(const mutate of [(v:typeof wire)=>{v.items[0]!.place.dataEpoch="00000000-0000-4000-8000-000000000001";},(v:typeof wire)=>{v.items[0]!.category.groupCode="CE7" as never;},(v:typeof wire)=>{v.items[0]!.libraryCategory="POPUP";},(v:typeof wire)=>{v.counts.total=4;},(v:typeof wire)=>{v.items.push(v.items[0]!);},(v:typeof wire)=>{v.query.category="OTHER";},(v:typeof wire)=>{v.items[0]!.address.road="조작된 주소";},(v:typeof wire)=>{v.items[0]!.place.location.longitude="1269873882";}]){const invalid=copy();mutate(invalid);expect(()=>parseNeutralLibraryUxPage(invalid)).toThrow();}
  expect(()=>parseNeutralLibraryUxPage(wire,"00000000-0000-4000-8000-000000000001")).toThrow();
  expect(()=>parseNeutralLibraryPage(wire,"UNKNOWN" as never)).toThrow();
 });
 it("keeps personal data as a distinct branch and rejects fabricated provider coordinates/category",()=>{
  const personal=copy();const row=personal.items[0]!;Object.assign(row,{origin:"USER_CONFIRMED",place:null,libraryCategory:"OTHER",displayCategoryLabel:"기타",address:{kind:"USER_CONFIRMED",displayLabel:"내 장소 주소",road:null,lot:null},category:{displayLabel:null,name:null,groupCode:null,groupName:null}});expect(parseNeutralLibraryUxPage(personal).items[0]!.place).toBeNull();row.address.road="내 장소 주소";expect(()=>parseNeutralLibraryUxPage(personal)).toThrow();
 });
 it("rejects duplicate JSON members and late or cross-epoch append responses",()=>{
  const raw=JSON.stringify(wire).replace('"counts":','"dataEpoch":"00000000-0000-4000-8000-000000000001","counts":');expect(()=>decodeNeutralLibraryPage(bytes(raw),"LIBRARY_UX")).toThrow();
  const page=parseNeutralLibraryUxPage(wire);expect(()=>appendNeutralLibraryPage(page,page,"pplq1.test.x.y",1,2)).toThrow();expect(()=>appendNeutralLibraryPage(page,page,"pplq1.test.x.y",1,1)).toThrow();
 });
});

it("only accepts the negotiated source variant and keeps server fallback pages separate", () => {
 const legacy = copy();
 const url = "https://www.tiktok.com/@pinpop/video/12345";
 const tiktok = {...legacy, schemaVersion: "saved-place-library.tiktok.v1", items: legacy.items.map((row, index) => ({
   ...row, thumbnail: null, primarySource: index === 0 ? {platform: "TIKTOK", url} : null,
 }))};
 expect(buildTikTokLibraryRequest("LIBRARY_UX").headers).toEqual({
   "X-PinPop-Place-Contract": "neutral-v2", "X-PinPop-Source-Contract": "tiktok-v1",
 });
 expect(decodeTikTokCompatibleLibraryPage(bytes(JSON.stringify(legacy)), "LIBRARY_UX", null))
   .toEqual(parseNeutralLibraryPage(legacy, "LIBRARY_UX"));
 const page = decodeTikTokCompatibleLibraryPage(bytes(JSON.stringify(tiktok)), "LIBRARY_UX", "tiktok-v1");
 expect(page.items[0]).toMatchObject({primarySource: {platform: "TIKTOK", url}});
 expect(() => decodeTikTokCompatibleLibraryPage(bytes(JSON.stringify(tiktok)), "LIBRARY_UX", null)).toThrow();
 expect(() => decodeTikTokCompatibleLibraryPage(bytes(JSON.stringify(legacy)), "LIBRARY_UX", "tiktok-v1")).toThrow();
 expect(() => decodeTikTokCompatibleLibraryPage(bytes(JSON.stringify(tiktok)), "LIBRARY_UX", "tiktok-v1, tiktok-v1")).toThrow();
 expect(() => parseTikTokLibraryPage({...tiktok, items: [{...tiktok.items[0],
   primarySource: {platform: "TIKTOK", url: "https://vt.tiktok.com/code"}},
 ]}, "LIBRARY_UX")).toThrow();
 const cursor = "pplq1.test.x.y";
 const classic = parseNeutralLibraryPage(legacy, "LIBRARY_UX");
 expect(() => appendNeutralLibraryPage<typeof page | typeof classic>(
   {...classic, page: {...classic.page, nextCursor: cursor}}, page, cursor, 1, 1,
 )).toThrow();
});


it.each(["HOTEL", "LEISURE"] as const)("allows %s only as a neutral Archive query", (category) => {
 const row = wire.items.find((item) => item.libraryCategory === "OTHER")!;
 const page = {...wire, query: {...wire.query, category}, items: [row],
  counts: {total: 1, pending: 1, thisWeek: 0, visited: 0}, page: {limit: 20, nextCursor: null}};
 expect(buildNeutralLibraryUxRequest({category, q: "서울 장소", sort: "NAME"}).path)
  .toContain(`category=${category}&q=${encodeURIComponent("서울 장소")}`);
 const decoded = parseNeutralLibraryUxPage(page);
 expect(decoded.query.category).toBe(category);
 expect(decoded.items[0]).toMatchObject({origin: "NAVER", libraryCategory: "OTHER", place: {libraryCategory: "OTHER"}});
 expect(() => buildNeutralLibraryRequest("CARD_LIST_V2", {category})).toThrow();
 expect(() => parseNeutralLibraryPage(page, "CARD_LIST_V1")).toThrow();
 expect(() => parseNeutralLibraryUxPage({...page, items: [wire.items.find((item) => item.libraryCategory === "FOOD")]})).toThrow();
 const unobserved = {...row, category: {...row.category, name: null}, place: {...row.place, providerCategoryRaw: null}};
 expect(() => parseNeutralLibraryUxPage({...page, items: [unobserved]})).toThrow();
 const personal = {...row, origin: "USER_CONFIRMED", place: null, displayCategoryLabel: "기타",
  category: {displayLabel: null, name: null, groupCode: null, groupName: null},
  address: {kind: "USER_CONFIRMED", displayLabel: "서울 주소", road: null, lot: null}};
 expect(parseNeutralLibraryUxPage({...page, query: {...page.query, category: "ALL"}, items: [personal]}).items[0]?.origin).toBe("USER_CONFIRMED");
 expect(() => parseNeutralLibraryUxPage({...page, items: [personal]})).toThrow();
});
