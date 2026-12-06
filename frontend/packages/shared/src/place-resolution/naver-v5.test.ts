import {utf8ByteLength} from "../extraction/code-points";
import {readFileSync} from "node:fs";
import {describe,it,expect} from "vitest";
import {parseLegacyNeutralExtractionSelection as parseNeutralExtractionSelection} from "../extraction-job/legacy-neutral-selection";
import {parseNaverPlaceCandidateResolutionV5,parseNaverFullLookup} from "./naver-v5";
const id="11111111-1111-4111-8111-111111111111";
function naverReady() {
 const v=JSON.parse(readFileSync(new URL("../../../../../backend/src/test/resources/place-resolution/contract/place-resolution-ready-address-hint.json",import.meta.url),{encoding:"utf8"}));
 v.schemaVersion="instagram-place-candidate-resolution.v5";v.processingPolicy="PUBLIC_URL_SOURCE_ENTRY_ADDRESS_RECOVERY_V1";v.profile="NAVER_V1";v.dataEpoch=id;
 v.contextExtraction.origin="GEMINI_CURRENT_REQUEST";v.document.provenance.profileVersion="apify-instagram-caption-public-derived-cache-v1";
 v.lookupDiagnostic=null;
 v.sourcePresentation={status:"NOT_STATED",title:null,tags:[]};v.recovery={reason:"NONE",nextAction:"NONE"};
 for(const p of v.places){p.identityKind="NAMED";p.sourceInformation=null;p.recovery={reason:"NONE",nextAction:"NONE"};p.lookup.regionPolicyVersion="korean-admin-region-v2";p.lookup.diagnostic=null;
 p.lookup.candidates=[{candidateId:"candidate-1",sourceEntryId:p.placeContextId,name:"카페 핀팝",providerCategoryRaw:null,libraryCategory:"OTHER",categoryPolicyVersion:"saved-place-library-category.v2",roadAddress:"서울 마포구 백범로 12",lotAddress:null,regionMatch:"NOT_CONSTRAINED",floorUnitMatch:{floor:"NOT_CONSTRAINED",unit:"NOT_CONSTRAINED"},coordinate:null,externalAlias:null,websiteUrl:null,observedPlaceUrl:null,savedCardId:null,identitySelection:"NEW",identityOptions:[],mapAction:{provider:"NAVER",mode:"SEARCH",provenance:"NAME_ADDRESS",url:"https://map.naver.com/p/search/"+encodeURIComponent("카페 핀팝 서울 마포구 백범로 12")},evidenceKind:"NAVER_LOCAL",observationDigest:"a".repeat(64),rightsProfileId:"profile-1",dataEpoch:id}];}
 return v;
}
function failedLookup(code:string,retryable:boolean,status="FAILED",reasonCode="PLACE_PROVIDER_FAILED") {
 return {status,reasonCode,warningCodes:[],retryable,observedCount:0,retainedCount:0,rejectedCount:0,regionPolicyVersion:"korean-admin-region-v2",rejectionReasonCounts:{regionAddressConflict:0,regionMismatch:0,regionUnverifiable:0,malformedDocument:0,duplicateProviderId:0,invalidPlaceUrl:0},requiresSelection:false,candidates:[],diagnostic:{schemaVersion:"place-provider-diagnostic.v1",stage:code==="RATE_LIMITED"?"NAVER_GEOCODE":"NAVER_LOCAL",code,retryable}};
}
const proof="ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA";
function jobFor(result:any,dataEpoch=id) {
 const count=result.places.reduce((n:number,p:any)=>n+p.lookup.candidates.length,0);
 const failure=result.places.find((p:any)=>["FAILED","TIMED_OUT","RATE_LIMITED"].includes(p.lookup.status))?.lookup.diagnostic??null;
 return {schemaVersion:"extraction-job.v2",profile:"NAVER_V1",dataEpoch,jobId:result.jobId,status:count>0?"READY":failure?"FAILED":"NO_CANDIDATE",revision:4,notificationRevision:2,createdAt:"2026-10-01T00:00:00Z",processingDeadlineAt:"2026-10-01T00:15:00Z",expiresAt:"2026-10-02T00:00:00Z",completedAt:"2026-10-01T00:01:00Z",failureCode:count===0&&failure?"PLACE_PROVIDER_UNAVAILABLE":null,retryable:count===0&&failure?failure.retryable:false,candidateCount:count>0?count:null,dismissed:false,failureDiagnostic:count===0?failure:null};
}
function wrapResult(result:any,dataEpoch=id){return {schemaVersion:"extraction-job-selection.v3",profile:"NAVER_V1",dataEpoch,job:jobFor(result,dataEpoch),result};}
function resume(root=naverReady()) {
 const result={schemaVersion:"extraction-job-selection.v3",jobId:id,resultRevision:1,expiresAt:"2026-10-02T00:00:00Z",source:{platform:"INSTAGRAM",normalizedUrl:"https://www.instagram.com/p/DemoPlace0X/",resolvedContentType:"POST",previewImageUrl:null,title:"게시글",tags:[]},places:root.places.map((p:any)=>({...p,...Object.fromEntries(["placeName","branchHint","regionHint","addressHint","contextHint"].map(k=>[k,{value:p[k].value,warningCodes:p[k].warningCodes}]))})),lookupDiagnostic:root.lookupDiagnostic,saveProof:proof,saveProofExpiresAt:"2026-10-01T00:10:00Z",recovery:root.recovery};
 return wrapResult(result);
}
describe("Naver v5 strict profile and neutral lookup",()=>{
 it("preserves provider-free source terminal envelopes with a new profile/epoch",()=>{
  const old=JSON.parse(readFileSync(new URL("./fixtures/place-resolution-v3-disabled-cache.json",import.meta.url),{encoding:"utf8"}));
  const root={...old,schemaVersion:"instagram-place-candidate-resolution.v5",processingPolicy:"PUBLIC_URL_SOURCE_ENTRY_ADDRESS_RECOVERY_V1",profile:"NAVER_V1",dataEpoch:id,lookupDiagnostic:null,recovery:{reason:"NONE",nextAction:"NONE"}};
  expect(parseNaverPlaceCandidateResolutionV5(root).places).toEqual([]);expect(()=>parseNaverPlaceCandidateResolutionV5({...root,profile:"QUALITY_V2"})).toThrow();expect(()=>parseNaverPlaceCandidateResolutionV5({...root,schemaVersion:old.schemaVersion})).toThrow();
 });
 it("preserves partition counts and forbids mixing failure with empty",()=>{
  const root={status:"NO_CANDIDATE",reasonCode:"PROVIDER_ZERO_RESULTS",warningCodes:[],retryable:false,observedCount:0,retainedCount:0,rejectedCount:0,regionPolicyVersion:"korean-admin-region-v2",rejectionReasonCounts:{regionAddressConflict:0,regionMismatch:0,regionUnverifiable:0,malformedDocument:0,duplicateProviderId:0,invalidPlaceUrl:0},requiresSelection:false,candidates:[],diagnostic:null};
  expect(parseNaverFullLookup(root).reasonCode).toBe("PROVIDER_ZERO_RESULTS");expect(()=>parseNaverFullLookup({...root,reasonCode:"KAKAO_ZERO_RESULTS"})).toThrow();expect(()=>parseNaverFullLookup({...root,observedCount:1})).toThrow();
 });

 it("keeps region-unverifiable candidates selectable instead of counting them as rejected",()=>{
  const root=naverReady();root.places[0].lookup.candidates[0].regionMatch="UNVERIFIABLE";
  expect(parseNaverPlaceCandidateResolutionV5(root).places[0]?.lookup.candidates[0]?.regionMatch).toBe("UNVERIFIABLE");
  expect(parseNeutralExtractionSelection(resume(root)).places[0]?.lookup.candidates[0]?.regionMatch).toBe("UNVERIFIABLE");
  const retained=root.places[0].lookup;
  const empty={...retained,status:"NO_CANDIDATE",reasonCode:"NO_REGION_MATCH",candidates:[],retainedCount:0,rejectedCount:1,requiresSelection:false,rejectionReasonCounts:{...retained.rejectionReasonCounts,regionUnverifiable:1}};
  expect(()=>parseNaverFullLookup(empty)).toThrow();
  expect(()=>parseNaverFullLookup({...retained,observedCount:2,rejectedCount:1,rejectionReasonCounts:empty.rejectionReasonCounts})).toThrow();
  for(const cause of ["regionAddressConflict","regionMismatch"]){
   const reasons={...retained.rejectionReasonCounts,[cause]:1};
   expect(parseNaverFullLookup({...empty,rejectionReasonCounts:reasons}).reasonCode).toBe("NO_REGION_MATCH");
  }
 });
 it.each([
  ["AUTHENTICATION_FAILED",false,"FAILED","PLACE_PROVIDER_FAILED"],
  ["TRANSPORT_ERROR",true,"FAILED","PLACE_PROVIDER_FAILED"],
  ["TRANSPORT_TIMEOUT",true,"TIMED_OUT","PLACE_PROVIDER_TIMEOUT"],
  ["RATE_LIMITED",true,"RATE_LIMITED","PLACE_PROVIDER_RATE_LIMITED"],
 ])("rejects READY when every lookup failed (%s)",(code,retryable,status,reasonCode)=>{
  const root=naverReady();root.places[0].lookup=failedLookup(code as string,retryable as boolean,status as string,reasonCode as string);root.lookupDiagnostic=root.places[0].lookup.diagnostic;root.saveProof=null;root.warningCodes=["SOME_LOOKUPS_FAILED"];
  expect(()=>parseNaverPlaceCandidateResolutionV5(root)).toThrow();
  Object.assign(root,{status,reasonCode,retryable});expect(parseNaverPlaceCandidateResolutionV5(root).status).toBe(status);
  expect(()=>parseNaverPlaceCandidateResolutionV5({...root,retryable:!retryable})).toThrow();
 });
 it("preserves successful, partial and declared-count aggregation precedence",()=>{
  const root=naverReady();expect(parseNaverPlaceCandidateResolutionV5(root).status).toBe("READY");
  const second=JSON.parse(JSON.stringify(root.places[0]));second.placeContextId="pc-2";second.lookup=failedLookup("TRANSPORT_ERROR",true);root.places.push(second);root.lookupDiagnostic=second.lookup.diagnostic;root.warningCodes=["SOME_CANDIDATES_UNVERIFIED","SOME_LOOKUPS_FAILED"];
  expect(()=>parseNaverPlaceCandidateResolutionV5(root)).toThrow();Object.assign(root,{status:"PARTIAL",reasonCode:"MIXED_PLACE_RESULTS",retryable:true});expect(parseNaverPlaceCandidateResolutionV5(root).status).toBe("PARTIAL");
  root.document.caption.text+=" 3곳";root.document.caption.byteLength=utf8ByteLength(root.document.caption.text);const start=Array.from(root.document.caption.text).length-2;root.collectionContext.declaredPlaceCount={value:3,evidence:{channel:"CAPTION",quote:"3곳",startCodePoint:start,endCodePoint:start+2},warningCodes:[]};root.collectionContext.multiPlaceIntent={...root.collectionContext.declaredPlaceCount,value:true};root.contextExtraction.status="PARTIAL";root.contextExtraction.reasonCode="DECLARED_COUNT_SHORTFALL";root.reasonCode="DECLARED_COUNT_SHORTFALL";root.recovery={reason:"SOURCE_INCOMPLETE",nextAction:"SEARCH"};
  expect(parseNaverPlaceCandidateResolutionV5(root).reasonCode).toBe("DECLARED_COUNT_SHORTFALL");expect(()=>parseNaverPlaceCandidateResolutionV5({...root,recovery:{reason:"NONE",nextAction:"NONE"}})).toThrow();
  expect(()=>parseNaverPlaceCandidateResolutionV5({...root,reasonCode:"MIXED_PLACE_RESULTS"})).toThrow();
 });
 it("keeps retained failure selections and source hints without a fake candidate",()=>{
  const field=(value:string|null)=>({value,warningCodes:[]});const diagnostic={schemaVersion:"place-provider-diagnostic.v1",stage:"NAVER_LOCAL",code:"AUTHENTICATION_FAILED",retryable:false};
  const lookup={status:"FAILED",reasonCode:"PLACE_PROVIDER_FAILED",warningCodes:[],retryable:false,observedCount:0,retainedCount:0,rejectedCount:0,regionPolicyVersion:"korean-admin-region-v2",rejectionReasonCounts:{regionAddressConflict:0,regionMismatch:0,regionUnverifiable:0,malformedDocument:0,duplicateProviderId:0,invalidPlaceUrl:0},requiresSelection:false,candidates:[],diagnostic};
  const source={platform:"INSTAGRAM",normalizedUrl:"https://www.instagram.com/p/DemoPlace0X/",resolvedContentType:"POST",previewImageUrl:null,title:"게시글",tags:[]};
  const result={schemaVersion:"extraction-job-selection.v3",jobId:id,resultRevision:1,expiresAt:"2026-10-02T00:00:00Z",source,places:[{placeContextId:"pc-1",placeName:field("헤이트커피"),branchHint:field(null),regionHint:field("대구 중구"),addressHint:field(null),contextHint:field(null),effectiveRegion:null,regionStatus:"MISSING",lookup,identityKind:"NAMED",sourceInformation:null,recovery:{reason:"NONE",nextAction:"NONE"}}],lookupDiagnostic:diagnostic,saveProof:null,saveProofExpiresAt:null,recovery:{reason:"NONE",nextAction:"NONE"}};
  const wrapper=wrapResult(result);expect(parseNeutralExtractionSelection(wrapper).places[0]?.placeName.value).toBe("헤이트커피");for(const dataEpoch of ["11111111-1111-1111-8111-111111111111","11111111-1111-7111-8111-111111111111"])expect(parseNeutralExtractionSelection({...wrapper,dataEpoch,job:{...wrapper.job,dataEpoch}}).dataEpoch).toBe(dataEpoch);expect(()=>parseNeutralExtractionSelection({...wrapper,dataEpoch:"broken"})).toThrow();expect(()=>parseNeutralExtractionSelection({...wrapper,profile:"QUALITY_V2"})).toThrow();
 });

 it("uses the synchronous lookup recovery tuples after a stored-result resume",()=>{
  const field=(value:string|null)=>({value,warningCodes:[]});const ready=naverReady();
  const place={placeContextId:"pc-1",placeName:field("헤이트커피"),branchHint:field(null),regionHint:field(null),addressHint:field(null),contextHint:field(null),effectiveRegion:null,regionStatus:"MISSING",lookup:ready.places[0].lookup,identityKind:"NAMED",sourceInformation:null,recovery:{reason:"NONE",nextAction:"NONE"}};
  const result={schemaVersion:"extraction-job-selection.v3",jobId:id,resultRevision:1,expiresAt:"2026-10-02T00:00:00Z",source:{platform:"INSTAGRAM",normalizedUrl:"https://www.instagram.com/p/DemoPlace0X/",resolvedContentType:"POST",previewImageUrl:null,title:"게시글",tags:[]},places:[place],lookupDiagnostic:null,saveProof:"ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA",saveProofExpiresAt:"2026-10-01T00:10:00Z",recovery:{reason:"NONE",nextAction:"NONE"}};
  const wrapper=wrapResult(result);
  expect(parseNeutralExtractionSelection(wrapper).places[0]?.recovery.reason).toBe("NONE");
  for(const recovery of [{reason:"NO_CANDIDATE_FOUND",nextAction:"SEARCH"},{reason:"SOURCE_INCOMPLETE",nextAction:"SEARCH"},{reason:"NEEDS_USER_INPUT",nextAction:"SEARCH"}])expect(()=>parseNeutralExtractionSelection({...wrapper,result:{...result,places:[{...place,recovery}]}})).toThrow();
  const choose={...place.lookup,candidates:place.lookup.candidates.map((c:Record<string,unknown>)=>({...c,identitySelection:"CHOOSE_EXISTING_OR_NEW",identityOptions:[{placeId:id,cardId:id,revision:1,name:"카페 핀팝",address:"서울 마포구 백범로 12"}]}))};
  const selection={reason:"NEEDS_USER_INPUT",nextAction:"SELECT"};
  expect(parseNeutralExtractionSelection({...wrapper,result:{...result,recovery:selection,places:[{...place,lookup:choose,recovery:selection}]}}).places[0]?.recovery.nextAction).toBe("SELECT");
  expect(()=>parseNeutralExtractionSelection({...wrapper,result:{...result,places:[{...place,lookup:choose}]}})).toThrow();
  for(const identitySelection of ["NEW","EXACT"]){const lookup={...place.lookup,candidates:place.lookup.candidates.map((c:Record<string,unknown>)=>({...c,identitySelection}))};expect(parseNeutralExtractionSelection({...wrapper,result:{...result,recovery:selection,places:[{...place,lookup,recovery:selection}]}}).places[0]?.recovery.nextAction).toBe("SELECT");}
  const sync=naverReady();sync.places[0].lookup=choose;expect(()=>parseNaverPlaceCandidateResolutionV5(sync)).toThrow();sync.places[0].recovery=selection;sync.recovery=selection;expect(parseNaverPlaceCandidateResolutionV5(sync).places[0]?.recovery.nextAction).toBe("SELECT");
  for(const identitySelection of ["NEW","EXACT"]){const single=naverReady();single.places[0].lookup.candidates[0].identitySelection=identitySelection;single.places[0].recovery=selection;single.recovery=selection;expect(parseNaverPlaceCandidateResolutionV5(single).places[0]?.recovery.nextAction).toBe("SELECT");}
  const empty={...place.lookup,status:"NO_CANDIDATE",reasonCode:"PROVIDER_ZERO_RESULTS",candidates:[],observedCount:0,retainedCount:0,rejectedCount:0,requiresSelection:false};
  for(const [lookup,recovery] of [[empty,{reason:"NO_CANDIDATE_FOUND",nextAction:"SEARCH"}],[{...empty,status:"SOURCE_INCOMPLETE",reasonCode:"QUERY_TOO_LONG"},{reason:"SOURCE_INCOMPLETE",nextAction:"SEARCH"}],[failedLookup("TRANSPORT_ERROR",true),{reason:"NONE",nextAction:"NONE"}]] as const){
   const restored=wrapResult({...result,lookupDiagnostic:lookup.diagnostic,saveProof:null,saveProofExpiresAt:null,recovery,places:[{...place,lookup,recovery}]});
   expect(parseNeutralExtractionSelection(restored).places).toHaveLength(1);
   if(lookup.status==="SOURCE_INCOMPLETE")for(const recovery of [{reason:"NONE",nextAction:"NONE"},{reason:"NO_CANDIDATE_FOUND",nextAction:"SEARCH"}])expect(()=>parseNeutralExtractionSelection({...restored,result:{...restored.result,recovery}})).toThrow();
   for(const wrong of [{reason:"NONE",nextAction:"NONE"},{reason:"NO_CANDIDATE_FOUND",nextAction:"SEARCH"},{reason:"SOURCE_INCOMPLETE",nextAction:"SEARCH"}])if(wrong.reason!==recovery.reason)expect(()=>parseNeutralExtractionSelection({...restored,result:{...restored.result,places:[{...place,lookup,recovery:wrong}]}})).toThrow();
  }
 });

 it("requires candidate IDs unique across all source entries in sync and cold resume",()=>{
  const root=naverReady();const second=JSON.parse(JSON.stringify(root.places[0]));second.placeContextId="pc-2";second.lookup.candidates[0].sourceEntryId="pc-2";root.places.push(second);
  expect(()=>parseNaverPlaceCandidateResolutionV5(root)).toThrow();expect(()=>parseNeutralExtractionSelection(resume(root))).toThrow();
  second.lookup.candidates[0].candidateId="candidate-2";
  expect(parseNaverPlaceCandidateResolutionV5(root).places).toHaveLength(2);expect(parseNeutralExtractionSelection(resume(root)).places).toHaveLength(2);
 });
 it("validates nonnull sync and async SAVE proofs with the same canonical grammar",()=>{
  const root=naverReady();root.saveProof=proof;expect(parseNaverPlaceCandidateResolutionV5(root).saveProof).toBe(proof);expect(parseNeutralExtractionSelection(resume(root)).saveProof).toBe(proof);
  for(const bad of ["ppsp1.invalid",proof+"=",proof.slice(0,-1)+"B"]){expect(()=>parseNaverPlaceCandidateResolutionV5({...root,saveProof:bad})).toThrow();const wrapper=resume(root);wrapper.result.saveProof=bad;expect(()=>parseNeutralExtractionSelection(wrapper)).toThrow();}
 });
 it("caps the original cold-resume wrapper with individually valid bounded candidates",()=>{
  const root=naverReady();const base=root.places[0];root.places=Array.from({length:10},(_,p)=>{
   const place=JSON.parse(JSON.stringify(base));place.placeContextId=`pc-${p+1}`;place.recovery={reason:"NEEDS_USER_INPUT",nextAction:"SELECT"};
   place.lookup={...place.lookup,status:"AMBIGUOUS",observedCount:5,retainedCount:5,candidates:Array.from({length:5},(_,c)=>{
    const observed="https://map.naver.com/p/entry/place/1?pad="+"x".repeat(3800);
    return {...base.lookup.candidates[0],candidateId:`candidate-${p}-${c}`,sourceEntryId:place.placeContextId,websiteUrl:"https://example.invalid/"+"x".repeat(3800),observedPlaceUrl:observed,mapAction:{provider:"NAVER",mode:"EXACT_PLACE",provenance:"NAVER_LOCAL",url:observed}};
   })};expect(parseNaverFullLookup(place.lookup).candidates).toHaveLength(5);return place;
  });
  const wrapper=resume(root);expect(utf8ByteLength(JSON.stringify(wrapper))).toBeGreaterThan(262144);expect(()=>parseNeutralExtractionSelection(wrapper)).toThrow();
  const smaller=resume(naverReady());expect(parseNeutralExtractionSelection(smaller).places).toHaveLength(1);
 });


 it("preserves zero-dispatch and rejection-kind counts in full lookups",()=>{
  const zero={status:"NO_CANDIDATE",reasonCode:"PROVIDER_ZERO_RESULTS",warningCodes:[],retryable:false,observedCount:0,retainedCount:0,rejectedCount:0,regionPolicyVersion:"korean-admin-region-v2",rejectionReasonCounts:{regionAddressConflict:0,regionMismatch:0,regionUnverifiable:0,malformedDocument:0,duplicateProviderId:0,invalidPlaceUrl:0},requiresSelection:false,candidates:[],diagnostic:null};
  const rejected={...zero,observedCount:1,rejectedCount:1,rejectionReasonCounts:{...zero.rejectionReasonCounts,malformedDocument:1}};
  for(const [status,reasonCode] of [["NOT_STARTED",null],["SOURCE_INCOMPLETE","QUERY_TOO_LONG"],["NO_CANDIDATE","PROVIDER_ZERO_RESULTS"]]){
   expect(parseNaverFullLookup({...zero,status,reasonCode}).observedCount).toBe(0);
   expect(()=>parseNaverFullLookup({...rejected,status,reasonCode})).toThrow();
  }
  for(const failure of [failedLookup("TRANSPORT_ERROR",true),failedLookup("TRANSPORT_TIMEOUT",true,"TIMED_OUT","PLACE_PROVIDER_TIMEOUT"),failedLookup("RATE_LIMITED",true,"RATE_LIMITED","PLACE_PROVIDER_RATE_LIMITED")])
   expect(()=>parseNaverFullLookup({...failure,observedCount:1,rejectedCount:1,rejectionReasonCounts:rejected.rejectionReasonCounts})).toThrow();
  const region={...rejected,reasonCode:"NO_REGION_MATCH",rejectionReasonCounts:{...zero.rejectionReasonCounts,regionMismatch:1}};
  expect(parseNaverFullLookup(region).reasonCode).toBe("NO_REGION_MATCH");
  expect(parseNaverFullLookup({...rejected,reasonCode:"ALL_DOCUMENTS_INVALID"}).reasonCode).toBe("ALL_DOCUMENTS_INVALID");
  for(const lookup of [{...zero,reasonCode:"NO_REGION_MATCH"},{...rejected,reasonCode:"NO_REGION_MATCH"},{...region,reasonCode:"ALL_DOCUMENTS_INVALID"},{...zero,reasonCode:"ALL_DOCUMENTS_INVALID"}])expect(()=>parseNaverFullLookup(lookup)).toThrow();
  const wrapper=resume();wrapper.result.places[0].lookup={...rejected,status:"NOT_STARTED",reasonCode:null};wrapper.result.places[0].recovery={reason:"NONE",nextAction:"NONE"};const invalidResume={...wrapper,result:{...wrapper.result,saveProof:null,saveProofExpiresAt:null}};
  expect(()=>parseNeutralExtractionSelection(invalidResume)).toThrow();
 });
 it("binds root warnings to actual nested outcomes and preserves warning order",()=>{
  const root=naverReady();expect(parseNaverPlaceCandidateResolutionV5(root).status).toBe("READY");
  for(const warningCodes of [["CAPTION_TRUNCATED",...root.warningCodes],[...root.warningCodes,"SOME_LOOKUPS_FAILED"],[...root.warningCodes,"CANDIDATE_LIMIT_REACHED"],["SOME_PLACE_NAMES_MISSING",...root.warningCodes]])
   expect(()=>parseNaverPlaceCandidateResolutionV5({...root,warningCodes})).toThrow();
  expect(()=>parseNaverPlaceCandidateResolutionV5({...root,warningCodes:[]})).toThrow();
  const matched=naverReady();matched.places[0].lookup.candidates[0].regionMatch="MATCHED";matched.warningCodes=[];
  expect(parseNaverPlaceCandidateResolutionV5(matched).warningCodes).toEqual([]);expect(()=>parseNaverPlaceCandidateResolutionV5({...matched,warningCodes:["SOME_CANDIDATES_UNVERIFIED"]})).toThrow();
  const limited=naverReady();limited.places[0].lookup.warningCodes=["CANDIDATE_LIMIT_REACHED"];
  expect(()=>parseNaverPlaceCandidateResolutionV5(limited)).toThrow();limited.warningCodes.push("CANDIDATE_LIMIT_REACHED");
  expect(parseNaverPlaceCandidateResolutionV5(limited).warningCodes).toEqual(limited.warningCodes);
  expect(()=>parseNaverPlaceCandidateResolutionV5({...limited,warningCodes:[...limited.warningCodes].reverse()})).toThrow();
  const empty=naverReady();empty.places[0].lookup={...empty.places[0].lookup,status:"NO_CANDIDATE",reasonCode:"PROVIDER_ZERO_RESULTS",observedCount:0,retainedCount:0,rejectedCount:0,requiresSelection:false,candidates:[]};empty.places[0].recovery={reason:"NO_CANDIDATE_FOUND",nextAction:"SEARCH"};Object.assign(empty,{status:"NO_CANDIDATE",reasonCode:"NO_MATCHING_CANDIDATE",retryable:false,warningCodes:[],saveProof:null,recovery:empty.places[0].recovery});
  expect(parseNaverPlaceCandidateResolutionV5(empty).status).toBe("NO_CANDIDATE");expect(()=>parseNaverPlaceCandidateResolutionV5({...empty,warningCodes:["SAVE_PROOF_UNAVAILABLE"]})).toThrow();
 });


 it("preserves retained candidates on a deadline without issuing an ineligible save proof",()=>{
  const ready=naverReady();const deadline={...ready,status:"TIMED_OUT",reasonCode:"REQUEST_DEADLINE_EXCEEDED",retryable:true,saveProof:null};
  expect(parseNaverPlaceCandidateResolutionV5(deadline).places[0]?.lookup.candidates).toHaveLength(1);
  expect(()=>parseNaverPlaceCandidateResolutionV5({...deadline,saveProof:proof})).toThrow();
  expect(()=>parseNaverPlaceCandidateResolutionV5({...deadline,warningCodes:[...deadline.warningCodes,"SAVE_PROOF_UNAVAILABLE"]})).toThrow();
  const unavailable={...ready,saveProof:null,warningCodes:[...ready.warningCodes,"SAVE_PROOF_UNAVAILABLE"]};
  expect(parseNaverPlaceCandidateResolutionV5(unavailable).saveProof).toBeNull();
 });

 it("requires explicit strict source-order diagnostic summaries on sync and resumed results",()=>{
  const root=naverReady();expect(parseNaverPlaceCandidateResolutionV5(root).lookupDiagnostic).toBeNull();
  const {lookupDiagnostic,...missing}=root;expect(()=>parseNaverPlaceCandidateResolutionV5(missing)).toThrow();
  const wrapper=resume(root);expect(parseNeutralExtractionSelection(wrapper).lookupDiagnostic).toBeNull();
  const {lookupDiagnostic:ignored,...result}=wrapper.result;expect(()=>parseNeutralExtractionSelection({...wrapper,result})).toThrow();
  const wrong={schemaVersion:"place-provider-diagnostic.v1",stage:"NAVER_LOCAL",code:"TRANSPORT_ERROR",retryable:true};
  expect(()=>parseNaverPlaceCandidateResolutionV5({...root,lookupDiagnostic:wrong})).toThrow();
  expect(()=>parseNeutralExtractionSelection({...wrapper,result:{...wrapper.result,lookupDiagnostic:wrong}})).toThrow();
 });
 it("chooses the first blocking diagnostic before an earlier optional Geocode failure",()=>{
  const root=naverReady();const optional={schemaVersion:"place-provider-diagnostic.v1",stage:"NAVER_GEOCODE",code:"GEOCODE_SYSTEM_ERROR",retryable:true};
  root.places[0].lookup.diagnostic=optional;root.lookupDiagnostic=optional;
  expect(parseNaverPlaceCandidateResolutionV5(root).lookupDiagnostic).toEqual(optional);expect(parseNeutralExtractionSelection(resume(root)).job.failureDiagnostic).toBeNull();
  const first=JSON.parse(JSON.stringify(root.places[0]));first.placeContextId="pc-2";first.lookup=failedLookup("AUTHENTICATION_FAILED",false);first.recovery={reason:"NONE",nextAction:"NONE"};
  const later=JSON.parse(JSON.stringify(first));later.placeContextId="pc-3";later.lookup=failedLookup("TRANSPORT_ERROR",true);
  root.places.push(first,later);Object.assign(root,{status:"PARTIAL",reasonCode:"MIXED_PLACE_RESULTS",retryable:true,warningCodes:["SOME_CANDIDATES_UNVERIFIED","SOME_LOOKUPS_FAILED"],lookupDiagnostic:first.lookup.diagnostic});
  const parsed=parseNaverPlaceCandidateResolutionV5(root);expect(parsed.lookupDiagnostic).toEqual(first.lookup.diagnostic);expect(parsed.places[0]?.lookup.diagnostic).toEqual(optional);expect(parsed.places[2]?.lookup.diagnostic?.code).toBe("TRANSPORT_ERROR");
  for(const lookupDiagnostic of [null,optional,later.lookup.diagnostic,{...first.lookup.diagnostic,retryable:true},{...first.lookup.diagnostic,message:"raw"}])expect(()=>parseNaverPlaceCandidateResolutionV5({...root,lookupDiagnostic})).toThrow();
  const restored=resume(root);expect(parseNeutralExtractionSelection(restored).lookupDiagnostic).toEqual(first.lookup.diagnostic);expect(parseNeutralExtractionSelection(restored).job.failureDiagnostic).toBeNull();
  expect(()=>parseNeutralExtractionSelection({...restored,result:{...restored.result,lookupDiagnostic:later.lookup.diagnostic}})).toThrow();
 });
 it("preserves zero-candidate partial aggregation without inferring the terminal cause from a lookup",()=>{
  const blocked=naverReady();blocked.places[0].lookup=failedLookup("AUTHENTICATION_FAILED",false);
  Object.assign(blocked,{status:"PARTIAL",reasonCode:"MIXED_PLACE_RESULTS",retryable:false,saveProof:null,warningCodes:["SOME_LOOKUPS_FAILED"],lookupDiagnostic:blocked.places[0].lookup.diagnostic});
  blocked.contextExtraction={...blocked.contextExtraction,status:"PARTIAL",reasonCode:"EVIDENCE_MISMATCH"};
  expect(parseNaverPlaceCandidateResolutionV5(blocked).status).toBe("PARTIAL");
  const inheritedResume=(root:any)=>{
   const restored=resume(root);Object.assign(restored.result,{saveProof:null,saveProofExpiresAt:null});
   Object.assign(restored.job,{status:"NO_CANDIDATE",failureCode:null,retryable:false,failureDiagnostic:null,candidateCount:null});return restored;
  };
  const hiddenContext=inheritedResume(blocked);
  expect(parseNeutralExtractionSelection(hiddenContext).job.status).toBe("NO_CANDIDATE");
  expect(parseNeutralExtractionSelection(hiddenContext).lookupDiagnostic?.code).toBe("AUTHENTICATION_FAILED");
  expect(parseNeutralExtractionSelection(hiddenContext).job.failureDiagnostic).toBeNull();
  const mixed=JSON.parse(JSON.stringify(blocked));mixed.contextExtraction={...mixed.contextExtraction,status:"SUCCEEDED",reasonCode:null};
  const empty=JSON.parse(JSON.stringify(mixed.places[0]));empty.placeContextId="pc-2";
  empty.lookup={...empty.lookup,status:"NO_CANDIDATE",reasonCode:"PROVIDER_ZERO_RESULTS",diagnostic:null};empty.recovery={reason:"NO_CANDIDATE_FOUND",nextAction:"SEARCH"};mixed.places.push(empty);
  expect(parseNaverPlaceCandidateResolutionV5(mixed).status).toBe("PARTIAL");
  expect(parseNeutralExtractionSelection(inheritedResume(mixed)).job.failureDiagnostic).toBeNull();
  // A causal provider-failed job must still bind the first blocking diagnostic exactly.
  const causal={...hiddenContext,job:{...hiddenContext.job,status:"FAILED",failureCode:"PLACE_PROVIDER_UNAVAILABLE",failureDiagnostic:blocked.lookupDiagnostic}};
  expect(parseNeutralExtractionSelection(causal).job.failureDiagnostic).toEqual(blocked.lookupDiagnostic);
  expect(()=>parseNeutralExtractionSelection({...causal,job:{...causal.job,failureDiagnostic:null}})).toThrow();
 });
 it("preserves the embedded stored job and keeps aggregate retryability independent",()=>{
  const root=naverReady();root.places[0].lookup=failedLookup("AUTHENTICATION_FAILED",false);root.lookupDiagnostic=root.places[0].lookup.diagnostic;
  const restored=resume(root);Object.assign(restored.result,{saveProof:null,saveProofExpiresAt:null});restored.job.retryable=true;
  const parsed=parseNeutralExtractionSelection(restored);expect(parsed.job.failureDiagnostic).toEqual(root.lookupDiagnostic);expect(parsed.job.retryable).toBe(true);expect(parsed.lookupDiagnostic?.retryable).toBe(false);expect(parsed.job.revision).toBe(4);expect(parsed.resultRevision).toBe(1);
  for(const failureDiagnostic of [null,{...root.lookupDiagnostic,code:"TRANSPORT_ERROR",retryable:true}])expect(()=>parseNeutralExtractionSelection({...restored,job:{...restored.job,failureDiagnostic}})).toThrow();
  const otherCause={...restored,job:{...restored.job,failureCode:"EXTRACTION_UNAVAILABLE",failureDiagnostic:null}};
  expect(parseNeutralExtractionSelection(otherCause).job.failureDiagnostic).toBeNull();expect(parseNeutralExtractionSelection(otherCause).lookupDiagnostic).toEqual(root.lookupDiagnostic);
  expect(()=>parseNeutralExtractionSelection({...otherCause,job:{...otherCause.job,failureDiagnostic:root.lookupDiagnostic}})).toThrow();
 });
 it("preserves represented recovery needs in sync and cold-resume root summaries",()=>{
  const select={reason:"NEEDS_USER_INPUT",nextAction:"SELECT"};
  const search={reason:"NEEDS_USER_INPUT",nextAction:"SEARCH"};
  const incomplete={reason:"SOURCE_INCOMPLETE",nextAction:"SEARCH"};
  const none={reason:"NONE",nextAction:"NONE"};
  const empty={reason:"NO_CANDIDATE_FOUND",nextAction:"SEARCH"};
  const root=naverReady();root.places[0].lookup.candidates[0].identitySelection="CHOOSE_EXISTING_OR_NEW";
  root.places[0].lookup.candidates[0].identityOptions=[{placeId:id,cardId:id,revision:1,name:"카페 핀팝",address:"서울 마포구 백범로 12"}];
  root.places[0].recovery=select;root.recovery=select;
  const accepts=(value:any)=>{expect(parseNaverPlaceCandidateResolutionV5(value).recovery).toEqual(value.recovery);expect(parseNeutralExtractionSelection(resume(value)).recovery).toEqual(value.recovery);};
  const rejects=(value:any,recovery:any)=>{expect(()=>parseNaverPlaceCandidateResolutionV5({...value,recovery})).toThrow();const restored=resume(value);expect(()=>parseNeutralExtractionSelection({...restored,result:{...restored.result,recovery}})).toThrow();};
  accepts(root);expect(()=>parseNaverPlaceCandidateResolutionV5({...root,recovery:incomplete})).toThrow();expect(parseNeutralExtractionSelection(resume({...root,recovery:incomplete})).recovery).toEqual(incomplete);
  for(const recovery of [none,empty,search])rejects(root,recovery);
  const second=JSON.parse(JSON.stringify(root.places[0]));second.placeContextId="pc-2";
  second.lookup={...second.lookup,status:"NO_CANDIDATE",reasonCode:"PROVIDER_ZERO_RESULTS",candidates:[],observedCount:0,retainedCount:0,rejectedCount:0,requiresSelection:false};second.recovery=empty;
  const mixed={...root,places:[root.places[0],second],status:"PARTIAL",reasonCode:"MIXED_PLACE_RESULTS",recovery:search};
  accepts(mixed);expect(()=>parseNaverPlaceCandidateResolutionV5({...mixed,recovery:incomplete})).toThrow();expect(parseNeutralExtractionSelection(resume({...mixed,recovery:incomplete})).recovery).toEqual(incomplete);for(const recovery of [none,empty,select])rejects(mixed,recovery);
  const onlyEmpty={...root,places:[{...second,placeContextId:"pc-1"}],status:"NO_CANDIDATE",reasonCode:"NO_MATCHING_CANDIDATE",saveProof:null,warningCodes:[],recovery:empty};
  expect(parseNaverPlaceCandidateResolutionV5(onlyEmpty).recovery).toEqual(empty);
  const emptyResume=resume(onlyEmpty);Object.assign(emptyResume.result,{saveProof:null,saveProofExpiresAt:null});
  expect(parseNeutralExtractionSelection(emptyResume).recovery).toEqual(empty);
  for(const recovery of [none,select,search]){expect(()=>parseNaverPlaceCandidateResolutionV5({...onlyEmpty,recovery})).toThrow();expect(()=>parseNeutralExtractionSelection({...emptyResume,result:{...emptyResume.result,recovery}})).toThrow();}
  const failed=naverReady();failed.places[0].lookup=failedLookup("AUTHENTICATION_FAILED",false);failed.lookupDiagnostic=failed.places[0].lookup.diagnostic;
  Object.assign(failed,{status:"FAILED",reasonCode:"PLACE_PROVIDER_FAILED",retryable:false,saveProof:null,warningCodes:["SOME_LOOKUPS_FAILED"],recovery:none});
  expect(parseNaverPlaceCandidateResolutionV5(failed).recovery).toEqual(none);
  const failedResume=resume(failed);Object.assign(failedResume.result,{saveProof:null,saveProofExpiresAt:null});
  expect(parseNeutralExtractionSelection(failedResume).recovery).toEqual(none);
  expect(()=>parseNaverPlaceCandidateResolutionV5({...failed,recovery:empty})).toThrow();expect(()=>parseNeutralExtractionSelection({...failedResume,result:{...failedResume.result,recovery:empty}})).toThrow();
 });
 it("requires represented needs before emitting an aggregate selection or search request",()=>{
  const root=naverReady();
  const failed=naverReady();failed.places[0].lookup=failedLookup("AUTHENTICATION_FAILED",false);failed.lookupDiagnostic=failed.places[0].lookup.diagnostic;
  Object.assign(failed,{status:"FAILED",reasonCode:"PLACE_PROVIDER_FAILED",retryable:false,saveProof:null,warningCodes:["SOME_LOOKUPS_FAILED"]});
  for(const value of [root,failed]){
   expect(parseNaverPlaceCandidateResolutionV5(value).recovery.reason).toBe("NONE");
   const restored=resume(value);if(value===failed)Object.assign(restored.result,{saveProof:null,saveProofExpiresAt:null});
   expect(parseNeutralExtractionSelection(restored).recovery.reason).toBe("NONE");
   for(const recovery of [{reason:"NEEDS_USER_INPUT",nextAction:"SELECT"},{reason:"NEEDS_USER_INPUT",nextAction:"SEARCH"}]){
    expect(()=>parseNaverPlaceCandidateResolutionV5({...value,recovery})).toThrow();expect(()=>parseNeutralExtractionSelection({...restored,result:{...restored.result,recovery}})).toThrow();
   }
  }
  const select={reason:"NEEDS_USER_INPUT",nextAction:"SELECT"};root.places[0].recovery=select;root.recovery=select;
  expect(parseNaverPlaceCandidateResolutionV5(root).recovery).toEqual(select);expect(parseNeutralExtractionSelection(resume(root)).recovery).toEqual(select);
 });
 it("requires synchronous incomplete evidence while retaining async omitted coverage and partial contexts",()=>{
  const root=naverReady(),incomplete={reason:"SOURCE_INCOMPLETE",nextAction:"SEARCH"};
  expect(parseNaverPlaceCandidateResolutionV5(root).status).toBe("READY");
  expect(()=>parseNaverPlaceCandidateResolutionV5({...root,recovery:incomplete})).toThrow();
  expect(parseNeutralExtractionSelection(resume({...root,recovery:incomplete})).recovery).toEqual(incomplete);
  const partial={...root,contextExtraction:{...root.contextExtraction,status:"PARTIAL",reasonCode:"PLACE_NAMES_MISSING"},status:"PARTIAL",reasonCode:"MIXED_PLACE_RESULTS",recovery:incomplete};
  expect(parseNaverPlaceCandidateResolutionV5(partial).recovery).toEqual(incomplete);
  const missing={...root,places:[],saveProof:null,status:"NO_CANDIDATE",reasonCode:"NO_PLACE_EVIDENCE",warningCodes:[],recovery:incomplete};
  expect(parseNaverPlaceCandidateResolutionV5(missing).recovery).toEqual(incomplete);
  const noContext={...missing,contextExtraction:{...root.contextExtraction,status:"NO_CANDIDATE",reasonCode:"NO_PLACE_EVIDENCE"}};
  expect(parseNaverPlaceCandidateResolutionV5(noContext).recovery).toEqual(incomplete);
  for(const value of [missing,noContext])expect(()=>parseNaverPlaceCandidateResolutionV5({...value,recovery:{reason:"NONE",nextAction:"NONE"}})).toThrow();
  const skipped=naverReady();skipped.places[0].lookup={...skipped.places[0].lookup,status:"SOURCE_INCOMPLETE",reasonCode:"QUERY_TOO_LONG",candidates:[],observedCount:0,retainedCount:0,rejectedCount:0,requiresSelection:false};skipped.places[0].recovery=incomplete;
  Object.assign(skipped,{saveProof:null,status:"SOURCE_INCOMPLETE",reasonCode:"QUERY_TOO_LONG",warningCodes:[],recovery:incomplete});
  expect(parseNaverPlaceCandidateResolutionV5(skipped).recovery).toEqual(incomplete);
  expect(()=>parseNaverPlaceCandidateResolutionV5({...skipped,recovery:{reason:"NONE",nextAction:"NONE"}})).toThrow();
 });
 it("rejects selectable candidates in FAILED jobs while preserving mixed READY and zero-candidate failures",()=>{
  const root=naverReady();const blocked=JSON.parse(JSON.stringify(root.places[0]));
  blocked.placeContextId="pc-2";blocked.lookup=failedLookup("AUTHENTICATION_FAILED",false);root.places.push(blocked);root.lookupDiagnostic=blocked.lookup.diagnostic;
  const ready=resume(root);expect(ready.job.status).toBe("READY");
  expect(parseNeutralExtractionSelection(ready).places[0]?.lookup.candidates).toHaveLength(1);
  expect(parseNeutralExtractionSelection(ready).job.failureDiagnostic).toBeNull();
  expect(()=>parseNeutralExtractionSelection({...ready,job:{...ready.job,candidateCount:2}})).toThrow();
  const failed={...ready,job:{...ready.job,status:"FAILED",candidateCount:null,failureCode:"PLACE_PROVIDER_UNAVAILABLE",retryable:false,failureDiagnostic:blocked.lookup.diagnostic}};
  expect(()=>parseNeutralExtractionSelection(failed)).toThrow();
  expect(()=>parseNeutralExtractionSelection({...failed,job:{...failed.job,failureCode:"RESULT_INVALID",failureDiagnostic:null}})).toThrow();
  const empty=naverReady();empty.places[0].lookup=failedLookup("AUTHENTICATION_FAILED",false);empty.lookupDiagnostic=empty.places[0].lookup.diagnostic;
  const failedEmpty=resume(empty);Object.assign(failedEmpty.result,{saveProof:null,saveProofExpiresAt:null});
  expect(parseNeutralExtractionSelection(failedEmpty).job.status).toBe("FAILED");
  expect(parseNeutralExtractionSelection(failedEmpty).saveProof).toBeNull();
 });
 it("binds the result to a strict terminal job of the same profile, epoch and identity",()=>{
  const restored=resume();expect(parseNeutralExtractionSelection(restored).job.status).toBe("READY");
  const {job,...missing}=restored;expect(()=>parseNeutralExtractionSelection(missing)).toThrow();
  for(const patch of [{jobId:"22222222-2222-4222-8222-222222222222"},{dataEpoch:"22222222-2222-4222-8222-222222222222"},{profile:"QUALITY_V2"},{candidateCount:2},{raw:"private"}])expect(()=>parseNeutralExtractionSelection({...restored,job:{...job,...patch}})).toThrow();
  const queued={...job,status:"QUEUED",completedAt:null,notificationRevision:1,candidateCount:null};expect(()=>parseNeutralExtractionSelection({...restored,job:queued})).toThrow();
  expect(()=>parseNeutralExtractionSelection({...restored,result:{...restored.result,expiresAt:"2026-10-03T00:00:00Z"}})).toThrow();
  const earlier={...restored,result:{...restored.result,expiresAt:"2026-10-01T12:00:00Z"}};expect(parseNeutralExtractionSelection(earlier).expiresAt).toBe("2026-10-01T12:00:00Z");
 });

 it("does not invent a Naver failure diagnostic for unstarted outcome-unknown work",()=>{
  const root=naverReady();const lookup=root.places[0].lookup;
  root.places[0].lookup={...lookup,status:"NOT_STARTED",reasonCode:null,candidates:[],observedCount:0,retainedCount:0,rejectedCount:0,requiresSelection:false};
  const restored=resume(root);Object.assign(restored.result,{saveProof:null,saveProofExpiresAt:null});
  Object.assign(restored.job,{status:"FAILED",failureCode:"PROCESSING_OUTCOME_UNKNOWN",retryable:true,failureDiagnostic:null});
  expect(parseNeutralExtractionSelection(restored).job.failureDiagnostic).toBeNull();
  expect(()=>parseNeutralExtractionSelection({...restored,job:{...restored.job,failureCode:"PLACE_PROVIDER_UNAVAILABLE"}})).toThrow();
 });

 it("requires result and proof expiry strictly after job creation at microsecond precision",()=>{
  const restored=resume();
  Object.assign(restored.job,{createdAt:"2026-10-01T00:00:00.123456Z",processingDeadlineAt:"2026-10-01T00:15:00.123456Z",expiresAt:"2026-10-02T00:00:00.123456Z"});
  const created=restored.job.createdAt;
  for(const expiresAt of ["2026-09-30T23:59:59Z","2026-10-01T00:00:00.123455Z",created]){
   const invalid={...restored,result:{...restored.result,expiresAt,saveProofExpiresAt:expiresAt}};
   expect(()=>parseNeutralExtractionSelection(invalid)).toThrow();
   expect(()=>parseNeutralExtractionSelection({...restored,result:{...restored.result,saveProofExpiresAt:expiresAt}})).toThrow();
  }
  restored.job.completedAt=created;
  const after="2026-10-01T00:00:00.123457Z";
  expect(parseNeutralExtractionSelection({...restored,result:{...restored.result,expiresAt:after,saveProofExpiresAt:after}}).expiresAt).toBe(after);
  const equivalent=resume();Object.assign(equivalent.job,{createdAt:"2026-10-01T00:00:00.1Z",processingDeadlineAt:"2026-10-01T00:15:00.1Z",expiresAt:"2026-10-02T00:00:00.1Z"});
  for(const field of ["expiresAt","saveProofExpiresAt"]){expect(()=>parseNeutralExtractionSelection({...equivalent,result:{...equivalent.result,[field]:"2026-10-01T00:00:00.100000Z"}})).toThrow();}
  const empty=resume();empty.result.places=[];Object.assign(empty.result,{saveProof:null,saveProofExpiresAt:null,recovery:{reason:"SOURCE_INCOMPLETE",nextAction:"SEARCH"}});Object.assign(empty.job,{status:"NO_CANDIDATE",candidateCount:null});
  expect(parseNeutralExtractionSelection(empty).places).toEqual([]);
  expect(()=>parseNeutralExtractionSelection({...empty,result:{...empty.result,expiresAt:empty.job.createdAt}})).toThrow();
 });
 it("requires result and fresh proof expiry strictly after the committed completion timestamp",()=>{
  const restored=resume();restored.job.completedAt="2026-10-01T00:01:00.123456Z";
  for(const expiry of ["2026-10-01T00:00:30Z","2026-10-01T00:01:00.123455Z",restored.job.completedAt]){
   expect(()=>parseNeutralExtractionSelection({...restored,result:{...restored.result,expiresAt:expiry,saveProofExpiresAt:expiry}})).toThrow();
   expect(()=>parseNeutralExtractionSelection({...restored,result:{...restored.result,saveProofExpiresAt:expiry}})).toThrow();
  }
  const after="2026-10-01T00:01:00.123457Z";
  expect(parseNeutralExtractionSelection({...restored,result:{...restored.result,expiresAt:after,saveProofExpiresAt:after}}).saveProofExpiresAt).toBe(after);
  restored.job.completedAt="2026-10-01T00:01:00.1Z";
  for(const field of ["expiresAt","saveProofExpiresAt"])
   expect(()=>parseNeutralExtractionSelection({...restored,result:{...restored.result,[field]:"2026-10-01T00:01:00.100000Z"}})).toThrow();
  const empty=resume();empty.result.places=[];Object.assign(empty.result,{saveProof:null,saveProofExpiresAt:null,recovery:{reason:"SOURCE_INCOMPLETE",nextAction:"SEARCH"}});Object.assign(empty.job,{status:"NO_CANDIDATE",candidateCount:null});
  expect(()=>parseNeutralExtractionSelection({...empty,result:{...empty.result,expiresAt:empty.job.completedAt}})).toThrow();
 });
 it("compares job, result and proof expiry with full wire microsecond precision",()=>{
  const restored=resume();const stamp="2026-10-02T00:00:00.000001Z";
  Object.assign(restored.job,{createdAt:"2026-10-01T00:00:00.000001Z",processingDeadlineAt:"2026-10-01T00:15:00.000001Z",expiresAt:stamp});
  restored.result.expiresAt=stamp;expect(parseNeutralExtractionSelection(restored).expiresAt).toBe(stamp);
  expect(()=>parseNeutralExtractionSelection({...restored,result:{...restored.result,expiresAt:"2026-10-02T00:00:00.000002Z"}})).toThrow();
  const earlier={...restored,result:{...restored.result,expiresAt:"2026-10-01T00:10:00.000001Z",saveProofExpiresAt:"2026-10-01T00:10:00.000001Z"}};
  expect(parseNeutralExtractionSelection(earlier).saveProofExpiresAt).toBe(earlier.result.expiresAt);
  expect(()=>parseNeutralExtractionSelection({...earlier,result:{...earlier.result,saveProofExpiresAt:"2026-10-01T00:10:00.000002Z"}})).toThrow();
  const same=resume();Object.assign(same.job,{createdAt:"2026-10-01T00:00:00.1Z",processingDeadlineAt:"2026-10-01T00:15:00.1Z",expiresAt:"2026-10-02T00:00:00.1Z"});same.result.expiresAt="2026-10-02T00:00:00.100000Z";
  expect(parseNeutralExtractionSelection(same).expiresAt).toBe(same.result.expiresAt);
  Object.assign(same.result,{expiresAt:"2026-10-01T00:10:00.1Z",saveProofExpiresAt:"2026-10-01T00:10:00.100000Z"});expect(parseNeutralExtractionSelection(same).saveProofExpiresAt).toBe(same.result.saveProofExpiresAt);
 });

});
