import { utf8ByteLength } from "../extraction/code-points";
import { invalidMapPlace, mapBytes, mapCap, mapExact, mapNumber, mapProblem, mapProof, mapText, mapTimestamp, mapUuid } from "./wire";
export { MapPlaceContractViolation } from "./wire";

export const MAP_PLACE_SEARCH_SCHEMA_VERSION="pinpop-map-place-search.v1" as const;
export const MAP_PLACE_SEARCH_REQUEST_MAX_BYTES=4096;
export const MAP_PLACE_SEARCH_RESPONSE_MAX_BYTES=65_536;
export type MapPlaceSearchRequest=Readonly<{query:string}>;
export type MapPlaceSearchPoi=Readonly<{resultId:string;kind:"KAKAO_PLACE";providerPlaceId:string;placeName:string;categoryName:string|null;
  addressName:string|null;roadAddressName:string|null;longitude:number;latitude:number;placeUrl:string;savedCardId:string|null}>;
export type MapPlaceSearchAddress=Readonly<{resultId:string;kind:"ADDRESS";displayName:string;addressName:string;longitude:number;latitude:number}>;
export type MapPlaceSearchResult=MapPlaceSearchPoi|MapPlaceSearchAddress;
export type MapPlaceSearchResponse=Readonly<{schemaVersion:typeof MAP_PLACE_SEARCH_SCHEMA_VERSION;searchId:string;status:"FOUND"|"NO_RESULTS";
  results:readonly MapPlaceSearchResult[];selectionProof:string|null;expiresAt:string|null}>;

export function parseMapPlaceSearchRequest(value:unknown):MapPlaceSearchRequest {
  const row=mapExact(value,["query"]); mapCap(value,MAP_PLACE_SEARCH_REQUEST_MAX_BYTES);
  const query=mapText(row.query,4096).trim();
  if ([...query].length<2 || utf8ByteLength(query)>512) return invalidMapPlace();
  return {query};
}
export function decodeMapPlaceSearchRequest(bytes:Uint8Array):MapPlaceSearchRequest {
  return parseMapPlaceSearchRequest(mapBytes(bytes,MAP_PLACE_SEARCH_REQUEST_MAX_BYTES));
}
export function parseMapPlaceSearchResponse(value:unknown):MapPlaceSearchResponse {
  const root=mapExact(value,["schemaVersion","searchId","status","results","selectionProof","expiresAt"]);
  mapCap(value,MAP_PLACE_SEARCH_RESPONSE_MAX_BYTES);
  if(root.schemaVersion!==MAP_PLACE_SEARCH_SCHEMA_VERSION || !Array.isArray(root.results) || root.results.length>5
    || !["FOUND","NO_RESULTS"].includes(root.status as string)) return invalidMapPlace();
  const searchId=mapUuid(root.searchId), seen=new Set<string>(), rawResults=root.results;
  const results=rawResults.map((value:unknown,rank:number):MapPlaceSearchResult=>{
    if(value===null||typeof value!=="object") return invalidMapPlace();
    const kind=(value as Record<string,unknown>).kind;
    const row=mapExact(value,kind==="KAKAO_PLACE"?["resultId","kind","providerPlaceId","placeName","categoryName","addressName","roadAddressName","longitude","latitude","placeUrl","savedCardId"]
      :["resultId","kind","displayName","addressName","longitude","latitude"]);
    const longitude=mapNumber(row.longitude,-180,180),latitude=mapNumber(row.latitude,-90,90);
    if(kind==="ADDRESS") {
      if(rawResults.length>3||row.resultId!==`map:${searchId}:address:${rank+1}`) return invalidMapPlace();
      return {resultId:row.resultId as string,kind,displayName:mapText(row.displayName,1024),addressName:mapText(row.addressName,1024),longitude,latitude};
    }
    if(kind!=="KAKAO_PLACE") return invalidMapPlace();
    const providerPlaceId=mapText(row.providerPlaceId,32);
    if(!/^[1-9][0-9]{0,31}$/u.test(providerPlaceId)||seen.has(providerPlaceId)
      ||row.resultId!==`map:${searchId}:place:${providerPlaceId}`||row.placeUrl!==`https://place.map.kakao.com/${providerPlaceId}`) return invalidMapPlace();
    seen.add(providerPlaceId);
    const addressName=row.addressName===null?null:mapText(row.addressName,1024),roadAddressName=row.roadAddressName===null?null:mapText(row.roadAddressName,1024);
    if(addressName===null&&roadAddressName===null) return invalidMapPlace();
    return {resultId:row.resultId as string,kind,providerPlaceId,placeName:mapText(row.placeName,1024),categoryName:row.categoryName===null?null:mapText(row.categoryName,1024),
      addressName,roadAddressName,longitude,latitude,placeUrl:row.placeUrl as string,savedCardId:row.savedCardId===null?null:mapUuid(row.savedCardId)};
  });
  if((root.status==="NO_RESULTS")!==(results.length===0) || results.some(r=>r.kind!==results[0]?.kind)) return invalidMapPlace();
  const poi=results[0]?.kind==="KAKAO_PLACE";
  if(!poi&&(root.selectionProof!==null||root.expiresAt!==null)) return invalidMapPlace();
  return {schemaVersion:MAP_PLACE_SEARCH_SCHEMA_VERSION,searchId,status:root.status as "FOUND"|"NO_RESULTS",results,
    selectionProof:poi?mapProof(root.selectionProof):null,expiresAt:poi?mapTimestamp(root.expiresAt):null};
}
export function decodeMapPlaceSearchResponse(bytes:Uint8Array):MapPlaceSearchResponse {
  return parseMapPlaceSearchResponse(mapBytes(bytes,MAP_PLACE_SEARCH_RESPONSE_MAX_BYTES));
}
export const MAP_PLACE_SEARCH_PROBLEMS={
  MAP_SEARCH_REQUEST_INVALID:[400,false],MAP_SEARCH_REQUEST_TOO_LARGE:[413,false],MAP_SEARCH_UNSUPPORTED_MEDIA_TYPE:[415,false],
  MAP_SEARCH_UNAVAILABLE:[503,true],MAP_SEARCH_INTERNAL_ERROR:[500,false],MAP_SEARCH_TIMED_OUT:[504,true],MAP_SEARCH_PROVIDER_FAILED:[502,true],
  MAP_SEARCH_RATE_LIMITED:[429,true],MAP_SEARCH_RESULT_TOO_LARGE:[502,false],
} as const;
export type MapPlaceSearchProblemCode=keyof typeof MAP_PLACE_SEARCH_PROBLEMS;
export function parseMapPlaceSearchProblem(value:unknown){return mapProblem(value,"search",MAP_PLACE_SEARCH_PROBLEMS);}
export function decodeMapPlaceSearchProblem(bytes:Uint8Array){return parseMapPlaceSearchProblem(mapBytes(bytes,4096));}

export * from "./neutral";
