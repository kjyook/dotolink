import {parseAnnouncementListResponse,parseAnnouncementDetailResponse,type AnnouncementSummary,type AnnouncementDetail} from '@pinpop/shared/announcements';
import {parseCommunicationProblem,assertCommunicationOrder,descendingText} from '@pinpop/shared/support';
import type {NativeCommunicationRequest,NativeCommunicationResponse} from '../auth';
export interface AnnouncementPort {request(request:NativeCommunicationRequest,signal:AbortSignal):Promise<NativeCommunicationResponse>}
export type AnnouncementState=Readonly<{items:readonly AnnouncementSummary[];cursor:string|null;id:string|null;detail:AnnouncementDetail|null;loading:boolean;error:string|null}>;
export class NativeAnnouncementsController {
  private state:AnnouncementState={items:[],cursor:null,id:null,detail:null,loading:false,error:null};
  private readonly listeners=new Set<()=>void>();private generation=0;private disposed=false;private active=true;
  private flight:Readonly<{key:string;abort:AbortController;promise:Promise<void>}>|null=null;
  constructor(private readonly port:AnnouncementPort) {}
  snapshot=()=>this.state;subscribe=(f:()=>void)=>{this.listeners.add(f);return()=>{this.listeners.delete(f);};};
  private patch(value:Partial<AnnouncementState>){if(this.disposed)return;this.state={...this.state,...value};for(const f of this.listeners)f();}
  setActive(value:boolean){if(this.active!==value){this.active=value;if(!value){this.cancel();this.patch({loading:false});}}if(value)void this.refresh();}
  private cancel(){this.generation++;this.flight?.abort.abort();this.flight=null;}
  private run(key:string,request:NativeCommunicationRequest,apply:(body:unknown)=>void):Promise<void>{
    if(this.disposed||!this.active)return Promise.resolve();if(this.flight?.key===key)return this.flight.promise;this.cancel();const generation=this.generation,abort=new AbortController();this.patch({loading:true,error:null});
    const promise=this.port.request(request,abort.signal).then(response=>{
      if(this.disposed||!this.active||abort.signal.aborted||generation!==this.generation)return;
      try{
        if(response.kind!=='response')throw new Error('Unavailable');
        if(response.status!==200){const problem=parseCommunicationProblem(response.body,response.status);this.patch({error:problem.code==='NOT_FOUND'?'공지사항을 찾을 수 없어요.':'공지사항을 불러오지 못했어요.'});return;}
        apply(response.body);
      }catch{this.patch({error:'공지사항을 불러오지 못했어요. 잠시 후 다시 시도해 주세요.'});}
    },()=>{if(!this.disposed&&!abort.signal.aborted&&generation===this.generation)this.patch({error:'공지사항을 불러오지 못했어요.'});}).finally(()=>{if(generation===this.generation){this.flight=null;this.patch({loading:false});}});
    this.flight={key,abort,promise};return promise;
  }
  refresh=():Promise<void>=>this.state.id?this.loadDetail(this.state.id):this.list(null);
  next=()=>{if(this.state.cursor&&!this.state.loading)void this.list(this.state.cursor);};
  private list(cursor:string|null):Promise<void>{return this.run('list:'+(cursor??''),{kind:'announcements',cursor},body=>{
    const page=parseAnnouncementListResponse(body),items=cursor?[...this.state.items,...page.items]:page.items;
    assertCommunicationOrder(items,t=>t.id,(a,b)=>Number(b.pinned)-Number(a.pinned)||descendingText(a.publishedAt,b.publishedAt)||descendingText(a.id,b.id));this.patch({items,cursor:page.nextCursor});
  });}
  open=(id:string)=>{this.cancel();this.patch({id,detail:null,error:null});void this.loadDetail(id);};
  private loadDetail(id:string):Promise<void>{return this.run('detail:'+id,{kind:'announcement',id},body=>{const detail=parseAnnouncementDetailResponse(body);if(detail.id!==id)throw new Error('Invalid detail');this.patch({detail});});}
  back=()=>{this.cancel();this.patch({id:null,detail:null,error:null});void this.list(null);};
  dispose=()=>{this.disposed=true;this.cancel();this.state={items:[],cursor:null,id:null,detail:null,loading:false,error:null};this.listeners.clear();};
}
