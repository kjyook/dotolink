import {decodeAuthJson,parseAuthProblem,type AuthProblem} from '@pinpop/shared/auth';
import {COMMUNICATION_REQUEST_MAX_BYTES,COMMUNICATION_RESPONSE_MAX_BYTES,communicationUtf8,decodeCommunicationJson,parseSupportIdempotencyKey,uuid} from '@pinpop/shared/support';
import {requireNativeAuthMediaType} from './auth-api';
import {requireNormalizedOrigin} from './auth-url';
import {nativeRequestIdentity,type NativePrivateRequestDependencies} from './saved-place-library-ux-request/native-request-identity';

export type NativeCommunicationRequest =
  | Readonly<{kind:'announcements'|'tickets';cursor?:string|null}>
  | Readonly<{kind:'announcement'|'ticket';id:string}>
  | Readonly<{kind:'create-ticket';body:string;key:string}>;
export type NativeCommunicationResponse =
  | Readonly<{kind:'response';status:number;body:unknown;retryAfterSeconds:number|null}>
  | Readonly<{kind:'transport';outcomeUnknown:boolean}>
  | Readonly<{kind:'auth-required'}>;
type AuthResponse=Readonly<{kind:'auth';problem:AuthProblem;retryNotBeforeEpochMs:number|null}>;
export type NativeCommunicationWireResponse=NativeCommunicationResponse|AuthResponse;
const DEADLINE=8000;

function target(request:NativeCommunicationRequest):{path:string;method:'GET'|'POST';public:boolean;body?:string;key?:string} {
  const keys=Object.keys(request).sort().join(',');
  if(request.kind==='announcements'||request.kind==='tickets') {
    if(keys!=='kind'&&keys!=='cursor,kind')throw new Error('Invalid communication request');
    const cursor=request.cursor;
    if(cursor!==undefined&&cursor!==null&&(typeof cursor!=='string'||cursor.length>2048||!/^[A-Za-z0-9_-]+$/.test(cursor)))throw new Error('Invalid communication request');
    return {path:(request.kind==='announcements'?'/api/v1/announcements':'/api/v1/support/tickets')+'?pageSize=20'+(cursor?'&cursor='+encodeURIComponent(cursor):''),method:'GET',public:request.kind==='announcements'};
  }
  if(request.kind==='announcement'||request.kind==='ticket') {
    if(keys!=='id,kind')throw new Error('Invalid communication request');
    return {path:(request.kind==='announcement'?'/api/v1/announcements/':'/api/v1/support/tickets/')+uuid(request.id),method:'GET',public:request.kind==='announcement'};
  }
  if(request.kind==='create-ticket') {
    if(keys!=='body,key,kind'||typeof request.body!=='string'||communicationUtf8(request.body).length>COMMUNICATION_REQUEST_MAX_BYTES)throw new Error('Invalid communication request');
    parseSupportIdempotencyKey(request.key);
    return {path:'/api/v1/support/tickets',method:'POST',public:false,body:request.body,key:request.key};
  }
  throw new Error('Invalid communication request');
}
async function bounded(response:Response,cap:number):Promise<Uint8Array> {
  const length=response.headers.get('Content-Length');
  if(length!==null&&(!/^(0|[1-9][0-9]*)$/.test(length)||Number(length)>cap))throw new Error('Invalid communication response');
  if(!response.body||typeof response.body.getReader!=='function') {
    const bytes=new Uint8Array(await response.arrayBuffer());
    if(bytes.length>cap||length!==null&&Number(length)!==bytes.length)throw new Error('Invalid communication response');
    return bytes;
  }
  const reader=response.body.getReader(),parts:Uint8Array[]=[];let size=0;
  for(;;) {const part=await reader.read();if(part.done)break;size+=part.value.length;if(size>cap){await reader.cancel().catch(()=>undefined);throw new Error('Invalid communication response');}parts.push(part.value);}
  if(length!==null&&Number(length)!==size)throw new Error('Invalid communication response');
  const bytes=new Uint8Array(size);let offset=0;for(const part of parts){bytes.set(part,offset);offset+=part.length;}return bytes;
}
/** Auth alone constructs Bearer headers. Public requests explicitly omit all credentials. */
export class NativeSupportRequester {
  private readonly origin:string;
  constructor(private readonly dependencies:NativePrivateRequestDependencies) {this.origin=requireNormalizedOrigin(dependencies.apiOrigin,'api');}
  request(token:string|null,request:NativeCommunicationRequest,external:AbortSignal):Promise<NativeCommunicationWireResponse> {
    let route:ReturnType<typeof target>;
    try {route=target(request);}catch{return Promise.resolve({kind:'transport',outcomeUnknown:false});}
    if(external.aborted)return Promise.resolve({kind:'transport',outcomeUnknown:false});
    if(!route.public&&token===null)return Promise.resolve({kind:'auth-required'});
    const abort=new AbortController();let dispatched=false;
    const unknown=():NativeCommunicationResponse=>({kind:'transport',outcomeUnknown:route.method==='POST'&&dispatched});
    let interrupt!:(value:NativeCommunicationResponse)=>void;
    const stopped=new Promise<NativeCommunicationResponse>(resolve=>{interrupt=resolve;});
    const stop=()=>{abort.abort();interrupt(unknown());};external.addEventListener('abort',stop,{once:true});
    const timer=setTimeout(stop,DEADLINE);
    const perform=async():Promise<NativeCommunicationWireResponse>=>{
      try {
        const authorization:Record<string,string>=route.public?{}:{Authorization:nativeRequestIdentity(this.dependencies,token!).authorization};
        const url=this.origin+route.path;dispatched=true;
        const response=await this.dependencies.fetch(url,{method:route.method,body:route.body,signal:abort.signal,credentials:'omit',cache:'no-store',redirect:'error',headers:{Accept:'application/json, application/problem+json',...authorization,...(route.body===undefined?{}:{'Content-Type':'application/json'}),...(route.key===undefined?{}:{'Idempotency-Key':route.key})}});
        if(response.redirected||response.url!==''&&response.url!==url||!response.headers.get('Cache-Control')?.split(',').some(v=>v.trim().toLowerCase()==='no-store')||response.headers.get('Referrer-Policy')!=='no-referrer')return unknown();
        const media=response.headers.get('Content-Type')?.split(';')[0]?.trim().toLowerCase();
        if(media!=='application/json'&&media!=='application/problem+json')return unknown();
        requireNativeAuthMediaType(response.headers.get('Content-Type'),media);
        const bytes=await bounded(response,response.status>=400?8192:COMMUNICATION_RESPONSE_MAX_BYTES);
        if(media==='application/problem+json'&&response.status>=400) {
          const problem=parseAuthProblem(decodeAuthJson(bytes,'problem'),response.status);
          return {kind:'auth',problem,retryNotBeforeEpochMs:response.status===429&&response.headers.get('Retry-After')==='60'?Date.now()+60000:null};
        }
        if(media!=='application/json'||response.status>=200&&response.status<300&&response.status!==(route.method==='POST'?201:200))return unknown();
        let retryAfterSeconds:number|null=null;
        if(response.status===429) {
          const value=response.headers.get('Retry-After');
          if(value===null||!/^[1-9][0-9]*$/.test(value)||!Number.isSafeInteger(Number(value)))return unknown();
          retryAfterSeconds=Number(value);
        }
        return {kind:'response',status:response.status,body:decodeCommunicationJson(bytes,response.status>=400?4096:COMMUNICATION_RESPONSE_MAX_BYTES),retryAfterSeconds};
      }catch{return unknown();}
    };
    return Promise.race([perform(),stopped]).finally(()=>{clearTimeout(timer);external.removeEventListener('abort',stop);});
  }
}
