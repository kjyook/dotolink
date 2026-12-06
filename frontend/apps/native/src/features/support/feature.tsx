import { CheckboxMark } from '../../components/ui/checkbox-mark';
import {useEffect,useLayoutEffect,useMemo,useRef,useState,useSyncExternalStore} from 'react';
import {AccessibilityInfo,AppState,BackHandler,findNodeHandle,KeyboardAvoidingView,Modal,Platform,Pressable,ScrollView,StyleSheet,TextInput,View} from 'react-native';
import {useSafeAreaInsets} from 'react-native-safe-area-context';
import {nativeLightTokens as t} from '@pinpop/design-system/native';
import type {SupportCategory,SupportDiagnostics} from '@pinpop/shared/support';
import {Button,Text} from '../../components/ui';
import {useNativeAuth} from '../auth';
import {NativeSupportController} from './model';
import { translateText } from '../../components/ui/localization';

export const nativeSupportEnabled=()=>process.env.EXPO_PUBLIC_PINPOP_SUPPORT_ENABLED==='true';
const categories:ReadonlyArray<readonly[SupportCategory,string]>=[['BUG','오류 신고'],['USABILITY','이용 불편'],['SUGGESTION','개선 제안'],['OTHER','기타 문의']];
const category=(value:string)=>categories.find(([id])=>id===value)?.[1]??value;
const validVersion=(value:string|null)=>value!==null&&/^[A-Za-z0-9._+-]{1,40}$/.test(value)?value:null;
export function useNativeSupportFeature(screen:'MY_PAGE'|'MAP'='MY_PAGE') {
  const auth=useNativeAuth();const latest=useMemo(()=>({current:{auth,screen}}),[]);latest.current={auth,screen};
  const owner=auth.notificationPrincipalEpoch;
  const controller=useMemo(()=>new NativeSupportController({
    currentOwner:()=>latest.current.auth.currentMyHomePrincipalEpoch?.()??-1,
    ready:()=>latest.current.auth.state.phase==='authenticated'&&latest.current.auth.savedPlaceRuntimeActive,
    now:Date.now,createKey:()=>latest.current.auth.createSupportMutationKey(),
    request:(request,signal,epoch)=>latest.current.auth.requestCommunication(request,signal,epoch),
    diagnostics:():SupportDiagnostics=>{const Application=require('expo-application') as typeof import('expo-application');const os=parseInt(Platform.OS==='android'?Platform.constants.Release:String(Platform.Version),10);return {platform:Platform.OS==='ios'?'IOS':'ANDROID',appVersion:validVersion(Application.nativeApplicationVersion),buildVersion:validVersion(Application.nativeBuildVersion),osMajor:Number.isInteger(os)&&os>=1&&os<=99?os:null,screen:latest.current.screen};},
  },owner),[owner]);
  const ready=auth.state.phase==='authenticated'&&auth.savedPlaceRuntimeActive;
  useEffect(()=>controller.setReady(ready),[controller,ready,auth.savedPlaceForegroundResult]);
  useEffect(()=>()=>controller.dispose(),[controller]);
  const state=useSyncExternalStore(controller.subscribe,controller.snapshot,controller.snapshot);
  return {controller,open:state.open,ready};
}
const s=StyleSheet.create({
  overlay:{position:'absolute',top:0,right:0,bottom:0,left:0,zIndex:20},
  backdrop:{flex:1,backgroundColor:'rgba(25,20,12,0.35)',justifyContent:'flex-end'},
  panel:{flex:1,minHeight:0,backgroundColor:t.color.surface,borderTopLeftRadius:28,borderTopRightRadius:28,paddingHorizontal:20,paddingTop:16},
  header:{flexDirection:'row',alignItems:'center',justifyContent:'space-between',gap:12,marginBottom:12},
  heading:{flex:1,fontSize:22,lineHeight:30,fontWeight:'700'},
  close:{minWidth:44,minHeight:44,alignItems:'center',justifyContent:'center'},
  tabs:{flexDirection:'row',gap:8,marginBottom:12},tab:{flex:1,minHeight:44,padding:10,borderRadius:12,borderWidth:1,borderColor:t.color.borderSubtle,justifyContent:'center',alignItems:'center'},selected:{backgroundColor:t.color.secondaryPressedSurface,borderColor:t.color.primary},
  content:{gap:16,paddingBottom:24},label:{fontWeight:'700'},input:{borderWidth:1,borderColor:t.color.borderSubtle,borderRadius:12,minHeight:48,padding:12,color:t.color.contentPrimary,fontSize:16,backgroundColor:t.color.canvas},body:{minHeight:160,textAlignVertical:'top'},
  categories:{flexDirection:'row',flexWrap:'wrap',gap:8},choice:{minHeight:44,paddingHorizontal:12,paddingVertical:10,borderRadius:12,borderWidth:1,borderColor:t.color.borderSubtle,justifyContent:'center'},
  copy:{fontSize:13,lineHeight:21,color:t.color.contentSecondary},error:{borderWidth:1,borderColor:t.color.borderSubtle,borderRadius:12,padding:12,gap:8},card:{borderWidth:1,borderColor:t.color.borderSubtle,borderRadius:16,padding:16,gap:8},actions:{gap:10},
});

export function NativeSupportFeature({controller,presented,onOpenAuth,onReturnFocus}:{controller:NativeSupportController;presented:boolean;onOpenAuth:()=>void;onReturnFocus:()=>void}) {
  const state=useSyncExternalStore(controller.subscribe,controller.snapshot,controller.snapshot);const insets=useSafeAreaInsets();
  const title=useRef<View|null>(null),titleInput=useRef<TextInput|null>(null),bodyInput=useRef<TextInput|null>(null);
  const visible=state.open&&presented;
  useEffect(()=>{const update=(phase:string)=>controller.setPresented(presented&&phase==='active');update(AppState.currentState);const sub=AppState.addEventListener('change',update);return()=>{sub.remove();controller.setPresented(false);};},[controller,presented]);
  const focusTitle=()=>{try {const node=findNodeHandle(title.current);if(node!==null)AccessibilityInfo.setAccessibilityFocus(node);}catch{/* The native view can detach during dismissal. */}};
  // RN delivers dismissal through the latest props of one Modal instance. Keep
  // that instance through close, but isolate events from a reopened presentation.
  const [presentation,setPresentation]=useState({controller,visible,key:0});
  if(presentation.controller!==controller||presentation.visible!==visible) {
    setPresentation({controller,visible,key:presentation.key+(presentation.controller!==controller||visible?1:0)});
  }
  const returnCycle=useMemo(()=>({pending:false}),[controller,presentation.key]);
  const backCycle=useRef<typeof returnCycle|null>(null);
  // Commit invalidates the previous presentation before passive listener cleanup.
  useLayoutEffect(()=>{
    backCycle.current=visible?returnCycle:null;
    return()=>{backCycle.current=null;};
  },[visible,returnCycle]);
  useEffect(()=>{
    if(Platform.OS!=='android'||!visible)return;
    let attached=true;
    const subscription=BackHandler.addEventListener('hardwareBackPress',()=>{
      if(!attached||backCycle.current!==returnCycle||AppState.currentState!=='active'||!controller.snapshot().open)return false;
      controller.back();
      return true;
    });
    return()=>{attached=false;subscription.remove();};
  },[controller,returnCycle,visible]);
  const previous=useRef({controller,visible:false});
  const latestReturnFocus=useRef(onReturnFocus);
  useLayoutEffect(()=>{latestReturnFocus.current=onReturnFocus;});
  const finishReturnFocus=()=>{
    if(!returnCycle.pending||controller.snapshot().open)return;
    returnCycle.pending=false;
    latestReturnFocus.current();
  };
  useLayoutEffect(()=>{
    const closed=previous.current.controller===controller&&previous.current.visible&&!state.open;
    previous.current={controller,visible};
    returnCycle.pending=closed;
    return()=>{returnCycle.pending=false;};
  },[controller,returnCycle,state.open,visible,presented]);
  useEffect(()=>{
    if(Platform.OS!=='android'||!returnCycle.pending)return;
    const frame=requestAnimationFrame(finishReturnFocus);
    return()=>cancelAnimationFrame(frame);
  },[controller,returnCycle,state.open,visible,presented]);
  useEffect(()=>{if(!visible)return;const timer=setTimeout(focusTitle,120);return()=>clearTimeout(timer);},[visible,state.view,state.confirm]);
  useEffect(()=>{if(!visible||!state.field)return;(state.field==='title'?titleInput:bodyInput).current?.focus();if(state.error)AccessibilityInfo.announceForAccessibility(translateText(state.error));},[visible,state.field,state.error]);
  useEffect(()=>{if(Platform.OS!=='ios'||!visible||state.view!=='receipt'||!state.receipt||state.confirm)return;const timer=setTimeout(()=>{if(AppState.currentState==='active')AccessibilityInfo.announceForAccessibilityWithOptions(translateText('문의가 접수됐어요. 운영팀 답변은 내 문의에서 확인해 주세요.'),{queue:true});},300);return()=>clearTimeout(timer);},[visible,state.view,state.receipt,state.confirm]);
  if(Platform.OS==='android'&&!visible)return null;
  const close=()=>controller.requestClose();const locked=controller.locked();const ready=controller.available();
  const body=state.confirm?<ScrollView keyboardShouldPersistTaps="handled" contentContainerStyle={s.content}>
    <Text accessibilityRole="header" textRole="title">{state.confirm==='close'?'작성 중인 문의를 닫을까요?':'작성 내용을 비울까요?'}</Text>
    <Text>{state.confirm==='close'?'현재 계정에서 다시 열면 이어서 작성할 수 있어요. 앱을 종료하거나 로그아웃하면 입력 내용은 사라져요.':'입력한 내용과 접수 확인 정보를 지워요. 접수 결과가 불분명하면 내 문의에서 접수 여부를 먼저 확인해 주세요.'}</Text>
    <Button label="계속 작성" onPress={()=>controller.cancelConfirm()} />
    <Button label={state.confirm==='close'?'내용 유지하고 닫기':'내용 비우기'} variant="secondary" onPress={()=>state.confirm==='close'?controller.close():controller.confirmClear()} />
  </ScrollView>:!ready?<View style={s.content}><Text accessibilityRole="alert">로그인 상태를 확인하고 있어요.</Text><Button label="로그인 및 계정 관리" onPress={()=>{controller.close();onOpenAuth();}} /></View>:<>
    <View style={s.tabs} accessibilityRole="tablist">
      <Pressable accessibilityRole="tab" accessibilityLabel={translateText('문의 작성')} accessibilityState={{selected:state.view==='compose'||state.view==='receipt'}} style={[s.tab,(state.view==='compose'||state.view==='receipt')&&s.selected]} onPress={()=>controller.compose()}><Text>문의 작성</Text></Pressable>
      <Pressable accessibilityRole="tab" accessibilityLabel={translateText('내 문의')} accessibilityState={{selected:state.view==='list'||state.view==='detail'}} style={[s.tab,(state.view==='list'||state.view==='detail')&&s.selected]} onPress={()=>controller.list()}><Text>내 문의</Text></Pressable>
    </View>
    <ScrollView keyboardShouldPersistTaps="handled" contentContainerStyle={s.content}>
      {state.error&&<View accessibilityRole="alert" accessibilityLiveRegion="polite" style={s.error}><Text>{state.error}</Text></View>}
      {state.view==='compose'&&<>
        <Text style={s.copy}>앱을 종료하기 전에 보낸 문의는 이미 접수됐을 수 있어요. 다시 보내기 전에 내 문의에서 확인해 주세요.</Text>
        <Text style={s.label}>문의 유형</Text><View style={s.categories}>{categories.map(([value,label])=><Pressable key={value} accessibilityRole="radio" accessibilityLabel={translateText(label)} accessibilityState={{checked:state.draft.category===value,disabled:locked}} disabled={locked} onPress={()=>controller.draft({category:value})} style={[s.choice,state.draft.category===value&&s.selected]}><Text>{label}</Text></Pressable>)}</View>
        <Text style={s.label}>제목</Text><TextInput ref={titleInput} accessibilityLabel={translateText('문의 제목')} accessibilityHint={translateText('1자부터 80자까지 입력할 수 있어요.')} placeholder={translateText('어떤 점이 궁금하거나 불편한가요?')} value={state.draft.title} editable={!locked} onChangeText={title=>controller.draft({title})} style={s.input} returnKeyType="next" onSubmitEditing={()=>bodyInput.current?.focus()} />
        <Text style={s.copy}>{[...state.draft.title].length}/80자</Text>
        <Text style={s.label}>내용</Text><TextInput ref={bodyInput} accessibilityLabel={translateText('문의 내용')} accessibilityHint={translateText('1자부터 5,000자까지 입력할 수 있어요.')} placeholder={translateText('불편했던 상황을 자세히 알려 주세요.')} multiline value={state.draft.body} editable={!locked} onChangeText={body=>controller.draft({body})} style={[s.input,s.body]} />
        <Text style={s.copy}>{[...state.draft.body].length}/5,000자</Text>
        <Pressable accessibilityRole="checkbox" accessibilityLabel={translateText('앱 진단 정보 함께 보내기')} accessibilityState={{checked:state.draft.diagnostics,disabled:locked}} disabled={locked} onPress={()=>controller.draft({diagnostics:!state.draft.diagnostics})} style={[s.choice,{flexDirection:'row',alignItems:'center',gap:12}]}><CheckboxMark checked={state.draft.diagnostics} disabled={locked} /><Text style={{flex:1}}>앱 진단 정보 함께 보내기 (선택)</Text></Pressable>
        <Text style={s.copy}>동의하면 플랫폼, 앱·빌드 버전, OS 주요 버전과 진입 화면 정보를 보내요.</Text>
        <Text style={s.copy}>민감한 개인정보는 입력하지 마세요. 문의 내용과 답변은 접수 후 90일 동안 앱에 보관해요. 답변은 내 문의에서 확인할 수 있어요.</Text>
        <Text style={s.copy}>Discord에는 문의 제목과 내용을 전달해요. 긴 내용은 일부만 표시돼요. 발송본은 운영팀이 별도로 수동 관리하며 앱 내 보관 기간이 지나거나 탈퇴해도 자동으로 삭제되지 않아요.</Text>
        <Button label={state.busy?'접수 확인 중…':state.uncertain?'같은 내용으로 접수 확인':'문의 보내기'} disabled={state.busy||state.expired} onPress={()=>void controller.submit()} testID="support-submit" />
        {controller.canClear()&&(state.draft.title!==''||state.draft.body!=='')&&<Button label="작성 내용 비우기" variant="tertiary" disabled={state.busy} onPress={()=>controller.clear()} />}
      </>}
      {state.view==='receipt'&&state.receipt&&<>
        <Text accessibilityRole="header" textRole="title">문의가 접수됐어요</Text><Text accessibilityLiveRegion="polite">접수 번호 {state.receipt.ticketNumber}</Text><Text>접수 시각 {state.receipt.receivedAt.replace('T',' ').replace('Z',' UTC')}</Text><Text>운영팀 답변은 내 문의에서 확인해 주세요.</Text>
        <Button label="내 문의 확인" onPress={()=>controller.list()} /><Button label="새 문의 작성" variant="secondary" onPress={()=>controller.clear()} /><Button label="닫기" variant="tertiary" onPress={()=>controller.close()} />
      </>}
      {(state.view==='list'||state.view==='detail')&&<Button label={state.loading?'불러오는 중…':'새로고침'} variant="secondary" disabled={state.loading} onPress={()=>void controller.refresh()} />}
      {state.view==='list'&&<>
        {!state.loading&&state.items.length===0&&!state.error&&<Text>아직 접수한 문의가 없어요.</Text>}
        {state.items.map(item=><Pressable key={item.ticketId} accessibilityRole="button" accessibilityLabel={`${item.title}, ${translateText(item.replyState==='REPLIED'?'답변 완료':'답변 대기')}`} style={s.card} onPress={()=>controller.detail(item.ticketId)}><Text style={s.label} translate={false}>{item.title}</Text><Text>{item.replyState==='REPLIED'?'답변 완료':'답변 대기'}</Text><Text style={s.copy}>{category(item.category)} · {item.receivedAt.slice(0,10)}</Text></Pressable>)}
        {state.cursor&&<Button label="문의 더 보기" variant="secondary" disabled={state.loading} onPress={()=>controller.next()} />}
      </>}
      {state.view==='detail'&&<>
        <Button label="내 문의 목록으로" variant="tertiary" onPress={()=>controller.list()} />
        {state.detail&&<><Text accessibilityRole="header" textRole="title" translate={false}>{state.detail.title}</Text><Text style={s.copy}>{state.detail.ticketNumber} · {state.detail.receivedAt.slice(0,10)}</Text><Text selectable translate={false}>{state.detail.body}</Text>
          <View style={s.card}><Text style={s.label}>{state.detail.reply?'운영팀 답변':'답변을 기다리고 있어요'}</Text>{state.detail.reply?<><Text selectable translate={false}>{state.detail.reply.body}</Text><Text style={s.copy}>{state.detail.reply.publishedAt.slice(0,10)}</Text></>:<Text>답변이 등록되면 이 화면에서 확인할 수 있어요.</Text>}</View></>}
      </>}
    </ScrollView>
  </>;
  const content=<KeyboardAvoidingView behavior={Platform.OS==='ios'?'padding':'height'} style={[s.backdrop,{paddingTop:Math.max(insets.top+12,40)}]}>
      <View accessibilityViewIsModal importantForAccessibility="yes" style={[s.panel,{paddingBottom:Math.max(insets.bottom,16)}]}>
        <View style={s.header}><View ref={title} accessible accessibilityRole="header" accessibilityLabel={translateText('문의하기')} style={{flex:1}}><Text style={s.heading}>문의하기</Text></View><Pressable accessibilityRole="button" accessibilityLabel={translateText('문의 닫기')} style={s.close} onPress={close}><Text>닫기</Text></Pressable></View>{body}
      </View>
    </KeyboardAvoidingView>;
  if(Platform.OS==='android')return <View key={presentation.key} style={s.overlay}>{content}</View>;
  return <Modal key={presentation.key} visible={visible} transparent animationType="slide" onShow={focusTitle} onRequestClose={()=>controller.back()} onDismiss={finishReturnFocus} statusBarTranslucent>{content}</Modal>;
}
