import {describe,it,expect} from 'vitest';
import fixtures from './fixtures/naver-direct-result-cases.json';
import {parseNaverDirectEnrichment,parseNaverDirectFreshness,naverDirectStaleCitationIds} from './naver-direct';
import {decodeNaverDirectJson,NaverDirectBodyBuffer,encodeNaverDirectJsonText} from './naver-wire';
describe('neutral practical graph parity',()=>{
  for(const row of fixtures.valid)it(`accepts ${row.name}`,()=>expect(parseNaverDirectEnrichment(row.result).status).toBe(row.result.status));
  for(const row of fixtures.invalid)it(`rejects ${row.name}`,()=>expect(()=>parseNaverDirectEnrichment(row.result)).toThrow());
  it('isolates malformed optional prose without accepting an invalid graph',()=>{
    for(const description of [{},{text:' ',citationIds:[]},{text:'소개',citationIds:['00000000-0000-4000-8000-000000000000']},{text:'a'.repeat(501),citationIds:[fixtures.ready.citations[0]!.id]}]){
      expect(parseNaverDirectEnrichment({...fixtures.ready,description}).description).toBeNull();
      expect(()=>parseNaverDirectEnrichment({...fixtures.ready,status:'FAILED',description})).toThrow();
    }
  });
  it('accepts the additive Naver 500 codepoint/2000 byte boundary and isolates oversized optional text',()=>{
    const refs=[fixtures.ready.citations[0]!.id];
    for(const text of ['가'.repeat(201),'😀'.repeat(500)])expect(parseNaverDirectEnrichment({...fixtures.ready,description:{text,citationIds:refs}}).description?.text).toBe(text);
    const graph=parseNaverDirectEnrichment({...fixtures.ready,description:{text:'😀'.repeat(501),citationIds:refs}});
    expect(graph.description).toBeNull();expect(graph.facts).toEqual(fixtures.ready.facts);expect(graph.status).toBe('READY');
  });
  it('computes exact ordered 30 day subset using publication before observation',()=>{
    const raw={...fixtures.ready,citations:fixtures.ready.citations.map(c=>({...c,publishedAt:'2026-09-17T00:00:00Z'}))};const graph=parseNaverDirectEnrichment(raw),id=graph.citations[0]!.id;
    expect(naverDirectStaleCitationIds(graph,'2026-10-16T23:59:59Z')).toEqual([]);
    expect(parseNaverDirectFreshness({evaluatedAt:'2026-10-17T00:00:00Z',staleCitationIds:[id]},graph)?.staleCitationIds).toEqual([id]);
    for(const staleCitationIds of [[],[id,id],['00000000-0000-4000-8000-000000000000']])expect(()=>parseNaverDirectFreshness({evaluatedAt:'2026-10-17T00:00:00Z',staleCitationIds},graph)).toThrow();
    expect(()=>parseNaverDirectFreshness(null,graph)).toThrow();
    expect(parseNaverDirectFreshness(null,null)).toBeNull();
    expect(()=>parseNaverDirectFreshness({evaluatedAt:'2026-10-16T23:59:59Z',staleCitationIds:[]},graph)).toThrow();
    expect(graph.status).toBe('READY');expect(graph.keywords).toHaveLength(1);
  });
  it('rejects duplicate keys, escaped duplicate keys, nonfinite, invalid UTF8 and lone surrogate JSON',()=>{
    for(const raw of ['{"x":1,"x":2}','{"x":1,"\\u0078":2}','{"x":1e400}','{"x":"\\ud800"}','\ufeff{}','{}{}'])expect(()=>decodeNaverDirectJson(raw,100)).toThrow();
    expect(()=>decodeNaverDirectJson(Uint8Array.of(0xc0,0x80),100)).toThrow();
  });
  it('caps chunks even for missing or understated Content-Length, without IO',()=>{
    for(const header of [null,'1','10']){const body=new NaverDirectBodyBuffer(10,header);body.append(encodeNaverDirectJsonText('1234567890'));expect(body.finish()).toHaveLength(10);expect(()=>body.append(Uint8Array.of(32))).toThrow();expect(()=>body.finish()).toThrow();}
    for(const header of ['11','-1','x','1,1','1.0','01',''])expect(()=>new NaverDirectBodyBuffer(10,header)).toThrow();
  });
});
