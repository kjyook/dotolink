import {describe, it, expect} from 'vitest';
import {parseNaverPracticalDetails} from './practical-details';
const ids=Array.from({length:8},(_,i)=>`10000000-0000-4000-8000-${String(i+1).padStart(12,'0')}`);
const state=(factIds: readonly string[])=>({applicability:'APPLICABLE' as const,status:'PRESENT' as const,factIds:[...factIds]});
const graph={fields:{MENU:state([ids[0]!]),PRICE:state(ids.slice(1,5)),BUSINESS_HOURS:state([ids[5]!]),PARKING:state([ids[6]!] )}};
describe('optional structured practical rows',()=>{
 it.each([0,1,3,4])('preserves %s prices independently of representative menu names',count=>{
  const prices=Array.from({length:count},(_,i)=>({factId:ids[i+1],menuName:'대표 밖 메뉴'+i,priceText:['시가','소 25,000 / 대 35,000','1인 7.0','변동'][i]}));
  const result=parseNaverPracticalDetails({PRICE:prices,MENU:[{factId:ids[0],menuName:'대표 메뉴'}]},graph);
  expect(result.PRICE??[]).toHaveLength(count);expect(result.MENU).toEqual([{factId:ids[0],menuName:'대표 메뉴'}]);
  if(count===4)expect(result.PRICE?.[3]).toEqual(prices[3]);
 });
 it('omits only bad rows and cross-field references, keeping useful labels and conditions',()=>{
  const result=parseNaverPracticalDetails({PRICE:[null,{factId:ids[0],menuName:'잘못된 필드',priceText:'시가'},{factId:ids[1],menuName:'정상',priceText:'1인 7.0'},{factId:ids[2],menuName:false,priceText:'변동'}],
   BUSINESS_HOURS:[{factId:ids[5],label:'월~금',value:'11:00~21:00'}],PARKING:[{factId:ids[6],label:'무료 조건',value:'평일 식사 시 1시간 무료'}]},graph);
  expect(result.PRICE).toEqual([{factId:ids[1],menuName:'정상',priceText:'1인 7.0'}]);expect(result.BUSINESS_HOURS?.[0]).toMatchObject({label:'월~금',value:'11:00~21:00'});expect(result.PARKING?.[0]).toMatchObject({value:'평일 식사 시 1시간 무료'});
 });
 it('keeps absent and malformed optional structures empty without a new request',()=>{for(const input of [undefined,null,7,[],{PRICE:false}])expect(parseNaverPracticalDetails(input,graph)).toEqual({});});
});
