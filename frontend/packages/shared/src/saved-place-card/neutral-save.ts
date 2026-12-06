import {parseCanonicalYoutubeVideoUrl} from "../extraction/youtube-url";
import {parseCanonicalTikTokPostUrl} from "../extraction/tiktok-url";
import {parseCanonicalSaveProof} from "./parse";
import {mapExact,mapText,mapUuid,mapCap,invalidMapPlace} from "../map-place-search/wire";
import {parseCanonicalInstagramUrl} from "../extraction/url";
import {parseUserConfirmedPlace,type UserConfirmedPlace} from "../place-resolution/user-confirmed";
import {parseNeutralPlaceIdentity,parseNeutralIdentityChoice,neutralUuidV4,type NeutralIdentityChoice} from "../place-resolution/neutral";
import {parseSourceInformationChoice,type SourceInformationChoice,parseSourceInformationComparison,readTikTokSourceInformationComparison,readSocialSourceInformationComparison} from "./source-information";
export interface NeutralIdentityConfirmation {readonly candidateId:string;readonly identityChoice:NeutralIdentityChoice;}
export type NeutralSavedPlaceSelection=UserConfirmedPlace|Readonly<{origin:"NAVER_VERIFIED";candidateId:string;identityChoice?:NeutralIdentityChoice;sourceInformationChoice:SourceInformationChoice}>;
export interface NeutralSaveBatchRequest {readonly url:string;readonly saveProof:string|null;readonly idempotencyKey:string;readonly selections:readonly NeutralSavedPlaceSelection[];}
export function parseNeutralSaveBatchRequest(value:unknown):NeutralSaveBatchRequest {
 return readSaveBatchRequest(value,false);
}
export function parseTikTokSaveBatchRequest(value:unknown):NeutralSaveBatchRequest {
 return readSaveBatchRequest(value,true);
}
export function parseSocialSaveBatchRequest(value:unknown):NeutralSaveBatchRequest {
 return readSaveBatchRequest(value,true,true);
}
function readSaveBatchRequest(value:unknown,tiktok:boolean,youtube=false):NeutralSaveBatchRequest {
 const r=mapExact(value,["url","saveProof","idempotencyKey","selections"]);mapCap(value,262144);
 const url=mapText(r.url,2048);if(!sourceUrlAllowed(url,tiktok,youtube)||!Array.isArray(r.selections)||r.selections.length<1||r.selections.length>10)return invalidMapPlace();
 const selections=r.selections.map((v):NeutralSavedPlaceSelection=>{
  if((v as {origin?:unknown}|null)?.origin==="USER_CONFIRMED")return parseUserConfirmedPlace(v);
  const hasChoice=v!==null&&typeof v==="object"&&Object.hasOwn(v,"identityChoice");const s=mapExact(v,hasChoice?["origin","candidateId","identityChoice","sourceInformationChoice"]:["origin","candidateId","sourceInformationChoice"]);
  if(s.origin!=="NAVER_VERIFIED")return invalidMapPlace();return {origin:"NAVER_VERIFIED",candidateId:mapText(s.candidateId,1024),...(hasChoice?{identityChoice:parseNeutralIdentityChoice(s.identityChoice)}:{}),sourceInformationChoice:parseSourceInformationChoice(s.sourceInformationChoice)};
 });
 const named=selections.filter((s):s is Exclude<NeutralSavedPlaceSelection,UserConfirmedPlace>=>s.origin==="NAVER_VERIFIED");const privateIds=selections.filter((s):s is UserConfirmedPlace=>s.origin==="USER_CONFIRMED").map(s=>s.draftId);
 if((parseCanonicalTikTokPostUrl(url)!==null||parseCanonicalYoutubeVideoUrl(url)!==null)&&named.length!==selections.length)return invalidMapPlace();
 if(new Set(named.map(s=>s.candidateId)).size!==named.length||new Set(privateIds).size!==privateIds.length||(named.length===0?r.saveProof!==null:r.saveProof===null))return invalidMapPlace();
 return {url,saveProof:r.saveProof===null?null:parseCanonicalSaveProof(r.saveProof),idempotencyKey:neutralUuidV4(r.idempotencyKey),selections};
}
function sourceUrlAllowed(url:string,tiktok:boolean,youtube:boolean) {
 return parseCanonicalInstagramUrl(url)!==null||tiktok&&parseCanonicalTikTokPostUrl(url)!==null||youtube&&parseCanonicalYoutubeVideoUrl(url)!==null;
}
export function parseNeutralSourceComparisonRequest(value:unknown){
 return readSourceComparisonRequest(value,false);
}
export function parseTikTokSourceComparisonRequest(value:unknown){
 return readSourceComparisonRequest(value,true);
}
export function parseSocialSourceComparisonRequest(value:unknown){
 return readSourceComparisonRequest(value,true,true);
}
function readSourceComparisonRequest(value:unknown,tiktok:boolean,youtube=false){
 const r=mapExact(value,["url","saveProof","selectedCandidateIds","identityChoices"]);mapCap(value,196608);
 const url=mapText(r.url,2048);if(!sourceUrlAllowed(url,tiktok,youtube)||!Array.isArray(r.selectedCandidateIds)||r.selectedCandidateIds.length<1||r.selectedCandidateIds.length>10||!Array.isArray(r.identityChoices))return invalidMapPlace();
 const ids=r.selectedCandidateIds.map(v=>mapText(v,1024));if(new Set(ids).size!==ids.length)return invalidMapPlace();
 const choices=r.identityChoices.map(v=>{const c=mapExact(v,["candidateId","identityChoice"]);return {candidateId:mapText(c.candidateId,1024),identityChoice:parseNeutralIdentityChoice(c.identityChoice)};});
 const positions=choices.map(c=>ids.indexOf(c.candidateId));if(positions.some((p,i)=>p<0||(i>0&&p<=positions[i-1]!)))return invalidMapPlace();
 return {url,saveProof:parseCanonicalSaveProof(r.saveProof),selectedCandidateIds:ids,identityChoices:choices};
}
export function parseNeutralSourceComparison(value:unknown,request:ReturnType<typeof parseNeutralSourceComparisonRequest>){
 return readSourceComparison(value,request,"saved-place-source-information-comparison.v3",parseSourceInformationComparison);
}
export function parseTikTokSourceComparison(value:unknown,request:ReturnType<typeof parseTikTokSourceComparisonRequest>){
 return readSourceComparison(value,request,"saved-place-source-information-comparison.tiktok.v1",readTikTokSourceInformationComparison);
}
export function parseSocialSourceComparison(value:unknown,request:ReturnType<typeof parseSocialSourceComparisonRequest>){
 return readSourceComparison(value,request,"saved-place-source-information-comparison.social.v2",readSocialSourceInformationComparison);
}
function readSourceComparison<Version extends string>(value:unknown,request:ReturnType<typeof parseNeutralSourceComparisonRequest>,
 version:Version,parseComparison:typeof parseSourceInformationComparison){
 mapCap(value,262144);
 const r=mapExact(value,["schemaVersion","dataEpoch","items"]);if(r.schemaVersion!==version)return invalidMapPlace();
 if(!Array.isArray(r.items))return invalidMapPlace();
 const identities=r.items.map(item=>{const row=item as Record<string,unknown>;return parseNeutralPlaceIdentity(row.placeId,row.identityScheme);});
 const legacyItems=r.items.map(item=>{const row=mapExact(item,["candidateId","action","expectedCardId","expectedRevision","existingInformation","incomingInformation","placeId","identityScheme"]);const {placeId:ignored,identityScheme:ignoredScheme,...legacy}=row;return legacy;});
 const old=parseComparison({schemaVersion:"saved-place-source-information-comparison.v1",items:legacyItems},{url:request.url,saveProof:request.saveProof,selectedCandidateIds:request.selectedCandidateIds});
 for(const confirmation of request.identityChoices){
  const item=old.items.find(i=>i.candidateId===confirmation.candidateId);if(item===undefined)return invalidMapPlace();
  const choice=confirmation.identityChoice;
  if(choice.kind==="NEW"?(item.expectedCardId!==null||item.expectedRevision!==null||item.action!=="NEW"):(item.expectedCardId!==choice.cardId||item.expectedRevision!==choice.expectedRevision))return invalidMapPlace();
 }
 return {...old,items:old.items.map((item,index)=>({...item,...identities[index]!})),schemaVersion:version,dataEpoch:mapUuid(r.dataEpoch)};
}

export function parseLegacyNeutralSourceComparison(value:unknown,request:ReturnType<typeof parseNeutralSourceComparisonRequest>){
 mapCap(value,262144);
 const r=mapExact(value,["schemaVersion","dataEpoch","items"]);if(r.schemaVersion!=="saved-place-source-information-comparison.v2")return invalidMapPlace();
 const old=parseSourceInformationComparison({schemaVersion:"saved-place-source-information-comparison.v1",items:r.items},{url:request.url,saveProof:request.saveProof,selectedCandidateIds:request.selectedCandidateIds});
 for(const confirmation of request.identityChoices){
  const item=old.items.find(i=>i.candidateId===confirmation.candidateId);if(item===undefined)return invalidMapPlace();
  const choice=confirmation.identityChoice;
  if(choice.kind==="NEW"?(item.expectedCardId!==null||item.expectedRevision!==null||item.action!=="NEW"):(item.expectedCardId!==choice.cardId||item.expectedRevision!==choice.expectedRevision))return invalidMapPlace();
 }
 return {...old,schemaVersion:"saved-place-source-information-comparison.v2" as const,dataEpoch:mapUuid(r.dataEpoch)};
}
