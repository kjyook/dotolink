import {describe,it,expect} from "vitest";
import wire from "./neutral-wire.fixture.json";
import {buildNeutralWalkingRouteRequest,parseNeutralWalkingRouteResponse,parseNeutralWalkingRouteProblem} from "./neutral";
describe("neutral walking uses the existing route-only v2 contract",()=>{
 it("carries the neutral header without adding category/destination to request or response",()=>{
  const request=buildNeutralWalkingRouteRequest("00000000-0000-4000-8000-000000000001",{longitude:126.9,latitude:37.5});expect(request.headers).toEqual({"X-PinPop-Place-Contract":"neutral-v2","Content-Type":"application/json"});expect(JSON.parse(request.body)).toEqual({schemaVersion:"pinpop-saved-place-walking-route-request.v2",cardId:"00000000-0000-4000-8000-000000000001",origin:{longitude:126.9,latitude:37.5}});
  const result=parseNeutralWalkingRouteResponse(wire);expect(Object.keys(result)).toEqual(["schemaVersion","route"]);expect(result.route.geometry.coordinates[1]).toEqual([126.9873882,37.5666103]);expect(()=>parseNeutralWalkingRouteResponse({...wire,destination:{libraryCategory:"CAFE"}})).toThrow();
 });
 it("distinguishes current rights and old epoch failures while retaining existing walking errors",()=>{
  const base={type:"https://pinpop.example/problems/saved-place-walking-route",title:"Saved place walking route request failed",retryable:false};expect(parseNeutralWalkingRouteProblem({...base,status:503,code:"PLACE_CAPABILITY_UNAVAILABLE"},503).code).toBe("PLACE_CAPABILITY_UNAVAILABLE");expect(parseNeutralWalkingRouteProblem({...base,status:410,code:"PLACE_DATA_EPOCH_EXPIRED"},410).code).toBe("PLACE_DATA_EPOCH_EXPIRED");expect(parseNeutralWalkingRouteProblem({...base,status:404,code:"WALKING_ROUTE_NOT_FOUND"},404).code).toBe("WALKING_ROUTE_NOT_FOUND");expect(()=>parseNeutralWalkingRouteProblem({...base,status:401,code:"PLACE_CAPABILITY_UNAVAILABLE"},401)).toThrow();
 });
});
