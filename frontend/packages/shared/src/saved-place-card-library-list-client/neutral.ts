import {isTikTokPreviewUrl} from "../extraction/tiktok-url";
import {isYoutubePreviewUrl, parseCanonicalYoutubeVideoUrl} from "../extraction/youtube-url";
import {SOCIAL_SOURCE_CONTRACT} from "../extraction-job/social-capability";
import {TIKTOK_SOURCE_CONTRACT, TIKTOK_SOURCE_CONTRACT_HEADER} from "../extraction-job/tiktok-capability";
import {mapExact,mapUuid,mapText,mapNumber,mapTimestamp,mapBytes,mapCap,invalidMapPlace} from "../map-place-search/wire";
import {parseSavedPlaceSourceSummary} from "../saved-place-card/source-information";
import {parseNeutralSavedPlaceCard,type NeutralSavedPlaceCard} from "../saved-place-card/neutral";
import {parseNeutralLibraryCategory,type NeutralLibraryCategory} from "../place-resolution/neutral";
import {isSavedPlaceLibraryVenueFilter,type SavedPlaceLibraryVenueFilter} from "../saved-place-library-ux/types";
import {normalizeSavedPlaceCardLibrarySearchV1} from "../saved-place-card-query-v2";

export type NeutralLibraryFamily="CARD_LIST_V1"|"CARD_LIST_V2"|"LIBRARY_UX";
export interface NeutralLibraryQuery {
 readonly category?:"ALL"|NeutralLibraryCategory|SavedPlaceLibraryVenueFilter;readonly q?:string;readonly execution?:"ALL"|"PENDING"|"THIS_WEEK"|"VISITED";
 readonly favoriteOnly?:boolean;readonly sort?:"RECENT"|"NAME";readonly limit?:number;readonly cursor?:string;readonly regionCode?:string;
 readonly includeUserConfirmed?:boolean;readonly includeMapSaved?:boolean;
}
const REGIONS:Readonly<Record<string,string>>={SEOUL:"서울",BUSAN:"부산",DAEGU:"대구",INCHEON:"인천",GWANGJU:"광주",DAEJEON:"대전",ULSAN:"울산",SEJONG:"세종",GYEONGGI:"경기",GANGWON:"강원",CHUNGBUK:"충북",CHUNGNAM:"충남",JEONBUK:"전북",JEONNAM:"전남",GYEONGBUK:"경북",GYEONGNAM:"경남",JEJU:"제주"};
const integer=(v:unknown,min=0):number=>{const n=mapNumber(v,min,Number.MAX_SAFE_INTEGER);return Number.isSafeInteger(n)?n:invalidMapPlace();};
const bool=(v:unknown):boolean=>typeof v==="boolean"?v:invalidMapPlace();
const optional=(v:unknown,cap:number):string|null=>v===null?null:mapText(v,cap);
function date(v:unknown):string {if(typeof v!=="string"||!/^\d{4}-\d{2}-\d{2}$/u.test(v)||!Number.isFinite(Date.parse(v))||new Date(v).toISOString().slice(0,10)!==v)return invalidMapPlace();return v;}
function timestamp(v:unknown):string {const t=mapTimestamp(v);return /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{6}Z$/u.test(t)?t:invalidMapPlace();}
function cursor(v:unknown,family:NeutralLibraryFamily):string|null {if(v===null)return null;const s=mapText(v,512);return new RegExp(`^${family==="LIBRARY_UX"?"pplq1":"ppcq2"}\\.[A-Za-z0-9_-]{1,32}\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+$`,"u").test(s)?s:invalidMapPlace();}
/** Transport descriptor: callers preserve their existing cookie/bearer handling and cancellation. */
export function buildNeutralLibraryRequest(family:NeutralLibraryFamily,input:NeutralLibraryQuery={}) {
 if(!["CARD_LIST_V1","CARD_LIST_V2","LIBRARY_UX"].includes(family)||Object.keys(input).some(k=>!["category","q","execution","favoriteOnly","sort","limit","cursor","regionCode","includeUserConfirmed","includeMapSaved"].includes(k)))return invalidMapPlace();
 const ux=family==="LIBRARY_UX",v1=family==="CARD_LIST_V1";const category=parseQueryCategory(input.category??"ALL",family);
 if(ux&&category==="OTHER"||!ux&&(input.favoriteOnly!==undefined||input.sort!==undefined)||v1&&(input.q!==undefined||input.execution!==undefined)||!v1&&input.regionCode!==undefined)return invalidMapPlace();
 if(input.regionCode!==undefined&&!Object.hasOwn(REGIONS,input.regionCode))return invalidMapPlace();
 if(input.execution!==undefined&&!["ALL","PENDING","THIS_WEEK","VISITED"].includes(input.execution)||input.sort!==undefined&&!["RECENT","NAME"].includes(input.sort))return invalidMapPlace();
 for(const flag of [input.includeUserConfirmed,input.includeMapSaved,input.favoriteOnly])if(flag!==undefined)bool(flag);
 const limit=input.limit??20;if(integer(limit,1)>50)return invalidMapPlace();const params=new Map<string,string>();
 if(category!=="ALL")params.set(ux?"category":"libraryCategory",category);
 if(input.q!==undefined){mapText(input.q,1024);const normalized=normalizeSavedPlaceCardLibrarySearchV1(input.q);if(normalized)params.set("q",normalized);}
 if(input.execution!==undefined&&input.execution!=="ALL")params.set("execution",input.execution);
 if(input.favoriteOnly)params.set("favoriteOnly","true");if(input.sort==="NAME")params.set("sort","NAME");if(input.regionCode!==undefined)params.set("regionCode",input.regionCode);
 params.set("limit",String(limit));if(input.cursor!==undefined){cursor(input.cursor,family);params.set("cursor",input.cursor);}
 if(input.includeUserConfirmed)params.set("includeUserConfirmed","true");if(input.includeMapSaved)params.set("includeMapSaved","true");
 // Query syntax uses percent-encoded spaces. '+' is deliberately rejected by the Backend decoder.
 const query=[...params].map(([key,value])=>`${key}=${encodeURIComponent(value)}`).join("&");if(query.length>2048)return invalidMapPlace();
 const path=ux?"/api/v2/saved-place-library":v1?"/api/v1/saved-place-cards":"/api/v2/saved-place-cards";
 return Object.freeze({family,method:"GET" as const,path:`${path}?${query}`,headers:Object.freeze({"X-PinPop-Place-Contract":"neutral-v2"}),deadlineMs:2000,successCapBytes:4194304});
}
function parseQueryCategory(value:unknown,family:NeutralLibraryFamily):"ALL"|NeutralLibraryCategory|SavedPlaceLibraryVenueFilter {
 if(value==="ALL")return value;
 if(family==="LIBRARY_UX"&&isSavedPlaceLibraryVenueFilter(value))return value;
 return parseNeutralLibraryCategory(value);
}
function region(v:unknown){const r=mapExact(v,["status","code","label","reason"]);if(r.status==="AVAILABLE"){if(typeof r.code!=="string"||!Object.hasOwn(REGIONS,r.code)||r.label!==REGIONS[r.code]||r.reason!==null)return invalidMapPlace();return {status:"AVAILABLE" as const,code:r.code,label:r.label as string,reason:null};}
 if(r.status!=="NOT_AVAILABLE"||r.code!==null||r.label!==null||!["ADDRESS_REGION_CONFLICT","ADDRESS_REGION_UNRECOGNIZED"].includes(r.reason as string))return invalidMapPlace();return {status:"NOT_AVAILABLE" as const,code:null,label:null,reason:r.reason as string};}
function item(value:unknown,epoch:string){
 const r=mapExact(value,["cardId","origin","displayName","region","address","category","lastSavedAt","thumbnail","libraryCategory","displayCategoryLabel","displayKeywords","executionStatus","visitCount","lastVisitedAt","nextPlannedForDate","favorite","keywordCount","hasAdditionalKeywords","revision","place"]);
 const cardId=mapUuid(r.cardId),displayName=mapText(r.displayName,1024),address=mapExact(r.address,["kind","displayLabel","road","lot"]),category=mapExact(r.category,["displayLabel","name","groupCode","groupName"]);
 if(category.groupCode!==null||category.groupName!==null||address.kind!==r.origin||!["NAVER","USER_CONFIRMED"].includes(r.origin as string))return invalidMapPlace();
 const parsedAddress={kind:r.origin as "NAVER"|"USER_CONFIRMED",displayLabel:optional(address.displayLabel,1024),road:optional(address.road,1024),lot:optional(address.lot,1024)};
 const parsedCategory={displayLabel:optional(category.displayLabel,1024),name:optional(category.name,1024),groupCode:null,groupName:null};
 const libraryCategory=parseNeutralLibraryCategory(r.libraryCategory);let place:NeutralSavedPlaceCard|null=null;
 if(r.origin==="NAVER"){place=parseNeutralSavedPlaceCard(r.place);if(place.cardId!==cardId||place.dataEpoch!==epoch||place.name!==displayName||place.roadAddress!==parsedAddress.road||place.lotAddress!==parsedAddress.lot||place.providerCategoryRaw!==parsedCategory.name||place.libraryCategory!==libraryCategory||place.displayCategoryLabel!==r.displayCategoryLabel||place.revision!==r.revision||parsedAddress.displayLabel!==(place.roadAddress??place.lotAddress))return invalidMapPlace();}
 else if(r.place!==null||parsedAddress.road!==null||parsedAddress.lot!==null||parsedAddress.displayLabel===null||libraryCategory!=="OTHER"||parsedCategory.name!==null||parsedCategory.displayLabel!==null||r.displayCategoryLabel!=="기타")return invalidMapPlace();
 let thumbnail=null as Readonly<{kind:"SOURCE_PREVIEW";url:string}>|null;if(r.thumbnail!==null){const t=mapExact(r.thumbnail,["kind","url"]);if(t.kind!=="SOURCE_PREVIEW")return invalidMapPlace();const url=mapText(t.url,4096);if(!/^https:\/\/[^\s]+$/u.test(url))return invalidMapPlace();thumbnail={kind:"SOURCE_PREVIEW",url};}
 if(!Array.isArray(r.displayKeywords)||r.displayKeywords.length>3)return invalidMapPlace();const displayKeywords=r.displayKeywords.map(v=>mapText(v,64));const keywordCount=integer(r.keywordCount);if(keywordCount>50||keywordCount<displayKeywords.length||r.hasAdditionalKeywords!==(keywordCount>displayKeywords.length))return invalidMapPlace();
 const visitCount=integer(r.visitCount),lastVisitedAt=r.lastVisitedAt===null?null:timestamp(r.lastVisitedAt),nextPlannedForDate=r.nextPlannedForDate===null?null:date(r.nextPlannedForDate);if((visitCount===0)!==(lastVisitedAt===null)||!["PENDING","THIS_WEEK","VISITED"].includes(r.executionStatus as string)||r.executionStatus==="PENDING"&&visitCount!==0||r.executionStatus==="VISITED"&&visitCount===0||r.executionStatus==="THIS_WEEK"&&nextPlannedForDate===null)return invalidMapPlace();
 return {cardId,origin:r.origin as "NAVER"|"USER_CONFIRMED",displayName,region:region(r.region),address:parsedAddress,category:parsedCategory,lastSavedAt:timestamp(r.lastSavedAt),thumbnail,libraryCategory,displayCategoryLabel:mapText(r.displayCategoryLabel,1024),displayKeywords,executionStatus:r.executionStatus as "PENDING"|"THIS_WEEK"|"VISITED",visitCount,lastVisitedAt,nextPlannedForDate,favorite:bool(r.favorite),keywordCount,hasAdditionalKeywords:bool(r.hasAdditionalKeywords),revision:integer(r.revision,1),place};
}
export function parseNeutralLibraryPage(value:unknown,family:NeutralLibraryFamily,expectedEpoch?:string) {
 return readLibraryPage(value,family,"saved-place-library.neutral.v2",item,expectedEpoch);
}

export function buildTikTokLibraryRequest(family: NeutralLibraryFamily, input: NeutralLibraryQuery = {}) {
 const request = buildNeutralLibraryRequest(family, input);
 return Object.freeze({...request, headers: Object.freeze({...request.headers,
   [TIKTOK_SOURCE_CONTRACT_HEADER]: TIKTOK_SOURCE_CONTRACT})});
}

export function parseTikTokLibraryPage(value: unknown, family: NeutralLibraryFamily, expectedEpoch?: string) {
 return readLibraryPage(value, family, "saved-place-library.tiktok.v1", tiktokItem, expectedEpoch);
}

function tiktokItem(value: unknown, epoch: string) {
 if (value === null || typeof value !== "object" || Array.isArray(value) || !Object.hasOwn(value, "primarySource")) return invalidMapPlace();
 const {primarySource, ...legacy} = value as Record<string, unknown>;
 const row = item(legacy, epoch);
 const source = parseSavedPlaceSourceSummary(primarySource);
 if (source?.platform === "TIKTOK" && row.thumbnail !== null && !isTikTokPreviewUrl(row.thumbnail.url)) return invalidMapPlace();
 return {...row, primarySource: source};
}

export function buildSocialLibraryRequest(family: NeutralLibraryFamily, input: NeutralLibraryQuery = {}) {
 const request = buildNeutralLibraryRequest(family, input);
 return Object.freeze({...request, headers: Object.freeze({...request.headers,
   [TIKTOK_SOURCE_CONTRACT_HEADER]: SOCIAL_SOURCE_CONTRACT})});
}

export function parseSocialLibraryPage(value: unknown, family: NeutralLibraryFamily, expectedEpoch?: string) {
 return readLibraryPage(value, family, "saved-place-library.social.v2", socialItem, expectedEpoch);
}

function socialItem(value: unknown, epoch: string) {
 if (value === null || typeof value !== "object" || Array.isArray(value) || !Object.hasOwn(value, "primarySource")) return invalidMapPlace();
 const {primarySource, ...legacy} = value as Record<string, unknown>;
 if (primarySource === null || typeof primarySource !== "object" || !("platform" in primarySource)
     || primarySource.platform !== "YOUTUBE") return tiktokItem(value, epoch);
 const row = item(legacy, epoch);
 const source = mapExact(primarySource, ["platform", "url"]);
 const video = typeof source.url === "string" ? parseCanonicalYoutubeVideoUrl(source.url) : null;
 if (video === null || row.thumbnail !== null && !isYoutubePreviewUrl(row.thumbnail.url, video.videoId)) return invalidMapPlace();
 return {...row, primarySource: {platform: "YOUTUBE" as const, url: video.canonicalUrl}};
}

function readLibraryPage<Version extends string, Item extends ReturnType<typeof item>>(
 value: unknown, family: NeutralLibraryFamily, version: Version,
 parseItem: (value: unknown, epoch: string) => Item, expectedEpoch?: string,
) {
 if(!["CARD_LIST_V1","CARD_LIST_V2","LIBRARY_UX"].includes(family))return invalidMapPlace();
 const r=mapExact(value,["schemaVersion","dataEpoch","query","library","counts","items","page"]);mapCap(value,4194304);if(r.schemaVersion!==version)return invalidMapPlace();const dataEpoch=mapUuid(r.dataEpoch);if(expectedEpoch!==undefined&&dataEpoch!==mapUuid(expectedEpoch))return invalidMapPlace();
 const query=mapExact(r.query,["category","execution","sort","favoriteOnly","timeZone","weekStart","weekEndExclusive","regionCode"]);const category=parseQueryCategory(query.category,family);if(family==="LIBRARY_UX"&&category==="OTHER"||!["ALL","PENDING","THIS_WEEK","VISITED"].includes(query.execution as string)||!["RECENT","NAME"].includes(query.sort as string)||family!=="LIBRARY_UX"&&(query.sort!=="RECENT"||query.favoriteOnly!==false)||query.timeZone!=="Asia/Seoul")return invalidMapPlace();
 const weekStart=date(query.weekStart),weekEndExclusive=date(query.weekEndExclusive);if(new Date(weekStart).getUTCDay()!==1||Date.parse(weekEndExclusive)-Date.parse(weekStart)!==604800000)return invalidMapPlace();
 const regionCode=query.regionCode===null?null:mapText(query.regionCode,32);if(regionCode!==null&&(family!=="CARD_LIST_V1"||!Object.hasOwn(REGIONS,regionCode)))return invalidMapPlace();
 const c=mapExact(r.counts,["total","pending","thisWeek","visited"]),counts={total:integer(c.total),pending:integer(c.pending),thisWeek:integer(c.thisWeek),visited:integer(c.visited)};if(counts.total!==counts.pending+counts.thisWeek+counts.visited)return invalidMapPlace();const library=mapExact(r.library,["activeTotal"]),activeTotal=integer(library.activeTotal);if(activeTotal<counts.total)return invalidMapPlace();
 const p=mapExact(r.page,["limit","nextCursor"]),limit=integer(p.limit,1);if(limit>50||!Array.isArray(r.items)||r.items.length>limit||r.items.length>counts.total)return invalidMapPlace();const nextCursor=cursor(p.nextCursor,family);if(nextCursor!==null&&r.items.length!==limit)return invalidMapPlace();
 const items=r.items.map(v=>parseItem(v,dataEpoch));if(new Set(items.map(v=>v.cardId)).size!==items.length)return invalidMapPlace();for(const row of items){const planned=row.nextPlannedForDate!==null&&row.nextPlannedForDate>=weekStart&&row.nextPlannedForDate<weekEndExclusive;const categoryMatches = isSavedPlaceLibraryVenueFilter(category)
   ? row.origin === "NAVER" && row.libraryCategory === "OTHER" && row.place?.providerCategoryRaw != null
   : category === "ALL" || row.libraryCategory === category;
 if(!categoryMatches||query.execution!=="ALL"&&row.executionStatus!==query.execution||query.favoriteOnly&&!row.favorite||regionCode!==null&&row.region.code!==regionCode||(row.executionStatus==="THIS_WEEK")!==planned)return invalidMapPlace();}
 return {schemaVersion:version,dataEpoch,query:{category,execution:query.execution as "ALL"|"PENDING"|"THIS_WEEK"|"VISITED",sort:query.sort as "RECENT"|"NAME",favoriteOnly:bool(query.favoriteOnly),timeZone:"Asia/Seoul" as const,weekStart,weekEndExclusive,regionCode},library:{activeTotal},counts,items,page:{limit,nextCursor}};
}
export type TikTokLibraryPage = ReturnType<typeof parseTikTokLibraryPage>;
export type SocialLibraryPage = ReturnType<typeof parseSocialLibraryPage>;

export function decodeSocialCompatibleLibraryPage(bytes: Uint8Array, family: NeutralLibraryFamily,
 responseSourceContract: string | null, expectedEpoch?: string): SocialLibraryPage | TikTokLibraryPage | NeutralLibraryPage {
 if (responseSourceContract === SOCIAL_SOURCE_CONTRACT) {
   return parseSocialLibraryPage(mapBytes(bytes, 4194304), family, expectedEpoch);
 }
 return decodeTikTokCompatibleLibraryPage(bytes, family, responseSourceContract, expectedEpoch);
}
export function decodeTikTokCompatibleLibraryPage(bytes: Uint8Array, family: NeutralLibraryFamily,
 responseSourceContract: string | null, expectedEpoch?: string): TikTokLibraryPage | NeutralLibraryPage {
 const value = mapBytes(bytes, 4194304);
 if (responseSourceContract === null) return parseNeutralLibraryPage(value, family, expectedEpoch);
 if (responseSourceContract !== TIKTOK_SOURCE_CONTRACT) return invalidMapPlace();
 return parseTikTokLibraryPage(value, family, expectedEpoch);
}

export type NeutralLibraryPage=ReturnType<typeof parseNeutralLibraryPage>;
export function decodeNeutralLibraryPage(bytes:Uint8Array,family:NeutralLibraryFamily,expectedEpoch?:string):NeutralLibraryPage {return parseNeutralLibraryPage(mapBytes(bytes,4194304),family,expectedEpoch);}
/** Prevent late responses, cross-epoch appends, duplicate cards and cursor loops from extending a traversal. */
export function appendNeutralLibraryPage<Page extends NeutralLibraryPage | TikTokLibraryPage | SocialLibraryPage>(current:Page,incoming:Page,requestedCursor:string,principalEpoch:number,currentPrincipalEpoch:number) {
 if(current.schemaVersion!==incoming.schemaVersion||principalEpoch!==currentPrincipalEpoch||current.dataEpoch!==incoming.dataEpoch||current.page.nextCursor!==requestedCursor||incoming.page.nextCursor===requestedCursor||current.page.limit!==incoming.page.limit||JSON.stringify(current.query)!==JSON.stringify(incoming.query))return invalidMapPlace();const items=[...current.items,...incoming.items];if(new Set(items.map(v=>v.cardId)).size!==items.length)return invalidMapPlace();return items;
}
