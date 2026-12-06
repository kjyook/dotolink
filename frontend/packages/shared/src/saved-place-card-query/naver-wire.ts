import {decodeSavedPlaceContractJson} from '../saved-place-visit/contract';
import {isWellFormedUnicode, utf8ByteLength} from '../extraction/code-points';
import {utf8} from '../place-images/validation';
export {utf8 as encodeNaverDirectJsonText};
export class NaverDirectContractViolation extends Error {
  constructor() {super('Invalid Naver direct enrichment contract');this.name='NaverDirectContractViolation';}
}
export const naverInvalid=():never=>{throw new NaverDirectContractViolation();};
export function naverExact(value:unknown,keys:readonly string[]):Record<string,unknown>{
  if(value===null||typeof value!=='object'||Array.isArray(value))return naverInvalid();
  const row=value as Record<string,unknown>;
  if(Object.keys(row).length!==keys.length||keys.some(k=>!Object.hasOwn(row,k)))return naverInvalid();
  return row;
}
export function naverList(value:unknown,min:number,max:number):unknown[]{return Array.isArray(value)&&value.length>=min&&value.length<=max?value:naverInvalid();}
export function naverEnum<const T extends readonly string[]>(value:unknown,options:T):T[number]{return typeof value==='string'&&options.includes(value)?value as T[number]:naverInvalid();}
export function naverUuid(value:unknown):string{return typeof value==='string'&&/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/u.test(value)?value:naverInvalid();}
export function naverSecond(value:unknown):string{
  if(typeof value!=='string'||!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/u.test(value))return naverInvalid();
  const ms=Date.parse(value);return Number.isFinite(ms)&&ms>=0&&new Date(ms).toISOString()===value.replace('Z','.000Z')?value:naverInvalid();
}
export function naverText(value:unknown,cap:number):string{
  return typeof value==='string'&&value.trim().length>0&&isWellFormedUnicode(value)&&value.normalize('NFC')===value
    && !value.includes('\0')&&!/(?:https?:\/\/|data:image\/|<script|<html)/iu.test(value)&&utf8ByteLength(value)<=cap?value:naverInvalid();
}
function scalarTree(value:unknown,depth=0):void{
  if(depth>32)return naverInvalid();
  if(typeof value==='number'&&!Number.isFinite(value)||typeof value==='string'&&!isWellFormedUnicode(value))return naverInvalid();
  if(value!==null&&typeof value==='object')for(const [key,entry] of Object.entries(value)){
    if(!isWellFormedUnicode(key))return naverInvalid();scalarTree(entry,depth+1);
  }
}
/** Does not reconstruct JSON before enforcing received byte bounds or the nested value's span. */
export function decodeNaverDirectJson(input:Uint8Array|string,cap:number):{value:unknown;bytes:Uint8Array}{
  const bytes=typeof input==='string'?utf8(input):input;
  if(!(bytes instanceof Uint8Array))return naverInvalid();
  const value=decodeSavedPlaceContractJson(bytes,cap);scalarTree(value);return {value,bytes};
}
const ws=(b:number|undefined)=>b===32||b===9||b===10||b===13;
/** Input must already have passed the strict full JSON decoder. Indices are UTF-8 byte indices. */
export function naverRootValueBytes(bytes:Uint8Array,key:string):number{
  let at=0;const space=()=>{while(ws(bytes[at]))at++;};
  const stringEnd=()=>{at++;while(at<bytes.length){if(bytes[at]===92){at+=2;continue;}if(bytes[at++]===34)return;}return naverInvalid();};
  const valueEnd=()=>{
    if(bytes[at]===34){stringEnd();return;}
    if(bytes[at]===123||bytes[at]===91){let depth=0;do{const b=bytes[at];if(b===34){stringEnd();continue;}if(b===123||b===91)depth++;if(b===125||b===93)depth--;at++;}while(depth>0&&at<bytes.length);return;}
    while(at<bytes.length&&!ws(bytes[at])&&bytes[at]!==44&&bytes[at]!==125)at++;
  };
  space();if(bytes[at++]!==123)return naverInvalid();space();
  while(at<bytes.length&&bytes[at]!==125){
    const start=at;if(bytes[at]!==34)return naverInvalid();stringEnd();
    const member=decodeSavedPlaceContractJson(bytes.subarray(start,at),bytes.length);
    space();if(bytes[at++]!==58)return naverInvalid();space();const valueStart=at;valueEnd();
    if(member===key)return at-valueStart;
    space();if(bytes[at]===44){at++;space();}else break;
  }
  return naverInvalid();
}
/** Pure streaming accumulator: the app supplies chunks and owns cancellation/IO. A header never disables the cap. */
export class NaverDirectBodyBuffer {
  private readonly chunks:Uint8Array[]=[];private size=0;private failed=false;
  constructor(private readonly cap:number,contentLength?:string|null){
    if(!Number.isSafeInteger(cap)||cap<1)return naverInvalid();
    if(contentLength!=null&&(!/^(?:0|[1-9][0-9]*)$/u.test(contentLength)||!Number.isSafeInteger(Number(contentLength))||Number(contentLength)>cap))return naverInvalid();
  }
  append(chunk:Uint8Array):void{
    if(this.failed||!(chunk instanceof Uint8Array)||this.size+chunk.length>this.cap){this.failed=true;this.chunks.length=0;return naverInvalid();}
    this.chunks.push(chunk.slice());this.size+=chunk.length;
  }
  finish():Uint8Array{
    if(this.failed)return naverInvalid();const bytes=new Uint8Array(this.size);let offset=0;
    for(const chunk of this.chunks){bytes.set(chunk,offset);offset+=chunk.length;}return bytes;
  }
}
