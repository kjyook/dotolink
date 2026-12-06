import {NaverDirectVisibility} from './naver-direct-visibility';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { PlaceImagesProjection, PlaceImagesReadResult } from '@pinpop/shared/place-images';
import type { ClientLibraryResponse } from '@pinpop/shared';
const foreground = vi.hoisted(() => ({ active: true, listener: (() => undefined) as () => void }));
const optionalAuth = vi.hoisted(() => ({ current: null as any }));
vi.mock('react', async (original) => {
  const actual = await original<typeof import('react')>();
  const { hooks } = await import('./place-images-lifecycle-test-support');
  return {
    ...actual,
    useState: hooks.useState.bind(hooks),
    useRef: hooks.useRef.bind(hooks),
    useMemo: hooks.useMemo.bind(hooks),
    useEffect: hooks.useEffect.bind(hooks),
    useLayoutEffect: hooks.useEffect.bind(hooks),
  };
});
vi.mock('./auth-provider', () => ({ useOptionalNativeAuthForPlaceImages: () => optionalAuth.current }));
vi.mock('react-native', () => ({
  AppState: {
    get currentState() {
      return foreground.active ? 'active' : 'background';
    },
    addEventListener: (_type: string, callback: (value: string) => void) => {
      foreground.listener = () => callback(foreground.active ? 'active' : 'background');
      return {
        remove: () => {
          foreground.listener = () => undefined;
        },
      };
    },
  },
}));
import { SavedPlaceImagesQuery as QueryComponent, type PlaceImagesClientPort } from './saved-place-images-query';
import { hooks } from './place-images-lifecycle-test-support';
import { imageTestId, imageTestValue, imageTestOrigin } from './place-images-test-fixtures';
// Traverse the profile boundary so the existing hook harness runs its child component.
function SavedPlaceImagesQuery(props: Parameters<typeof QueryComponent>[0]) {
  const element=QueryComponent(props);
  return (element.type as (props: typeof element.props) => unknown)(element.props);
}
const ids = Array.from({ length: 60 }, (_, i) => imageTestId(i + 1));
let owner: number | null, shown: PlaceImagesProjection;
let loadingCardIds: readonly string[];
let fallbackCardIds: readonly string[];
let decodeFailure: ((cardId: string, imageId: string) => void) | undefined;
const success = (selected: readonly string[], pending = false): PlaceImagesReadResult => ({
  kind: 'success',
  response: imageTestValue([...selected], pending ? 'PENDING' : 'READY'),
});
async function drain() {
  for (let i = 0; i < 30; i++) await Promise.resolve();
}
function subject(request: NonNullable<PlaceImagesClientPort['request']>, retainLoadedPhotos = false) {
  let selected = ids.slice(0, 20),
    generation = 0,
    active = true;
  const render = () =>
    hooks.render(() =>
      SavedPlaceImagesQuery({
        cardIds: selected,
        retainLoadedPhotos,
        generation,
        active,
        ownerEpoch: owner ?? 0,
        port: { ownerEpoch: owner, ready: owner !== null, currentOwner: () => owner, request },
        children: (value, _onDecodeFailure, context) => {
          shown = value;
          loadingCardIds = context?.loadingCardIds ?? [];
          fallbackCardIds = context?.fallbackCardIds ?? [];
          decodeFailure = _onDecodeFailure;
          return null;
        },
      }),
    );
  return {
    render,
    append: () => {
      selected = ids;
      render();
    },
    route: () => {
      generation++;
      render();
    },
    active: (value: boolean) => {
      active = value;
      render();
    },
  };
}
beforeEach(() => {
  hooks.reset();
  optionalAuth.current = null;
  owner = 7;
  shown = {};
  loadingCardIds = [];
  fallbackCardIds = [];
  decodeFailure = undefined;
  foreground.active = true;
  foreground.listener = () => undefined;
  vi.useFakeTimers();
  vi.setSystemTime(0);
  vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED', '1');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_IMAGES_PUBLIC_ORIGIN', imageTestOrigin);
});

describe('cold map source previews', () => {
  it('keeps previews and pagination across visibility publications and request callback changes', async () => {
    const targets = ids.slice(0, 2), pending: Array<(value: any) => void> = [];
    const callbackVersions: number[] = [];
    let version = 0, urls: Readonly<Record<string, string>> = {};
    const request = vi.fn((_query: {cursor?: string}, _auth: boolean, _signal: AbortSignal) =>
      new Promise(resolve => pending.push(resolve)));
    const callback = () => {
      const current = version;
      return (...args: Parameters<typeof request>) => { callbackVersions.push(current); return request(...args); };
    };
    const renew = () => { version++; optionalAuth.current = {...optionalAuth.current, requestSavedPlaceLibrary: callback()}; };
    const visibility = new NaverDirectVisibility(renew);
    visibility.snapshot('map');
    optionalAuth.current = {savedPlacePrincipalEpoch: 7, savedPlaceRuntimeActive: true,
      currentSavedPlacePrincipalEpoch: () => 7, placeProjectionContext: 'map',
      currentPlaceProjectionContext: () => 'map', currentNaverVisibility: () => visibility.snapshot('map'),
      requestSavedPlaceLibrary: callback()};
    const render = () => hooks.render(() => SavedPlaceImagesQuery({cardIds: targets, generation: 0,
      includeSourcePreviews: true, sourcePreviewsOnly: true,
      children: (_images, _failure, context) => {urls = context?.sourcePreviewByCardId ?? {};return null;}}));
    const accept = (index: number, cardId: string, nextCursor: string | null) => {
      const value = visibility.library(visibility.snapshot('map'), {items: [{cardId,
        thumbnail: {url: 'https://preview.example.test/'+cardId}, displayKeywords: [], keywordCount: 0}],
        page: {nextCursor}} as unknown as ClientLibraryResponse);
      pending[index]!({kind: 'success', value, publication: visibility.stamp('library', [cardId])});
    };
    render();
    expect(request).toHaveBeenCalledOnce();
    renew();render();
    expect(request.mock.calls[0]![2].aborted).toBe(false);
    expect(request).toHaveBeenCalledOnce();
    accept(0, targets[0]!, 'page-2');await drain();render();
    expect(urls).toEqual({[targets[0]!]: 'https://preview.example.test/'+targets[0]});
    expect(callbackVersions).toEqual([0, 1]);
    expect(request.mock.calls.map(call => call[0].cursor)).toEqual([undefined, 'page-2']);
    const secondSignal = request.mock.calls[1]![2];
    for (let i = 0; i < 5; i++) {renew();render();await drain();}
    expect(secondSignal.aborted).toBe(false);
    expect(request).toHaveBeenCalledTimes(2);
    expect(urls[targets[0]!]).toBe('https://preview.example.test/'+targets[0]);
    accept(1, targets[1]!, null);await drain();render();
    renew();render();
    expect(Object.keys(urls)).toEqual(targets);
    expect(request).toHaveBeenCalledTimes(2);
  });

  it('clears previews and rejects a pending old-owner completion when the principal changes', async () => {
    let epoch = 7, urls: Readonly<Record<string, string>> = {};
    const pending: Array<(value: any) => void> = [];
    const request = vi.fn((_query: unknown, _auth: boolean, _signal: AbortSignal) =>
      new Promise(resolve => pending.push(resolve)));
    const auth = () => ({savedPlacePrincipalEpoch: epoch, savedPlaceRuntimeActive: true,
      currentSavedPlacePrincipalEpoch: () => epoch, placeProjectionContext: 'map',
      currentPlaceProjectionContext: () => 'map', requestSavedPlaceLibrary: request});
    optionalAuth.current = auth();
    const render = () => hooks.render(() => SavedPlaceImagesQuery({cardIds: ids.slice(0, 1), generation: 0,
      includeSourcePreviews: true, sourcePreviewsOnly: true,
      children: (_images, _failure, context) => {urls = context?.sourcePreviewByCardId ?? {};return null;}}));
    render();epoch = 8;optionalAuth.current = auth();render();
    expect(request.mock.calls[0]![2].aborted).toBe(true);
    pending[0]!({kind: 'success', value: {items: [{cardId: ids[0], thumbnail: {url: 'https://preview.example.test/old-owner'}}], page: {nextCursor: null}}});
    await drain();render();
    expect(urls).toEqual({});
    expect(request).toHaveBeenCalledTimes(2);
  });
});
afterEach(() => {
  hooks.reset();
  vi.useRealTimers();
  vi.unstubAllEnvs();
  vi.unstubAllGlobals();
});
describe('native app-owned photo query lifecycle', () => {
  it('distinguishes an unresolved first read from retry placeholder and new appended cards', async () => {
    const pending: Array<(result: PlaceImagesReadResult) => void> = [];
    const f = subject(() => new Promise(resolve => {pending.push(resolve);}));
    f.render();
    expect(loadingCardIds).toEqual(ids.slice(0, 20));
    await drain();
    pending.shift()!({kind: 'unavailable'});
    await drain(); f.render();
    expect(shown).toEqual({});
    expect(loadingCardIds).toEqual([]);
    expect(fallbackCardIds).toEqual([]);
    f.append();
    expect(loadingCardIds).toEqual(ids.slice(20));
    await drain();
    pending.shift()!(success(ids.slice(20)));
    await drain(); f.render();
    expect(loadingCardIds).toEqual([]);
  });
  it('queries one batch per page and only new IDs on append, never on presentation rerenders', async () => {
    const request = vi.fn(async (cards: readonly string[]) => success(cards));
    const f = subject(request);
    f.render();
    await drain();
    f.render();
    expect(Object.keys(shown)).toHaveLength(20);
    f.append();
    await drain();
    f.render();
    f.render();
    expect(request.mock.calls.map((call) => call[0])).toEqual([ids.slice(0, 20), ids.slice(20)]);
    expect(Object.keys(shown)).toHaveLength(60);
  });
  it('refreshes only pending cards within six dispatches / twelve seconds', async () => {
    const request = vi.fn(async (cards: readonly string[]) => success(cards, true));
    const f = subject(request);
    f.render();
    await drain();
    await vi.advanceTimersByTimeAsync(12000);
    f.render();
    expect(request).toHaveBeenCalledTimes(6);
    expect(Object.keys(shown)).toHaveLength(20);
    await vi.advanceTimersByTimeAsync(40000);
    expect(request).toHaveBeenCalledTimes(6);
  });
  it('rejects late owner/route results synchronously and after completion', async () => {
    const pending: Array<(result: PlaceImagesReadResult) => void> = [];
    const request = vi.fn(
      (_cards: readonly string[], _signal: AbortSignal) =>
        new Promise<PlaceImagesReadResult>((resolve) => {
          void _cards;
          void _signal;
          pending.push(resolve);
        }),
    );
    const f = subject(request);
    f.render();
    await drain();
    owner = 8;
    f.render();
    await drain();
    expect(request.mock.calls[0]![1].aborted).toBe(true);
    expect(shown).toEqual({});
    pending[0]!(success(ids.slice(0, 20)));
    await drain();
    f.render();
    expect(shown).toEqual({});
    f.route();
    await drain();
    pending[1]!(success(ids.slice(0, 20)));
    await drain();
    f.render();
    expect(shown).toEqual({});
    pending[2]!(success(ids.slice(0, 20)));
    await drain();
    f.render();
    expect(Object.keys(shown)).toHaveLength(20);
    owner = null;
    f.render();
    expect(shown).toEqual({});
  });
  it('aborts background requests and cannot reset a spent budget by resuming', async () => {
    const request = vi.fn(
      (_cards: readonly string[], _signal: AbortSignal) =>
        new Promise<PlaceImagesReadResult>(() => {
          void _cards;
          void _signal;
        }),
    );
    const f = subject(request);
    f.render();
    await drain();
    foreground.active = false;
    foreground.listener();
    f.render();
    expect(request.mock.calls[0]![1].aborted).toBe(true);
    expect(shown).toEqual({});
    await vi.advanceTimersByTimeAsync(12000);
    foreground.active = true;
    foreground.listener();
    f.render();
    await drain();
    expect(request).toHaveBeenCalledOnce();
    f.active(false);
    expect(shown).toEqual({});
  });
  it('keeps unavailable and a non-cooperative timeout local, without retries', async () => {
    const request = vi.fn(async () => ({ kind: 'unavailable' }) as const);
    const f = subject(request);
    f.render();
    await drain();
    f.render();
    expect(shown).toEqual({});
    await vi.advanceTimersByTimeAsync(40000);
    expect(request).toHaveBeenCalledOnce();
    hooks.reset();
    const hanging = vi.fn(() => new Promise<PlaceImagesReadResult>(() => undefined));
    const h = subject(hanging);
    h.render();
    await drain();
    await vi.advanceTimersByTimeAsync(8000);
    h.render();
    expect(shown).toEqual({});
    expect(hanging).toHaveBeenCalledOnce();
  });
  it('default-off and invalid origin never issue a request', async () => {
    const request = vi.fn(async (cards: readonly string[]) => success(cards));
    vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED', '0');
    const f = subject(request);
    f.render();
    await drain();
    expect(request).not.toHaveBeenCalled();
    expect(fallbackCardIds).toEqual(ids.slice(0,20)); // Explicit feature-off keeps the existing source-only UI.
    expect(loadingCardIds).toEqual([]);
    vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED', '1');
    vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_IMAGES_PUBLIC_ORIGIN', 'http://bad.test');
    f.render();
    await drain();
    expect(request).not.toHaveBeenCalled();
    expect(shown).toEqual({});
  });
});


it('filters accepted cached photos on suppression and never re-stamps them after unhide',async()=>{
  const store=new NaverDirectVisibility(()=>{}),start=store.snapshot('context'),cardIds=[ids[0]!];
  const request=vi.fn(async()=>({...success(cardIds),publication:store.stamp('images',cardIds)}));
  const render=()=>hooks.render(()=>SavedPlaceImagesQuery({cardIds,generation:0,port:{ownerEpoch:owner,ready:true,currentOwner:()=>owner,request,
    context:'context',currentContext:()=>store.snapshot('context').context,visibility:store.snapshot('context'),currentVisibility:()=>store.snapshot('context')},
    children:value=>{shown=value;return null;}}));
  render();await drain();render();expect(shown[cardIds[0]!]).toBeDefined();
  store.accept(start,cardIds[0]!,'images',true);render();expect(shown[cardIds[0]!]).toBeUndefined();
  store.accept(store.snapshot('context'),cardIds[0]!,'images',false);render();expect(shown[cardIds[0]!]).toBeUndefined();expect(request).toHaveBeenCalledOnce();
});

it('allows legacy fallback only for accepted empty or all failed decodes, never suspended or failed metadata', async () => {
  const f=subject(async cards=>success(cards));
  f.render();await drain();f.render();
  const selected=ids[0]!;
  expect(shown[selected]!.images).toHaveLength(3);
  expect(fallbackCardIds).toEqual([]);
  for(let n=0;n<3;n++) {
    decodeFailure!(selected,shown[selected]!.images[0]!.id); f.render();
    expect(fallbackCardIds.includes(selected)).toBe(n===2);
  }
  f.active(false);
  expect(loadingCardIds).toEqual(ids.slice(0,20));
  expect(fallbackCardIds).toEqual([]);
  hooks.reset();
  const empty=subject(async cards=>({kind:'success',response:imageTestValue([...cards],'EMPTY',0)}));
  empty.render();await drain();empty.render();
  expect(fallbackCardIds).toEqual(ids.slice(0,20));
  owner=8;empty.render();
  expect(fallbackCardIds).toEqual([]);
});

it('stops the legacy pending spinner when its bounded poll budget is spent', async () => {
  const f=subject(async cards=>({kind:'success',response:imageTestValue([...cards],'PENDING',0)}));
  f.render();await drain();f.render();
  expect(loadingCardIds).toEqual(ids.slice(0,20));
  await vi.advanceTimersByTimeAsync(14000);f.render();
  expect(loadingCardIds).toEqual([]);
  expect(fallbackCardIds).toEqual([]);
});

it('recovers an evicted preview when scrolling back before a retained cursor', async () => {
  let targets=[imageTestId(1)], urls: Readonly<Record<string,string>>={};
  const all=Array.from({length:640},(_,i)=>imageTestId(i+1));
  const request=vi.fn(async (q:{cursor?:string})=> {
    const start=Number(q.cursor ?? 0), end=Math.min(start+20,all.length);
    return {kind:'success',value:{items:all.slice(start,end).map(cardId=>({cardId,thumbnail:{url:'https://preview.example.test/'+cardId}})),page:{nextCursor:end<all.length?String(end):null}}};
  });
  optionalAuth.current={savedPlacePrincipalEpoch:7,savedPlaceRuntimeActive:true,currentSavedPlacePrincipalEpoch:()=>7,placeProjectionContext:'map',currentPlaceProjectionContext:()=> 'map',requestSavedPlaceLibrary:request};
  const render=()=>hooks.render(()=>SavedPlaceImagesQuery({cardIds:targets,generation:0,includeSourcePreviews:true,sourcePreviewsOnly:true,children:(_images,_failure,context)=>{urls=context?.sourcePreviewByCardId??{};return null;}}));
  render();for(let i=0;i<20;i++)await drain();render();
  expect(urls[all[0]!]).toBeDefined();
  targets=[all[600]!];render();for(let i=0;i<100;i++)await drain();render();
  expect(urls[all[600]!]).toBeDefined();
  const forwardRequests=request.mock.calls.length;
  targets=[all[0]!];render();for(let i=0;i<100;i++)await drain();render();
  expect(urls[all[0]!]).toBeDefined();
  expect(request.mock.calls.length-forwardRequests).toBe(2); // EOF then one restart; cap evicted this card.
});

it('retains an in-flight source preview page when an overlapping demand adds one card', async () => {
 let targets=[imageTestId(1)];
 const request=vi.fn((_query:unknown,_auth:boolean,_signal:AbortSignal)=>new Promise(()=>{}));
 optionalAuth.current={savedPlacePrincipalEpoch:7,savedPlaceRuntimeActive:true,currentSavedPlacePrincipalEpoch:()=>7,placeProjectionContext:'map',currentPlaceProjectionContext:()=> 'map',requestSavedPlaceLibrary:request};
 const render=()=>hooks.render(()=>SavedPlaceImagesQuery({cardIds:targets,generation:0,includeSourcePreviews:true,sourcePreviewsOnly:true,children:()=>null}));
 render();expect(request).toHaveBeenCalledOnce();
 const signal=request.mock.calls[0]![2];targets=[imageTestId(1),imageTestId(2)];render();await drain();
 expect(signal.aborted).toBe(false);
 expect(request).toHaveBeenCalledOnce();
});

it.each([false, true])('terminates missing-card traversal across self publications with mixed demand=%s', async mixed => {
 const target=imageTestId(1),other=imageTestId(2),visibility=new NaverDirectVisibility(()=>{});
 visibility.snapshot('map');
 const request=vi.fn(async()=>{
   await Promise.resolve();
   const start=visibility.snapshot('map');
   const value=visibility.library(start,{items:[{cardId:other,thumbnail:{url:'https://preview.example.test/other'},displayKeywords:[],keywordCount:0}],page:{nextCursor:null}} as any);
   return {kind:'success',value,publication:visibility.stamp('library',[other])};
 });
 optionalAuth.current={savedPlacePrincipalEpoch:7,savedPlaceRuntimeActive:true,currentSavedPlacePrincipalEpoch:()=>7,placeProjectionContext:'map',currentPlaceProjectionContext:()=> 'map',currentNaverVisibility:()=>visibility.snapshot('map'),requestSavedPlaceLibrary:request};
 const render=()=>hooks.render(()=>SavedPlaceImagesQuery({cardIds:mixed ? [target,other] : [target],generation:0,includeSourcePreviews:true,sourcePreviewsOnly:true,children:()=>null}));
 render();await drain();
 for(let i=0;i<5;i++){render();await drain();}
 expect(request).toHaveBeenCalledOnce();
});

it('retains authorized photos during a new Archive generation then accepts the replacement', async () => {
  let release!: (value: PlaceImagesReadResult) => void;
  const request = vi.fn().mockImplementationOnce(async (selected) => success(selected))
    .mockImplementation(() => new Promise(resolve => {release = resolve;}));
  const f = subject(request, true); f.render(); await drain(); f.render();
  const initial = shown;
  expect(Object.keys(initial)).toHaveLength(20);
  f.route(); await drain(); f.render();
  expect(shown).toEqual(initial);
  release({kind:'success', response: imageTestValue(ids.slice(0,20), 'EMPTY', 0)});
  await drain(); f.render();
  expect(shown[ids[0]!]!.images).toHaveLength(0);
  owner = 8; f.render();
  expect(shown).toEqual({});
});

it('drops retained Archive images immediately when their publication is revoked', async () => {
  const id = ids[0]!;
  const store = new NaverDirectVisibility(() => {});
  store.snapshot('retention');
  let generation = 0;
  const request = vi.fn().mockImplementationOnce(async () => ({...success([id]), publication: store.stamp('images', [id])}))
    .mockImplementation(() => new Promise(() => {}));
  const render = () => hooks.render(() => SavedPlaceImagesQuery({cardIds: [id], generation,
    retainLoadedPhotos: true,
    port: {ownerEpoch: owner, ready: true, currentOwner: () => owner, context: 'retention',
      currentContext: () => 'retention', currentVisibility: () => store.snapshot('retention'), request},
    children: value => {shown = value; return null;}}));
  render(); await drain(); render();
  expect(shown[id]?.images).toHaveLength(3);
  generation++; render(); await drain(); render();
  expect(shown[id]?.images).toHaveLength(3);
  store.accept(store.snapshot('retention'), id, 'images', true); render();
  expect(shown[id]).toBeUndefined();
  store.accept(store.snapshot('retention'), id, 'images', false); render();
  expect(shown[id]).toBeUndefined();
});
