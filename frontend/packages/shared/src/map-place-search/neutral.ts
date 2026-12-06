import {parseCanonicalSaveProof} from "../saved-place-card/parse";
import { mapExact,mapUuid,mapProof,mapTimestamp,mapCap,mapText,invalidMapPlace } from "./wire";
import { parseNeutralCandidate,parsePublicNeutralCandidate,type PublicNeutralCandidate,parseNeutralCoordinate,parseNeutralMapAction,validateNeutralCoordinateAction,type NeutralCandidate,type NeutralCoordinate,type NeutralMapAction } from "../place-resolution/neutral";
export interface NeutralAddressFocus {readonly kind:"ADDRESS";readonly resultId:string;readonly displayName:string;readonly address:string;readonly coordinate:NeutralCoordinate;readonly mapAction:NeutralMapAction;readonly dataEpoch:string;}
export function parseNeutralAddressFocus(value:unknown):NeutralAddressFocus {
 const r=mapExact(value,["kind","resultId","displayName","address","coordinate","mapAction","dataEpoch"]);if(r.kind!=="ADDRESS")return invalidMapPlace();
 const coordinate=parseNeutralCoordinate(r.coordinate);const mapAction=parseNeutralMapAction(r.mapAction);
 if(coordinate===null||coordinate.kind!=="ADDRESS_GEOCODE"||mapAction.mode!=="COORDINATE"||mapAction.provenance!=="ADDRESS_GEOCODE")return invalidMapPlace();
 validateNeutralCoordinateAction(mapAction,coordinate);
 return {kind:"ADDRESS",resultId:mapText(r.resultId,1024),displayName:mapText(r.displayName,1024),address:mapText(r.address,1024),coordinate,mapAction,dataEpoch:mapUuid(r.dataEpoch)};
}
export interface NeutralMapSearchResponse {readonly schemaVersion:"map-search.v3";readonly profile:"NAVER_V1";readonly dataEpoch:string;readonly searchId:string;readonly status:"FOUND"|"NO_RESULTS";readonly results:readonly (PublicNeutralCandidate|NeutralAddressFocus)[];readonly selectionProof:string|null;readonly expiresAt:string|null;}
export function parseNeutralMapSearchResponse(value:unknown):NeutralMapSearchResponse {
 const r=mapExact(value,["schemaVersion","profile","dataEpoch","searchId","status","results","selectionProof","expiresAt"]);mapCap(value,131072);
 if(r.schemaVersion!=="map-search.v3"||r.profile!=="NAVER_V1"||!Array.isArray(r.results)||r.results.length>5)return invalidMapPlace();
 const dataEpoch=mapUuid(r.dataEpoch);const results=r.results.map(v=>(v as {kind?:unknown}|null)?.kind==="ADDRESS"?parseNeutralAddressFocus(v):parsePublicNeutralCandidate(v));
 if(results.some(c=>c.dataEpoch!==dataEpoch||("sourceEntryId" in c&&(c.sourceEntryId!==null||c.regionMatch==="CONFLICTED")))||new Set(results.map(c=>"candidateId" in c?c.candidateId:c.resultId)).size!==results.length)return invalidMapPlace();
 if(r.status!=="FOUND"&&r.status!=="NO_RESULTS")return invalidMapPlace();
 const addresses=results.filter(c=>"kind" in c);const placeCount=results.length-addresses.length;
 if(addresses.length>1||(addresses.length>0&&placeCount>0))return invalidMapPlace();
 if(r.status==="NO_RESULTS"?results.length!==0||r.selectionProof!==null||r.expiresAt!==null:results.length===0||(placeCount>0?r.selectionProof===null||r.expiresAt===null:r.selectionProof!==null||r.expiresAt!==null))return invalidMapPlace();
 return {schemaVersion:"map-search.v3",profile:"NAVER_V1",dataEpoch,searchId:mapUuid(r.searchId),status:r.status,results,selectionProof:r.selectionProof===null?null:parseCanonicalSaveProof(mapProof(r.selectionProof)),expiresAt:r.expiresAt===null?null:mapTimestamp(r.expiresAt)};
}

export interface LegacyNeutralMapSearchResponse {readonly schemaVersion:"map-search.v2";readonly profile:"NAVER_V1";readonly dataEpoch:string;readonly searchId:string;readonly status:"FOUND"|"NO_RESULTS";readonly results:readonly (NeutralCandidate|NeutralAddressFocus)[];readonly selectionProof:string|null;readonly expiresAt:string|null;}
export function parseLegacyNeutralMapSearchResponse(value:unknown):LegacyNeutralMapSearchResponse {
 const r=mapExact(value,["schemaVersion","profile","dataEpoch","searchId","status","results","selectionProof","expiresAt"]);mapCap(value,131072);
 if(r.schemaVersion!=="map-search.v2"||r.profile!=="NAVER_V1"||!Array.isArray(r.results)||r.results.length>5)return invalidMapPlace();
 const dataEpoch=mapUuid(r.dataEpoch);const results=r.results.map(v=>(v as {kind?:unknown}|null)?.kind==="ADDRESS"?parseNeutralAddressFocus(v):parseNeutralCandidate(v));
 if(results.some(c=>c.dataEpoch!==dataEpoch||("sourceEntryId" in c&&(c.sourceEntryId!==null||c.regionMatch==="CONFLICTED")))||new Set(results.map(c=>"candidateId" in c?c.candidateId:c.resultId)).size!==results.length)return invalidMapPlace();
 if(r.status!=="FOUND"&&r.status!=="NO_RESULTS")return invalidMapPlace();
 const addresses=results.filter(c=>"kind" in c);const placeCount=results.length-addresses.length;
 if(addresses.length>1||(addresses.length>0&&placeCount>0))return invalidMapPlace();
 if(r.status==="NO_RESULTS"?results.length!==0||r.selectionProof!==null||r.expiresAt!==null:results.length===0||(placeCount>0?r.selectionProof===null||r.expiresAt===null:r.selectionProof!==null||r.expiresAt!==null))return invalidMapPlace();
 return {schemaVersion:"map-search.v2",profile:"NAVER_V1",dataEpoch,searchId:mapUuid(r.searchId),status:r.status,results,selectionProof:r.selectionProof===null?null:parseCanonicalSaveProof(mapProof(r.selectionProof)),expiresAt:r.expiresAt===null?null:mapTimestamp(r.expiresAt)};
}
