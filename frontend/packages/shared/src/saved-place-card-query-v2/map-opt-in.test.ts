import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { parseSavedPlaceCardLibraryListV2Response } from "./parse";
import { buildSavedPlaceCardLibraryQueryV2 } from "./normalization";
import { parseSavedPlaceLibraryResponse, buildSavedPlaceLibraryQuery, savedPlaceLibraryKeywordsPath } from "../saved-place-library-ux/contract";
import { savedPlaceContractUtf8 } from "../saved-place-visit/contract";
const fixture=():any=>JSON.parse(readFileSync(new URL("./fixtures/list-v2-valid.json",import.meta.url),{encoding:"utf8"}));
const mapList=():any=>{
  const wire=fixture(); wire.schemaVersion="pinpop-saved-place-card-list.v4";
  wire.items[0].address={kind:"KAKAO",...wire.items[0].address}; return wire;
};
const personalList=():any=>{
  const wire=mapList();
  Object.assign(wire.items[0], {
    address:{kind:"USER_CONFIRMED",displayLabel:"서울 합성 주소"},
    category:{displayLabel:null,name:null,groupCode:null,groupName:null},
    libraryCategory:"OTHER",displayCategoryLabel:"기타",displayKeywords:[],thumbnail:null,
  });
  return wire;
};
const libraryWire=(list:any):any=>({
  schemaVersion:"pinpop-saved-place-library.v3",
  query:{category:"ALL",favoriteOnly:false,execution:"ALL",sort:"RECENT",timeZone:list.query.timeZone,weekStart:list.query.weekStart,weekEndExclusive:list.query.weekEndExclusive},
  library:{activeTotal:3},counts:list.counts,
  items:[{...list.items[0],favorite:false,keywordCount:0,hasAdditionalKeywords:false,revision:1}],page:list.page,
});
describe("explicit collection/library map opt-in",()=>{
  it.each([false,true])("accepts personal cards only with their own opt-in (map=%s)",(includeMapSaved)=>{
    const list=personalList();
    list.schemaVersion=includeMapSaved?"pinpop-saved-place-card-list.v4":"pinpop-saved-place-card-list.v3";
    expect(parseSavedPlaceCardLibraryListV2Response(savedPlaceContractUtf8(JSON.stringify(list)),200,true,includeMapSaved).items[0]?.address.kind).toBe("USER_CONFIRMED");
    const withoutPersonal={...list,schemaVersion:includeMapSaved?"pinpop-saved-place-card-list.v4":"pinpop-saved-place-card-list.v2"};
    expect(()=>parseSavedPlaceCardLibraryListV2Response(savedPlaceContractUtf8(JSON.stringify(withoutPersonal)),200,false,includeMapSaved)).toThrow();
  });
  it.each([false,true])("library requires personal opt-in independently (map=%s)",(includeMapSaved)=>{
    const list=personalList();
    const library=libraryWire(list);
    library.schemaVersion=includeMapSaved?"pinpop-saved-place-library.v3":"pinpop-saved-place-library.v2";
    expect(parseSavedPlaceLibraryResponse(library,true,includeMapSaved).items[0]?.address.kind).toBe("USER_CONFIRMED");
    expect(()=>parseSavedPlaceLibraryResponse({...library,schemaVersion:includeMapSaved?"pinpop-saved-place-library.v3":"pinpop-saved-place-library.v1"},false,includeMapSaved)).toThrow();
  });
  it("requires literal opt-in and preserves independent personal mode",()=>{
    expect(buildSavedPlaceCardLibraryQueryV2({includeMapSaved:true,includeUserConfirmed:true})).toContain("includeMapSaved=true");
    expect(buildSavedPlaceLibraryQuery({includeMapSaved:true})).toContain("includeMapSaved=true");
    for(const includeMapSaved of [false,"true",null]) {
      expect(()=>buildSavedPlaceCardLibraryQueryV2({includeMapSaved} as any)).toThrow();
      expect(()=>buildSavedPlaceLibraryQuery({includeMapSaved} as any)).toThrow();
    }
    expect(savedPlaceLibraryKeywordsPath(fixture().items[0].cardId,true,true)).toContain("?includeUserConfirmed=true&includeMapSaved=true");
    expect(parseSavedPlaceCardLibraryListV2Response(savedPlaceContractUtf8(JSON.stringify(mapList())),200,false,true).schemaVersion).toBe("pinpop-saved-place-card-list.v4");
    expect(()=>parseSavedPlaceCardLibraryListV2Response(savedPlaceContractUtf8(JSON.stringify(mapList())))).toThrow();
  });
  it("library successor retains enrichment count above selected-description cap",()=>{
    const list=mapList(); const item={...list.items[0],favorite:false,keywordCount:16,hasAdditionalKeywords:true,revision:1};
    const wire={schemaVersion:"pinpop-saved-place-library.v3",query:{category:"ALL",favoriteOnly:false,execution:"ALL",sort:"RECENT",timeZone:list.query.timeZone,weekStart:list.query.weekStart,weekEndExclusive:list.query.weekEndExclusive},library:{activeTotal:3},counts:list.counts,items:[item],page:list.page};
    expect(parseSavedPlaceLibraryResponse(wire,false,true).items[0]?.keywordCount).toBe(16);
    expect(()=>parseSavedPlaceLibraryResponse(wire,true,true)).toThrow();
    expect(()=>parseSavedPlaceLibraryResponse(wire)).toThrow();
    expect(()=>parseSavedPlaceLibraryResponse({...wire,extra:true},false,true)).toThrow();
  });
});
