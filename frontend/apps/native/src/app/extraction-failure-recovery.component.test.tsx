import {afterEach,beforeEach,expect,it,vi} from 'vitest';
import type {MapPlaceSearchResponse} from '@pinpop/shared/map-place-search';
const runtime=vi.hoisted(()=>({effects:[] as (()=>void)[],focus:vi.fn()}));
vi.mock('react', async load => {
 const {hooks}=await import('../features/map/native-sheet-test-support');
 return {...await load<typeof import('react')>(), useEffect:hooks.useEffect.bind(hooks),useState:hooks.useState.bind(hooks),
  useRef:(initial:unknown)=>{const ref=hooks.useRef(initial);if(initial===null&&!Object.getOwnPropertyDescriptor(ref,'current')?.set){let value=ref.current;Object.defineProperty(ref,'current',{get:()=>value,set:next=>{value=next?.testNode?{...next,focus:runtime.focus}:next;}});}return ref;},
  useSyncExternalStore:(_s:unknown,snapshot:()=>unknown)=>snapshot()};
});
vi.mock('react-native',()=>({View:'View',Image:'Image',TextInput:'TextInput',Pressable:'Pressable',ScrollView:'ScrollView',Platform:{OS:'ios'},StyleSheet:{create:(x:unknown)=>x},Keyboard:{dismiss:vi.fn()},
 useWindowDimensions:()=>({width:390,fontScale:1}),
 Animated:{View:'View',Value:class{interpolate(){return 1;}stopAnimation(){}},timing:()=>({start(){},stop(){}})},
 AccessibilityInfo:{announceForAccessibility:vi.fn(),isReduceMotionEnabled:async()=>true,addEventListener:()=>({remove(){}})},Linking:{},AppState:{currentState:'active'}}));
import {hooks} from '../features/map/native-sheet-test-support';
beforeEach(()=>hooks.reset());
vi.mock('react-native-safe-area-context',()=>({useSafeAreaInsets:()=>({top:59,bottom:34})}));
vi.mock('../components/ui',()=>({Text:'Text',Button:'Button'}));
vi.mock('../features/map/identity-choice-sheet',()=>({IdentityChoiceSheet:'IdentityChoiceSheet'}));
vi.mock('../features/map/place-sheet-icon',()=>({PlaceSheetIcon:'PlaceSheetIcon'}));
vi.mock('../features/map/map-control-icon',()=>({MapControlIcon:'MapControlIcon'}));
vi.mock('../features/map/notice-toast',()=>({MapSearchNoticeToast:'MapSearchNoticeToast'}));
import {MapSearchView} from '../features/map/map-search-view';
import {AccessibilityInfo} from 'react-native';
import {installDisplayLanguage} from '../components/ui/localization';
import {englishCopy} from '../features/extraction-jobs/copy.en';
import {ExtractionFailureRecoveryScreen} from '../features/extraction-jobs/extraction-failure-recovery-screen';
import {NativeMapSearchSession,type NativeMapSearchPort} from '../features/map/map-search-controller';
const id='00000000-0000-4000-8000-000000000001';
const response:MapPlaceSearchResponse={schemaVersion:'pinpop-map-place-search.v1',searchId:id,status:'FOUND',results:[{kind:'KAKAO_PLACE',resultId:`map:${id}:place:456`,providerPlaceId:'456',placeName:'다른 도시 카페',categoryName:'카페',addressName:'부산 해운대구',roadAddressName:null,longitude:129,latitude:35,placeUrl:'https://place.map.kakao.com/456',savedCardId:null}],selectionProof:'map-proof-only',expiresAt:'2026-10-30T03:10:00Z'};
function elements(node:any,predicate:(n:any)=>boolean):any[]{if(Array.isArray(node))return node.flatMap(n=>elements(n,predicate));if(!node||typeof node!=='object'||!('props' in node))return [];return [...predicate(node)?[node]:[],...elements(node.props.children,predicate)];}
afterEach(()=>{hooks.reset();runtime.effects=[];vi.clearAllMocks();});
it('connects explicit recovery CTA to a visible focused empty search, close, selection and from-map save without SNS authority',async()=>{
 const port:NativeMapSearchPort={epoch:()=>1,now:()=>Date.parse('2026-10-30T03:00:00Z'),search:vi.fn(async()=>({kind:'success' as const,value:response})),key:vi.fn(async()=>id),save:vi.fn(async()=>({kind:'success' as const,value:{schemaVersion:'pinpop-map-place-save.v1' as const,cardId:id,outcome:'CREATED' as const}})),changed:vi.fn()};
 const session=new NativeMapSearchSession(1,port);session.activate(true);
 const view=()=>hooks.render(()=>MapSearchView({session,onOpenDetail:vi.fn(),hideIdleSearch:true}));
 expect(elements(view(),n=>n.props.testID==='map-search-input')).toHaveLength(0);
 const recovery=ExtractionFailureRecoveryScreen({available:true,onDirectFind:()=>session.beginDirectFind(),onClose:vi.fn()});
 elements(recovery,n=>n.props.label==='직접 찾기')[0].props.onPress();
 const opened=view();const input=elements(opened,n=>n.props.testID==='map-search-input')[0];expect(input.props.value).toBe('');
 runtime.effects.forEach(effect=>effect());expect(runtime.focus).toHaveBeenCalled();
 expect(port.search).not.toHaveBeenCalled();expect(port.save).not.toHaveBeenCalled();
 elements(opened,n=>n.props.accessibilityLabel==='장소 검색 취소')[0].props.onPress();
 expect(elements(view(),n=>n.props.testID==='map-search-input')).toHaveLength(0);
 session.beginDirectFind();const typed=elements(view(),n=>n.props.testID==='map-search-input')[0];typed.props.onChangeText('게시글과 다른 장소');await session.search();
 expect(port.save).not.toHaveBeenCalled();session.select(response.results[0]!.resultId);await session.save();
 expect(port.save).toHaveBeenCalledExactlyOnceWith({selectionProof:'map-proof-only',resultId:response.results[0]!.resultId},id,expect.any(AbortSignal));
 expect(JSON.stringify(vi.mocked(port.save).mock.calls[0]![0])).not.toMatch(/source|instagram|introduc|extraction/i);session.dispose();
});
it('renders close and an explanation when direct find is unavailable',()=>{
 const close=vi.fn(),direct=vi.fn();const tree=ExtractionFailureRecoveryScreen({available:false,onDirectFind:direct,onClose:close});
 expect(elements(tree,n=>n.props.label==='직접 찾기')).toHaveLength(0);expect(elements(tree,n=>n.props.accessibilityRole==='alert')).toHaveLength(1);
 elements(tree,n=>n.props.label==='닫기')[0].props.onPress();expect(close).toHaveBeenCalledOnce();expect(direct).not.toHaveBeenCalled();
});

it.each([
 ['ko','연령 제한으로 게시물 사진을 읽을 수 없어요.','다른 공개 게시물 링크로 시도해 주세요.'],
 ['en',"We can't read the photos in this age-restricted post.",'Try sharing a different public post.'],
] as const)('gives visible and spoken guidance for a confirmed restriction in %s', (language,title,body)=>{
 try {
  installDisplayLanguage(language,[englishCopy]);
  const tree=hooks.render(()=>ExtractionFailureRecoveryScreen({available:false,instagramAgeRestricted:true,onClose:vi.fn(),onDirectFind:vi.fn()}));
  expect(elements(tree,n=>n.props.accessibilityRole==='header')[0].props.children).toBe(title);
  expect(elements(tree,n=>n.props.children===body)).toHaveLength(1);
  expect(AccessibilityInfo.announceForAccessibility).toHaveBeenCalledWith(title+' '+body);
  expect(elements(tree,n=>n.props.label==='직접 찾기')).toHaveLength(0);
 } finally { installDisplayLanguage('ko'); }
});
