import {readFileSync, statSync} from 'node:fs';
import {execFileSync} from 'node:child_process';
import {createHash} from 'node:crypto';
import {afterEach, beforeAll, beforeEach, describe, expect, it, vi} from 'vitest';
vi.mock('react', async original => {
  const actual = await original<typeof import('react')>();
  const {hooks} = await import('../map/native-sheet-test-support');
  return {...actual, useState: hooks.useState.bind(hooks), useRef: hooks.useRef.bind(hooks), useMemo: hooks.useMemo.bind(hooks),
    useCallback: (fn: unknown, deps: unknown[]) => hooks.useMemo(() => fn, deps),
    useEffect: hooks.useEffect.bind(hooks), useLayoutEffect: hooks.useEffect.bind(hooks)};
});
vi.mock('react-native', () => ({View:'view', Text:'text', Image:'image', Pressable:'button', ScrollView:({ref,...props}:any)=>{if(ref&&typeof ref==='object')ref.current={scrollTo:vi.fn()};return {type:'scroll',props};}, ActivityIndicator:'activity', Modal:'modal',
  StyleSheet:{create:(s:unknown)=>s,absoluteFill:{}}, AccessibilityInfo:{isReduceMotionEnabled:async()=>true,addEventListener:()=>({remove:()=>{}}),announceForAccessibility:vi.fn(),setAccessibilityFocus:vi.fn(),sendAccessibilityEvent:vi.fn()},
  BackHandler:{addEventListener:()=>({remove:vi.fn()})}, findNodeHandle:()=>1, useWindowDimensions:()=>({width:390,height:844}),
  InteractionManager:{runAfterInteractions:(fn:()=>void)=>{fn();return{cancel:vi.fn()};}},
  Animated:{View:'animated',Value:class{setValue(){} stopAnimation(){}},timing:()=>({start:vi.fn()})}}));
vi.mock('react-native-safe-area-context',()=>({useSafeAreaInsets:()=>({top:44,bottom:34,left:0,right:0})}));
vi.mock('../../components/ui',()=>({Text:'text'}));
vi.mock('../../components/ui/text',()=>({Text:'text'}));
vi.mock('../../components/ui/dp-icon',()=>({DpIcon:'dp-icon'}));
vi.mock('../../components/ui/toast-icon',()=>({ToastIcon:'icon'}));
// Keep the device image/SVG primitive at the same host boundary as React Native.
vi.mock('../../components/ui/content-image',async()=>{
  const {createElement}=await import('react');
  return {ContentImage:(props:any)=>createElement('image',{
    ...props,source:props.uri?{uri:props.uri}:undefined,
    accessibilityLabel:props.uri?props.label:'대표 이미지 없음',
  })};
});
vi.mock('../../components/ui/loading-skeleton',()=>({SkeletonBlock:'skeleton',useSkeletonMotion:()=>null}));
vi.mock('../../components/ui/feedback-motion',()=>({useFeedbackMotionEnabled:()=>false}));
vi.mock('../../components/ui/feedback-modal',()=>({FeedbackPanel:'feedback-panel',
  FeedbackModal:({visible, children}: {visible:boolean; children:unknown})=>visible ? children : null}));
vi.mock('./saved-place-card-detail-icons',()=>({SavedPlaceCardDetailIcon:'icon'}));
vi.mock('./place-sheet-icon',()=>({PlaceSheetIcon:'icon'}));
import {frames, hooks, elements, renderedText, type TestElement} from '../map/native-sheet-test-support';
import {parseNaverReviewSavedPlaceDetail, parseNaverDirectSavedPlaceDetail, type NaverDirectSavedPlaceDetail} from '@pinpop/shared/saved-place-card-detail-client';
import {parseNeutralPlaceImagesResponse} from '@pinpop/shared/place-images';
import {NativeSavedPlaceCardDetailController, type NativeSavedPlaceCardDetailRuntimePort} from './saved-place-card-detail-controller';
import {SavedPlaceCardDetailScreen} from './saved-place-card-detail-screen';
import {SavedPlaceCardDetailSheetScreen} from './saved-place-card-detail-sheet-screen';
import {NativeArchiveListController, type NativeArchiveListRuntimePort} from '../archive/archive-controller';
import {projectNaverDirectInformation} from './naver-direct-presentation';
import {NaverDirectVisibility} from '../auth/naver-direct-visibility';
import {naverLibrary} from '../auth/naver-direct-test-fixtures';
import {NativeSharedEnrichmentClient} from '../auth/shared-enrichment-client';
import {parseSharedEnrichmentResponse, parseSharedReviewEnrichmentResponse, type SharedEnrichmentResponse} from '@pinpop/shared';
const enabled = process.env.PINPOP_NAVER_DIRECT_FLOW_INTEGRATION === '1';
const root = decodeURIComponent(new URL('../../../../../../', import.meta.url).pathname);
const directory = root + 'backend/build/naver-direct-flow';
const git = (...args: string[]) => execFileSync('git', args, {cwd:root, encoding:'utf8'}).trim();
const no = () => undefined;
const expand = (node: unknown): unknown => {
  if (Array.isArray(node)) return node.map(expand);
  if (!node || typeof node !== 'object' || !('props' in node)) return node;
  const element = node as TestElement;
  if (typeof element.type === 'function') return expand(element.type(element.props));
  return {...element, props:{...element.props, children:expand(element.props.children)}};
};
type Scenario = {cardId:string; dataEpoch:string; files:string[]};
type Manifest = {schemaVersion:string;runId:string;sourceSha:string;sourceDirty:boolean;generatedAt:string;transport:string;scenarios:Record<string,Scenario>;files:Record<string,string>};
let manifest: Manifest;
const bytes = (file: string) => new Uint8Array(readFileSync(`${directory}/${file}`));
function detail(scenario:string,file:string) {
  const {cardId,dataEpoch}=manifest.scenarios[scenario]!;
  return (['ready-review-detail.json','structured-detail.json'].includes(file) ? parseNaverReviewSavedPlaceDetail : parseNaverDirectSavedPlaceDetail)(bytes(file),cardId,`/api/v2/saved-place-card-details/${cardId}`,dataEpoch);
}
function images(scenario:string,file:string) {
  const {cardId,dataEpoch}=manifest.scenarios[scenario]!;
  return parseNeutralPlaceImagesResponse(bytes(file),[cardId],'https://images.pinpop.test',dataEpoch);
}
const flush = async () => {for(let i=0;i<12;i++)await Promise.resolve();};
async function controller(value:NaverDirectSavedPlaceDetail) {
  const port:NativeSavedPlaceCardDetailRuntimePort={request:vi.fn<NativeSavedPlaceCardDetailRuntimePort['request']>(async()=>({kind:'detail',result:{kind:'DETAIL_RESPONSE',response:value.detail},naverDirect:value})),
    recoverAuth:async()=>'failed',confirmSession:async()=>'failed',handoffAuth:async()=>{},openExternal:async()=>{},now:()=>0,monotonicNow:()=>0,
    setTimeout,clearTimeout,onBackToArchive:no,onPrincipalUnavailable:no};
  const instance=new NativeSavedPlaceCardDetailController(7,value.detail.detail.card.id,port,true,'NAVER_V1');instance.start(7);await flush();return{instance,port};
}
function render(instance:NativeSavedPlaceCardDetailController,photos:ReturnType<typeof images>['items'][number]['images'],sheet:boolean,shared?:import('@pinpop/shared').SharedEnrichmentItem,preserveState=false,imageRevision?:string) {
  if(!preserveState)hooks.reset();
  const props={state:instance.snapshot(),details:shared?{...instance.presentationDetails()!,naverDirect:shared.enrichment?projectNaverDirectInformation({enrichment:shared.enrichment.graph,freshness:shared.enrichment.freshness,fieldSummaries:'fieldSummaries' in shared.enrichment ? shared.enrichment.fieldSummaries : {},practicalDetails:'practicalDetails' in shared.enrichment ? shared.enrichment.practicalDetails : {}},Date.parse(shared.enrichment.freshness.evaluatedAt)):null}:instance.presentationDetails(),reduceMotion:true,onBack:no,onRetry:no,onAuthAction:no,onToggle:no,onPlaceholder:no,onExternal:no,
    auxiliaryActionsEnabled:true,favorite:{phase:'ready',value:false,revision:1} as const,onFavorite:no,visit:{phase:'ready',value:0} as const,onVisitRetry:no,onCopyAddress:()=>true,placeImages:photos,placeImagesRevision:imageRevision};
  return hooks.render(()=>expand(sheet ? SavedPlaceCardDetailSheetScreen({...props,sheet:{visible:true,categoryLabel:'장소',onCollapse:no,onOverlayChange:no,onScrollOffset:no}}) : SavedPlaceCardDetailScreen(props)));
}
describe.runIf(enabled)('fixed-source Backend owner HTTP → Shared → Native integration',()=>{
  beforeAll(()=>{
    manifest=JSON.parse(readFileSync(`${directory}/manifest.json`,'utf8'));
    expect(manifest.schemaVersion).toBe('naver-direct-flow-fixture.v1');expect(manifest.transport).toBe('loopback-synthetic-with-production-parser-and-codec');
    expect(manifest.runId).toMatch(/^[0-9a-f-]{36}$/);expect(manifest.sourceSha).toBe(git('rev-parse','HEAD'));expect(manifest.sourceDirty).toBe(false);
    expect(git('status','--porcelain','--untracked-files=all')).toBe('');
    const age=Date.now()-Date.parse(manifest.generatedAt);expect(age).toBeGreaterThanOrEqual(0);expect(age).toBeLessThan(30*60*1000);
    expect(Object.keys(manifest.scenarios).sort()).toEqual(['direct','image-failed','partial','structured-reader','supplemented']);expect(Object.keys(manifest.files)).toHaveLength(13);
    for(const [file,digest] of Object.entries(manifest.files)){
      expect(file).toMatch(/^[a-z-]+\.json$/);expect(createHash('sha256').update(bytes(file)).digest('hex')).toBe(digest);
      expect(Math.abs(statSync(`${directory}/${file}`).mtimeMs-Date.parse(manifest.generatedAt))).toBeLessThan(60_000);
    }
    console.info(`Synthetic Backend run ${manifest.runId} at source ${manifest.sourceSha}; all 13 owner-response hashes verified`);
  });
  beforeEach(()=>{
    hooks.reset();frames.pending.clear();
    vi.stubGlobal('requestAnimationFrame',frames.request.bind(frames));
    vi.stubGlobal('cancelAnimationFrame',frames.cancel.bind(frames));
  });
  afterEach(()=>{hooks.reset();frames.pending.clear();vi.unstubAllGlobals();expect(git('rev-parse','HEAD')).toBe(manifest.sourceSha);expect(git('status','--porcelain','--untracked-files=all')).toBe('');});
  for(const [scenario,detailFile,imageFile] of [['direct','ready-detail.json','ready-images.json'],['supplemented','supplemented-detail.json','supplemented-images.json'],['partial','partial-detail.json','partial-images.json'],['image-failed','image-failed-detail.json','image-failed-images.json']])it(`renders actual ${scenario} detail and images in full screen and sheet`,async()=>{
    const value=detail(scenario!,detailFile!), photo=images(scenario!,imageFile!), {instance,port}=await controller(value);
    for(const sheet of [false,true]){
      const tree=render(instance,photo.items[0]!.images,sheet), text=renderedText(tree);
      frames.flush();
      expect(text).toContain(value.detail.detail.place.name);expect(text).toContain('방문 전에 확인해요');
      for(const fact of value.enrichment!.facts)expect(text).toContain(fact.value);
      expect(elements(tree,node=>node.props.testID==='naver-direct-information')).toHaveLength(1);
      const sources = instance.presentationDetails()?.naverDirect?.informationSources ?? [];
      const section = elements(tree,node=>node.props.testID==='place-information-sources');
      expect(section).toHaveLength(sources.length ? 1 : 0);
      if (sources.length) {
        const header = elements(section[0],node=>node.props.accessibilityLabel==='정보 출처 펼치기')[0]!;
        expect(header.props.accessibilityState).toEqual({expanded:false});
        // Actual key/state lifecycle and complete expanded DOM are verified by the direct-HTTP browser entrypoint.
        expect(renderedText(section)).not.toContain('최근 확인일:');
      }
      if(photo.items[0]!.images.length)expect(elements(tree,node=>node.props.source?.uri===photo.items[0]!.images[0]!.url).length).toBeGreaterThan(0);
    }
    expect(port.request).toHaveBeenCalledOnce();expect(value.enrichment?.status).toBe(scenario==='partial'?'PARTIAL':'READY');instance.dispose();
  });
  it('renders private adapter-derived structured owner JSON with complete expanded prices',async()=>{
    const value=detail('structured-reader','structured-detail.json'),{instance}=await controller(value);
    if(value.schemaVersion!=='saved-place-detail.neutral.v4')throw new Error('Expected the actual structured owner response');
    expect(value.practicalDetails.PRICE).toHaveLength(4);expect(value.enrichment!.keywords).toHaveLength(16);
    try{for(const sheet of [false,true]){
      const collapsed=render(instance,[],sheet),text=renderedText(collapsed);
      for(const summary of Object.values(value.fieldSummaries))expect(text).toContain(summary.text);
      expect(text).not.toContain('합성 주스');expect(text).not.toContain('방문 특징15');
      const trigger=elements(collapsed,e=>e.props.accessibilityLabel===(sheet?'가격 펼치기':'가격 정보 펼치기'))[0]!;
      expect(trigger).toBeDefined();trigger.props.onPress({currentTarget:{}});
      const expanded=render(instance,[],sheet,undefined,true);
      expect(renderedText(expanded)).toContain('합성 주스 - L 7.5');expect(renderedText(expanded)).toContain('추가 샷 500원');
      hooks.reset();
    }}finally{instance.dispose();}
  });
  it('reads legacy private snapshot through the new selector without inventing summaries',()=>{
    const value=detail('direct','ready-review-detail.json'),legacy=detail('direct','ready-detail.json');
    expect('fieldSummaries' in value && value.fieldSummaries).toEqual({});expect(value.enrichment).toEqual(legacy.enrichment);expect(value.detail).toEqual(legacy.detail);
  });
  it('consumes actual pending/null/SKIPPED responses and removes an earlier Native projection',async()=>{
    const pending=detail('direct','pending-detail.json');expect(pending.enrichment!.status).toBe('PENDING');
    const ready=detail('direct','ready-detail.json'), hidden=detail('direct','suppressed-detail.json'), image=images('direct','suppressed-images.json');
    expect(hidden.enrichment).toBeNull();expect(image.items[0]).toMatchObject({status:'SKIPPED',images:[]});
    const {instance}=await controller(ready), hiddenController=await controller(hidden);
    expect(renderedText(render(instance,[],false))).toContain(ready.enrichment!.facts[0]!.value);
    expect(renderedText(render(hiddenController.instance,[],false))).not.toContain(ready.enrichment!.facts[0]!.value);
    for (const sheet of [false,true]) expect(elements(render(hiddenController.instance,[],sheet),node=>node.props.testID==='place-information-sources')).toHaveLength(0);
    expect(hiddenController.instance.snapshot().presentation!.hero.title).toBe(ready.detail.detail.place.name);instance.dispose();hiddenController.instance.dispose();
  });
  it('integrates actual suppression with a separately synthetic Archive list projection',async()=>{
    const value=detail('direct','ready-detail.json'),hidden=detail('direct','suppressed-detail.json'),id=value.detail.detail.card.id;
    const store=new NaverDirectVisibility(no),start=store.snapshot(manifest.runId),list=naverLibrary();
    list.items=[{...list.items[0]!,cardId:id,displayName:value.detail.detail.place.name,place:value.detail.detail.place,displayKeywords:['합성 보강 키워드'],keywordCount:1}];
    const port:NativeArchiveListRuntimePort={list:async()=>({kind:'success',value:list,publication:store.stamp('library',[id])}),keywords:async()=>({kind:'transport',outcomeUnknown:false}),
      favorite:async()=>({kind:'transport',outcomeUnknown:false}),remove:async()=>({kind:'transport',outcomeUnknown:false}),recoverAuth:async()=>false,confirmSession:async()=>false,requestAuthHandoff:async()=>{},
      now:()=>0,createIdempotencyKey:async()=>id,currentNaverVisibility:()=>store.snapshot(manifest.runId)};
    const archive=new NativeArchiveListController(7,port);archive.setVisible(true);await flush();
    expect(archive.snapshot().items[0]!.displayKeywords).toEqual(['합성 보강 키워드']);
    store.accept(start,id,'detail',hidden.enrichment===null);archive.applyNaverVisibility(store.snapshot(manifest.runId));
    expect(archive.snapshot().items[0]!.displayKeywords).toEqual([]);expect(archive.snapshot().items[0]!.displayName).toBe(value.detail.detail.place.name);archive.dispose();
  });
});

it.runIf(enabled || process.env.PINPOP_SHARED_ENRICHMENT_FLOW_INTEGRATION==='1')('renders actual shared facts and persisted photos in the full and sheet product components',async()=>{
 const {parseSharedReviewEnrichmentResponse}=await import('@pinpop/shared');const {naverParsed}=await import('../auth/naver-direct-test-fixtures');const dir=root+'backend/build/shared-enrichment-flow/';const m=JSON.parse(readFileSync(dir+'manifest.json','utf8'));expect(m.schemaVersion).toBe('shared-enrichment-flow.v1');expect(m.executionProfile).toBe('naver-direct-joint.v3');expect(m.parser).toBe('naver-public-html.v5');expect(m.sourceSha).toBe(git('rev-parse','HEAD'));expect(m.sourceDirty).toBe(false);expect(git('status','--porcelain','--untracked-files=all')).toBe('');
 const age=Date.now()-Date.parse(m.generatedAt);expect(age).toBeGreaterThanOrEqual(0);expect(age).toBeLessThan(30*60*1000);
 for(const [file,digest] of Object.entries(m.files)){expect(file).toMatch(/^(?:[a-z-]+\.json|[0-9a-f-]+\.webp)$/);expect(createHash('sha256').update(readFileSync(dir+file)).digest('hex')).toBe(digest);}
 const result=parseSharedReviewEnrichmentResponse(new Uint8Array(readFileSync(dir+'ready-detail.json')),[m.cardId],'DETAIL','https://api.example.test',m.dataEpoch);const item=result.items[0]!;
 expect(item.enrichment!.graph.description!.text.length).toBeGreaterThan(200);expect(item.enrichment!.practicalDetails!.PRICE).toHaveLength(4);expect(item.enrichment!.practicalDetails!.BUSINESS_HOURS?.[0]).toMatchObject({label:'매일',value:'09:00-21:00'});
 const photos=item.images.map(p=>({...p,url:'data:image/webp;base64,'+globalThis.btoa(Array.from(new Uint8Array(readFileSync(dir+p.id+'.webp')),v=>String.fromCharCode(v)).join(''))}));
 const base=naverParsed(), baseDetail=base.detail.detail;
 const cafe=naverLibrary().items.find(item=>item.libraryCategory==='CAFE')!.place!;
 const place={...baseDetail.place, providerCategoryRaw:cafe.providerCategoryRaw, category:cafe.category,
   libraryCategory:cafe.libraryCategory, displayCategoryLabel:cafe.displayCategoryLabel};
 const {instance}=await controller({...base, detail:{...base.detail, detail:{...baseDetail, place}}});
 hooks.reset();frames.pending.clear();vi.stubGlobal('requestAnimationFrame',frames.request.bind(frames));vi.stubGlobal('cancelAnimationFrame',frames.cancel.bind(frames));
 try{for(const sheet of [false,true]){const tree=render(instance,photos,sheet,item);expect(renderedText(tree)).toContain(base.detail.detail.place.name);for(const summary of Object.values(item.enrichment!.fieldSummaries))expect(renderedText(tree)).toContain(summary.text);expect(item.enrichment!.graph.keywords).toHaveLength(16);expect(renderedText(tree)).toContain('방문 특징2');expect(renderedText(tree)).not.toContain('방문 특징15');expect(renderedText(tree)).toContain(item.enrichment!.graph.description!.text);expect(elements(tree,e=>e.props.source?.uri===photos[0]!.url).length).toBeGreaterThan(0);
   expect(renderedText(tree)).not.toContain('합성 주스');
   const trigger=elements(tree,e=>e.props.accessibilityLabel===(sheet?'가격 펼치기':'가격 정보 펼치기'))[0]!;expect(trigger).toBeDefined();trigger.props.onPress({currentTarget:{}});
   const expanded=render(instance,photos,sheet,item,true);expect(renderedText(expanded)).toContain('합성 주스 - L 7.5');expect(renderedText(expanded)).toContain('추가 샷 500원');
   hooks.reset();
  }}
 finally{instance.dispose();hooks.reset();frames.pending.clear();vi.unstubAllGlobals();}
});

it.runIf(process.env.PINPOP_PROGRESSIVE_ENRICHMENT_FLOW_INTEGRATION === '1').each([
  {selector: 1, sheet: false}, {selector: 2, sheet: true},
])('keeps the first decoded progressive photo visible through completion (v$selector, sheet=$sheet)', async ({selector, sheet}) => {
  const directory = root + 'backend/build/progressive-enrichment-wire';
  const capture = (stage: string): SharedEnrichmentResponse => {
    const body = readFileSync(`${directory}/${stage}-v${selector}.json`, 'utf8');
    const wire = JSON.parse(body);
    const parse = selector === 1 ? parseSharedEnrichmentResponse : parseSharedReviewEnrichmentResponse;
    return parse(body, [wire.items[0].cardId], 'DETAIL', 'https://api.example.test', wire.dataEpoch);
  };
  const intermediate = capture('intermediate'), finished = capture('final');
  const initial = intermediate.items[0]!, final = finished.items[0]!;
  const first = initial.images[0]!, second = final.images[1]!;
  expect(final.images[0]!.id).toBe(first.id);
  expect(initial.enrichment!.graph.facts).toHaveLength(4);
  expect(initial.enrichment!.graph.description).toBeNull();
  expect(final.enrichment!.graph.description).not.toBeNull();
  expect(initial.cacheState).toBe('REFRESHING');
  expect(final.cacheState).toBe('FRESH');
  const revision = BigInt(initial.publicationRevision);
  expect(BigInt(final.publicationRevision)).toBeGreaterThan(revision + 2n);
  const uri = 'data:image/webp;base64,first', secondUri = 'data:image/webp;base64,second';
  const {naverParsed} = await import('../auth/naver-direct-test-fixtures');
  const {instance} = await controller(naverParsed());
  vi.useFakeTimers();
  vi.setSystemTime(Date.parse(intermediate.evaluatedAt));
  vi.stubGlobal('requestAnimationFrame', frames.request.bind(frames));
  vi.stubGlobal('cancelAnimationFrame', frames.cancel.bind(frames));
  hooks.reset();
  let current = initial;
  let releaseFirst!: (value: {kind: 'success'; value: string}) => void;
  const port = {
    query: vi.fn(async (_ids: readonly string[], projection: 'SUMMARY' | 'DETAIL') => {
      const {enrichment, ...summary} = current;
      return {kind: 'success' as const, value: {...intermediate, projection,
        evaluatedAt: new Date(Date.now()).toISOString().replace('.000Z', 'Z'),
        items: [projection === 'DETAIL' ? {...summary, enrichment} : summary]}};
    }),
    image: vi.fn(async (_id: string, photo: {id: string}, _signal: AbortSignal) =>
      photo.id === first.id ? new Promise<{kind: 'success'; value: string}>(resolve => {releaseFirst = resolve;})
        : {kind: 'success' as const, value: secondUri}),
    refresh: vi.fn(async () => ({kind: 'transport' as const})),
  };
  const client = new NativeSharedEnrichmentClient(port, Date.now);
  client.setScope(`owner/session/${intermediate.dataEpoch}`);
  const card = initial.cardId;
  const screen = () => {
    const item = client.snapshot()[card]!;
    return render(instance, client.photos([card], 'DETAIL')[card]!.images, sheet,
      item, true, `${item.incarnationId}:${item.publicationRevision}`);
  };
  const hostImage = (tree: unknown, source: string) => elements(tree, node => node.props.source?.uri === source)[0]!;
  try {
    client.watch([card], 'SUMMARY');
    client.watch([card], 'DETAIL');
    await flush();
    expect(renderedText(screen())).toContain('김치찌개');
    expect(client.photos([card], 'SUMMARY')[card]!.images).toEqual([]);
    // The controller captures the first and final wire responses. Replay the two intermediate changes separately.
    current = {...initial, publicationRevision: String(revision + 1n), enrichment: final.enrichment};
    await vi.advanceTimersByTimeAsync(2000);
    expect(renderedText(screen())).toContain(final.enrichment!.graph.description!.text);
    current = {...current, publicationRevision: String(revision + 2n), images: final.images};
    await vi.advanceTimersByTimeAsync(2000);
    const firstRequests = port.image.mock.calls.filter(([, photo]) => photo.id === first.id);
    expect(firstRequests).toHaveLength(1);
    expect(firstRequests[0]![2].aborted).toBe(false);
    releaseFirst({kind: 'success', value: uri});
    await flush();
    const before = screen();
    const beforeImage = hostImage(before, uri);
    beforeImage.props.onLoad();
    const loaded = screen();
    expect(client.snapshot()[card]!.cacheState).toBe('REFRESHING');
    expect(client.photos([card], 'SUMMARY')[card]!.images[0]!.url).toBe(uri);
    const pager = elements(loaded, node => node.props.accessibilityLabel === '사진 갤러리')[0]!;
    pager.props.onAccessibilityAction({nativeEvent: {actionName: 'increment'}});
    expect(elements(screen(), node => node.props.accessibilityLabel === '사진 갤러리')[0]!.props.accessibilityValue.now).toBe(2);
    expect(hostImage(screen(), secondUri)).toBeDefined();
    current = final;
    await vi.advanceTimersByTimeAsync(2000);
    expect(client.snapshot()[card]!.cacheState).toBe('FRESH');
    expect(port.image.mock.calls.filter(([, photo]) => photo.id === first.id)).toHaveLength(1);
    const afterImage = hostImage(screen(), uri);

    // Give the real image component its own hook state, as on the device.
    const {ContentImage} = await vi.importActual<typeof import('../../components/ui/content-image')>('../../components/ui/content-image');
    hooks.reset();
    const renderImage = (image: TestElement) => hooks.render(() => expand(ContentImage({
      ...image.props, uri: image.props.uri, onLoad: undefined, onError: undefined,
    })));
    hostImage(renderImage(beforeImage), uri).props.onLoad();
    expect(hostImage(renderImage(beforeImage), uri).props.style).toContainEqual({opacity: 1});
    expect(hostImage(renderImage(afterImage), uri).props.style).toContainEqual({opacity: 1});
  } finally {
    client.setScope(null);
    instance.dispose();
    hooks.reset();
    frames.pending.clear();
    vi.useRealTimers();
    vi.unstubAllGlobals();
  }
});
