import {describe,it,expect,vi} from 'vitest';
import {NaverDirectVisibility,naverPublicationCurrent} from './naver-direct-visibility';
import {naverLibrary,naverCardId as id} from './naver-direct-test-fixtures';
describe('immutable card publication barriers',()=>{
  it('suppresses only derived detail/library and leaves independent images; cannot bless old cached stamps',()=>{
    const change=vi.fn(), store=new NaverDirectVisibility(change), start=store.snapshot('owner:profile:v2:on');
    const oldDetail=store.stamp('detail',[id]), oldImages=store.stamp('images',[id]), oldList=store.stamp('library',[id]);
    store.accept(start,id,'detail',true);const suppressed=store.snapshot(start.context);
    expect(naverPublicationCurrent(suppressed,oldDetail,id)).toBe(false);expect(naverPublicationCurrent(suppressed,oldList,id)).toBe(false);
    expect(naverPublicationCurrent(suppressed,oldImages,id)).toBe(true);
    store.accept(start,id,'detail',true);expect(change).toHaveBeenCalledOnce();
    expect(store.accept(start,id,'detail',false)).toBe(false);
    expect(store.accept(suppressed,id,'detail',false)).toBe(true);
    store.accept(start,id,'detail',true);
    expect(naverPublicationCurrent(store.snapshot(start.context),store.stamp('detail',[id]),id)).toBe(true);
    expect(naverPublicationCurrent(store.snapshot(start.context),oldDetail,id)).toBe(false);
    expect(naverPublicationCurrent(store.snapshot(start.context),store.stamp('detail',[id]),id)).toBe(true);
  });
  it('sanitizes late list fields while preserving base values and lets fresh private keywords return',()=>{
    const store=new NaverDirectVisibility(()=>{}), start=store.snapshot('a');
    const list=naverLibrary();list.items[0]!.displayKeywords=['old'];list.items[0]!.keywordCount=1;
    store.accept(start,id,'detail',true);
    const result=store.library(start,list);expect(result.items[0]).toMatchObject({displayName:list.items[0]!.displayName,revision:list.items[0]!.revision,displayKeywords:[],keywordCount:0});
    const fresh=store.snapshot('a');expect(store.library(fresh,list).items[0]!.displayKeywords).toEqual(['old']);
    expect(store.library(start,list).items[0]!.displayKeywords).toEqual([]);
  });
  it('an empty image result invalidates previous photo responses independently',()=>{
    const store=new NaverDirectVisibility(()=>{}), start=store.snapshot('a'), old=store.stamp('images',[id]);
    store.accept(start,id,'images',true);const fresh=store.snapshot('a');
    expect(store.accept(start,id,'images',false)).toBe(false);expect(store.accept(fresh,id,'images',false)).toBe(true);
    expect(naverPublicationCurrent(store.snapshot('a'),old,id)).toBe(false);
    expect(naverPublicationCurrent(store.snapshot('b'),store.stamp('images',[id]),id)).toBe(true);
    expect(store.accept(start,id,'images',false)).toBe(false);
  });
});
