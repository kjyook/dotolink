import { mapExact, mapText, mapUuid, mapTimestamp, mapNumber, invalidMapPlace, mapCap } from "../map-place-search/wire";

export const NEUTRAL_PLACE_CONTRACT="neutral-v2" as const;
export const LEGACY_NEUTRAL_PLACE_HEADER = {"X-PinPop-Place-Contract":"neutral-v1"} as const;
export const NEUTRAL_PLACE_HEADER = { "X-PinPop-Place-Contract": NEUTRAL_PLACE_CONTRACT } as const;
export const NEUTRAL_CATEGORY_POLICY = "saved-place-library-category.v2" as const;
export const NEUTRAL_LIBRARY_CATEGORIES = ["CAFE", "FOOD", "EXHIBITION", "POPUP", "OTHER"] as const;
export type NeutralLibraryCategory = typeof NEUTRAL_LIBRARY_CATEGORIES[number];
export const NEUTRAL_MATCHES = ["MATCHED", "CONFLICTED", "UNVERIFIABLE", "NOT_CONSTRAINED"] as const;
export type NeutralMatch = typeof NEUTRAL_MATCHES[number];
export type PlaceEffectiveProfile = "LEGACY_V1" | "QUALITY_V2" | "NAVER_V1";
/** Pure configuration policy. Only callers read env; profile never changes because a producer is off. */
export {effectivePlaceProfile} from './effective-profile.cjs';

export const NEUTRAL_PLACE_ROUTES = Object.freeze({
  mapSearch: "/api/v3/map-place-searches", nameSearch: "/api/v3/place-searches", addressSearch: "/api/v3/place-address-searches",
  selectionProof: "/api/v3/place-selection-proofs", resolution: "/api/v3/place-candidate-resolutions",
  batchSave: "/api/v3/saved-place-cards/batch", mapSave: "/api/v3/saved-place-cards/from-map",
  sourceComparison: "/api/v3/saved-place-cards/source-information-comparisons", jobs: "/api/v3/extraction-jobs",
  nativeShareIngestion: "/api/v3/native-share-ingestions",
  notifications: "/api/v3/native-notifications/extractions",
  notificationSummary: "/api/v3/native-notifications/extractions/summary",
  notificationResolution: "/api/v3/native-notifications/resolutions",
  notificationRead: (jobId:string) => `/api/v3/native-notifications/extractions/${mapUuid(jobId)}/read`,
} as const);
export const NEUTRAL_PROOF_LIMITS = { requestBytes: 524288, responseBytes: 163840, deadlineMs: 3000, mapSelections: 1, sourceSelections: 10 } as const;
export type NeutralSelectionContext = Readonly<{kind:"MAP_SEARCH"; requestId:string}> | Readonly<{kind:"SOURCE_RESULT"; jobId:string; resultRevision:number}>;
export type NeutralIdentityChoice = Readonly<{kind:"NEW"}> | Readonly<{kind:"EXISTING";placeId:string;cardId:string;expectedRevision:number}>;
export interface NeutralIdentityOption {readonly placeId:string;readonly cardId:string;readonly revision:number;readonly name:string;readonly address:string;}
export interface NeutralCoordinate {readonly lat:number;readonly lng:number;readonly kind:"NAVER_POI"|"ADDRESS_GEOCODE";}
export interface NeutralCandidate {
 readonly candidateId:string;readonly sourceEntryId:string|null;readonly name:string;readonly providerCategoryRaw:string|null;
 readonly libraryCategory:NeutralLibraryCategory;readonly categoryPolicyVersion:typeof NEUTRAL_CATEGORY_POLICY;
 readonly roadAddress:string|null;readonly lotAddress:string|null;readonly regionMatch:NeutralMatch;
 readonly floorUnitMatch:Readonly<{floor:NeutralMatch;unit:NeutralMatch}>;readonly coordinate:NeutralCoordinate|null;
 readonly externalAlias:Readonly<{provider:"NAVER";externalId:string}>|null;readonly websiteUrl:string|null;readonly observedPlaceUrl:string|null;
 readonly savedCardId:string|null;readonly identitySelection:"EXACT"|"CHOOSE_EXISTING_OR_NEW"|"NEW";readonly identityOptions:readonly NeutralIdentityOption[];
 readonly mapAction:NeutralMapAction;readonly evidenceKind:"NAVER_LOCAL"|"SERP_ADDRESS_BLOCK";readonly observationDigest:string;readonly rightsProfileId:string;readonly dataEpoch:string;
}
export function naverMapActionLabel(action: Pick<NeutralMapAction, 'mode'>) {
 return ({EXACT_PLACE: '네이버 지도에서 보기', SEARCH: '네이버 지도에서 검색', COORDINATE: '네이버 지도에서 위치 보기'} as const)[action.mode];
}
export type NeutralMapAction=Readonly<{provider:"NAVER";mode:"EXACT_PLACE"|"SEARCH"|"COORDINATE";url:string;provenance:"NAVER_LOCAL"|"SERP_ADDRESS_BLOCK"|"NAME_ADDRESS"|"NAVER_POI"|"ADDRESS_GEOCODE"}>;
function enumValue<T extends string>(v:unknown, values:readonly T[]):T { return typeof v === "string" && values.includes(v as T)?v as T:invalidMapPlace(); }
function optionalText(v:unknown,cap:number):string|null{return v===null?null:mapText(v,cap);}
function revision(v:unknown):number { const n=mapNumber(v,1,Number.MAX_SAFE_INTEGER);return Number.isSafeInteger(n)?n:invalidMapPlace(); }
export function neutralUuidV4(v:unknown):string{const id=mapUuid(v);return /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/u.test(id)?id:invalidMapPlace();}
export function parseNeutralProviderCategory(v:unknown):string|null {
 if(v===null)return null;const raw=mapText(v,1024);return raw===raw.normalize("NFC")?raw:invalidMapPlace();
}
/** Bind navigation to this observation; URLs alone are never place authority. */
export function validateNeutralCoordinateAction(action:NeutralMapAction,coordinate:Readonly<{lat:number|string;lng:number|string;kind:NeutralCoordinate["kind"]}>|null):void {
 if(action.mode!=="COORDINATE")return;
 if(coordinate===null||action.provenance!==coordinate.kind)return invalidMapPlace();
 const query=/^https:\/\/map\.naver\.com\/p\?([^#\s]+)$/u.exec(action.url)?.[1];
 if(query===undefined)return invalidMapPlace();
 let center:string|undefined;
 for(const entry of query.split("&")){
  const at=entry.indexOf("="),key=queryPart(at<0?entry:entry.slice(0,at));
  if(key==="c"){if(center!==undefined||at<0)return invalidMapPlace();center=queryPart(entry.slice(at+1));}
 }
 if(center===undefined)return invalidMapPlace();const pair=center.split(",");
 if(pair.length!==2||pair.some(v=>! /^-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?$/u.test(v))||!sameCoordinateComponent(pair[0]!,coordinate.lng)||!sameCoordinateComponent(pair[1]!,coordinate.lat))return invalidMapPlace();
}
/** SEARCH is a name plus one actual full address, with only NFC/whitespace normalization. */
export function validateNeutralSearchAction(action:NeutralMapAction,name:string,roadAddress:string|null,lotAddress:string|null):void {
 if(action.mode!=="SEARCH")return;
 const segment=/^https:\/\/map\.naver\.com\/p\/search\/([^/?#\s]+)(?:\?[^#\s]*)?$/u.exec(action.url)?.[1];
 if(segment===undefined)return invalidMapPlace();
 let query:string;try{query=mapText(decodeURIComponent(segment),4096);}catch{return invalidMapPlace();}
 const normalized=(value:string)=>value.normalize("NFC").replace(/\s+/gu," ").trim();
 if(![roadAddress,lotAddress].some(address=>address!==null&&normalized(query)===normalized(name+" "+address)))return invalidMapPlace();
}
function queryPart(value:string):string {
 try{return decodeURIComponent(value.replace(/\+/gu," "));}catch{return invalidMapPlace();}
}
function sameCoordinateComponent(encoded:string,observed:number|string):boolean {
 // Numeric candidate DTOs use the same JS double as MapLibre; saved scale-15 strings stay exact.
 return typeof observed==="number"?Number(encoded)===observed:canonicalDecimal(encoded)===canonicalDecimal(observed);
}
function canonicalDecimal(value:number|string):string {
 const [whole,fraction=""]=String(value).split(".");return whole+"."+fraction.replace(/0+$/u,"");
}
function placeListingId(url:string):string {
 const id=/^https:\/\/(?:m\.place\.naver\.com\/[a-z][a-z0-9-]{0,31}\/|map\.naver\.com\/p\/entry\/place\/)([1-9][0-9]{0,31})(?:\/|\?|$)/u.exec(url)?.[1];return id??invalidMapPlace();
}
function validateCandidateMapAction(action:NeutralMapAction,coordinate:NeutralCoordinate|null,alias:NeutralCandidate["externalAlias"],observedUrl:string|null,evidence:NeutralCandidate["evidenceKind"]):void {
 validateNeutralCoordinateAction(action,coordinate);
 const observedId=observedUrl===null?null:placeListingId(observedUrl);
 if(evidence==="SERP_ADDRESS_BLOCK"&&coordinate?.kind==="NAVER_POI"&&observedId===null)return invalidMapPlace();
 if(alias!==null&&(observedId===null||alias.externalId!==observedId))return invalidMapPlace();
 if(action.mode==="EXACT_PLACE"&&(observedId===null||placeListingId(action.url)!==observedId||action.provenance!==evidence))return invalidMapPlace();
}
export function parseNeutralLibraryCategory(v:unknown):NeutralLibraryCategory{return enumValue(v,NEUTRAL_LIBRARY_CATEGORIES);}
export function parseNeutralSelectionContext(v:unknown):NeutralSelectionContext {
 const kind=(v as {kind?:unknown}|null)?.kind;
 if(kind==="MAP_SEARCH"){const r=mapExact(v,["kind","requestId"]);return {kind,requestId:mapUuid(r.requestId)};}
 const r=mapExact(v,["kind","jobId","resultRevision"]);if(r.kind!=="SOURCE_RESULT")return invalidMapPlace();
 return {kind:"SOURCE_RESULT",jobId:mapUuid(r.jobId),resultRevision:revision(r.resultRevision)};
}
export function parseNeutralIdentityChoice(v:unknown):NeutralIdentityChoice {
 if((v as {kind?:unknown}|null)?.kind==="NEW"){mapExact(v,["kind"]);return {kind:"NEW"};}
 const r=mapExact(v,["kind","placeId","cardId","expectedRevision"]);if(r.kind!=="EXISTING")return invalidMapPlace();
 return {kind:"EXISTING",placeId:neutralUuidV4(r.placeId),cardId:mapUuid(r.cardId),expectedRevision:revision(r.expectedRevision)};
}
export function parseNeutralCoordinate(v:unknown):NeutralCoordinate|null {
 if(v===null)return null;const r=mapExact(v,["lat","lng","kind"]);
 return {lat:mapNumber(r.lat,33,39),lng:mapNumber(r.lng,124,132),kind:enumValue(r.kind,["NAVER_POI","ADDRESS_GEOCODE"])};
}
export function parseNeutralMapAction(v:unknown):NeutralMapAction {
 const r=mapExact(v,["provider","mode","url","provenance"]);if(r.provider!=="NAVER")return invalidMapPlace();
 const mode=enumValue(r.mode,["EXACT_PLACE","SEARCH","COORDINATE"]);const url=mapText(r.url,4096);
 const provenance=enumValue(r.provenance,["NAVER_LOCAL","SERP_ADDRESS_BLOCK","NAME_ADDRESS","NAVER_POI","ADDRESS_GEOCODE"]);
 const valid=mode==="EXACT_PLACE"?(["NAVER_LOCAL","SERP_ADDRESS_BLOCK"].includes(provenance)&&/^https:\/\/(?:m\.place\.naver\.com\/[a-z][a-z0-9-]{0,31}\/[1-9][0-9]{0,31}(?:\/[a-z][a-z0-9-]{0,31})?|map\.naver\.com\/p\/entry\/place\/[1-9][0-9]{0,31})(?:\?[^#\s]*)?$/u.test(url)):
  mode==="SEARCH"?(provenance==="NAME_ADDRESS"&&/^https:\/\/map\.naver\.com\/p\/search\/[^#\s]+$/u.test(url)):
  (["NAVER_POI","ADDRESS_GEOCODE"].includes(provenance)&&/^https:\/\/map\.naver\.com\/p(?:\?|\/)[^#\s]+$/u.test(url));
 if(!valid)return invalidMapPlace();return {provider:"NAVER",mode,url,provenance};
}
export function parseNeutralCandidate(v:unknown):NeutralCandidate {
 const r=mapExact(v,["candidateId","sourceEntryId","name","providerCategoryRaw","libraryCategory","categoryPolicyVersion","roadAddress","lotAddress","regionMatch","floorUnitMatch","coordinate","externalAlias","websiteUrl","observedPlaceUrl","savedCardId","identitySelection","identityOptions","mapAction","evidenceKind","observationDigest","rightsProfileId","dataEpoch"]);
 if(r.categoryPolicyVersion!==NEUTRAL_CATEGORY_POLICY)return invalidMapPlace();
 const floor=mapExact(r.floorUnitMatch,["floor","unit"]);const roadAddress=optionalText(r.roadAddress,1024),lotAddress=optionalText(r.lotAddress,1024);
 if(roadAddress===null&&lotAddress===null)return invalidMapPlace();
 const selection=enumValue(r.identitySelection,["EXACT","CHOOSE_EXISTING_OR_NEW","NEW"]);
 if(!Array.isArray(r.identityOptions)||r.identityOptions.length>10||(selection==="CHOOSE_EXISTING_OR_NEW"?r.identityOptions.length===0:r.identityOptions.length!==0))return invalidMapPlace();
 const identityOptions=r.identityOptions.map(v=>{const o=mapExact(v,["placeId","cardId","revision","name","address"]);return {placeId:neutralUuidV4(o.placeId),cardId:mapUuid(o.cardId),revision:revision(o.revision),name:mapText(o.name,1024),address:mapText(o.address,2048)};});
 if(new Set(identityOptions.map(o=>o.cardId)).size!==identityOptions.length||new Set(identityOptions.map(o=>o.placeId)).size!==identityOptions.length)return invalidMapPlace();
 let externalAlias:NeutralCandidate["externalAlias"]=null;
 if(r.externalAlias!==null){const a=mapExact(r.externalAlias,["provider","externalId"]);if(a.provider!=="NAVER"||typeof a.externalId!=="string"||!/^[1-9][0-9]{0,31}$/u.test(a.externalId))return invalidMapPlace();externalAlias={provider:"NAVER",externalId:a.externalId};}
 const websiteUrl=optionalText(r.websiteUrl,4096),observedPlaceUrl=optionalText(r.observedPlaceUrl,4096);
 if(websiteUrl!==null&&!/^https:\/\/[^\s]+$/u.test(websiteUrl))return invalidMapPlace();
 if(observedPlaceUrl!==null&&!/^https:\/\/(?:m\.place\.naver\.com\/[a-z][a-z0-9-]{0,31}\/[1-9][0-9]{0,31}(?:\/[a-z][a-z0-9-]{0,31})?|map\.naver\.com\/p\/entry\/place\/[1-9][0-9]{0,31})(?:\?[^#\s]*)?$/u.test(observedPlaceUrl))return invalidMapPlace();
 if(typeof r.observationDigest!=="string"||! /^[0-9a-f]{64}$/u.test(r.observationDigest))return invalidMapPlace();
 const name=mapText(r.name,1024),coordinate=parseNeutralCoordinate(r.coordinate),mapAction=parseNeutralMapAction(r.mapAction),evidenceKind=enumValue(r.evidenceKind,["NAVER_LOCAL","SERP_ADDRESS_BLOCK"] as const);
 validateCandidateMapAction(mapAction,coordinate,externalAlias,observedPlaceUrl,evidenceKind);
 validateNeutralSearchAction(mapAction,name,roadAddress,lotAddress);
 return {candidateId:mapText(r.candidateId,1024),sourceEntryId:optionalText(r.sourceEntryId,1024),name,providerCategoryRaw:parseNeutralProviderCategory(r.providerCategoryRaw),libraryCategory:parseNeutralLibraryCategory(r.libraryCategory),categoryPolicyVersion:NEUTRAL_CATEGORY_POLICY,roadAddress,lotAddress,regionMatch:enumValue(r.regionMatch,NEUTRAL_MATCHES),floorUnitMatch:{floor:enumValue(floor.floor,NEUTRAL_MATCHES),unit:enumValue(floor.unit,NEUTRAL_MATCHES)},coordinate,externalAlias,websiteUrl,observedPlaceUrl,savedCardId:r.savedCardId===null?null:mapUuid(r.savedCardId),identitySelection:selection,identityOptions,mapAction,evidenceKind,observationDigest:r.observationDigest,rightsProfileId:mapText(r.rightsProfileId,128),dataEpoch:mapUuid(r.dataEpoch)};
}

export type NaverLookupStatus="NOT_STARTED"|"SOURCE_INCOMPLETE"|"SINGLE_CANDIDATE"|"AMBIGUOUS"|"NO_CANDIDATE"|"TIMED_OUT"|"RATE_LIMITED"|"FAILED";
export type NaverLookupReason="QUERY_TOO_LONG"|"PROVIDER_ZERO_RESULTS"|"NO_REGION_MATCH"|"ALL_DOCUMENTS_INVALID"|"PLACE_PROVIDER_TIMEOUT"|"PLACE_PROVIDER_RATE_LIMITED"|"PLACE_PROVIDER_FAILED";

/** The current public identity is separate from card/request/owner binding UUIDs. */
export type NeutralIdentityScheme="OWNER_PRIVATE_V1"|"NAVER_LOCAL_PUBLIC_V1";
export function parseNeutralPlaceIdentity(id:unknown,scheme:unknown):Readonly<{placeId:string;identityScheme:NeutralIdentityScheme}>{
 const placeId=mapUuid(id);
 if(scheme==="OWNER_PRIVATE_V1")return {placeId:neutralUuidV4(placeId),identityScheme:scheme};
 if(scheme!=="NAVER_LOCAL_PUBLIC_V1"||! /^[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/u.test(placeId))return invalidMapPlace();
 return {placeId,identityScheme:scheme};
}
export interface PublicNeutralCandidate extends NeutralCandidate {
 readonly placeId:string;readonly identityScheme:"NAVER_LOCAL_PUBLIC_V1";
 readonly identitySelection:"EXACT"|"NEW";readonly evidenceKind:"NAVER_LOCAL";
 readonly mapActionEvidenceKind:"NAVER_LOCAL"|"SERP_ADDRESS_BLOCK";
}
export function parsePublicNeutralCandidate(value:unknown):PublicNeutralCandidate {
 const r=mapExact(value,["candidateId","sourceEntryId","name","providerCategoryRaw","libraryCategory","categoryPolicyVersion","roadAddress","lotAddress","regionMatch","floorUnitMatch","coordinate","externalAlias","websiteUrl","observedPlaceUrl","savedCardId","identitySelection","identityOptions","mapAction","evidenceKind","observationDigest","rightsProfileId","dataEpoch","placeId","identityScheme","mapActionEvidenceKind"]);
 const identity=parseNeutralPlaceIdentity(r.placeId,r.identityScheme);
 if(identity.identityScheme!=="NAVER_LOCAL_PUBLIC_V1"||r.evidenceKind!=="NAVER_LOCAL"||! ["EXACT","NEW"].includes(r.identitySelection as string)||! ["NAVER_LOCAL","SERP_ADDRESS_BLOCK"].includes(r.mapActionEvidenceKind as string))return invalidMapPlace();
 const {placeId:ignored,identityScheme:ignoredScheme,mapActionEvidenceKind,...legacy}=r;
 // The old decoder stays byte-for-byte strict for v5; navigation provenance is validated independently here.
 const core=parseNeutralCandidate({...legacy,evidenceKind:mapActionEvidenceKind});
 if(core.coordinate!==null&&core.coordinate.kind!=="NAVER_POI")return invalidMapPlace();
 return {...core,placeId:identity.placeId,identityScheme:identity.identityScheme,identitySelection:r.identitySelection as PublicNeutralCandidate["identitySelection"],evidenceKind:"NAVER_LOCAL",mapActionEvidenceKind:mapActionEvidenceKind as PublicNeutralCandidate["mapActionEvidenceKind"]};
}
