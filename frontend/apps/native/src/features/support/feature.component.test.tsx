import {afterEach,beforeEach,describe,expect,it,vi} from 'vitest';
import type {ReactElement} from 'react';
import type {NativeCommunicationResponse} from '../auth';
import {NativeSupportController,type NativeSupportPort} from './model';

type Effect=()=>void|(()=>void);
type Node=ReactElement<Record<string,any>>;
const runtime=vi.hoisted(()=>({
  hooks:null as HookHost|null,
  platform:{OS:'android'},
  appState:{currentState:'active',listeners:new Set<(phase:string)=>void>()},
  backListeners:new Set<()=>boolean>(),
}));
vi.mock('react',async original=>({
  ...(await original<typeof import('react')>()),
  useState:<T,>(initial:T|(()=>T))=>runtime.hooks!.state(initial),
  useRef:<T,>(value:T)=>runtime.hooks!.ref(value),
  useMemo:<T,>(create:()=>T,deps:readonly unknown[])=>runtime.hooks!.memo(create,deps),
  useEffect:(create:Effect,deps?:readonly unknown[])=>runtime.hooks!.effect(create,deps,false),
  useLayoutEffect:(create:Effect,deps?:readonly unknown[])=>runtime.hooks!.effect(create,deps,true),
  useSyncExternalStore:(_subscribe:unknown,snapshot:()=>unknown)=>snapshot(),
}));
vi.mock('react-native',()=>({
  AccessibilityInfo:{setAccessibilityFocus:vi.fn(),announceForAccessibility:vi.fn(),announceForAccessibilityWithOptions:vi.fn()},
  AppState:{get currentState(){return runtime.appState.currentState;},addEventListener:(_event:string,listener:(phase:string)=>void)=>{
    runtime.appState.listeners.add(listener);return {remove:()=>runtime.appState.listeners.delete(listener)};
  }},
  BackHandler:{addEventListener:(_event:string,listener:()=>boolean)=>{runtime.backListeners.add(listener);return {remove:()=>runtime.backListeners.delete(listener)};}},
  findNodeHandle:()=>null,
  KeyboardAvoidingView:'keyboard',Modal:'modal',Platform:runtime.platform,
  Pressable:'pressable',ScrollView:'scroll',StyleSheet:{create:(x:unknown)=>x},TextInput:'input',View:'view',
}));
vi.mock('react-native-safe-area-context',()=>({useSafeAreaInsets:()=>({top:20,bottom:16,left:0,right:0})}));
vi.mock('../../components/ui',()=>({Button:'button',Text:'text'}));
vi.mock('../auth',()=>({useNativeAuth:vi.fn()}));
import {NativeSupportFeature} from './feature';

const same=(a:readonly unknown[]|undefined,b:readonly unknown[]|undefined)=>
  a!==undefined&&b!==undefined&&a.length===b.length&&a.every((v,i)=>Object.is(v,b[i]));

// React's render/commit boundary is explicit: abandoned render effects do not
// run, layout cleanup precedes setup, and native hosts see committed props only.
class HookHost {
  slots:unknown[]=[];cursor=0;rerender=false;
  committed=new Map<number,{create:Effect;deps:readonly unknown[]|undefined;layout:boolean;cleanup?:()=>void}>();
  pending=new Map<number,{create:Effect;deps:readonly unknown[]|undefined;layout:boolean}>();
  state<T>(initial:T|(()=>T)):[T,(next:T|((previous:T)=>T))=>void] {
    const i=this.cursor++;
    if(!(i in this.slots))this.slots[i]=typeof initial==='function'?(initial as ()=>T)():initial;
    return [this.slots[i] as T,next=>{
      const value=typeof next==='function'?(next as (previous:T)=>T)(this.slots[i] as T):next;
      if(!Object.is(value,this.slots[i])){this.slots[i]=value;this.rerender=true;}
    }];
  }
  ref<T>(value:T):{current:T} {
    const i=this.cursor++;if(!(i in this.slots))this.slots[i]={current:value};return this.slots[i] as {current:T};
  }
  memo<T>(create:()=>T,deps:readonly unknown[]):T {
    const i=this.cursor++;const previous=this.slots[i] as {value:T;deps:readonly unknown[]}|undefined;
    if(!previous||!same(previous.deps,deps))this.slots[i]={value:create(),deps};
    return (this.slots[i] as {value:T}).value;
  }
  effect(create:Effect,deps:readonly unknown[]|undefined,layout:boolean) {
    const i=this.cursor++;
    if(!same(this.committed.get(i)?.deps,deps))this.pending.set(i,{create,deps,layout});
  }
  render(run:()=>Node|null):Node|null {
    for(let attempt=0;attempt<25;attempt++) {
      this.cursor=0;this.rerender=false;this.pending.clear();runtime.hooks=this;
      const node=run();runtime.hooks=null;if(!this.rerender)return node;
    }
    throw new Error('Render-phase update did not converge');
  }
  flushEffects(layout:boolean) {
      const next=[...this.pending].filter(([,effect])=>effect.layout===layout);
      for(const [i] of next)this.committed.get(i)?.cleanup?.();
      for(const [i,effect] of next){this.committed.set(i,{...effect,cleanup:effect.create()||undefined});this.pending.delete(i);}
  }
  commit(deferPassive=false) {this.flushEffects(true);if(!deferPassive)this.flushEffects(false);}
  unmount(){for(const effect of this.committed.values())effect.cleanup?.();this.committed.clear();this.pending.clear();}
}
function nodes(value:unknown):Node[] {
  if(Array.isArray(value))return value.flatMap(nodes);
  if(value===null||typeof value!=='object'||!('props' in value))return [];
  const node=value as Node;return [node,...nodes(node.props.children)];
}
const ID='71000000-0000-4000-8000-000000000001';
const receivedAt='2026-10-24T00:00:00.000Z';
const expiresAt=new Date(Date.parse(receivedAt)+90*86400000).toISOString();
const receipt={schemaVersion:1,ticketId:ID,ticketNumber:'SUP-ABCDEFGH2345',receivedAt,expiresAt};
const detail={...receipt,category:'BUG',title:'합성 문의',body:'문의 내용',diagnostics:null,replyState:'WAITING_FOR_REPLY',reply:null};
const ok=(body:unknown,status=200):NativeCommunicationResponse=>({kind:'response',status,body,retryAfterSeconds:null});
function controllerFixture(owner=1) {
  const request=vi.fn<NativeSupportPort['request']>().mockResolvedValue(ok(receipt,201));
  const controller=new NativeSupportController({
    currentOwner:()=>owner,ready:()=>true,now:()=>Date.parse(receivedAt),
    createKey:async()=>`support-v1.${Date.parse(receivedAt)}.${ID}`,request,
    diagnostics:()=>({platform:'IOS',appVersion:'1.0.0',buildVersion:'1',osMajor:27,screen:'MY_PAGE'}),
  },owner);
  return {controller,request};
}
const frames=new Map<number,FrameRequestCallback>();let nextFrame=0;
const flushFrames=()=>{const pending=[...frames.values()];frames.clear();for(const callback of pending)callback(16);};
const flush=async()=>{for(let i=0;i<10;i++)await Promise.resolve();};
const mounted:HookHost[]=[];
function fixture(platform:'android'|'ios') {
  runtime.platform.OS=platform;
  const f=controllerFixture(),hooks=new HookHost();mounted.push(hooks);
  const props={controller:f.controller,presented:true,onOpenAuth:vi.fn(),onReturnFocus:vi.fn()};
  let tree:Node|null,pending:Node|null,lastKey='initial-hidden';
  // RN Modal's onDismiss reads the latest props of that same mounted instance.
  // Keeping these host records prevents a stale-closure mock from hiding races.
  const instances=new Map<string,Node>();
  const renderOnly=()=>{hooks.flushEffects(false);pending=hooks.render(()=>NativeSupportFeature(props));return pending;};
  const commit=(deferPassive=false)=>{tree=pending;if(tree){lastKey=String(tree.key);instances.set(lastKey,tree);}hooks.commit(deferPassive);return tree;};
  const render=()=>{renderOnly();return commit();};
  const one=(predicate:(node:Node)=>boolean)=>{const found=nodes(tree).filter(predicate);expect(found).toHaveLength(1);return found[0]!;};
  const press=(label:string)=>{one(n=>n.props.accessibilityLabel===label||n.props.label===label).props.onPress();return render();};
  const dismiss=(key=lastKey)=>{if(platform==='android')return;const modal=instances.get(key);expect(modal).toBeDefined();modal!.props.onDismiss?.();};
  const finish=()=>{if(platform==='android')flushFrames();else dismiss();};
  render();
  return {...f,props,render,renderOnly,commit,press,dismiss,finish,one,instances,flushPassive:()=>hooks.flushEffects(false),
    get tree(){return tree;},get key(){return lastKey;},get visible(){return tree?.type==='modal'?tree.props.visible:tree!==null;},
    open:()=>{props.controller.open();return render();},
    back:()=>{if(platform==='android')hardwareBack();else tree!.props.onRequestClose();return render();},
    unmount:()=>hooks.unmount(),
  };
}
function hardwareBack(){for(const listener of [...runtime.backListeners].reverse())if(listener())return true;return false;}
beforeEach(()=>{
  vi.useFakeTimers();runtime.appState.currentState='active';runtime.appState.listeners.clear();runtime.backListeners.clear();frames.clear();nextFrame=0;
  vi.stubGlobal('requestAnimationFrame',vi.fn((callback:FrameRequestCallback)=>{frames.set(++nextFrame,callback);return nextFrame;}));
  vi.stubGlobal('cancelAnimationFrame',vi.fn((id:number)=>frames.delete(id)));
});
afterEach(()=>{for(const host of mounted.splice(0))host.unmount();vi.clearAllTimers();vi.useRealTimers();vi.unstubAllGlobals();});

describe.each(['android','ios'] as const)('%s support modal return focus',platform=>{
  it('explains inquiry content delivery and manual Discord retention before submission',()=>{
    const f=fixture(platform);f.open();
    const disclosure=f.one(n=>typeof n.props.children==='string'&&n.props.children.startsWith('Discord에는')).props.children;
    expect(disclosure).toContain('문의 제목과 내용을 전달해요');
    expect(disclosure).toContain('긴 내용은 일부만 표시돼요');
    expect(disclosure).toContain('별도로 수동 관리');
    expect(disclosure).toContain('탈퇴해도 자동으로 삭제되지 않아요');
    expect(f.one(n=>typeof n.props.children==='string'&&n.props.children.includes('민감한 개인정보')).props.children).toContain('접수 후 90일');
    expect(f.request).not.toHaveBeenCalled();
  });
  it('does not return focus from an initially hidden mount, timer or unsolicited dismissal',()=>{
    const f=fixture(platform);vi.advanceTimersByTime(2000);flushFrames();f.dismiss();expect(f.props.onReturnFocus).not.toHaveBeenCalled();
  });
  it('returns once only after committed header close and the platform completion',()=>{
    const f=fixture(platform);f.open();
    if(platform==='ios')expect(f.tree!.props.animationType).toBe('slide');
    else expect(nodes(f.tree).some(n=>n.type==='modal')).toBe(false);
    f.one(n=>n.props.accessibilityLabel==='문의 닫기').props.onPress();
    expect(f.controller.snapshot().open).toBe(false);
    f.renderOnly();expect(f.visible).toBe(true);flushFrames();expect(f.props.onReturnFocus).not.toHaveBeenCalled();
    f.commit();expect(f.visible).toBe(false);expect(f.props.onReturnFocus).not.toHaveBeenCalled();
    if(platform==='ios'){vi.advanceTimersByTime(2000);flushFrames();expect(f.props.onReturnFocus).not.toHaveBeenCalled();}
    f.finish();f.finish();f.dismiss();expect(f.props.onReturnFocus).toHaveBeenCalledOnce();
  });
  it('returns after Root clears presented together with the logical close',()=>{
    const f=fixture(platform);f.open();f.controller.close();f.props.presented=false;
    f.renderOnly();expect(f.visible).toBe(true);f.commit();expect(f.visible).toBe(false);
    f.finish();expect(f.props.onReturnFocus).toHaveBeenCalledOnce();
  });
  it('closes a receipt once and keeps it when reopening a new modal instance',async()=>{
    const f=fixture(platform);f.open();f.controller.draft({title:'접수 제목',body:'접수 내용'});f.render();
    f.press('문의 보내기');await flush();f.render();expect(f.controller.snapshot().receipt).toEqual(receipt);
    const key=f.key;f.press('닫기');f.finish();expect(f.props.onReturnFocus).toHaveBeenCalledOnce();
    f.open();expect(f.key).not.toBe(key);expect(f.controller.snapshot()).toMatchObject({view:'receipt',receipt});
    f.dismiss(key);expect(f.props.onReturnFocus).toHaveBeenCalledOnce();
  });
  it('keeps dirty input through cancel, accepted close and reopen',()=>{
    const f=fixture(platform);f.open();f.one(n=>n.props.accessibilityLabel==='문의 제목').props.onChangeText('보존할 제목');f.render();
    const key=f.key;f.press('문의 닫기');expect(f.controller.snapshot().confirm).toBe('close');
    f.press('계속 작성');f.finish();expect(f.controller.snapshot().open).toBe(true);expect(f.props.onReturnFocus).not.toHaveBeenCalled();
    f.press('문의 닫기');f.press('내용 유지하고 닫기');f.finish();expect(f.props.onReturnFocus).toHaveBeenCalledOnce();
    f.open();expect(f.key).not.toBe(key);expect(f.one(n=>n.props.accessibilityLabel==='문의 제목').props.value).toBe('보존할 제목');
  });
  it('returns once for a system Back that actually closes the modal',()=>{
    const f=fixture(platform);f.open();f.back();expect(f.controller.snapshot().open).toBe(false);f.finish();f.dismiss();expect(f.props.onReturnFocus).toHaveBeenCalledOnce();
  });
  it('does not restore focus when system Back opens or cancels the dirty confirmation',()=>{
    const f=fixture(platform);f.open();f.controller.draft({body:'작성 중'});f.render();f.back();
    expect(f.controller.snapshot().confirm).toBe('close');f.back();expect(f.controller.snapshot()).toMatchObject({open:true,confirm:null});
    f.finish();expect(f.props.onReturnFocus).not.toHaveBeenCalled();
  });
  it('keeps focus inside the modal for detail-to-list Back',async()=>{
    const f=fixture(platform);f.open();f.request.mockResolvedValue(ok(detail));f.controller.detail(ID);await flush();f.render();
    expect(f.controller.snapshot().view).toBe('detail');f.request.mockResolvedValue(ok({schemaVersion:1,items:[],nextCursor:null}));
    f.back();await flush();f.render();f.finish();expect(f.controller.snapshot()).toMatchObject({open:true,view:'list'});expect(f.props.onReturnFocus).not.toHaveBeenCalled();
    f.back();f.finish();expect(f.props.onReturnFocus).toHaveBeenCalledOnce();
  });
  it('does not treat background or a covering surface as a logical close',()=>{
    const f=fixture(platform);f.open();f.controller.draft({title:'숨겨져도 유지'});f.render();
    runtime.appState.currentState='background';for(const listener of runtime.appState.listeners)listener('background');f.render();f.finish();
    runtime.appState.currentState='active';for(const listener of runtime.appState.listeners)listener('active');
    f.props.presented=false;f.render();f.finish();expect(f.controller.snapshot().open).toBe(true);expect(f.props.onReturnFocus).not.toHaveBeenCalled();
    f.props.presented=true;f.render();expect(f.controller.snapshot().draft.title).toBe('숨겨져도 유지');
    expect(f.one(n=>n.type==='view'&&n.props.accessibilityViewIsModal===true).props.importantForAccessibility).toBe('yes');
  });
  it('uses the latest return callback without losing a pending close on rerender',()=>{
    const f=fixture(platform);f.open();f.press('문의 닫기');const prior=f.props.onReturnFocus;
    f.props.onReturnFocus=vi.fn();f.render();f.finish();expect(prior).not.toHaveBeenCalled();expect(f.props.onReturnFocus).toHaveBeenCalledOnce();
  });
  it('isolates old native-instance dismissal and dequeued frame from a second close after reopen',()=>{
    const f=fixture(platform);f.open();const oldKey=f.key;f.press('문의 닫기');const oldFrame=[...frames.values()][0];
    f.open();expect(f.key).not.toBe(oldKey);expect(frames.size).toBe(0);oldFrame?.(16);f.dismiss(oldKey);expect(f.props.onReturnFocus).not.toHaveBeenCalled();
    f.press('문의 닫기');oldFrame?.(16);f.dismiss(oldKey);expect(f.props.onReturnFocus).not.toHaveBeenCalled();
    f.finish();expect(f.props.onReturnFocus).toHaveBeenCalledOnce();
  });
  it('isolates delayed dismissal from a covered instance after redisplay and close',()=>{
    const f=fixture(platform);f.open();const coveredKey=f.key;f.props.presented=false;f.render();f.dismiss(coveredKey);
    f.props.presented=true;f.render();expect(f.key).not.toBe(coveredKey);f.press('문의 닫기');
    f.dismiss(coveredKey);expect(f.props.onReturnFocus).not.toHaveBeenCalled();f.finish();expect(f.props.onReturnFocus).toHaveBeenCalledOnce();
  });
  it('invalidates feature-owned callbacks when the owner controller is replaced',()=>{
    const f=fixture(platform);f.open();const oldKey=f.key;f.press('문의 닫기');const oldFrame=[...frames.values()][0];
    f.controller.dispose();const next=controllerFixture(2);next.controller.open();f.props.controller=next.controller;f.render();
    expect(f.key).not.toBe(oldKey);expect(frames.size).toBe(0);oldFrame?.(16);f.dismiss(oldKey);expect(f.props.onReturnFocus).not.toHaveBeenCalled();
    f.press('문의 닫기');oldFrame?.(16);f.dismiss(oldKey);expect(f.props.onReturnFocus).not.toHaveBeenCalled();
    f.finish();expect(f.props.onReturnFocus).toHaveBeenCalledOnce();
  });
  it('cancels a pending feature-owned return on cover or unmount',()=>{
    const f=fixture(platform);f.open();f.press('문의 닫기');const oldKey=f.key,oldFrame=[...frames.values()][0];
    f.props.presented=false;f.render();expect(frames.size).toBe(0);oldFrame?.(16);f.dismiss(oldKey);expect(f.props.onReturnFocus).not.toHaveBeenCalled();
    f.props.presented=true;f.open();f.press('문의 닫기');const detachedFrame=[...frames.values()][0],detachedKey=f.key;
    f.unmount();expect(frames.size).toBe(0);detachedFrame?.(16);f.dismiss(detachedKey);expect(f.props.onReturnFocus).not.toHaveBeenCalled();
  });
});

// A deferred passive phase must not bypass the committed lifecycle guards.
describe('Android deferred return scheduling',()=>{
  it('waits for the passive phase before reserving the close frame',()=>{
    const f=fixture('android');f.open();f.controller.close();f.renderOnly();f.commit(true);
    flushFrames();expect(f.props.onReturnFocus).not.toHaveBeenCalled();expect(frames.size).toBe(0);
    f.flushPassive();expect(frames.size).toBe(1);f.finish();expect(f.props.onReturnFocus).toHaveBeenCalledOnce();
  });
  it.each(['reopen','cover','replace','unmount'] as const)('invalidates the deferred close before %s',action=>{
    const f=fixture('android');f.open();f.controller.close();f.renderOnly();f.commit(true);
    if(action==='reopen')f.open();
    else if(action==='cover'){f.props.presented=false;f.render();}
    else if(action==='replace'){f.controller.dispose();const next=controllerFixture(2);next.controller.open();f.props.controller=next.controller;f.render();}
    else f.unmount();
    f.flushPassive();f.finish();expect(f.props.onReturnFocus).not.toHaveBeenCalled();
  });
});


describe('Android same-window modal and Back ownership',()=>{
  it('mounts an absolute overlay only while presented and keeps modal accessibility on its panel',()=>{
    const f=fixture('android');expect(f.tree).toBeNull();expect(runtime.backListeners.size).toBe(0);
    f.open();expect(f.tree!.type).toBe('view');expect(f.tree!.props.style).toMatchObject({position:'absolute',top:0,right:0,bottom:0,left:0});
    expect(nodes(f.tree).some(n=>n.type==='modal')).toBe(false);
    expect(f.one(n=>n.props.accessibilityViewIsModal===true).props.importantForAccessibility).toBe('yes');
    expect(runtime.backListeners.size).toBe(1);
    f.props.presented=false;f.render();expect(f.tree).toBeNull();expect(runtime.backListeners.size).toBe(0);expect(hardwareBack()).toBe(false);
    expect(f.controller.snapshot().open).toBe(true);
  });
  it('ignores background Back and resumes the same open editor in the foreground',()=>{
    const f=fixture('android');f.open();
    runtime.appState.currentState='background';for(const listener of runtime.appState.listeners)listener('background');
    expect(hardwareBack()).toBe(false);expect(f.controller.snapshot().open).toBe(true);
    runtime.appState.currentState='active';for(const listener of runtime.appState.listeners)listener('active');
    expect(hardwareBack()).toBe(true);expect(f.controller.snapshot().open).toBe(false);
    expect(hardwareBack()).toBe(false);f.render();f.finish();expect(f.props.onReturnFocus).toHaveBeenCalledOnce();
  });
  it('invalidates a covered listener at commit before passive cleanup',()=>{
    const f=fixture('android');f.open();const listener=[...runtime.backListeners][0]!;
    f.props.presented=false;f.renderOnly();f.commit(true);
    expect(runtime.backListeners.size).toBe(1);expect(listener()).toBe(false);expect(f.controller.snapshot().open).toBe(true);
    f.flushPassive();expect(runtime.backListeners.size).toBe(0);expect(listener()).toBe(false);
  });
  it('rejects a previous owner listener before replacement cleanup',()=>{
    const f=fixture('android');f.open();const listener=[...runtime.backListeners][0]!;
    f.controller.dispose();const next=controllerFixture(2);next.controller.open();f.props.controller=next.controller;
    f.renderOnly();f.commit(true);expect(listener()).toBe(false);expect(next.controller.snapshot().open).toBe(true);
    f.flushPassive();expect(runtime.backListeners.size).toBe(1);expect(listener()).toBe(false);
    expect(hardwareBack()).toBe(true);expect(next.controller.snapshot().open).toBe(false);
  });
  it('rejects a closed presentation listener after reopening the same controller',()=>{
    const f=fixture('android');f.open();const listener=[...runtime.backListeners][0]!;
    f.press('문의 닫기');f.open();expect(listener()).toBe(false);expect(f.controller.snapshot().open).toBe(true);
    expect(runtime.backListeners.size).toBe(1);expect(hardwareBack()).toBe(true);
  });
  it('removes and invalidates Back listeners when unmounted',()=>{
    const f=fixture('android');f.open();const listener=[...runtime.backListeners][0]!;
    f.unmount();expect(runtime.backListeners.size).toBe(0);expect(listener()).toBe(false);expect(f.controller.snapshot().open).toBe(true);
  });
  it('leaves iOS Back delivery with the native Modal',()=>{
    const f=fixture('ios');f.open();expect(f.tree!.type).toBe('modal');expect(runtime.backListeners.size).toBe(0);
    f.back();f.finish();expect(f.props.onReturnFocus).toHaveBeenCalledOnce();
  });
});
describe('Native support content and the display language',()=>{
  it('marks the inquiry title, body and reply as content that is never translated',async()=>{
    const f=fixture('ios');f.open();
    // 다른 화면의 UI 문구와 같은 값이어도 문의 내용은 원문 그대로 그린다.
    f.request.mockResolvedValue(ok({...detail,title:'카페',body:'저장됨',replyState:'REPLIED',
      reply:{body:'설정 닫기',publishedAt:receivedAt,authorLabel:'운영팀'}}));
    f.controller.detail(ID);await flush();f.render();
    const text=(value:string)=>nodes(f.tree).filter(n=>n.type==='text'&&n.props.children===value);
    for(const content of ['카페','저장됨','설정 닫기']) {
      expect(text(content)).toHaveLength(1);expect(text(content)[0]!.props.translate).toBe(false);
    }
    expect(text('운영팀 답변')).toHaveLength(1);expect(text('운영팀 답변')[0]!.props.translate).toBeUndefined();
  });
});
