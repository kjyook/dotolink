import {SOCIAL_SOURCE_CONTRACT} from "../extraction-job/social-capability";
import {parseCanonicalYoutubeVideoUrl} from "../extraction/youtube-url";
import {TIKTOK_SOURCE_CONTRACT,TIKTOK_SOURCE_CONTRACT_HEADER} from "../extraction-job/tiktok-capability";
import {mapExact,mapUuid,mapText,mapTimestamp,mapNumber,mapCap,invalidMapPlace} from "../map-place-search/wire";
import {parseNeutralMapSearchResponse} from "../map-place-search/neutral";
import {parseNeutralMapProofComposition,parseNeutralSourceProofComposition,parseTikTokSourceProofComposition,parseSocialSourceProofComposition} from "../map-place-save";
import {parseCanonicalSaveProof,parseNeutralSaveBatchRequest,parseNeutralSourceComparison,parseNeutralSourceComparisonRequest,parseTikTokSaveBatchRequest,parseTikTokSourceComparison,parseTikTokSourceComparisonRequest,parseSocialSaveBatchRequest,parseSocialSourceComparison,parseSocialSourceComparisonRequest,parseSavedPlaceCardBatchResponse,type NeutralSaveBatchRequest,type NeutralIdentityConfirmation} from "../saved-place-card";
import {NEUTRAL_PLACE_ROUTES,NEUTRAL_PLACE_HEADER,NEUTRAL_PLACE_CONTRACT,parseNeutralPlaceIdentity,neutralUuidV4,parseNeutralIdentityChoice,type NeutralCandidate} from "../place-resolution/neutral";

export interface NeutralComposedProof {readonly saveProof:string;readonly selectedCandidateIds:readonly string[];readonly expiresAt:string;}
export function parseNeutralComposedProof(value:unknown,expectedIds:readonly string[]):NeutralComposedProof {
  const r=mapExact(value,["saveProof","selectedCandidateIds","expiresAt"]);mapCap(value,163840);
  if(expectedIds.length<1||expectedIds.length>10||new Set(expectedIds).size!==expectedIds.length||!Array.isArray(r.selectedCandidateIds)||r.selectedCandidateIds.length!==expectedIds.length||r.selectedCandidateIds.some((id,index)=>id!==expectedIds[index]))return invalidMapPlace();
  return {saveProof:parseCanonicalSaveProof(r.saveProof),selectedCandidateIds:Object.freeze([...expectedIds]),expiresAt:mapTimestamp(r.expiresAt)};
}
export interface NeutralMapSaveRequest {readonly saveProof:string;readonly selectedCandidateIds:readonly [string];readonly identityChoices:readonly NeutralIdentityConfirmation[];}
export function parseNeutralMapSaveRequest(value:unknown):NeutralMapSaveRequest {
  const r=mapExact(value,["saveProof","selectedCandidateIds","identityChoices"]);mapCap(value,196608);
  if(!Array.isArray(r.selectedCandidateIds)||r.selectedCandidateIds.length!==1||!Array.isArray(r.identityChoices)||r.identityChoices.length>1)return invalidMapPlace();
  const id=mapText(r.selectedCandidateIds[0],1024);const identityChoices=r.identityChoices.map(v=>{const c=mapExact(v,["candidateId","identityChoice"]);if(c.candidateId!==id)return invalidMapPlace();return {candidateId:id,identityChoice:parseNeutralIdentityChoice(c.identityChoice)};});
  return {saveProof:parseCanonicalSaveProof(r.saveProof),selectedCandidateIds:[id],identityChoices};
}
export function buildNeutralMapSaveRequest(composition:unknown,issued:unknown):NeutralMapSaveRequest {
  const input=parseNeutralMapProofComposition(composition);const proof=parseNeutralComposedProof(issued,input.selections.map(s=>s.candidateId));
  return parseNeutralMapSaveRequest({saveProof:proof.saveProof,selectedCandidateIds:proof.selectedCandidateIds,identityChoices:input.selections.flatMap(s=>s.identityChoice===undefined?[]:[{candidateId:s.candidateId,identityChoice:s.identityChoice}])});
}
function revision(value:unknown):number {const n=mapNumber(value,1,Number.MAX_SAFE_INTEGER);return Number.isSafeInteger(n)?n:invalidMapPlace();}
function outcome(value:unknown):"CREATED"|"SOURCE_ATTACHED"|"ALREADY_SAVED" {return value==="CREATED"||value==="SOURCE_ATTACHED"||value==="ALREADY_SAVED"?value:invalidMapPlace();}
export function parseNeutralMapSaveResponse(value:unknown,expectedEpoch:string){
  const r=mapExact(value,["schemaVersion","dataEpoch","cardId","outcome","revision","placeId","identityScheme"]);mapCap(value,4096);
  if(r.schemaVersion!=="map-save.v3"||mapUuid(r.dataEpoch)!==mapUuid(expectedEpoch))return invalidMapPlace();
  const identity=parseNeutralPlaceIdentity(r.placeId,r.identityScheme);if(identity.identityScheme!=="NAVER_LOCAL_PUBLIC_V1")return invalidMapPlace();
  return {...identity,schemaVersion:"map-save.v3" as const,dataEpoch:expectedEpoch,cardId:mapUuid(r.cardId),outcome:outcome(r.outcome),revision:revision(r.revision)};
}
export function parseNeutralBatchSaveResponse(value:unknown,request:NeutralSaveBatchRequest,expectedEpoch:string|null){
  return readBatchSaveResponse(value,parseNeutralSaveBatchRequest(request),expectedEpoch);
}
export function parseTikTokBatchSaveResponse(value: unknown, request: NeutralSaveBatchRequest, expectedEpoch: string | null) {
  return readBatchSaveResponse(value,parseTikTokSaveBatchRequest(request),expectedEpoch);
}
export function parseSocialBatchSaveResponse(value: unknown, request: NeutralSaveBatchRequest, expectedEpoch: string | null) {
  const input = parseSocialSaveBatchRequest(request);
  if (parseCanonicalYoutubeVideoUrl(input.url) === null) return readBatchSaveResponse(value,input,expectedEpoch);
  const row = mapExact(value,["schemaVersion","dataEpoch","items"]);
  if (row.schemaVersion !== "saved-place-card-batch.youtube.v1") return invalidMapPlace();
  const parsed = readBatchSaveResponse({...row,schemaVersion:"saved-place-card-batch.v4"},input,expectedEpoch);
  return {...parsed,schemaVersion:"saved-place-card-batch.youtube.v1" as const};
}
function readBatchSaveResponse(value:unknown,input:NeutralSaveBatchRequest,expectedEpoch:string|null){
  if(input.selections.every(s=>s.origin==="USER_CONFIRMED")){const old=parseSavedPlaceCardBatchResponse(value);if(old.items.length!==input.selections.length)return invalidMapPlace();return old;}
  const r=mapExact(value,["schemaVersion","dataEpoch","items"]);mapCap(value,262144);
  if(r.schemaVersion!=="saved-place-card-batch.v4"||mapUuid(r.dataEpoch)!==mapUuid(expectedEpoch)||!Array.isArray(r.items)||r.items.length!==input.selections.length)return invalidMapPlace();
  // Repeated cardId is valid: distinct source entries can select the same owner place.
  const items=r.items.map((v,index)=>{const i=mapExact(v,["selectionIndex","cardId","outcome","revision","placeId","identityScheme"]);if(i.selectionIndex!==index)return invalidMapPlace();const identity=input.selections[index]!.origin==="USER_CONFIRMED"?(i.placeId===null&&i.identityScheme===null?{placeId:null,identityScheme:null}:invalidMapPlace()):parseNeutralPlaceIdentity(i.placeId,i.identityScheme);if(identity.identityScheme!==null&&identity.identityScheme!=="NAVER_LOCAL_PUBLIC_V1")return invalidMapPlace();return {...identity,selectionIndex:index,cardId:mapUuid(i.cardId),outcome:outcome(i.outcome),revision:revision(i.revision)};});
  return {schemaVersion:"saved-place-card-batch.v4" as const,dataEpoch:expectedEpoch,items};
}
export function parseNeutralSourceComparisonForEpoch(value:unknown,request:unknown,expectedEpoch:string){
  const parsed=parseNeutralSourceComparison(value,parseNeutralSourceComparisonRequest(request));if(parsed.dataEpoch!==mapUuid(expectedEpoch))return invalidMapPlace();return parsed;
}
export function parseTikTokSourceComparisonForEpoch(value:unknown,request:unknown,expectedEpoch:string){
  const parsed=parseTikTokSourceComparison(value,parseTikTokSourceComparisonRequest(request));
  if(parsed.dataEpoch!==mapUuid(expectedEpoch))return invalidMapPlace();
  return parsed;
}
export function parseSocialSourceComparisonForEpoch(value:unknown,request:unknown,expectedEpoch:string){
  const parsed=parseSocialSourceComparison(value,parseSocialSourceComparisonRequest(request));
  if(parsed.dataEpoch!==mapUuid(expectedEpoch))return invalidMapPlace();
  return parsed;
}
type SaveSourceContract = typeof TIKTOK_SOURCE_CONTRACT | typeof SOCIAL_SOURCE_CONTRACT;
export interface NeutralFrozenSaveAttempt<Source extends SaveSourceContract = typeof TIKTOK_SOURCE_CONTRACT> {readonly profile:"NAVER_V1";readonly placeContract:"neutral-v1"|"neutral-v2"|null;readonly sourceContract?:Source;readonly dataEpoch:string|null;readonly principalEpoch:number;readonly path:string;readonly body:string;readonly idempotencyKey:string;readonly headers:Readonly<Record<string,string>>;}
/** Only transport state owns the token-bearing body. Explicit retries reuse these exact bytes and key. */
export function freezeNeutralBatchSaveAttempt(request:unknown,dataEpoch:string|null,principalEpoch:number):NeutralFrozenSaveAttempt {
  return freezeBatchSaveRequest<typeof TIKTOK_SOURCE_CONTRACT>(parseNeutralSaveBatchRequest(request),dataEpoch,principalEpoch,null);
}
export function freezeTikTokBatchSaveAttempt(request: unknown, dataEpoch: string, principalEpoch: number): NeutralFrozenSaveAttempt {
  return freezeBatchSaveRequest(parseTikTokSaveBatchRequest(request),dataEpoch,principalEpoch,TIKTOK_SOURCE_CONTRACT);
}
export function freezeSocialBatchSaveAttempt(request: unknown, dataEpoch: string, principalEpoch: number): NeutralFrozenSaveAttempt<typeof SOCIAL_SOURCE_CONTRACT> {
  return freezeBatchSaveRequest(parseSocialSaveBatchRequest(request),dataEpoch,principalEpoch,SOCIAL_SOURCE_CONTRACT);
}
function freezeBatchSaveRequest<Source extends SaveSourceContract>(parsed: NeutralSaveBatchRequest, dataEpoch: string | null,
    principalEpoch: number, selector: Source | null): NeutralFrozenSaveAttempt<Source> {
  if(!Number.isSafeInteger(principalEpoch)||principalEpoch<0)return invalidMapPlace();
  const onlyPrivate = parsed.selections.every(s=>s.origin==="USER_CONFIRMED");
  const sourceHeaders: Record<string,string> = selector !== null && !onlyPrivate ? {[TIKTOK_SOURCE_CONTRACT_HEADER]:selector} : {};
  return Object.freeze({profile:"NAVER_V1",placeContract:onlyPrivate?null:NEUTRAL_PLACE_CONTRACT,
    ...(selector!==null&&!onlyPrivate?{sourceContract:selector}:{}),dataEpoch:onlyPrivate?null:mapUuid(dataEpoch),
    principalEpoch,path:NEUTRAL_PLACE_ROUTES.batchSave,body:JSON.stringify(parsed),idempotencyKey:parsed.idempotencyKey,
    headers:Object.freeze({"Content-Type":"application/json",...(onlyPrivate?{}:NEUTRAL_PLACE_HEADER),...sourceHeaders})});
}
export function freezeNeutralMapSaveAttempt(request:unknown,idempotencyKey:string,dataEpoch:string,principalEpoch:number):NeutralFrozenSaveAttempt {
  if(!Number.isSafeInteger(principalEpoch)||principalEpoch<0)return invalidMapPlace();const parsed=parseNeutralMapSaveRequest(request);const key=neutralUuidV4(idempotencyKey);
  return Object.freeze({profile:"NAVER_V1",placeContract:NEUTRAL_PLACE_CONTRACT,dataEpoch:mapUuid(dataEpoch),principalEpoch,path:NEUTRAL_PLACE_ROUTES.mapSave,body:JSON.stringify(parsed),idempotencyKey:key,headers:Object.freeze({"Content-Type":"application/json","Idempotency-Key":key,...NEUTRAL_PLACE_HEADER})});
}
export function neutralSaveCompletionIsCurrent(attempt:NeutralFrozenSaveAttempt<SaveSourceContract>,principalEpoch:number,dataEpoch:string|null,placeContract:"neutral-v1"|"neutral-v2"=NEUTRAL_PLACE_CONTRACT):boolean {return (attempt.placeContract===null||attempt.placeContract===placeContract)&&attempt.principalEpoch===principalEpoch&&(attempt.dataEpoch===null||attempt.dataEpoch===dataEpoch);}
export function parseNeutralManualSearchResponse(value:unknown){
  const r=mapExact(value,["schemaVersion","profile","dataEpoch","searchId","status","candidates","searchProof","expiresAt"]);mapCap(value,65536);
  if(r.schemaVersion!=="manual-place-search.v2")return invalidMapPlace();
  const parsed=parseNeutralMapSearchResponse({schemaVersion:"map-search.v3",profile:r.profile,dataEpoch:r.dataEpoch,searchId:r.searchId,status:r.status,results:r.candidates,selectionProof:r.searchProof,expiresAt:r.expiresAt});
  if(parsed.results.some(c=>!("candidateId" in c)))return invalidMapPlace();return {schemaVersion:"manual-place-search.v2" as const,profile:parsed.profile,dataEpoch:parsed.dataEpoch,searchId:parsed.searchId,status:parsed.status,candidates:parsed.results as readonly NeutralCandidate[],searchProof:parsed.selectionProof,expiresAt:parsed.expiresAt};
}
export function buildNeutralSourceComparisonRequest(composition:unknown,issued:unknown){
  const input=parseNeutralSourceProofComposition(composition);const proof=parseNeutralComposedProof(issued,input.selections.map(s=>s.candidateId));
  return parseNeutralSourceComparisonRequest({url:input.url,saveProof:proof.saveProof,selectedCandidateIds:proof.selectedCandidateIds,identityChoices:input.selections.flatMap(s=>s.identityChoice===undefined?[]:[{candidateId:s.candidateId,identityChoice:s.identityChoice}])});
}

export function buildTikTokSourceComparisonRequest(composition:unknown,issued:unknown){
  const input=parseTikTokSourceProofComposition(composition);
  const proof=parseNeutralComposedProof(issued,input.selections.map(s=>s.candidateId));
  return parseTikTokSourceComparisonRequest({url:input.url,saveProof:proof.saveProof,selectedCandidateIds:proof.selectedCandidateIds,
    identityChoices:input.selections.flatMap(s=>s.identityChoice===undefined?[]:[{candidateId:s.candidateId,identityChoice:s.identityChoice}])});
}

export function buildSocialSourceComparisonRequest(composition:unknown,issued:unknown){
  const input=parseSocialSourceProofComposition(composition);
  const proof=parseNeutralComposedProof(issued,input.selections.map(s=>s.candidateId));
  return parseSocialSourceComparisonRequest({url:input.url,saveProof:proof.saveProof,selectedCandidateIds:proof.selectedCandidateIds,
    identityChoices:input.selections.flatMap(s=>s.identityChoice===undefined?[]:[{candidateId:s.candidateId,identityChoice:s.identityChoice}])});
}

const NEUTRAL_SAVE_FAILURES={PLACE_CONTRACT_REQUIRED:[409,false],REQUEST_INVALID:[400,false],IDEMPOTENCY_CONFLICT:[409,false],IDENTITY_SELECTION_CHANGED:[409,false],IDENTITY_CONFLICT:[409,false],SAVED_PLACE_CARD_SOURCE_INFORMATION_STALE:[409,false],PLACE_DATA_EPOCH_EXPIRED:[410,false],PLACE_CAPABILITY_UNAVAILABLE:[503,false],PROOF_INVALID:[422,false],PROOF_EXPIRED:[409,false],CATEGORY_POLICY_CHANGED:[409,false],PAYLOAD_TOO_LARGE:[413,false],REQUEST_TOO_LARGE:[413,false],UNSUPPORTED_MEDIA_TYPE:[415,false],RESULT_TOO_LARGE:[502,false],UNAVAILABLE:[503,true]} as const;
export function parseNeutralSaveProblem(value:unknown,responseStatus:number){
 const r=mapExact(value,["type","title","status","code","retryable"]);mapCap(value,4096);
 if(typeof r.code!=="string"||!Object.hasOwn(NEUTRAL_SAVE_FAILURES,r.code))return invalidMapPlace();const code=r.code as keyof typeof NEUTRAL_SAVE_FAILURES;const rule=NEUTRAL_SAVE_FAILURES[code];
 if(r.type!=="https://pinpop.example/problems/saved-place-card"||r.title!==(code==="SAVED_PLACE_CARD_SOURCE_INFORMATION_STALE"?"Saved place information changed":"Saved place card request failed")||r.status!==responseStatus||r.status!==rule[0]||r.retryable!==rule[1])return invalidMapPlace();
 return {type:r.type as string,title:r.title as string,status:rule[0],code,retryable:rule[1]};
}

export function parseLegacyNeutralMapSaveResponse(value:unknown,expectedEpoch:string){
  const r=mapExact(value,["schemaVersion","dataEpoch","cardId","outcome","revision"]);mapCap(value,4096);
  if(r.schemaVersion!=="map-save.v2"||mapUuid(r.dataEpoch)!==mapUuid(expectedEpoch))return invalidMapPlace();
  return {schemaVersion:"map-save.v2" as const,dataEpoch:expectedEpoch,cardId:mapUuid(r.cardId),outcome:outcome(r.outcome),revision:revision(r.revision)};
}
export function parseLegacyNeutralBatchSaveResponse(value:unknown,request:NeutralSaveBatchRequest,expectedEpoch:string|null){
  const input=parseNeutralSaveBatchRequest(request);
  if(input.selections.every(s=>s.origin==="USER_CONFIRMED")){const old=parseSavedPlaceCardBatchResponse(value);if(old.items.length!==input.selections.length)return invalidMapPlace();return old;}
  const r=mapExact(value,["schemaVersion","dataEpoch","items"]);mapCap(value,262144);
  if(r.schemaVersion!=="saved-place-card-batch.v3"||mapUuid(r.dataEpoch)!==mapUuid(expectedEpoch)||!Array.isArray(r.items)||r.items.length!==input.selections.length)return invalidMapPlace();
  // Repeated cardId is valid: distinct source entries can select the same owner place.
  const items=r.items.map((v,index)=>{const i=mapExact(v,["selectionIndex","cardId","outcome","revision"]);if(i.selectionIndex!==index)return invalidMapPlace();return {selectionIndex:index,cardId:mapUuid(i.cardId),outcome:outcome(i.outcome),revision:revision(i.revision)};});
  return {schemaVersion:"saved-place-card-batch.v3" as const,dataEpoch:expectedEpoch,items};
}
