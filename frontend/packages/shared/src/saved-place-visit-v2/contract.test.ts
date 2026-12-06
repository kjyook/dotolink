import { savedPlaceContractUtf8 } from "../saved-place-visit/contract";
import { describe,expect,it } from "vitest";
import { decodeSavedPlaceLocationVisitRequest,parseSavedPlaceLocationVisitRequest,parseSavedPlaceLocationVisitResponse,
  parseSavedPlaceVisitStateV2Response,savedPlaceVisitKstDay,savedPlaceVisitNextEligibleAt,savedPlaceVisitPlainDecimal,savedPlaceLocationVisitDigestFrame,parseSavedPlaceLocationVisitProblem } from "./index";
const id="018f1d2a-3b4c-7def-8123-456789abcdef";
const request={completionMethod:"LOCATION",location:{latitude:37.5,longitude:126.9,accuracyMeters:50,capturedAt:"2026-10-05T14:59:59.999Z"}} as const;
const visit={visitId:id,visitCount:2,lastVisitedAt:"2026-10-05T15:00:00.000000Z",executionStatus:"VISITED",completedPlanRevision:null};
describe("location visit v2 foundation",()=>{
  it("requires bounded finite one-shot location without trusting day/distance/owner",()=>{
    expect(parseSavedPlaceLocationVisitRequest(request)).toEqual(request);
    expect(parseSavedPlaceLocationVisitRequest({...request,location:{...request.location,accuracyMeters:51}}).location.accuracyMeters).toBe(51);
    for(const location of [{...request.location,latitude:91},{...request.location,longitude:NaN},{...request.location,accuracyMeters:-1},
      {...request.location,capturedAt:"2026-02-30T00:00:00.000Z"},{...request.location,capturedAt:"2026-10-05T14:59:59Z"},
      {...request.location,ownerId:id}]) expect(()=>parseSavedPlaceLocationVisitRequest({...request,location})).toThrow();
    expect(()=>parseSavedPlaceLocationVisitRequest({...request,visitDay:"2026-10-05"})).toThrow();
    expect(()=>decodeSavedPlaceLocationVisitRequest(savedPlaceContractUtf8('{"completionMethod":"LOCATION","location":{"latitude":1,"latitude":2}}'))).toThrow();
    expect(()=>decodeSavedPlaceLocationVisitRequest(new Uint8Array(1025))).toThrow();
  });
  it("uses KST calendar midnight while retaining immutable replay core values",()=>{
    expect(savedPlaceVisitKstDay("2026-10-05T14:59:59.999999Z")).toBe("2026-10-05");
    expect(savedPlaceVisitKstDay("2026-10-05T15:00:00.000000Z")).toBe("2026-10-06");
    expect(savedPlaceVisitNextEligibleAt("2026-10-06")).toBe("2026-10-06T15:00:00.000000Z");
    const response={schemaVersion:"pinpop-saved-place-visit-record.v2",visit,visitDay:"2026-10-06",nextEligibleAt:"2026-10-06T15:00:00.000000Z"};
    expect(parseSavedPlaceLocationVisitResponse(response)).toEqual(response);
    expect(parseSavedPlaceLocationVisitResponse({...response,visit:{...visit,lastVisitedAt:"2026-10-07T15:00:00.000000Z"}}).visitDay).toBe("2026-10-06");
    expect(()=>parseSavedPlaceLocationVisitResponse({...response,visitDay:"2026-10-05"})).toThrow();
  });
  it("keeps current-day state independent from last visit and distinguishes unknown from zero",()=>{
    const state={schemaVersion:"pinpop-saved-place-visit-state.v2",executionStatus:"VISITED",visitCount:2,lastVisitedAt:visit.lastVisitedAt,
      nextPlannedForDate:null,activePlan:null,visitDay:"2026-10-07",todayRecorded:false,nextEligibleAt:null,canRequestLocationVisit:true};
    expect(parseSavedPlaceVisitStateV2Response(state).visitDay).toBe("2026-10-07");
    expect(()=>parseSavedPlaceVisitStateV2Response({...state,todayRecorded:true})).toThrow();
    expect(()=>parseSavedPlaceVisitStateV2Response({...state,visitCount:null})).toThrow();
    expect(()=>parseSavedPlaceVisitStateV2Response({...state,nextEligibleAt:"2026-10-07T15:00:00.000000Z"})).toThrow();
  });
  it("frames plain decimal coordinates and separates sample instants",()=>{
    expect(savedPlaceVisitPlainDecimal(-0)).toBe("0");
    expect(savedPlaceVisitPlainDecimal(1e-7)).toBe("0.0000001");
    expect(savedPlaceVisitPlainDecimal(-1e21)).toBe("-1000000000000000000000");
    expect(savedPlaceLocationVisitDigestFrame(id,id,request)).not.toEqual(savedPlaceLocationVisitDigestFrame(id,id,{...request,location:{...request.location,capturedAt:"2026-10-05T15:00:00.000Z"}}));
  });
  it("rejects unknown inner visit members and keeps location problem codes closed",()=>{
    const response={schemaVersion:"pinpop-saved-place-visit-record.v2",visit,visitDay:"2026-10-06",nextEligibleAt:"2026-10-06T15:00:00.000000Z"};
    expect(()=>parseSavedPlaceLocationVisitResponse({...response,visit:{...visit,location:request.location}})).toThrow();
    for(const [code,status] of [["VISIT_ALREADY_RECORDED_TODAY",409],["VISIT_OUTSIDE_RADIUS",422],["VISIT_LOCATION_STALE",422],["VISIT_LOCATION_INACCURATE",422],["VISIT_LOCATION_REQUIRED",422],["VISIT_DESTINATION_UNAVAILABLE",409]] as const) {
      const problem={type:"https://pinpop.example/problems/saved-place-visit",title:"Saved place visit request failed",code,status,retryable:false};
      expect(parseSavedPlaceLocationVisitProblem(problem).code).toBe(code);
      expect(()=>parseSavedPlaceLocationVisitProblem({...problem,retryable:true})).toThrow();
      expect(()=>parseSavedPlaceLocationVisitProblem({...problem,code:"__proto__"})).toThrow();
    }
  });

});
