import {naverExact as exact,naverList as list,naverEnum as choice,naverUuid as uuid,naverSecond as second,naverText as text,naverInvalid as invalid} from './naver-wire';
export const NAVER_DIRECT_ENRICHMENT_POLICY='naver-direct-enrichment.v1' as const;
export const NAVER_DIRECT_FIELDS=['MENU','PRICE','PARKING','BUSINESS_HOURS'] as const;
export type NaverDirectField=typeof NAVER_DIRECT_FIELDS[number];
const statuses=['PENDING','PROCESSING','RETRY_WAIT','READY','PARTIAL','FAILED','SKIPPED'] as const;
const failedReasons=['SOURCE_INCOMPLETE','IDENTITY_UNVERIFIED','ACCESS_BLOCKED','PROVIDER_UNAVAILABLE','BUDGET_EXHAUSTED','ATTEMPT_EXHAUSTED','DEADLINE','INTERNAL_FAILURE'] as const;
const skippedReasons=['STALE_TARGET','CAPABILITY_EXPIRED','OWNER_INACTIVE'] as const;
const warnings=['CONFLICT','SINGLETON_CONFLICT','REJECTED_ITEM','STAGE_FAILURE','SUPPLEMENTED','SKIPPED','NAVER_PARTIAL','SOURCE_INCOMPLETE','IDENTITY_UNVERIFIED','APPLICABILITY_UNKNOWN','SUPPLEMENT_SKIPPED','BUDGET_EXHAUSTED','OPTIONAL_MODEL_FAILED'] as const;
const links=(value:unknown,min=1,max=3):string[]=>{const ids=list(value,min,max).map(uuid);return new Set(ids).size===ids.length?ids:invalid();};
function fieldState(value:unknown){const r=exact(value,['applicability','status','factIds']);
  const applicability=choice(r.applicability,['APPLICABLE','UNKNOWN','NOT_APPLICABLE']);
  const status=choice(r.status,['PRESENT','PARTIAL','UNKNOWN','NOT_APPLICABLE']);const factIds=links(r.factIds,0,48);
  if((applicability==='NOT_APPLICABLE')!==(status==='NOT_APPLICABLE')||((status==='PRESENT'||status==='PARTIAL')?(applicability!=='APPLICABLE'||factIds.length===0):factIds.length>0))return invalid();
  return {applicability,status,factIds};
}
function origin(value:unknown):string{
  if(typeof value!=='string'||value.length>253||!/^https:\/\/(?:[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?|\[[0-9a-f:]+\])$/u.test(value))return invalid();
  // No path, query, credentials, port or uppercase origin is allowed.
  return value;
}
function optionalDescription(value:unknown,citationIds:Set<string>):{text:string;citationIds:readonly string[]}|null{
  try{
    if(value===null)return null;const r=exact(value,['text','citationIds']);const description=text(r.text,2000),refs=links(r.citationIds,1,5);
    return [...description].length<=500&&refs.every(id=>citationIds.has(id))?{text:description,citationIds:refs}:null;
  }catch{return null;}
}
export function parseNaverDirectEnrichment(value:unknown){
  const r=exact(value,['status','policyVersion','researchedAt','reason','fields','facts','citations','keywords','conflicts','warnings','description']);
  if(r.policyVersion!==NAVER_DIRECT_ENRICHMENT_POLICY)return invalid();
  const status=choice(r.status,statuses),researchedAt=r.researchedAt===null?null:second(r.researchedAt);
  const reason=r.reason===null?null:choice(r.reason,[...failedReasons,...skippedReasons]);
  const f=exact(r.fields,NAVER_DIRECT_FIELDS);
  const fields={MENU:fieldState(f.MENU),PRICE:fieldState(f.PRICE),PARKING:fieldState(f.PARKING),BUSINESS_HOURS:fieldState(f.BUSINESS_HOURS)};
  const facts=list(r.facts,0,48).map(value=>{const x=exact(value,['id','field','value','citationIds']);return {id:uuid(x.id),field:choice(x.field,NAVER_DIRECT_FIELDS),value:text(x.value,4096),citationIds:links(x.citationIds)};});
  const citations=list(r.citations,0,5).map(value=>{
    const x=exact(value,['id','sourceKind','retrievalMethod','sourceOrigin','pageDigest','observedAt','publishedAt']);
    const sourceKind=choice(x.sourceKind,['NAVER_PLACE_OBSERVATION','GENERAL_WEB_PAGE']),retrievalMethod=choice(x.retrievalMethod,['NAVER_DIRECT_HTTP','TAVILY_SEARCH','TAVILY_EXTRACT']);
    const observedAt=second(x.observedAt),publishedAt=x.publishedAt===null?null:second(x.publishedAt);
    if((sourceKind==='NAVER_PLACE_OBSERVATION')!==(retrievalMethod==='NAVER_DIRECT_HTTP')||researchedAt===null||observedAt>researchedAt||publishedAt!==null&&publishedAt>observedAt||typeof x.pageDigest!=='string'||!/^[0-9a-f]{64}$/u.test(x.pageDigest))return invalid();
    return {id:uuid(x.id),sourceKind,retrievalMethod,sourceOrigin:origin(x.sourceOrigin),pageDigest:x.pageDigest,observedAt,publishedAt};
  });
  const keywords=list(r.keywords,0,16).map(value=>{const x=exact(value,['id','text','citationIds']);return {id:uuid(x.id),text:text(x.text,64),citationIds:links(x.citationIds)};});
  const conflicts=list(r.conflicts,0,32).map(value=>{const x=exact(value,['field','alternatives','selectedValue','selectionReason']);
    const alternatives=list(x.alternatives,1,48).map(value=>{const a=exact(value,['value','citationIds']);return {value:text(a.value,4096),citationIds:links(a.citationIds)};});
    const selectedValue=x.selectedValue===null?null:text(x.selectedValue,4096),selectionReason=choice(x.selectionReason,['OFFICIAL','LATEST','SCORE','RETURN_ORDER','SINGLETON','UNRESOLVED']);
    if((selectedValue===null)!==(selectionReason==='UNRESOLVED'))return invalid();
    return {field:choice(x.field,NAVER_DIRECT_FIELDS),alternatives,selectedValue,selectionReason};
  });
  const notes=list(r.warnings,0,512).map(value=>{const w=exact(value,['code','field']);return {code:choice(w.code,warnings),field:w.field===null?null:choice(w.field,NAVER_DIRECT_FIELDS)};});
  const citationIds=new Set(citations.map(x=>x.id)),allIds=new Set([...facts,...keywords].map(x=>x.id));
  if(citationIds.size!==citations.length||allIds.size!==facts.length+keywords.length||allIds.size>48||facts.filter(x=>x.field==='MENU').length>3)return invalid();
  for(const item of [...facts,...keywords,...conflicts.flatMap(x=>x.alternatives)])if(item.citationIds.some(id=>!citationIds.has(id)))return invalid();
  const referred=new Set<string>();
  for(const field of NAVER_DIRECT_FIELDS)for(const id of fields[field].factIds){if(referred.has(id)||!facts.some(x=>x.id===id&&x.field===field))return invalid();referred.add(id);}
  if(referred.size!==facts.length||conflicts.some(x=>x.selectedValue!==null&&!facts.some(f=>f.field===x.field&&f.value===x.selectedValue)))return invalid();
  const description=optionalDescription(r.description,citationIds);
  const complete=Object.values(fields).every(f=>f.applicability==='NOT_APPLICABLE'||f.applicability==='APPLICABLE'&&f.status==='PRESENT');
  const practical=status==='READY'||status==='PARTIAL',nonterminal=status==='PENDING'||status==='PROCESSING'||status==='RETRY_WAIT';
  if((nonterminal||status==='SKIPPED')?(researchedAt!==null):(researchedAt===null))return invalid();
  if(nonterminal&&(reason!==null||notes.length>0)||status==='READY'&&(reason!==null||!complete)||status==='PARTIAL'&&(reason!=='SOURCE_INCOMPLETE'||complete)
    ||status==='FAILED'&&!(failedReasons as readonly unknown[]).includes(reason)||status==='SKIPPED'&&!(skippedReasons as readonly unknown[]).includes(reason))return invalid();
  if(practical?facts.length===0:(facts.length+citations.length+keywords.length+conflicts.length>0||description!==null||Object.values(fields).some(f=>f.applicability!=='UNKNOWN'||f.status!=='UNKNOWN')))return invalid();
  return {status,policyVersion:NAVER_DIRECT_ENRICHMENT_POLICY,researchedAt,reason,fields,facts,citations,keywords,conflicts,warnings:notes,description};
}
export type NaverDirectEnrichment=ReturnType<typeof parseNaverDirectEnrichment>;
export type NaverDirectFreshness=Readonly<{evaluatedAt:string;staleCitationIds:readonly string[]}>;
export const NAVER_DIRECT_STALE_SECONDS=2592000;
/** Pure read projection; no expiration of a stored value and no search scheduling. */
export function naverDirectStaleCitationIds(graph:NaverDirectEnrichment,evaluatedAt:string):readonly string[]{
  const now=Date.parse(second(evaluatedAt));return graph.citations.filter(c=>now-Date.parse(c.publishedAt??c.observedAt)>=NAVER_DIRECT_STALE_SECONDS*1000).map(c=>c.id);
}
export function parseNaverDirectFreshness(value:unknown,graph:NaverDirectEnrichment|null):NaverDirectFreshness|null{
  if(graph===null||graph.status!=='READY'&&graph.status!=='PARTIAL')return value===null?null:invalid();
  const r=exact(value,['evaluatedAt','staleCitationIds']),evaluatedAt=second(r.evaluatedAt),staleCitationIds=links(r.staleCitationIds,0,5);
  if(graph.researchedAt===null||evaluatedAt<graph.researchedAt||JSON.stringify(staleCitationIds)!==JSON.stringify(naverDirectStaleCitationIds(graph,evaluatedAt)))return invalid();
  return {evaluatedAt,staleCitationIds};
}
