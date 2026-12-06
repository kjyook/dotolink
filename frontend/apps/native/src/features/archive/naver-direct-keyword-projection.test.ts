import {describe, expect, it, vi} from 'vitest';
import {NaverDirectVisibility, naverPublicationCurrent} from '../auth/naver-direct-visibility';
import {naverLibrary, naverCardId as id} from '../auth/naver-direct-test-fixtures';
import {NativeArchiveListController, type NativeArchiveListRuntimePort} from './archive-controller';

const context = 'synthetic-owner:neutral-v2:direct';
const oldKeywords = ['첫 메뉴', '기존 운영시간', '만료 주차', '오래된 키워드'];
const keywords = (values: readonly string[]) => ({schemaVersion:'pinpop-saved-place-library-keywords.v1' as const,
  cardId:id, totalCount:values.length, keywords:values});
const list = (values: readonly string[]) => {
  const page = naverLibrary();
  return {...page, items:[{...page.items[0]!, cardId:id, displayKeywords:values.slice(0,3),
    keywordCount:values.length, hasAdditionalKeywords:values.length > 3}]};
};
const flush = async () => {for(let i=0;i<12;i++) await Promise.resolve();};

describe('authoritative Naver library keyword publication', () => {
  for(const background of [false,true]) for(const late of [false,true]) for(const replacement of [[],['새 개인 키워드'],[...oldKeywords.slice(0,3),'갱신된 네번째 키워드']]) {
    it(`${background?'reloads':'invalidates'} ${late?'late':'cached'} expanded keywords after a ${background?'foreground revalidation':'manual read'} of ${replacement.length} keywords`,async()=>{
      let controller:NativeArchiveListController | undefined;
      const store = new NaverDirectVisibility(()=>controller?.applyNaverVisibility(store.snapshot(context)));
      store.snapshot(context);
      let refreshed = false, release:()=>void = ()=>{};
      const port:NativeArchiveListRuntimePort = {
        currentNaverVisibility:()=>store.snapshot(context),
        list:vi.fn<NativeArchiveListRuntimePort['list']>(async()=>{
          const start=store.snapshot(context), value=store.library(start,list(refreshed?replacement:oldKeywords));
          return {kind:'success',value,publication:store.stamp('library',[id])};
        }),
        keywords:vi.fn<NativeArchiveListRuntimePort['keywords']>(async()=>{
          const start=store.snapshot(context);
          const values = refreshed ? replacement : oldKeywords;
          if(late && !refreshed) await new Promise<void>(resolve=>{release=resolve;});
          return {kind:'success',value:store.keywords(start,keywords(values)),publication:store.stamp('library',[id])};
        }),
        favorite:async()=>({kind:'transport',outcomeUnknown:false}),remove:async()=>({kind:'transport',outcomeUnknown:false}),
        recoverAuth:async()=>false,confirmSession:async()=>false,requestAuthHandoff:async()=>{},now:()=>0,createIdempotencyKey:async()=>id,
      };
      controller=new NativeArchiveListController(7,port);controller.setVisible(true);await flush();
      const expanded=controller.openKeywords(id);await flush();
      if(!late) expect(controller.snapshot().keywords).toMatchObject({keywords:oldKeywords});
      refreshed=true;
      if(background) controller.revalidateShared(); else controller.refresh();
      await flush();release();await expanded;await flush();
      expect(controller.snapshot().items[0]!.displayKeywords).toEqual(replacement.slice(0,3));
      expect(controller.snapshot().keywords).toMatchObject(keywords(background ? replacement : []));
      expect(controller.snapshot().items[0]!.displayName).toBe(list(oldKeywords).items[0]!.displayName);
      expect(port.list).toHaveBeenCalledTimes(2);
      expect(port.keywords).toHaveBeenCalledTimes(background ? 2 : 1);
      controller.dispose();
    });
  }
  it('compares full keywords with the same top-three/count list projection and fences a later removal',()=>{
    const store=new NaverDirectVisibility(()=>{});let start=store.snapshot(context);
    store.library(start,list(oldKeywords));const stamp=store.stamp('library',[id]);start=store.snapshot(context);
    expect(store.keywords(start,keywords(oldKeywords)).keywords).toEqual(oldKeywords);
    expect(naverPublicationCurrent(store.snapshot(context),stamp,id)).toBe(true);
    store.keywords(start,keywords([]));
    expect(naverPublicationCurrent(store.snapshot(context),stamp,id)).toBe(false);
    expect(store.library(start,list(oldKeywords)).items[0]!.displayKeywords).toEqual([]);
    const fresh=store.snapshot(context);store.library(fresh,list(['개인 메모']));
    expect(store.keywords(fresh,keywords(oldKeywords)).keywords).toEqual([]);
  });
});
