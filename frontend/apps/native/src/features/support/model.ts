import {canonicalSupportMutationPayload,parseTicketCreate,parseTicketReceiptResponse,parseTicketListResponse,parseTicketDetailResponse,parseCommunicationProblem,assertCommunicationOrder,descendingText,type SupportCategory,type SupportDiagnostics,type TicketReceipt,type TicketSummary,type TicketDetail} from '@pinpop/shared/support';
import type {NativeCommunicationRequest,NativeCommunicationResponse} from '../auth';

export type SupportDraft=Readonly<{category:SupportCategory;title:string;body:string;diagnostics:boolean}>;
export type SupportSnapshot=Readonly<{
  open:boolean;view:'compose'|'receipt'|'list'|'detail';draft:SupportDraft;busy:boolean;loading:boolean;
  items:readonly TicketSummary[];cursor:string|null;detail:TicketDetail|null;receipt:TicketReceipt|null;
  error:string|null;field:'title'|'body'|null;uncertain:boolean;expired:boolean;confirm:'close'|'clear'|null;
}>;
export interface NativeSupportPort {
  currentOwner():number;ready():boolean;now():number;createKey():Promise<string>;diagnostics():SupportDiagnostics;
  request(request:NativeCommunicationRequest,signal:AbortSignal,owner:number):Promise<NativeCommunicationResponse>;
}
const blank=():SupportDraft=>({category:'BUG',title:'',body:'',diagnostics:false});
const initial=():SupportSnapshot=>({open:false,view:'compose',draft:blank(),busy:false,loading:false,items:[],cursor:null,detail:null,receipt:null,error:null,field:null,uncertain:false,expired:false,confirm:null});
const generic='불러오지 못했어요. 잠시 후 다시 시도해 주세요.';
export class NativeSupportController {
  private state=initial();private readonly listeners=new Set<()=>void>();private disposed=false;
  private pending:Readonly<{body:string;key:string}>|null=null;
  private mutation:Promise<void>|null=null;private mutationAbort:AbortController|null=null;
  private generation=0;private read:Readonly<{key:string;abort:AbortController;promise:Promise<void>}>|null=null;
  private retryAt=0;private selectedId:string|null=null;private presented=true;
  constructor(private readonly port:NativeSupportPort,private readonly owner:number) {}
  snapshot=()=>this.state;
  subscribe=(listener:()=>void)=>{this.listeners.add(listener);return()=>{this.listeners.delete(listener);};};
  available=()=>this.owns()&&this.port.ready();
  private owns=()=>!this.disposed&&this.port.currentOwner()===this.owner;
  private patch(value:Partial<SupportSnapshot>) {if(!this.owns())return;this.state={...this.state,...value};for(const listener of this.listeners)listener();}
  private cancelRead() {this.generation++;this.read?.abort.abort();this.read=null;}
  setPresented(value:boolean) {if(this.presented===value)return;this.presented=value;if(!value){this.cancelRead();this.patch({loading:false});}else if(this.state.open)void this.refresh();}
  setReady(ready:boolean) {if(!ready){this.cancelRead();this.patch({loading:false});}else if(this.state.open)void this.refresh();}
  open() {if(!this.owns())return;this.patch({open:true,view:this.state.receipt&&this.pending===null?'receipt':'compose',confirm:null,error:this.state.uncertain?'접수 결과를 확인하지 못했어요. 같은 내용으로 접수 확인을 다시 해 주세요.':null});}
  compose() {this.cancelRead();this.patch({view:'compose',loading:false,error:null,field:null,confirm:null});}
  list() {this.selectedId=null;this.cancelRead();this.patch({open:true,view:'list',detail:null,error:null,field:null,confirm:null});void this.loadList(null);}
  detail(id:string) {this.selectedId=id;this.cancelRead();this.patch({view:'detail',detail:null,error:null});void this.loadDetail(id);}
  requestClose() {
    if(!this.owns())return;
    if(this.state.confirm){this.patch({confirm:null});return;}
    if(this.state.view==='compose'&&(this.state.draft.title!==''||this.state.draft.body!=='')&&!this.pending){this.patch({confirm:'close'});return;}
    this.close();
  }
  back() {if(this.state.confirm){this.cancelConfirm();return;}if(this.state.view==='detail'){this.list();return;}this.requestClose();}
  close() {this.cancelRead();this.patch({open:false,loading:false,confirm:null});}
  cancelConfirm() {this.patch({confirm:null});}
  canClear=()=>!this.state.busy&&(!this.state.uncertain||this.state.expired);
  clear() {if(!this.canClear())return;this.patch({confirm:'clear'});}
  confirmClear() {if(!this.canClear()||this.state.confirm!=='clear')return;this.pending=null;this.retryAt=0;this.cancelRead();this.patch({view:'compose',draft:blank(),receipt:null,error:null,field:null,uncertain:false,expired:false,confirm:null,loading:false});}
  draft(value:Partial<SupportDraft>) {if(this.available()&&!this.pending&&!this.state.busy)this.patch({draft:{...this.state.draft,...value},receipt:null,field:null,error:null});}
  locked=()=>this.pending!==null||this.state.busy;
  refresh():Promise<void> {
    if(!this.presented||!this.state.open||!this.available())return Promise.resolve();
    if(this.state.view==='list')return this.loadList(null);
    if(this.state.view==='detail'&&this.selectedId)return this.loadDetail(this.selectedId);
    return Promise.resolve();
  }
  next() {if(this.state.view==='list'&&this.state.cursor&&!this.state.loading)void this.loadList(this.state.cursor);}
  private flight(key:string,request:NativeCommunicationRequest,apply:(response:NativeCommunicationResponse)=>void):Promise<void> {
    if(!this.presented||!this.available()||!this.state.open)return Promise.resolve();
    if(this.read?.key===key)return this.read.promise;
    this.cancelRead();const generation=this.generation;const abort=new AbortController();this.patch({loading:true,error:null});
    const promise=this.port.request(request,abort.signal,this.owner).then(response=>{
      if(!this.owns()||!this.presented||abort.signal.aborted||generation!==this.generation||!this.state.open||!this.available())return;
      try {apply(response);}catch{if(!this.state.error)this.patch({error:generic});}
    },()=>{if(this.owns()&&!abort.signal.aborted&&generation===this.generation)this.patch({error:generic});}).finally(()=>{
      if(generation===this.generation){this.read=null;this.patch({loading:false});}
    });
    this.read={key,abort,promise};return promise;
  }
  private response(response:NativeCommunicationResponse,status:number):unknown {
    if(response.kind==='auth-required')throw new Error('Authentication unavailable');
    if(response.kind!=='response')throw new Error('Communication unavailable');
    if(response.status!==status){const problem=parseCommunicationProblem(response.body,response.status);this.patch({error:problem.code==='NOT_FOUND'?'문의가 없거나 보관 기간이 지났어요.':problem.code==='FEATURE_UNAVAILABLE'?'지금은 문의 기능을 이용할 수 없어요.':generic});throw new Error('Communication unavailable');}
    return response.body;
  }
  private loadList(cursor:string|null) {return this.flight('list:'+(cursor??''),{kind:'tickets',cursor},response=>{
    const page=parseTicketListResponse(this.response(response,200));const items=cursor?[...this.state.items,...page.items]:page.items;
    assertCommunicationOrder(items,t=>t.ticketId,(a,b)=>descendingText(a.receivedAt,b.receivedAt)||descendingText(a.ticketId,b.ticketId));
    this.patch({items,cursor:page.nextCursor});
  });}
  private loadDetail(id:string) {return this.flight('detail:'+id,{kind:'ticket',id},response=>{
    const detail=parseTicketDetailResponse(this.response(response,200));if(detail.ticketId!==id)throw new Error('Invalid detail');this.patch({detail});
  });}
  submit():Promise<void> {
    if(this.mutation)return this.mutation;
    if(!this.available()||this.state.expired)return Promise.resolve();
    if(this.port.now()<this.retryAt){this.patch({error:'잠시 기다린 후 다시 시도해 주세요.'});return Promise.resolve();}
    let body:string;
    try {
      if(this.pending)body=this.pending.body;
      else {
        const validated=parseTicketCreate({schemaVersion:1,category:this.state.draft.category,title:this.state.draft.title,body:this.state.draft.body,diagnostics:null});
        body=canonicalSupportMutationPayload('CREATE_TICKET',{...validated,diagnostics:this.state.draft.diagnostics?this.port.diagnostics():null});
      }
    }
    catch(error){const field=typeof error==='object'&&error!==null&&'field'in error?(error as {field:unknown}).field:null;this.patch({error:'제목은 1~80자, 내용은 1~5,000자로 입력해 주세요.',field:field==='title'||field==='body'?field:this.state.draft.title.trim()===''?'title':'body'});return Promise.resolve();}
    const wasUncertain=this.state.uncertain;
    this.patch({busy:true,error:null,field:null});const abort=new AbortController();this.mutationAbort=abort;
    const operation=(async()=>{
      try {
        if(!this.pending){const key=await this.port.createKey();if(!this.owns()||abort.signal.aborted)return;this.pending=Object.freeze({body,key});}
        const attempt=this.pending;
        const result=await this.port.request({kind:'create-ticket',...attempt},abort.signal,this.owner);
        if(!this.owns()||abort.signal.aborted||this.pending!==attempt)return;
        if(result.kind==='response'&&result.status===201){const receipt=parseTicketReceiptResponse(result.body);this.pending=null;this.patch({receipt,view:'receipt',draft:blank(),uncertain:false,expired:false,error:null});return;}
        if(result.kind==='response') {
          const problem=parseCommunicationProblem(result.body,result.status);
          if(problem.code==='IDEMPOTENCY_EXPIRED'){this.patch({expired:true,uncertain:true,error:'접수 확인 기한이 지났어요. 내 문의에서 접수 여부를 확인해 주세요.'});return;}
          if(problem.code==='RATE_LIMITED'){this.retryAt=this.port.now()+(result.retryAfterSeconds??60)*1000;this.patch({error:'접수 횟수 제한에 도달했어요. 잠시 후 다시 시도해 주세요.',uncertain:false});return;}
          if(['INVALID_REQUEST','PAYLOAD_TOO_LARGE','UNSUPPORTED_MEDIA_TYPE','INVALID_IDEMPOTENCY_KEY'].includes(problem.code)){this.pending=null;this.patch({error:'입력 내용을 확인하고 다시 보내 주세요.',field:problem.field==='title'||problem.field==='body'?problem.field:null,uncertain:false});return;}
          if((problem.code==='FEATURE_UNAVAILABLE'||problem.code==='WRITE_DISABLED')&&!wasUncertain){this.pending=null;this.retryAt=0;this.patch({error:'지금은 새 문의를 접수할 수 없어요. 입력 내용은 유지되며 수정하거나 비울 수 있어요.',uncertain:false});return;}
          this.patch({error:'접수 결과를 확인하지 못했어요. 같은 내용으로 접수 확인을 다시 해 주세요.',uncertain:true});return;
        }
        this.patch({error:result.kind==='auth-required'?'로그인 상태를 확인한 후 다시 시도해 주세요.':'접수 결과를 확인하지 못했어요. 같은 내용으로 접수 확인을 다시 해 주세요.',uncertain:true});
      }catch{if(this.owns()&&!abort.signal.aborted)this.patch({error:'접수 결과를 확인하지 못했어요. 같은 내용으로 접수 확인을 다시 해 주세요.',uncertain:this.pending!==null});}
      finally{this.mutation=null;this.mutationAbort=null;this.patch({busy:false});}
    })();
    this.mutation=operation;return operation;
  }
  dispose() {this.disposed=true;this.cancelRead();this.mutationAbort?.abort();this.pending=null;this.retryAt=0;this.state=initial();this.listeners.clear();}
}
