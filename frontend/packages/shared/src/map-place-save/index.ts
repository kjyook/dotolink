import { frameSavedPlaceVisitDigestSlots } from "../saved-place-visit/digest";
import { parseSavedPlaceVisitIdempotencyKey } from "../saved-place-visit/contract";
import { invalidMapPlace, mapBytes, mapCap, mapExact, mapProblem, mapProof, mapText, mapUuid } from "../map-place-search/wire";

export const MAP_PLACE_SAVE_SCHEMA_VERSION="pinpop-map-place-save.v1" as const;
export const MAP_PLACE_SAVE_REQUEST_MAX_BYTES=36_864;
export type MapPlaceSaveRequest=Readonly<{selectionProof:string;resultId:string}>;
export type MapPlaceSaveResponse=Readonly<{schemaVersion:typeof MAP_PLACE_SAVE_SCHEMA_VERSION;cardId:string;outcome:"CREATED"|"SOURCE_ATTACHED"|"ALREADY_SAVED"}>;
export const parseMapPlaceSaveIdempotencyKey=parseSavedPlaceVisitIdempotencyKey;
export function parseMapPlaceSaveRequest(value:unknown):MapPlaceSaveRequest {
  const row=mapExact(value,["selectionProof","resultId"]); mapCap(value,MAP_PLACE_SAVE_REQUEST_MAX_BYTES);
  const resultId=mapText(row.resultId,128);
  if(!/^map:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}:place:[1-9][0-9]{0,31}$/u.test(resultId)) return invalidMapPlace();
  return {selectionProof:mapProof(row.selectionProof),resultId};
}
export function decodeMapPlaceSaveRequest(bytes:Uint8Array){return parseMapPlaceSaveRequest(mapBytes(bytes,MAP_PLACE_SAVE_REQUEST_MAX_BYTES));}
export function parseMapPlaceSaveResponse(value:unknown):MapPlaceSaveResponse {
  const row=mapExact(value,["schemaVersion","cardId","outcome"]); mapCap(value,4096);
  if(row.schemaVersion!==MAP_PLACE_SAVE_SCHEMA_VERSION||!["CREATED","SOURCE_ATTACHED","ALREADY_SAVED"].includes(row.outcome as string)) return invalidMapPlace();
  return {schemaVersion:MAP_PLACE_SAVE_SCHEMA_VERSION,cardId:mapUuid(row.cardId),outcome:row.outcome as MapPlaceSaveResponse["outcome"]};
}
export function decodeMapPlaceSaveResponse(bytes:Uint8Array){return parseMapPlaceSaveResponse(mapBytes(bytes,4096));}
export const MAP_PLACE_SAVE_PROBLEMS={
  MAP_SAVE_REQUEST_INVALID:[400,false],MAP_SAVE_REQUEST_TOO_LARGE:[413,false],MAP_SAVE_UNSUPPORTED_MEDIA_TYPE:[415,false],
  MAP_SAVE_UNAVAILABLE:[503,true],MAP_SAVE_INTERNAL_ERROR:[500,false],MAP_SAVE_PROOF_INVALID:[422,false],MAP_SAVE_PROOF_EXPIRED:[409,false],MAP_SAVE_IDEMPOTENCY_CONFLICT:[409,false],
} as const;
export type MapPlaceSaveProblemCode=keyof typeof MAP_PLACE_SAVE_PROBLEMS;
export function parseMapPlaceSaveProblem(value:unknown){return mapProblem(value,"save",MAP_PLACE_SAVE_PROBLEMS);}
export function decodeMapPlaceSaveProblem(bytes:Uint8Array){return parseMapPlaceSaveProblem(mapBytes(bytes,4096));}
/** Proof digest is SHA-256 of the proof's exact UTF-8 bytes, computed by the consuming adapter. */
export function mapPlaceSaveDigestFrame(ownerId:string,request:MapPlaceSaveRequest,proofDigestHex:string):Uint8Array {
  mapUuid(ownerId); parseMapPlaceSaveRequest(request);
  if(!/^[0-9a-f]{64}$/u.test(proofDigestHex)) return invalidMapPlace();
  return frameSavedPlaceVisitDigestSlots(["pinpop.saved-place-map-save.v1",ownerId,request.resultId,proofDigestHex]);
}

export * from "./neutral";
