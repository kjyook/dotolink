import { savedPlaceContractUtf8 } from "../saved-place-visit/contract";
import { describe, expect, it } from "vitest";
import { decodeMapPlaceSearchRequest, parseMapPlaceSearchRequest, parseMapPlaceSearchResponse, parseMapPlaceSearchProblem } from "./index";

const id="018f1d2a-3b4c-7def-8123-456789abcdef";
const poi={resultId:`map:${id}:place:123`,kind:"KAKAO_PLACE",providerPlaceId:"123",placeName:"누린오후",categoryName:null,
  addressName:"서울 마포구",roadAddressName:null,longitude:126.9,latitude:37.5,placeUrl:"https://place.map.kakao.com/123",savedCardId:null};
const found={schemaVersion:"pinpop-map-place-search.v1",searchId:id,status:"FOUND",results:[poi],selectionProof:"opaque-map-proof",expiresAt:"2026-10-05T04:10:00Z"};
describe("map search bounded source-free wire",()=>{
  it("normalizes only outer whitespace and counts Unicode code points",()=>{
    expect(parseMapPlaceSearchRequest({query:"  서울 주소  "})).toEqual({query:"서울 주소"});
    expect(parseMapPlaceSearchRequest({query:"🌰🌰"}).query).toBe("🌰🌰");
    for(const query of ["🌰","a", "서울\n주소","\ud800x","가".repeat(171)]) expect(()=>parseMapPlaceSearchRequest({query})).toThrow();
    expect(()=>parseMapPlaceSearchRequest({query:"서울",url:"https://example.com"})).toThrow();
  });
  it("rejects duplicate decoded members, invalid UTF-8, BOM, trailing documents and oversized bodies",()=>{
    for(const raw of ['{"query":"서울","qu\\u0065ry":"부산"}','{"query":"서울"} {}','\ufeff{"query":"서울"}']) {
      expect(()=>decodeMapPlaceSearchRequest(savedPlaceContractUtf8(raw))).toThrow();
    }
    expect(()=>decodeMapPlaceSearchRequest(Uint8Array.of(0xc0,0xaf))).toThrow();
    expect(()=>decodeMapPlaceSearchRequest(new Uint8Array(4097))).toThrow();
  });
  it("keeps provider ordering and owner saved overlay while rejecting mixed result authority",()=>{
    expect(parseMapPlaceSearchResponse({...found,results:[{...poi,savedCardId:id}]}).results[0]).toMatchObject({savedCardId:id});
    const address={resultId:`map:${id}:address:1`,kind:"ADDRESS",displayName:"주소 위치",addressName:"서울 마포구",longitude:126.9,latitude:37.5};
    expect(parseMapPlaceSearchResponse({...found,results:[address],selectionProof:null,expiresAt:null})).toMatchObject({selectionProof:null});
    for(const invalid of [ {...found,results:[poi,poi]}, {...found,results:[{...poi,providerPlaceId:"0",resultId:`map:${id}:place:0`,placeUrl:"https://place.map.kakao.com/0"}]}, {...found,results:[poi,address]}, {...found,results:[{...poi,longitude:181}]},
      {...found,results:[{...poi,addressName:null}]}, {...found,selectionProof:null}, {...found,status:"NO_RESULTS"},
      {...found,results:[{...poi,placeUrl:"https://example.com/123"}]} ]) expect(()=>parseMapPlaceSearchResponse(invalid)).toThrow();
    expect(parseMapPlaceSearchResponse({...found,status:"NO_RESULTS",results:[],selectionProof:null,expiresAt:null}).results).toEqual([]);
  });
  it("keeps closed problem status/retryability and never accepts provider text",()=>{
    const problem={type:"https://pinpop.example/problems/map-place-search",title:"Map place search failed",status:429,code:"MAP_SEARCH_RATE_LIMITED",retryable:true};
    expect(parseMapPlaceSearchProblem(problem)).toEqual(problem);
    for(const invalid of [{...problem,status:503},{...problem,retryable:false},{...problem,debug:"query"},{...problem,code:"SEARCH_DISABLED"}]) expect(()=>parseMapPlaceSearchProblem(invalid)).toThrow();
  });
});
