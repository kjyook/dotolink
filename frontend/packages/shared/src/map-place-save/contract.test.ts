import { savedPlaceContractUtf8 } from "../saved-place-visit/contract";
import { describe,expect,it } from "vitest";
import { decodeMapPlaceSaveRequest, mapPlaceSaveDigestFrame, parseMapPlaceSaveRequest, parseMapPlaceSaveResponse } from "./index";
const owner="018f1d2a-3b4c-7def-8123-456789abcdef";
const request={selectionProof:"opaque-map-proof",resultId:`map:${owner}:place:123`};
describe("map save parity wire",()=>{
  it("stores only the exact proof-bound POI selection",()=>{
    expect(parseMapPlaceSaveRequest(request)).toEqual(request);
    for(const invalid of [{...request,latitude:37}, {...request,resultId:`map:${owner}:place:0`}, {...request,resultId:`map:${owner}:place:00123`}, {...request,resultId:`map:${owner}:address:1`}, {...request,selectionProof:"x".repeat(32769)}]) expect(()=>parseMapPlaceSaveRequest(invalid)).toThrow();
    expect(()=>decodeMapPlaceSaveRequest(savedPlaceContractUtf8('{"selectionProof":"one","selectionProof":"two","resultId":"id"}'))).toThrow();
  });
  it("preserves all three save outcomes, including CREATED restoration",()=>{
    for(const outcome of ["CREATED","SOURCE_ATTACHED","ALREADY_SAVED"]) expect(parseMapPlaceSaveResponse({schemaVersion:"pinpop-map-place-save.v1",cardId:owner,outcome}).outcome).toBe(outcome);
    expect(()=>parseMapPlaceSaveResponse({schemaVersion:"pinpop-map-place-save.v1",cardId:owner,outcome:"RESTORED"})).toThrow();
  });
  it("domain-separates owner/proof digest and rejects noncanonical digest input",()=>{
    const first=mapPlaceSaveDigestFrame(owner,request,"0".repeat(64));
    expect(first).not.toEqual(mapPlaceSaveDigestFrame(owner,request,"1".repeat(64)));
    expect(()=>mapPlaceSaveDigestFrame(owner,request,"0".repeat(63))).toThrow();
  });
});
