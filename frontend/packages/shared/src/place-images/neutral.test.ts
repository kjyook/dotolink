import {it,expect} from 'vitest';
import {parseNeutralPlaceImagesResponse,parseNeutralPlaceImagesProblem} from './neutral';
const epoch='00000000-0000-4000-8000-000000000001',origin='https://cdn.example.test';
const ids=(n:number)=>Array.from({length:n},(_,i)=>`10000000-0000-4000-8000-${String(i).padStart(12,'0')}`);
const wire=(n:number)=>JSON.stringify({schemaVersion:'pinpop-place-images.v2',dataEpoch:epoch,items:ids(n).map(cardId=>({cardId,status:'SKIPPED',images:[]}))});
it('accepts the exact one or fifty cards and rejects empty/overflow, duplicate, order and epoch',()=>{
  for(const n of [1,50])expect(parseNeutralPlaceImagesResponse(wire(n),ids(n),origin,epoch).items).toHaveLength(n);
  for(const n of [0,51])expect(()=>parseNeutralPlaceImagesResponse(wire(n),ids(n),origin,epoch)).toThrow();
  expect(()=>parseNeutralPlaceImagesResponse(wire(2),ids(2).reverse(),origin,epoch)).toThrow();
  expect(()=>parseNeutralPlaceImagesResponse(wire(1),ids(1),origin,ids(1)[0]!)).toThrow();
});
it('preserves own-origin assets from a previous run on failure, while SKIPPED is empty',()=>{
  const cardId=ids(1)[0]!,id=ids(2)[1]!,image={id,url:`${origin}/place-images/v1/${id}.webp`,width:800,height:600,order:1,label:'장소 사진 1'};
  const body=(status:string,images:unknown[])=>JSON.stringify({schemaVersion:'pinpop-place-images.v2',dataEpoch:epoch,items:[{cardId,status,images}]});
  for(const status of ['READY','FAILED','PENDING'])expect(parseNeutralPlaceImagesResponse(body(status,[image]),[cardId],origin,epoch).items[0]?.images).toHaveLength(1);
  expect(()=>parseNeutralPlaceImagesResponse(body('SKIPPED',[image]),[cardId],origin,epoch)).toThrow();
  expect(()=>parseNeutralPlaceImagesResponse(body('READY',[{...image,url:'https://source.test/raw'}]),[cardId],origin,epoch)).toThrow();
});
it('preserves all-or-nothing contract and rights failures',()=>{
 for(const [code,status] of [['PLACE_CONTRACT_REQUIRED',409],['PLACE_CONTRACT_RETIRED',410],['PLACE_DATA_EPOCH_CHANGED',410],['PLACE_DATA_RIGHTS_UNAVAILABLE',503]] as const){
   expect(parseNeutralPlaceImagesProblem(JSON.stringify({type:'https://pinpop.example/problems/place-images',title:'Place image query failed',code,status,retryable:status===503}),status).code).toBe(code);
 }
});
