import {parseCanonicalYoutubeVideoUrl} from "../extraction/youtube-url";
import {parseCanonicalTikTokPostUrl} from "../extraction/tiktok-url";
import {parseCanonicalSaveProof} from "../saved-place-card/parse";
import {parseCanonicalInstagramUrl} from "../extraction/url";
import {mapExact,mapProof,mapText,mapCap,invalidMapPlace} from "../map-place-search/wire";
import {parseNeutralSelectionContext,parseNeutralIdentityChoice,NEUTRAL_PROOF_LIMITS,type NeutralIdentityChoice} from "../place-resolution/neutral";
export function parseNeutralMapProofComposition(value:unknown){
 const r=mapExact(value,["selectionContext","selections","mapSearchSelectionProof"]);mapCap(value,NEUTRAL_PROOF_LIMITS.requestBytes);
 const context=parseNeutralSelectionContext(r.selectionContext);if(context.kind!=="MAP_SEARCH"||!Array.isArray(r.selections)||r.selections.length!==1)return invalidMapPlace();
 const selection=r.selections[0];if(selection===null||typeof selection!=="object"||Array.isArray(selection))return invalidMapPlace();
 const hasChoice=Object.hasOwn(selection,"identityChoice");const s=mapExact(selection,hasChoice?["candidateId","identityChoice"]:["candidateId"]);
 const identityChoice:NeutralIdentityChoice|undefined=hasChoice?parseNeutralIdentityChoice(s.identityChoice):undefined;
 return {selectionContext:context,selections:[{candidateId:mapText(s.candidateId,1024),...(identityChoice?{identityChoice}:{})}],mapSearchSelectionProof:parseCanonicalSaveProof(mapProof(r.mapSearchSelectionProof))};
}

export function parseNeutralSourceProofComposition(value:unknown){
 return readSourceProofComposition(value,false);
}
export function parseTikTokSourceProofComposition(value:unknown){
 return readSourceProofComposition(value,true);
}
export function parseSocialSourceProofComposition(value:unknown){
 return readSourceProofComposition(value,true,true);
}
function readSourceProofComposition(value:unknown,tiktok:boolean,youtube=false){
 const r=mapExact(value,["selectionContext","selections","url","baseSaveProof","manualSearchProofs"]);mapCap(value,NEUTRAL_PROOF_LIMITS.requestBytes);
 if(typeof r.url!=="string")return invalidMapPlace();
 const video=youtube?parseCanonicalYoutubeVideoUrl(r.url):null;
 if(video===null&&parseCanonicalInstagramUrl(r.url)===null&&(!tiktok||parseCanonicalTikTokPostUrl(r.url)===null))return invalidMapPlace();
 const context=parseNeutralSelectionContext(r.selectionContext);if(context.kind!=="SOURCE_RESULT"||!Array.isArray(r.selections)||r.selections.length<1||r.selections.length>10||!Array.isArray(r.manualSearchProofs)||r.manualSearchProofs.length>10)return invalidMapPlace();
 const selections=r.selections.map(v=>{
  if(v===null||typeof v!=="object"||Array.isArray(v))return invalidMapPlace();
  const keys=["candidateId","sourceEntryId","origin"];if(Object.hasOwn(v,"sourceContext"))keys.push("sourceContext");if(Object.hasOwn(v,"identityChoice"))keys.push("identityChoice");const s=mapExact(v,keys);
  if(s.origin!=="AUTO"&&s.origin!=="MANUAL")return invalidMapPlace();
  const sourceEntryId=mapText(s.sourceEntryId,1024);if(!/^pc-(?:[1-9]|10)$/u.test(sourceEntryId))return invalidMapPlace();
  let sourceContext:{jobId:string;resultRevision:number;placeContextId:string}|undefined;
  if(Object.hasOwn(s,"sourceContext")){if(s.origin!=="MANUAL")return invalidMapPlace();const c=mapExact(s.sourceContext,["jobId","resultRevision","placeContextId"]);if(c.jobId!==context.jobId||c.resultRevision!==context.resultRevision||c.placeContextId!==sourceEntryId)return invalidMapPlace();sourceContext={jobId:context.jobId,resultRevision:context.resultRevision,placeContextId:mapText(c.placeContextId,1024)};}
  return {candidateId:mapText(s.candidateId,1024),sourceEntryId,origin:s.origin,...(sourceContext?{sourceContext}:{}),...(Object.hasOwn(s,"identityChoice")?{identityChoice:parseNeutralIdentityChoice(s.identityChoice)}:{})};
 });
 const manualCount=selections.filter(s=>s.origin==="MANUAL").length;
 if(video!==null&&manualCount!==0)return invalidMapPlace();
 if(new Set(selections.map(s=>s.candidateId)).size!==selections.length||new Set(selections.map(s=>s.sourceEntryId)).size!==selections.length||r.manualSearchProofs.length>manualCount||manualCount>0&&r.manualSearchProofs.length===0||manualCount<selections.length&&r.baseSaveProof===null)return invalidMapPlace();
 return {selectionContext:context,selections,url:mapText(r.url,2048),baseSaveProof:r.baseSaveProof===null?null:parseCanonicalSaveProof(r.baseSaveProof),manualSearchProofs:r.manualSearchProofs.map(v=>parseCanonicalSaveProof(mapProof(v)))};
}
