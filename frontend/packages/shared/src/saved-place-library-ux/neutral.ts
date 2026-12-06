import {buildNeutralLibraryRequest,parseNeutralLibraryPage,decodeNeutralLibraryPage,type NeutralLibraryQuery} from "../saved-place-card-library-list-client/neutral";
import type {SavedPlaceLibraryQueryCategory,SavedPlaceLibraryVenueFilter} from "./types";
/** Venue values are only available to the neutral Archive query. */
export type NeutralLibraryUxQuery=Omit<NeutralLibraryQuery,"category"|"regionCode">&Readonly<{
 category?:SavedPlaceLibraryQueryCategory|SavedPlaceLibraryVenueFilter;
}>;
export const buildNeutralLibraryUxRequest=(query:NeutralLibraryUxQuery={})=>buildNeutralLibraryRequest("LIBRARY_UX",query);
export const parseNeutralLibraryUxPage=(value:unknown,epoch?:string)=>parseNeutralLibraryPage(value,"LIBRARY_UX",epoch);
export const decodeNeutralLibraryUxPage=(bytes:Uint8Array,epoch?:string)=>decodeNeutralLibraryPage(bytes,"LIBRARY_UX",epoch);

import {parseNeutralPlaceIdentity} from "../place-resolution/neutral";
import {mapUuid,invalidMapPlace} from "../map-place-search/wire";
import {savedPlaceLibraryKeywordsPath,savedPlaceLibraryFavoritePath,savedPlaceLibraryRemovalPath,buildSavedPlaceLibraryFavoriteBody,buildSavedPlaceLibraryEtag,validateSavedPlaceLibraryIdempotencyKey} from "./contract";
const neutralHeaders={"X-PinPop-Place-Contract":"neutral-v2"} as const;
export function buildNeutralLibraryKeywordsRequest(cardId:string){return Object.freeze({method:"GET" as const,path:savedPlaceLibraryKeywordsPath(mapUuid(cardId),true,true),headers:Object.freeze({...neutralHeaders}),deadlineMs:2000});}
export function buildNeutralLibraryFavoriteStateRequest(cardId:string){return Object.freeze({method:"GET" as const,path:savedPlaceLibraryFavoritePath(mapUuid(cardId)),headers:Object.freeze({...neutralHeaders}),deadlineMs:2000});}
/** Caller keeps the returned exact body/key on retry; authentication remains owned by its existing requester. */
export function buildNeutralLibraryFavoriteRequest(cardId:string,revision:number,favorite:boolean,idempotencyKey:string){return Object.freeze({method:"PUT" as const,path:savedPlaceLibraryFavoritePath(mapUuid(cardId)),body:buildSavedPlaceLibraryFavoriteBody(favorite),headers:Object.freeze({...neutralHeaders,"Content-Type":"application/json","If-Match":buildSavedPlaceLibraryEtag(cardId,revision),"Idempotency-Key":validateSavedPlaceLibraryIdempotencyKey(idempotencyKey)}),deadlineMs:3000});}
export function buildNeutralLibraryRemovalRequest(cardId:string,revision:number,idempotencyKey:string){if(!Number.isSafeInteger(revision)||revision<1)return invalidMapPlace();return Object.freeze({method:"DELETE" as const,path:savedPlaceLibraryRemovalPath(mapUuid(cardId)),headers:Object.freeze({...neutralHeaders,"If-Match":buildSavedPlaceLibraryEtag(cardId,revision),"Idempotency-Key":validateSavedPlaceLibraryIdempotencyKey(idempotencyKey)}),deadlineMs:3000});}

import {mapExact,mapCap} from "../map-place-search/wire";
import {decodeSavedPlaceLibraryJson,parseSavedPlaceRecentVisitsResponse} from "./contract";
import {SAVED_PLACE_RECENT_VISITS_ENDPOINT} from "./types";
import {savedPlaceContractUtf8} from "../saved-place-visit/contract";
/** Retained owner count and latest rows share one epoch; a failed read must clear the caller's old projection. */
export function parseNeutralRecentVisitsResponse(bytes:Uint8Array,expectedEpoch?:string){
 if(!(bytes instanceof Uint8Array)||bytes.length>65536)return invalidMapPlace();
 const root=mapExact(decodeSavedPlaceLibraryJson(bytes),["schemaVersion","dataEpoch","totalVisitCount","visits"]);mapCap(root,65536);
 const dataEpoch=mapUuid(root.dataEpoch);if(root.schemaVersion!=="saved-place-library.neutral.v2"||expectedEpoch!==undefined&&dataEpoch!==mapUuid(expectedEpoch))return invalidMapPlace();
 if(!Array.isArray(root.visits))return invalidMapPlace();
 const identity=root.visits.map(value=>{const row=mapExact(value,["visitId","cardId","displayName","visitedAt","placeId","identityScheme"]);return row.placeId===null?(row.identityScheme===null?{placeId:null,identityScheme:null}:invalidMapPlace()):parseNeutralPlaceIdentity(row.placeId,row.identityScheme);});
 const visits=root.visits.map(value=>{const {placeId:ignored,identityScheme:ignoredScheme,...row}=value as Record<string,unknown>;return row;});
 const core=parseSavedPlaceRecentVisitsResponse(savedPlaceContractUtf8(JSON.stringify({schemaVersion:"pinpop-saved-place-recent-visits.v1",totalVisitCount:root.totalVisitCount,visits})));
 return {...core,visits:core.visits.map((row,index)=>({...row,...identity[index]!})),schemaVersion:"saved-place-library.neutral.v2" as const,dataEpoch};
}
export function buildNeutralRecentVisitsRequest(){return {path:SAVED_PLACE_RECENT_VISITS_ENDPOINT,method:"GET" as const,headers:neutralHeaders,deadlineMs:2000};}
