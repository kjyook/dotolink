import {decodeNaverDirectJson,naverExact,naverInvalid,naverUuid,NaverDirectBodyBuffer} from '../saved-place-card-query/naver-wire';
import {parsePlaceImagesResponse} from './parse';
import {PLACE_IMAGES_MAX_BYTES,type PlaceImagesItem} from './types';
export const NEUTRAL_PLACE_IMAGES_SCHEMA='pinpop-place-images.v2' as const;
export type NeutralPlaceImagesResponse=Readonly<{schemaVersion:typeof NEUTRAL_PLACE_IMAGES_SCHEMA;dataEpoch:string;items:readonly PlaceImagesItem[]}>;
export function parseNeutralPlaceImagesResponse(input:Uint8Array|string,cardIds:readonly string[],origin:string,epoch:string):NeutralPlaceImagesResponse{
  const {value}=decodeNaverDirectJson(input,PLACE_IMAGES_MAX_BYTES.response),r=naverExact(value,['schemaVersion','dataEpoch','items']);
  if(r.schemaVersion!==NEUTRAL_PLACE_IMAGES_SCHEMA||r.dataEpoch!==naverUuid(epoch))return naverInvalid();
  const old=parsePlaceImagesResponse(JSON.stringify({schemaVersion:'pinpop-place-images.v1',items:r.items}),cardIds,origin);
  if(old.items.some(item=>item.status==='SKIPPED'&&item.images.length>0))return naverInvalid();
  return {schemaVersion:NEUTRAL_PLACE_IMAGES_SCHEMA,dataEpoch:epoch,items:old.items};
}
const problems={PLACE_IMAGES_QUERY_INVALID:400,PLACE_IMAGES_REQUEST_TOO_LARGE:413,PLACE_IMAGES_UNSUPPORTED_MEDIA_TYPE:415,PLACE_IMAGES_NOT_FOUND:404,PLACE_IMAGES_UNAVAILABLE:503,
  PLACE_CONTRACT_INVALID:400,PLACE_CONTRACT_REQUIRED:409,PLACE_CONTRACT_RETIRED:410,PLACE_DATA_EPOCH_CHANGED:410,PLACE_DATA_RIGHTS_UNAVAILABLE:503} as const;
export function parseNeutralPlaceImagesProblem(input:Uint8Array|string,status:number){
  const {value}=decodeNaverDirectJson(input,8192),r=naverExact(value,['type','title','status','code','retryable']);const code=r.code;
  if(typeof code!=='string'||!Object.hasOwn(problems,code)||problems[code as keyof typeof problems]!==status||r.status!==status||r.type!=='https://pinpop.example/problems/place-images'||r.title!=='Place image query failed'||r.retryable!==(status===503))return naverInvalid();
  return {type:r.type,title:r.title,status,code:code as keyof typeof problems,retryable:status===503};
}
export function createNeutralPlaceImagesBodyBuffer(kind:'success'|'problem',contentLength?:string|null){return new NaverDirectBodyBuffer(kind==='success'?PLACE_IMAGES_MAX_BYTES.response:8192,contentLength);}
