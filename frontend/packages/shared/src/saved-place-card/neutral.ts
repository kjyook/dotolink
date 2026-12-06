import {mapExact,mapText,mapUuid,mapNumber,invalidMapPlace} from "../map-place-search/wire";
import {neutralUuidV4,parseNeutralLibraryCategory,parseNeutralMapAction,parseNeutralProviderCategory,validateNeutralCoordinateAction,validateNeutralSearchAction,NEUTRAL_CATEGORY_POLICY,type NeutralMapAction,type NeutralLibraryCategory,type NeutralIdentityScheme,parseNeutralPlaceIdentity} from "../place-resolution/neutral";
/** Shared minimal basic-card projection; family envelopes/private source metadata are composed separately. */
export interface NeutralSavedPlaceCard {
 readonly identityScheme:NeutralIdentityScheme;readonly cardId:string;readonly placeId:string;readonly dataEpoch:string;readonly origin:"NAVER";readonly identityStatus:"CONFIRMED"|"PROVISIONAL";
 readonly rewardGroupId:string|null;readonly visitAvailability:"ELIGIBLE"|"IDENTITY_NOT_CONFIRMED"|"LOCATION_UNVERIFIED";
 readonly name:string;readonly roadAddress:string|null;readonly lotAddress:string|null;readonly providerCategoryRaw:string|null;
 readonly category:Readonly<{name:string|null;groupCode:null;groupName:null}>;readonly libraryCategory:NeutralLibraryCategory;
 readonly displayCategoryLabel:string;readonly categoryPolicyVersion:typeof NEUTRAL_CATEGORY_POLICY;
 readonly location:Readonly<{longitude:string;latitude:string}>|null;readonly coordinateKind:"NAVER_POI"|"ADDRESS_GEOCODE"|null;
 readonly mapAction:NeutralMapAction;readonly revision:number;
}
export function parseNeutralSavedPlaceCard(value:unknown):NeutralSavedPlaceCard {
 const r=mapExact(value,["cardId","placeId","dataEpoch","origin","identityStatus","rewardGroupId","visitAvailability","name","roadAddress","lotAddress","providerCategoryRaw","category","libraryCategory","displayCategoryLabel","categoryPolicyVersion","location","coordinateKind","mapAction","revision","identityScheme"]);
 if(r.origin!=="NAVER"||r.categoryPolicyVersion!==NEUTRAL_CATEGORY_POLICY||!["CONFIRMED","PROVISIONAL"].includes(r.identityStatus as string)||!["ELIGIBLE","IDENTITY_NOT_CONFIRMED","LOCATION_UNVERIFIED"].includes(r.visitAvailability as string))return invalidMapPlace();
 const optional=(v:unknown,cap:number):string|null=>v===null?null:mapText(v,cap);const providerCategoryRaw=parseNeutralProviderCategory(r.providerCategoryRaw);
 const c=mapExact(r.category,["name","groupCode","groupName"]);if(c.name!==providerCategoryRaw||c.groupCode!==null||c.groupName!==null)return invalidMapPlace();
 const roadAddress=optional(r.roadAddress,1024),lotAddress=optional(r.lotAddress,1024);if(roadAddress===null&&lotAddress===null)return invalidMapPlace();
 const coordinate=(v:unknown,min:number,max:number):string=>{
  const parts=typeof v==="string"?/^(0|[1-9][0-9]{0,2})\.([0-9]{15})$/u.exec(v):null;
  if(parts===null)return invalidMapPlace();const whole=Number(parts[1]);
  // The bounded integral part is exact; never round the scale-15 fractional value through Number.
  if(whole<min||whole>max||(whole===max&&parts[2]!=="000000000000000"))return invalidMapPlace();
  return v as string;
 };
 let location:NeutralSavedPlaceCard["location"]=null;
 if(r.location===null){if(r.coordinateKind!==null)return invalidMapPlace();}else{const l=mapExact(r.location,["longitude","latitude"]);if(r.coordinateKind!=="NAVER_POI"&&r.coordinateKind!=="ADDRESS_GEOCODE")return invalidMapPlace();location={longitude:coordinate(l.longitude,124,132),latitude:coordinate(l.latitude,33,39)};}
 if(r.identityStatus==="PROVISIONAL"&&r.visitAvailability!=="IDENTITY_NOT_CONFIRMED")return invalidMapPlace();
 if(r.visitAvailability==="ELIGIBLE"&&(r.rewardGroupId===null||location===null||r.coordinateKind!=="NAVER_POI"))return invalidMapPlace();
 if(r.visitAvailability==="LOCATION_UNVERIFIED"&&(r.rewardGroupId===null||(location!==null&&r.coordinateKind!=="ADDRESS_GEOCODE")))return invalidMapPlace();
 const name=mapText(r.name,1024),mapAction=parseNeutralMapAction(r.mapAction);
 validateNeutralSearchAction(mapAction,name,roadAddress,lotAddress);
 validateNeutralCoordinateAction(mapAction,location===null?null:{lat:location.latitude,lng:location.longitude,kind:r.coordinateKind as "NAVER_POI"|"ADDRESS_GEOCODE"});
 const libraryCategory=parseNeutralLibraryCategory(r.libraryCategory);
 const fallback={CAFE:"카페",FOOD:"맛집",EXHIBITION:"전시",POPUP:"팝업",OTHER:"기타"};
 const parts=providerCategoryRaw?.split(">").map(v=>v.trim()).filter(Boolean);
 const displayCategoryLabel=mapText(r.displayCategoryLabel,1024);
 if(displayCategoryLabel!==(parts?.at(-1)??fallback[libraryCategory]))return invalidMapPlace();
 const revision=mapNumber(r.revision,1,Number.MAX_SAFE_INTEGER);if(!Number.isSafeInteger(revision))return invalidMapPlace();
 return {cardId:mapUuid(r.cardId),...parseNeutralPlaceIdentity(r.placeId,r.identityScheme),dataEpoch:mapUuid(r.dataEpoch),origin:"NAVER",identityStatus:r.identityStatus as "CONFIRMED"|"PROVISIONAL",rewardGroupId:r.rewardGroupId===null?null:mapUuid(r.rewardGroupId),visitAvailability:r.visitAvailability as NeutralSavedPlaceCard["visitAvailability"],name,roadAddress,lotAddress,providerCategoryRaw,category:{name:providerCategoryRaw,groupCode:null,groupName:null},libraryCategory,displayCategoryLabel,categoryPolicyVersion:NEUTRAL_CATEGORY_POLICY,location,coordinateKind:r.coordinateKind as NeutralSavedPlaceCard["coordinateKind"],mapAction,revision};
}

export type LegacyNeutralSavedPlaceCard=Omit<NeutralSavedPlaceCard,"identityScheme">;
export function parseLegacyNeutralSavedPlaceCard(value:unknown):LegacyNeutralSavedPlaceCard {
 const r=mapExact(value,["cardId","placeId","dataEpoch","origin","identityStatus","rewardGroupId","visitAvailability","name","roadAddress","lotAddress","providerCategoryRaw","category","libraryCategory","displayCategoryLabel","categoryPolicyVersion","location","coordinateKind","mapAction","revision"]);
 if(r.origin!=="NAVER"||r.categoryPolicyVersion!==NEUTRAL_CATEGORY_POLICY||!["CONFIRMED","PROVISIONAL"].includes(r.identityStatus as string)||!["ELIGIBLE","IDENTITY_NOT_CONFIRMED","LOCATION_UNVERIFIED"].includes(r.visitAvailability as string))return invalidMapPlace();
 const optional=(v:unknown,cap:number):string|null=>v===null?null:mapText(v,cap);const providerCategoryRaw=parseNeutralProviderCategory(r.providerCategoryRaw);
 const c=mapExact(r.category,["name","groupCode","groupName"]);if(c.name!==providerCategoryRaw||c.groupCode!==null||c.groupName!==null)return invalidMapPlace();
 const roadAddress=optional(r.roadAddress,1024),lotAddress=optional(r.lotAddress,1024);if(roadAddress===null&&lotAddress===null)return invalidMapPlace();
 const coordinate=(v:unknown,min:number,max:number):string=>{
  const parts=typeof v==="string"?/^(0|[1-9][0-9]{0,2})\.([0-9]{15})$/u.exec(v):null;
  if(parts===null)return invalidMapPlace();const whole=Number(parts[1]);
  // The bounded integral part is exact; never round the scale-15 fractional value through Number.
  if(whole<min||whole>max||(whole===max&&parts[2]!=="000000000000000"))return invalidMapPlace();
  return v as string;
 };
 let location:LegacyNeutralSavedPlaceCard["location"]=null;
 if(r.location===null){if(r.coordinateKind!==null)return invalidMapPlace();}else{const l=mapExact(r.location,["longitude","latitude"]);if(r.coordinateKind!=="NAVER_POI"&&r.coordinateKind!=="ADDRESS_GEOCODE")return invalidMapPlace();location={longitude:coordinate(l.longitude,124,132),latitude:coordinate(l.latitude,33,39)};}
 if(r.identityStatus==="PROVISIONAL"&&r.visitAvailability!=="IDENTITY_NOT_CONFIRMED")return invalidMapPlace();
 if(r.visitAvailability==="ELIGIBLE"&&(r.rewardGroupId===null||location===null||r.coordinateKind!=="NAVER_POI"))return invalidMapPlace();
 if(r.visitAvailability==="LOCATION_UNVERIFIED"&&(r.rewardGroupId===null||(location!==null&&r.coordinateKind!=="ADDRESS_GEOCODE")))return invalidMapPlace();
 const name=mapText(r.name,1024),mapAction=parseNeutralMapAction(r.mapAction);
 validateNeutralSearchAction(mapAction,name,roadAddress,lotAddress);
 validateNeutralCoordinateAction(mapAction,location===null?null:{lat:location.latitude,lng:location.longitude,kind:r.coordinateKind as "NAVER_POI"|"ADDRESS_GEOCODE"});
 const libraryCategory=parseNeutralLibraryCategory(r.libraryCategory);
 const fallback={CAFE:"카페",FOOD:"맛집",EXHIBITION:"전시",POPUP:"팝업",OTHER:"기타"};
 const parts=providerCategoryRaw?.split(">").map(v=>v.trim()).filter(Boolean);
 const displayCategoryLabel=mapText(r.displayCategoryLabel,1024);
 if(displayCategoryLabel!==(parts?.at(-1)??fallback[libraryCategory]))return invalidMapPlace();
 const revision=mapNumber(r.revision,1,Number.MAX_SAFE_INTEGER);if(!Number.isSafeInteger(revision))return invalidMapPlace();
 return {cardId:mapUuid(r.cardId),placeId:neutralUuidV4(r.placeId),dataEpoch:mapUuid(r.dataEpoch),origin:"NAVER",identityStatus:r.identityStatus as "CONFIRMED"|"PROVISIONAL",rewardGroupId:r.rewardGroupId===null?null:mapUuid(r.rewardGroupId),visitAvailability:r.visitAvailability as LegacyNeutralSavedPlaceCard["visitAvailability"],name,roadAddress,lotAddress,providerCategoryRaw,category:{name:providerCategoryRaw,groupCode:null,groupName:null},libraryCategory,displayCategoryLabel,categoryPolicyVersion:NEUTRAL_CATEGORY_POLICY,location,coordinateKind:r.coordinateKind as LegacyNeutralSavedPlaceCard["coordinateKind"],mapAction,revision};
}
