import {describe,it,expect} from "vitest";
import {NEUTRAL_PLACE_ROUTES,effectivePlaceProfile,parseNeutralCandidate,parseNeutralIdentityChoice,parseNeutralSelectionContext} from "./neutral";
import {parseNeutralNotificationSummary} from "../extraction-job/neutral";
import {parseNeutralSourceProofComposition,parseNeutralMapProofComposition} from "../map-place-save/neutral";
import {parseLegacyNeutralMapSearchResponse as parseNeutralMapSearchResponse} from "../map-place-search/neutral";
import {parsePlaceProviderDiagnostic,parseNaverProviderProblem,parseNeutralExtractionJob,parseNeutralExtractionJobList,parseNeutralExtractionJobProgress} from "../extraction-job/neutral";
import {parseNaverPlaceLookup} from "./neutral-lookup";
import {parseLegacyNeutralSavedPlaceCard as parseNeutralSavedPlaceCard} from "../saved-place-card/neutral";
import {parseNeutralSaveBatchRequest,parseLegacyNeutralSourceComparison as parseNeutralSourceComparison,parseNeutralSourceComparisonRequest} from "../saved-place-card/neutral-save";
import {parseSourceInformationComparison} from "../saved-place-card/source-information";
import {utf8ByteLength} from "../extraction/code-points";
import {neutralLibraryQuery} from "../saved-place-card-query-v2/neutral";
const proof="ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA";
const id="11111111-1111-4111-8111-111111111111";
const candidate={candidateId:"candidate",sourceEntryId:null,name:"헤이트커피",providerCategoryRaw:null,libraryCategory:"OTHER",categoryPolicyVersion:"saved-place-library-category.v2",roadAddress:"대구 중구 교동",lotAddress:null,regionMatch:"MATCHED",floorUnitMatch:{floor:"NOT_CONSTRAINED",unit:"NOT_CONSTRAINED"},coordinate:null,externalAlias:null,websiteUrl:null,observedPlaceUrl:null,savedCardId:null,identitySelection:"NEW",identityOptions:[],mapAction:{provider:"NAVER",mode:"SEARCH",provenance:"NAME_ADDRESS",url:"https://map.naver.com/p/search/"+encodeURIComponent("헤이트커피 대구 중구 교동")},evidenceKind:"NAVER_LOCAL",observationDigest:"a".repeat(64),rightsProfileId:"naver-place-v1",dataEpoch:id};
describe("Naver-only neutral contracts",()=>{
 it("binds SEARCH to its full name and a supplied road or lot address",()=>{
  const search=(query:string)=>({...candidate.mapAction,url:"https://map.naver.com/p/search/"+encodeURIComponent(query)});
  for(const query of ["헤이트커피 대구 중구 교동","  헤이트커피   대구 중구 교동  ","헤이트커피 대구 중구 교동".normalize("NFD"),"헤이트커피\uFEFF대구 중구 교동"]){
   const mapAction=search(query);expect(parseNeutralCandidate({...candidate,mapAction}).mapAction).toEqual(mapAction);
   expect(parseNeutralSavedPlaceCard({...reviewCard(),mapAction}).mapAction).toEqual(mapAction);
  }
  const lotAddress="대구 중구 교동 82-8";
  expect(parseNeutralCandidate({...candidate,lotAddress,mapAction:search("헤이트커피 "+lotAddress)}).lotAddress).toBe(lotAddress);
  expect(parseNeutralSavedPlaceCard({...reviewCard(),lotAddress,mapAction:search("헤이트커피 "+lotAddress)}).lotAddress).toBe(lotAddress);
  for(const query of ["다른카페 대구 중구 교동","헤이트커피 대구 중구","헤이트커피 대구 중구 동성로","헤이트커피","대구 중구 교동"]){
   expect(()=>parseNeutralCandidate({...candidate,mapAction:search(query)})).toThrow();expect(()=>parseNeutralSavedPlaceCard({...reviewCard(),mapAction:search(query)})).toThrow();
  }
  for(const url of ["https://map.naver.com/p/search/%",search("헤이트커피 대구 중구 교동").url+"/home"]){
   expect(()=>parseNeutralCandidate({...candidate,mapAction:{...candidate.mapAction,url}})).toThrow();expect(()=>parseNeutralSavedPlaceCard({...reviewCard(),mapAction:{...candidate.mapAction,url}})).toThrow();
  }
  const malformed=search("카페� "+candidate.roadAddress);malformed.url=malformed.url.replace("%EF%BF%BD","%FF");
  expect(()=>parseNeutralCandidate({...candidate,name:"카페�",mapAction:malformed})).toThrow();expect(()=>parseNeutralSavedPlaceCard({...reviewCard(),name:"카페�",mapAction:malformed})).toThrow();
  const name="카페+핀/팝?";expect(parseNeutralCandidate({...candidate,name,mapAction:search(name+" "+candidate.roadAddress)}).name).toBe(name);
  expect(parseNeutralCandidate({...candidate,mapAction:{...search("헤이트커피 대구 중구 교동"),url:search("헤이트커피 대구 중구 교동").url+"?tracking=1"}}).name).toBe(candidate.name);
 });
 it("reserves location-unverified visits for confirmed rewards without a POI",()=>{
  const card={...reviewCard(),visitAvailability:"LOCATION_UNVERIFIED"};
  expect(parseNeutralSavedPlaceCard({...card,location:null,coordinateKind:null}).visitAvailability).toBe("LOCATION_UNVERIFIED");
  expect(parseNeutralSavedPlaceCard({...card,coordinateKind:"ADDRESS_GEOCODE"}).visitAvailability).toBe("LOCATION_UNVERIFIED");
  for(const patch of [{},{rewardGroupId:null,location:null,coordinateKind:null},{rewardGroupId:null,coordinateKind:"ADDRESS_GEOCODE"}])expect(()=>parseNeutralSavedPlaceCard({...card,...patch})).toThrow();
 });
 it.each([["QUERY_REJECTED",false,502,"PLACE_PROVIDER_REQUEST_FAILED"],["AUTHENTICATION_FAILED",false,503,"PLACE_PROVIDER_UNAVAILABLE"],["TRANSPORT_TIMEOUT",true,504,"PLACE_PROVIDER_TIMEOUT"]] as const)("binds %s provider problems to their actual HTTP status",(code,retryable,status,aggregate)=>{
  const type="https://pinpop.example/problems/place-provider",title="Place provider failed";
  const problem={type,title,status,code:aggregate,retryable,diagnostic:{schemaVersion:"place-provider-diagnostic.v1",stage:"NAVER_LOCAL",code,retryable}};
  expect(parseNaverProviderProblem(problem,status,type,title).status).toBe(status);
  for(const actual of [200,400,401,429,500,502,503,504])if(actual!==status)expect(()=>parseNaverProviderProblem(problem,actual,type,title)).toThrow();
  expect(()=>parseNaverProviderProblem({...problem,status:401},status,type,title)).toThrow();
  expect(()=>parseNaverProviderProblem(problem,status,type+"/other",title)).toThrow();
 });

 it("resolves one pure profile and rejects unknown settings",()=>{expect(effectivePlaceProfile("NAVER_V1","true")).toBe("NAVER_V1");expect(effectivePlaceProfile("","true")).toBe("QUALITY_V2");for(const v of ["1",true,"True",undefined])expect(effectivePlaceProfile(undefined,v)).toBe("LEGACY_V1");expect(()=>effectivePlaceProfile("QUALITY_V2","true")).toThrow();});
 it("uses the approved v3 native notification routes",()=>{
  expect(NEUTRAL_PLACE_ROUTES.notifications).toBe("/api/v3/native-notifications/extractions");
  expect(NEUTRAL_PLACE_ROUTES.notificationSummary).toBe("/api/v3/native-notifications/extractions/summary");
  expect(NEUTRAL_PLACE_ROUTES.notificationResolution).toBe("/api/v3/native-notifications/resolutions");
  expect(NEUTRAL_PLACE_ROUTES.notificationRead(id)).toBe(`/api/v3/native-notifications/extractions/${id}/read`);
  expect(()=>NEUTRAL_PLACE_ROUTES.notificationRead("../other")).toThrow();
 });
 it("preserves nullable coordinates/category without legacy provider identifiers",()=>{expect(parseNeutralCandidate(candidate)).toMatchObject({coordinate:null,libraryCategory:"OTHER"});for(const change of [{libraryCategory:"CE7"},{categoryPolicyVersion:"v3"},{coordinate:{lat:127,lng:37,kind:"NAVER_POI"}},{providerPlaceId:"123"},{rightsProfileDigest:"secret"},{identitySelection:"CHOOSE_EXISTING_OR_NEW"}])expect(()=>parseNeutralCandidate({...candidate,...change})).toThrow();});
 it("binds map contexts and search candidate epochs",()=>{expect(parseNeutralSelectionContext({kind:"MAP_SEARCH",requestId:id})).toEqual({kind:"MAP_SEARCH",requestId:id});expect(()=>parseNeutralSelectionContext({kind:"SOURCE_RESULT",jobId:id,resultRevision:0})).toThrow();expect(()=>parseNeutralIdentityChoice({kind:"NEW",placeId:id})).toThrow();const root={schemaVersion:"map-search.v2",profile:"NAVER_V1",dataEpoch:id,searchId:id,status:"FOUND",results:[candidate],selectionProof:"ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA",expiresAt:"2026-10-01T00:10:00Z"};expect(parseNeutralMapSearchResponse(root).results).toHaveLength(1);expect(()=>parseNeutralMapSearchResponse({...root,dataEpoch:"22222222-2222-4222-8222-222222222222"})).toThrow();});
 it("keeps diagnostic and stored aggregate retryability independent",()=>{const d={schemaVersion:"place-provider-diagnostic.v1",stage:"NAVER_LOCAL",code:"AUTHENTICATION_FAILED",retryable:false};expect(parsePlaceProviderDiagnostic(d)).toEqual(d);expect(()=>parsePlaceProviderDiagnostic({...d,retryable:true})).toThrow();expect(()=>parsePlaceProviderDiagnostic({...d,message:"raw"})).toThrow();const job={schemaVersion:"extraction-job.v2",profile:"NAVER_V1",dataEpoch:id,jobId:id,status:"FAILED",revision:2,notificationRevision:2,createdAt:"2026-10-01T00:00:00Z",processingDeadlineAt:"2026-10-01T00:15:00Z",expiresAt:"2026-10-02T00:00:00Z",completedAt:"2026-10-01T00:01:00Z",failureCode:"PLACE_PROVIDER_UNAVAILABLE",retryable:false,candidateCount:null,dismissed:false,failureDiagnostic:d};expect(parseNeutralExtractionJob(job).retryable).toBe(false);expect(parseNeutralExtractionJob({...job,failureDiagnostic:{...d,code:"TRANSPORT_TIMEOUT",retryable:true}}).failureDiagnostic?.retryable).toBe(true);});
 it("accepts OTHER filters and rejects Kakao raw-code filters",()=>{expect(neutralLibraryQuery({libraryCategory:"OTHER"}).libraryCategory).toBe("OTHER");expect(()=>neutralLibraryQuery({categoryGroupCode:"CE7"})).toThrow();});

 it("keeps the official WGS84 point in scale-15 cards and groups absent",()=>{
  const card={cardId:id,placeId:id,dataEpoch:id,origin:"NAVER",identityStatus:"CONFIRMED",rewardGroupId:id,visitAvailability:"ELIGIBLE",name:candidate.name,roadAddress:candidate.roadAddress,lotAddress:null,providerCategoryRaw:"카페>디저트",category:{name:"카페>디저트",groupCode:null,groupName:null},libraryCategory:"CAFE",displayCategoryLabel:"디저트",categoryPolicyVersion:candidate.categoryPolicyVersion,location:{longitude:"126.987388200000000",latitude:"37.566610300000000"},coordinateKind:"NAVER_POI",mapAction:candidate.mapAction,revision:1};
  expect(parseNeutralSavedPlaceCard(card).location).toEqual(card.location);expect(()=>parseNeutralSavedPlaceCard({...card,category:{...card.category,groupCode:"CE7"}})).toThrow();expect(parseNeutralSavedPlaceCard({...card,location:null,coordinateKind:null,visitAvailability:"LOCATION_UNVERIFIED"}).location).toBeNull();
 });
 it("rejects legacy Kakao failure tuples and distinguishes genuine empty",()=>{
  const empty={status:"NO_CANDIDATE",reasonCode:"PROVIDER_ZERO_RESULTS",retryable:false,candidates:[],diagnostic:null};expect(parseNaverPlaceLookup(empty)).toEqual(empty);expect(()=>parseNaverPlaceLookup({...empty,reasonCode:"KAKAO_ZERO_RESULTS"})).toThrow();
  const diagnostic={schemaVersion:"place-provider-diagnostic.v1",stage:"NAVER_LOCAL",code:"AUTHENTICATION_FAILED",retryable:false};expect(()=>parseNaverPlaceLookup({...empty,diagnostic})).toThrow();expect(parseNaverPlaceLookup({status:"FAILED",reasonCode:"PLACE_PROVIDER_FAILED",retryable:false,candidates:[],diagnostic}).diagnostic).toEqual(diagnostic);
 });

 it("returns address focus with no saving authority",()=>{
  const address={kind:"ADDRESS",resultId:"address",displayName:"주소 위치",address:"대구 중구 교동",coordinate:{lat:35.87,lng:128.6,kind:"ADDRESS_GEOCODE"},mapAction:{provider:"NAVER",mode:"COORDINATE",provenance:"ADDRESS_GEOCODE",url:"https://map.naver.com/p?c=128.6,35.87"},dataEpoch:id};
  const root={schemaVersion:"map-search.v2",profile:"NAVER_V1",dataEpoch:id,searchId:id,status:"FOUND",results:[address],selectionProof:null,expiresAt:null};expect(parseNeutralMapSearchResponse(root).selectionProof).toBeNull();expect(()=>parseNeutralMapSearchResponse({...root,selectionProof:"ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA",expiresAt:"2026-10-01T00:10:00Z"})).toThrow();
 });
 it("validates ordered source identity choices and immutable source context",()=>{
  const request={selectionContext:{kind:"SOURCE_RESULT",jobId:id,resultRevision:1},selections:[{candidateId:"manual",sourceEntryId:"pc-1",origin:"MANUAL",sourceContext:{jobId:id,resultRevision:1,placeContextId:"pc-1"},identityChoice:{kind:"NEW"}}],url:"https://www.instagram.com/p/DemoPlace0X/",baseSaveProof:null,manualSearchProofs:["ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA"]};
  for(const change of [{jobId:"22222222-2222-4222-8222-222222222222"},{resultRevision:2},{placeContextId:"pc-2"},{placeContextId:"pc-0"},{placeContextId:"pc-11"},{placeContextId:"manual-1"}])expect(()=>parseNeutralSourceProofComposition({...request,selections:[{...request.selections[0],sourceContext:{...request.selections[0]!.sourceContext,...change}}]})).toThrow();
  for(const sourceEntryId of ["pc-0","pc-11","manual-1"])expect(()=>parseNeutralSourceProofComposition({...request,selections:[{candidateId:"auto",sourceEntryId,origin:"AUTO"}]})).toThrow();
  expect(parseNeutralSourceProofComposition(request).selections).toHaveLength(1);expect(()=>parseNeutralSourceProofComposition({...request,selectionContext:{...request.selectionContext,resultRevision:2}})).toThrow();expect(()=>parseNeutralSourceProofComposition({...request,selections:[...request.selections,...request.selections]})).toThrow();
 });
 it("rejects manual proofs that no SOURCE selection can consume",()=>{
  const auto={candidateId:"auto",sourceEntryId:"pc-1",origin:"AUTO"};
  const manual={candidateId:"manual",sourceEntryId:"pc-2",origin:"MANUAL"};
  const request={selectionContext:{kind:"SOURCE_RESULT",jobId:id,resultRevision:1},selections:[auto],url:"https://www.instagram.com/p/DemoPlace0X/",baseSaveProof:proof,manualSearchProofs:[] as string[]};
  expect(parseNeutralSourceProofComposition(request).selections).toEqual([auto]);
  expect(()=>parseNeutralSourceProofComposition({...request,manualSearchProofs:[proof]})).toThrow();
  expect(parseNeutralSourceProofComposition({...request,selections:[auto,manual],manualSearchProofs:[proof]}).selections).toEqual([auto,manual]);
  expect(parseNeutralSourceProofComposition({...request,selections:[manual],baseSaveProof:null,manualSearchProofs:[proof]}).selections).toEqual([manual]);
  expect(()=>parseNeutralSourceProofComposition({...request,baseSaveProof:null})).toThrow();
  expect(()=>parseNeutralSourceProofComposition({...request,selections:[manual],baseSaveProof:null})).toThrow();
  const secondProof=proof.replace("fixture","fixture2"),otherManual={...manual,candidateId:"other-manual",sourceEntryId:"pc-3"};
  expect(()=>parseNeutralSourceProofComposition({...request,selections:[manual],baseSaveProof:null,manualSearchProofs:[proof,secondProof]})).toThrow();
  expect(parseNeutralSourceProofComposition({...request,selections:[manual,otherManual],baseSaveProof:null,manualSearchProofs:[proof]}).selections).toHaveLength(2);
  expect(parseNeutralSourceProofComposition({...request,selections:[auto,manual,otherManual],manualSearchProofs:[proof,secondProof]}).selections).toHaveLength(3);
 });
 it("rejects two candidates from one source entry across AUTO and MANUAL selections",()=>{
  const request={selectionContext:{kind:"SOURCE_RESULT",jobId:id,resultRevision:1},url:"https://www.instagram.com/p/DemoPlace0X/",baseSaveProof:proof,manualSearchProofs:[proof]};
  for(const origins of [["AUTO","AUTO"],["MANUAL","MANUAL"],["AUTO","MANUAL"]]) {
   const selections=origins.map((origin,index)=>({candidateId:`candidate-${index}`,sourceEntryId:"pc-1",origin}));
   expect(()=>parseNeutralSourceProofComposition({...request,selections,baseSaveProof:origins.includes("AUTO")?proof:null,manualSearchProofs:origins.includes("MANUAL")?[proof]:[]})).toThrow();
  }
  const selections=Array.from({length:10},(_,index)=>({candidateId:`candidate-${index+1}`,sourceEntryId:`pc-${index+1}`,origin:index%2===0?"AUTO":"MANUAL"}));
  expect(parseNeutralSourceProofComposition({...request,selections}).selections).toEqual(selections);
 });
 it("keeps v2 notification summaries strictly profile-scoped",()=>{
  const summary={schemaVersion:"native-extraction-notification-summary.v2",profile:"NAVER_V1",dataEpoch:id,processingCount:0,readyCount:0,attentionCount:0,unreadCount:0,highlight:null};expect(parseNeutralNotificationSummary(summary)).toEqual(summary);expect(()=>parseNeutralNotificationSummary({...summary,profile:"QUALITY_V2"})).toThrow();
 });

 it("keeps provisional cards in identity-not-confirmed state",()=>{
  const card=reviewCard();expect(parseNeutralSavedPlaceCard({...card,identityStatus:"PROVISIONAL",rewardGroupId:null,visitAvailability:"IDENTITY_NOT_CONFIRMED"}).visitAvailability).toBe("IDENTITY_NOT_CONFIRMED");
  for(const visitAvailability of ["ELIGIBLE","LOCATION_UNVERIFIED"])expect(()=>parseNeutralSavedPlaceCard({...card,identityStatus:"PROVISIONAL",visitAvailability})).toThrow();
  for(const patch of [{rewardGroupId:null},{location:null,coordinateKind:null},{coordinateKind:"ADDRESS_GEOCODE"}])expect(()=>parseNeutralSavedPlaceCard({...card,...patch})).toThrow();
  expect(parseNeutralSavedPlaceCard({...card,coordinateKind:"ADDRESS_GEOCODE",visitAvailability:"LOCATION_UNVERIFIED"}).visitAvailability).toBe("LOCATION_UNVERIFIED");
 });
 it("rejects decomposed provider category bytes in candidates and cards",()=>{
  const raw="카페>디저트";const decomposed=raw.normalize("NFD");expect(decomposed).not.toBe(raw);
  expect(parseNeutralCandidate({...candidate,providerCategoryRaw:raw})).toMatchObject({providerCategoryRaw:raw});
  expect(()=>parseNeutralCandidate({...candidate,providerCategoryRaw:decomposed})).toThrow();
  const card=reviewCard();expect(()=>parseNeutralSavedPlaceCard({...card,providerCategoryRaw:decomposed,category:{...card.category,name:decomposed}})).toThrow();
 });
 it("binds coordinate actions to the same point and provenance",()=>{
  const coordinate={lat:37.5666103,lng:126.9873882,kind:"NAVER_POI"};const action={provider:"NAVER",mode:"COORDINATE",provenance:"NAVER_POI",url:"https://map.naver.com/p?c=126.987388200,37.566610300"};
  expect(parseNeutralCandidate({...candidate,coordinate,mapAction:action}).mapAction).toEqual(action);
  for(const patch of [{coordinate:null},{coordinate:{...coordinate,kind:"ADDRESS_GEOCODE"}},{mapAction:{...action,url:"https://map.naver.com/p?c=128.6,35.87"}},{mapAction:{...action,url:"https://map.naver.com/p?c=126.9873882,37.5666103&c=128.6,35.87"}},{mapAction:{...action,url:"https://map.naver.com/p?c=,37.5666103"}},{mapAction:{...action,url:"https://map.naver.com/p/search/cafe"}}])expect(()=>parseNeutralCandidate({...candidate,coordinate,mapAction:action,...patch})).toThrow();
  const precise={lat:35.871234567890123,lng:128.601234567890123,kind:"NAVER_POI"};expect(parseNeutralCandidate({...candidate,coordinate:precise,mapAction:{...action,url:"https://map.naver.com/p?c=128.601234567890123,35.871234567890123"}}).coordinate).toEqual(precise);
  const card=reviewCard();expect(parseNeutralSavedPlaceCard({...card,mapAction:action}).mapAction).toEqual(action);
  for(const patch of [{location:null,coordinateKind:null},{coordinateKind:"ADDRESS_GEOCODE"},{mapAction:{...action,url:"https://map.naver.com/p?c=128.6,35.87"}},{mapAction:{...action,url:"https://map.naver.com/p?c=126.987388200000001,37.5666103"}}])expect(()=>parseNeutralSavedPlaceCard({...card,mapAction:action,...patch})).toThrow();
  const address={kind:"ADDRESS",resultId:"address",displayName:"주소",address:"주소",coordinate:{...coordinate,kind:"ADDRESS_GEOCODE"},mapAction:{...action,provenance:"ADDRESS_GEOCODE"},dataEpoch:id};
  const root={schemaVersion:"map-search.v2",profile:"NAVER_V1",dataEpoch:id,searchId:id,status:"FOUND",results:[address],selectionProof:null,expiresAt:null};
  expect(parseNeutralMapSearchResponse(root).results).toHaveLength(1);expect(()=>parseNeutralMapSearchResponse({...root,results:[{...address,mapAction:{...address.mapAction,url:"https://map.naver.com/p?c=128.6,35.87"}}]})).toThrow();
 });
 it("requires an observed Place anchor for SERP POI coordinates with search or coordinate navigation",()=>{
  const coordinate={lat:35.87,lng:128.6,kind:"NAVER_POI"};
  const coordinateAction={provider:"NAVER",mode:"COORDINATE",provenance:"NAVER_POI",url:"https://map.naver.com/p?c=128.6,35.87"};
  const observedPlaceUrl="https://m.place.naver.com/restaurant/123/home";
  for(const mapAction of [candidate.mapAction,coordinateAction]) {
   const serp={...candidate,evidenceKind:"SERP_ADDRESS_BLOCK",coordinate,mapAction};
   expect(()=>parseNeutralCandidate(serp)).toThrow();
   expect(parseNeutralCandidate({...serp,observedPlaceUrl}).coordinate).toEqual(coordinate);
   expect(parseNeutralCandidate({...serp,observedPlaceUrl,externalAlias:{provider:"NAVER",externalId:"123"}}).externalAlias?.externalId).toBe("123");
   expect(()=>parseNeutralCandidate({...serp,observedPlaceUrl,externalAlias:{provider:"NAVER",externalId:"456"}})).toThrow();
   expect(parseNeutralCandidate({...serp,evidenceKind:"NAVER_LOCAL"}).coordinate).toEqual(coordinate);
  }
  const addressPoint={...coordinate,kind:"ADDRESS_GEOCODE"};
  for(const mapAction of [candidate.mapAction,{...coordinateAction,provenance:"ADDRESS_GEOCODE"}])
   expect(parseNeutralCandidate({...candidate,evidenceKind:"SERP_ADDRESS_BLOCK",coordinate:addressPoint,mapAction}).coordinate).toEqual(addressPoint);
  expect(parseNeutralCandidate({...candidate,evidenceKind:"SERP_ADDRESS_BLOCK"}).coordinate).toBeNull();
 });
 it("binds exact actions to the observed listing without requiring an alias or coordinates",()=>{
  const anchor="https://m.place.naver.com/restaurant/123/home?x=1";const action={provider:"NAVER",mode:"EXACT_PLACE",provenance:"SERP_ADDRESS_BLOCK",url:"https://map.naver.com/p/entry/place/123?x=2"};
  const exact={...candidate,observedPlaceUrl:anchor,mapAction:action,evidenceKind:"SERP_ADDRESS_BLOCK"};
  expect(parseNeutralCandidate(exact)).toMatchObject({coordinate:null,externalAlias:null});expect(parseNeutralCandidate({...exact,externalAlias:{provider:"NAVER",externalId:"123"}}).mapAction).toEqual(action);
  for(const patch of [{observedPlaceUrl:null},{externalAlias:{provider:"NAVER",externalId:"456"}},{mapAction:{...action,url:"https://map.naver.com/p/entry/place/456"}},{mapAction:{...action,provenance:"NAVER_LOCAL"}}])expect(()=>parseNeutralCandidate({...exact,...patch})).toThrow();
 });
 it("keeps general epochs and binds source comparison to the requested identity",()=>{
  const request=parseNeutralSourceComparisonRequest({url:"https://www.instagram.com/p/DemoPlace0X/",saveProof:"ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA",selectedCandidateIds:["candidate"],identityChoices:[{candidateId:"candidate",identityChoice:{kind:"NEW"}}]});
  const item={candidateId:"candidate",expectedCardId:null,expectedRevision:null,action:"NEW",existingInformation:null,incomingInformation:null};
  const response={schemaVersion:"saved-place-source-information-comparison.v2",dataEpoch:"11111111-1111-7111-8111-111111111111",items:[item]};
  expect(parseNeutralSourceComparison(response,request).dataEpoch).toBe(response.dataEpoch);expect(()=>parseNeutralSourceComparison({...response,dataEpoch:"broken"},request)).toThrow();
  const existing={...item,expectedCardId:id,expectedRevision:2,action:"ALREADY_LINKED"};
  expect(()=>parseNeutralSourceComparison({...response,items:[existing]},request)).toThrow();
  const existingRequest=parseNeutralSourceComparisonRequest({...request,identityChoices:[{candidateId:"candidate",identityChoice:{kind:"EXISTING",placeId:id,cardId:id,expectedRevision:2}}]});
  expect(parseNeutralSourceComparison({...response,items:[existing]},existingRequest).items[0]?.expectedCardId).toBe(id);
  for(const changed of [item,{...existing,expectedCardId:"22222222-2222-4222-8222-222222222222"},{...existing,expectedRevision:3}])expect(()=>parseNeutralSourceComparison({...response,items:[changed]},existingRequest)).toThrow();
 });
 // Synthetic size-boundary seam: its oversized ID is not a valid comparison request.
 // The route-level cap is checked independently; this is not a live overflow reproduction.
 it("measures the original comparison envelope including its epoch",()=>{
  const item={candidateId:"",expectedCardId:null,expectedRevision:null,action:"NEW",existingInformation:null,incomingInformation:null};
  const old={schemaVersion:"saved-place-source-information-comparison.v1",items:[item]};
  item.candidateId="x".repeat(262144-utf8ByteLength(JSON.stringify(old)));
  const request={url:"https://www.instagram.com/p/DemoPlace0X/",saveProof:"ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA",selectedCandidateIds:[item.candidateId],identityChoices:[]};
  expect(utf8ByteLength(JSON.stringify(old))).toBe(262144);expect(parseSourceInformationComparison(old,request).items).toHaveLength(1);
  const response={...old,schemaVersion:"saved-place-source-information-comparison.v2",dataEpoch:id};
  expect(utf8ByteLength(JSON.stringify(response))).toBeGreaterThan(262144);expect(()=>parseNeutralSourceComparison(response,request)).toThrow();
 });
 it("preserves inherited page size, dismissal, descending order and cursor bounds",()=>{
  const low=reviewJob("11111111-1111-4111-8111-111111111111"),high=reviewJob("22222222-2222-4222-8222-222222222222");
  const root={schemaVersion:"extraction-job-list.v2",profile:"NAVER_V1",dataEpoch:id,items:[high,low],nextCursor:"cursor_1.-"};expect(parseNeutralExtractionJobList(root).items.map(j=>j.jobId)).toEqual([high.jobId,low.jobId]);
  const fractional=(job:ReturnType<typeof reviewJob>,fraction:string)=>({...job,createdAt:`2026-10-01T00:00:00.${fraction}Z`,processingDeadlineAt:`2026-10-01T00:15:00.${fraction}Z`,expiresAt:`2026-10-02T00:00:00.${fraction}Z`});
  const microseconds=[fractional(low,"000002"),fractional(high,"000001")];expect(parseNeutralExtractionJobList({...root,items:microseconds}).items).toHaveLength(2);expect(()=>parseNeutralExtractionJobList({...root,items:[...microseconds].reverse()})).toThrow();
  expect(parseNeutralExtractionJobList({...root,items:[fractional(high,"1"),fractional(low,"100000")]}).items).toHaveLength(2);
  expect(()=>parseNeutralExtractionJobList({...root,items:[fractional(low,"1"),fractional(high,"100000")]})).toThrow();
  expect(()=>parseNeutralExtractionJobList({...root,items:[low,fractional(high,"000000")]})).toThrow();
  const fifty=Array.from({length:50},(_,i)=>reviewJob(`00000000-0000-4000-8000-${(50-i).toString().padStart(12,"0")}`));expect(parseNeutralExtractionJobList({...root,items:fifty,nextCursor:"a".repeat(4096)}).items).toHaveLength(50);
  for(const patch of [{items:[...fifty,reviewJob("00000000-0000-4000-8000-000000000000")]},{items:[{...high,dismissed:true}]},{items:[low,high]},{items:[high,{...low,createdAt:"2026-10-01T00:00:01Z"}]},{items:[high,high]},{nextCursor:"a".repeat(4097)},{nextCursor:"cursor/invalid"}])expect(()=>parseNeutralExtractionJobList({...root,...patch})).toThrow();
 });
 it("allows stored false retryability while rejecting true for terminal-invalid failures",()=>{
  const job=reviewJob(id);expect(parseNeutralExtractionJob({...job,retryable:true}).retryable).toBe(true);
  const terminal={...job,failureCode:"RESULT_INVALID"};expect(parseNeutralExtractionJob(terminal).retryable).toBe(false);expect(()=>parseNeutralExtractionJob({...terminal,retryable:true})).toThrow();
 });

 it("binds saved category labels without reclassifying the authoritative library category",()=>{
  const base=reviewCard();
  for(const [raw,label] of [["카페>디저트","디저트"],["  카페 > 디저트 > ","디저트"],["카페>\u00a0디저트\uFEFF>\u2007","디저트"]] as const){
   const card={...base,providerCategoryRaw:raw,category:{name:raw,groupCode:null,groupName:null},displayCategoryLabel:label};
   expect(parseNeutralSavedPlaceCard(card).displayCategoryLabel).toBe(label);
   expect(parseNeutralSavedPlaceCard({...card,libraryCategory:"OTHER"}).libraryCategory).toBe("OTHER");
   expect(()=>parseNeutralSavedPlaceCard({...card,displayCategoryLabel:"맛집"})).toThrow();
  }
  for(const [libraryCategory,displayCategoryLabel] of [["CAFE","카페"],["FOOD","맛집"],["EXHIBITION","전시"],["POPUP","팝업"],["OTHER","기타"]] as const){
   for(const raw of [null,"> >"]){const card={...base,providerCategoryRaw:raw,category:{name:raw,groupCode:null,groupName:null},libraryCategory,displayCategoryLabel};expect(parseNeutralSavedPlaceCard(card).displayCategoryLabel).toBe(displayCategoryLabel);expect(()=>parseNeutralSavedPlaceCard({...card,displayCategoryLabel:"다른분류"})).toThrow();}
  }
  expect(parseNeutralSavedPlaceCard({...base,rewardGroupId:"11111111-1111-7111-8111-111111111111"}).rewardGroupId).toBe("11111111-1111-7111-8111-111111111111");
 });
 it("excludes region conflicts at selectable lookup and map boundaries while retaining floor/unit differences",()=>{
  const lookup={status:"SINGLE_CANDIDATE",reasonCode:null,retryable:false,candidates:[candidate],diagnostic:null};
  for(const regionMatch of ["MATCHED","UNVERIFIABLE","NOT_CONSTRAINED"]){const c={...candidate,regionMatch,floorUnitMatch:{floor:"CONFLICTED",unit:"CONFLICTED"}};expect(parseNaverPlaceLookup({...lookup,candidates:[c]}).candidates).toHaveLength(1);}
  const conflicted={...candidate,regionMatch:"CONFLICTED"};
  expect(()=>parseNaverPlaceLookup({...lookup,candidates:[conflicted]})).toThrow();
  expect(()=>parseNaverPlaceLookup({...lookup,status:"AMBIGUOUS",candidates:[candidate,{...conflicted,candidateId:"other"}]})).toThrow();
  const root={schemaVersion:"map-search.v2",profile:"NAVER_V1",dataEpoch:id,searchId:id,status:"FOUND",results:[conflicted],selectionProof:proof,expiresAt:"2026-10-01T00:10:00Z"};
  expect(()=>parseNeutralMapSearchResponse(root)).toThrow();
 });
 it("requires canonical proof envelopes at every neutral save, compare and composition boundary",()=>{
  const url="https://www.instagram.com/p/DemoPlace0X/";
  const batch={url,saveProof:proof,idempotencyKey:id,selections:[{origin:"NAVER_VERIFIED",candidateId:"candidate",sourceInformationChoice:{expectedCardId:null,expectedRevision:null,decision:"AUTO"}}]};
  const comparison={url,saveProof:proof,selectedCandidateIds:["candidate"],identityChoices:[]};
  const source={selectionContext:{kind:"SOURCE_RESULT",jobId:id,resultRevision:1},selections:[{candidateId:"candidate",sourceEntryId:"pc-1",origin:"AUTO"}],url,baseSaveProof:proof,manualSearchProofs:[]};
  const map={selectionContext:{kind:"MAP_SEARCH",requestId:id},selections:[{candidateId:"candidate"}],mapSearchSelectionProof:proof};
  expect(parseNeutralSaveBatchRequest(batch).saveProof).toBe(proof);expect(parseNeutralSourceComparisonRequest(comparison).saveProof).toBe(proof);expect(parseNeutralSourceProofComposition(source).baseSaveProof).toBe(proof);expect(parseNeutralMapProofComposition(map).mapSearchSelectionProof).toBe(proof);
  const invalid=["한글","ppsp1.invalid",proof+"=",proof.replace("fixture","x".repeat(33)),proof.replace("AAAAAAAAAAAAAAAA.","AAAAAAAAAAAAAAA."),proof.slice(0,-1)+"B",proof.replace(/A+$/,"A".repeat(22)),proof.replace(/A+$/,"A".repeat(131095))];
  for(const bad of invalid){expect(()=>parseNeutralSaveBatchRequest({...batch,saveProof:bad})).toThrow();expect(()=>parseNeutralSourceComparisonRequest({...comparison,saveProof:bad})).toThrow();expect(()=>parseNeutralSourceProofComposition({...source,baseSaveProof:bad})).toThrow();expect(()=>parseNeutralSourceProofComposition({...source,selections:[{candidateId:"manual",sourceEntryId:"pc-1",origin:"MANUAL"}],baseSaveProof:null,manualSearchProofs:[bad]})).toThrow();expect(()=>parseNeutralMapProofComposition({...map,mapSearchSelectionProof:bad})).toThrow();}
  const large=proof.replace(/A+$/,"A".repeat(44000));expect(parseNeutralSourceProofComposition({...source,baseSaveProof:large}).baseSaveProof).toBe(large);expect(()=>parseNeutralMapProofComposition({...map,mapSearchSelectionProof:large})).toThrow();
 });


 it("requires an actual matching Place anchor for every nonnull external alias",()=>{
  const alias={provider:"NAVER",externalId:"123"};
  for(const observedPlaceUrl of ["https://map.naver.com/p/entry/place/123","https://m.place.naver.com/restaurant/123/home?x=1"]){
   expect(parseNeutralCandidate({...candidate,externalAlias:alias,observedPlaceUrl}).externalAlias).toEqual(alias);
   expect(parseNeutralCandidate({...candidate,observedPlaceUrl}).externalAlias).toBeNull();
   expect(()=>parseNeutralCandidate({...candidate,externalAlias:{...alias,externalId:"456"},observedPlaceUrl})).toThrow();
  }
  expect(()=>parseNeutralCandidate({...candidate,externalAlias:alias})).toThrow();
  const coordinate={lat:35.87,lng:128.6,kind:"NAVER_POI"};const mapAction={provider:"NAVER",mode:"COORDINATE",provenance:"NAVER_POI",url:"https://map.naver.com/p?c=128.6,35.87"};
  expect(()=>parseNeutralCandidate({...candidate,coordinate,mapAction,externalAlias:alias})).toThrow();
 });
 it("rejects raw Unicode whitespace consistently across candidate URLs",()=>{
  const anchor="https://map.naver.com/p/entry/place/123";
  for(const suffix of ["?tracking=x\u00a0y","?tracking=x\uFEFFy"]){
   expect(()=>parseNeutralCandidate({...candidate,mapAction:{...candidate.mapAction,url:candidate.mapAction.url+suffix}})).toThrow();
   expect(()=>parseNeutralCandidate({...candidate,observedPlaceUrl:anchor+suffix})).toThrow();
  }
  const observedPlaceUrl=anchor+"?tracking=x%20y";
  expect(parseNeutralCandidate({...candidate,observedPlaceUrl,mapAction:{...candidate.mapAction,url:candidate.mapAction.url+"?tracking=x%20y"}}).observedPlaceUrl).toBe(observedPlaceUrl);
 });
 it("accepts only bounded non-whitespace HTTPS candidate homepage targets",()=>{
  for(const websiteUrl of ["https://example.com","https://example.com/카페?q=1#home"])
   expect(parseNeutralCandidate({...candidate,websiteUrl}).websiteUrl).toBe(websiteUrl);
  for(const websiteUrl of ["https://","http://example.com","https://example.com/a b","https://example.com/a\u00a0b","https://example.com/a\uFEFFb","https://example.com/"+"x".repeat(4096)])
   expect(()=>parseNeutralCandidate({...candidate,websiteUrl})).toThrow();
 });
 it("binds job diagnostics only to provider-caused failures across status, list and progress",()=>{
  const failureDiagnostic={schemaVersion:"place-provider-diagnostic.v1",stage:"NAVER_LOCAL",code:"AUTHENTICATION_FAILED",retryable:false};
  const base=reviewJob(id),valid={...base,failureDiagnostic};
  expect(parseNeutralExtractionJob(valid).failureDiagnostic).toEqual(failureDiagnostic);
  expect(parseNeutralExtractionJob({...valid,retryable:true}).retryable).toBe(true);
  expect(parseNeutralExtractionJob(base).failureDiagnostic).toBeNull();
  const list=(job:unknown)=>({schemaVersion:"extraction-job-list.v2",profile:"NAVER_V1",dataEpoch:id,items:[job],nextCursor:null});
  const progress=(job:unknown)=>({schemaVersion:"extraction-job-progress.v2",profile:"NAVER_V1",dataEpoch:id,job,stage:"TERMINAL"});
  for(const failureCode of ["SOURCE_UNAVAILABLE","EXTRACTION_UNAVAILABLE","RESULT_INVALID","RESULT_TOO_LARGE","PROCESSING_OUTCOME_UNKNOWN","PROCESSING_DEADLINE_EXCEEDED","INFRASTRUCTURE_UNAVAILABLE","PROVIDER_BUDGET_EXHAUSTED","RETENTION_NOT_AUTHORIZED"]){
   const invalid={...valid,failureCode};expect(()=>parseNeutralExtractionJob(invalid)).toThrow();expect(()=>parseNeutralExtractionJobList(list(invalid))).toThrow();expect(()=>parseNeutralExtractionJobProgress(progress(invalid))).toThrow();
   expect(parseNeutralExtractionJob({...invalid,failureDiagnostic:null}).failureDiagnostic).toBeNull();
  }
  for(const status of ["QUEUED","PROCESSING","READY","NO_CANDIDATE","EXPIRED"]){
   const job={...base,status,notificationRevision:["QUEUED","PROCESSING"].includes(status)?1:status==="EXPIRED"?3:2,failureCode:null,completedAt:["QUEUED","PROCESSING","EXPIRED"].includes(status)?null:base.completedAt,candidateCount:status==="READY"?1:null};
   expect(parseNeutralExtractionJob(job).failureDiagnostic).toBeNull();expect(()=>parseNeutralExtractionJob({...job,failureDiagnostic})).toThrow();
  }
 });


 it("compares canonical saved coordinate bounds without floating-point rounding",()=>{
  const base=reviewCard();
  for(const [longitude,latitude] of [["124.000000000000000","33.000000000000000"],["132.000000000000000","39.000000000000000"],["131.999999999999999","38.999999999999999"],["124.000000000000001","33.000000000000001"]]){
   const location={longitude,latitude};expect(parseNeutralSavedPlaceCard({...base,location}).location).toEqual(location);
  }
  for(const [longitude,latitude] of [["132.000000000000001","39.000000000000000"],["132.000000000000000","39.000000000000001"],["123.999999999999999","33.000000000000000"],["124.000000000000000","32.999999999999999"]])
   expect(()=>parseNeutralSavedPlaceCard({...base,location:{longitude,latitude}})).toThrow();
 });


 it("requires distinct place and card identities within one candidate's owner-scoped options",()=>{
  const first={placeId:id,cardId:id,revision:1,name:"카페",address:"대구 중구"};
  const second={...first,placeId:"22222222-2222-4222-8222-222222222222",cardId:"33333333-3333-4333-8333-333333333333"};
  const choose={...candidate,identitySelection:"CHOOSE_EXISTING_OR_NEW",identityOptions:[first,second]};
  expect(parseNeutralCandidate(choose).identityOptions).toHaveLength(2);
  expect(()=>parseNeutralCandidate({...choose,identityOptions:[first,{...second,placeId:first.placeId}]})).toThrow();
  expect(()=>parseNeutralCandidate({...choose,identityOptions:[first,{...second,cardId:first.cardId}]})).toThrow();
  const identityChoice={kind:"EXISTING",placeId:first.placeId,cardId:first.cardId,expectedRevision:1};
  const composition={selectionContext:{kind:"SOURCE_RESULT",jobId:id,resultRevision:1},selections:[{candidateId:"one",sourceEntryId:"pc-1",origin:"AUTO",identityChoice},{candidateId:"two",sourceEntryId:"pc-2",origin:"AUTO",identityChoice}],url:"https://www.instagram.com/p/DemoPlace0X/",baseSaveProof:proof,manualSearchProofs:[]};
  expect(parseNeutralSourceProofComposition(composition).selections).toHaveLength(2);
 });

 it("rejects terminal completion before creation at full microsecond precision",()=>{
  for(const status of ["READY","NO_CANDIDATE","FAILED"] as const) {
   const job={...reviewJob(id),status,candidateCount:status==="READY"?1:null,failureCode:status==="FAILED"?"PLACE_PROVIDER_UNAVAILABLE":null,createdAt:"2026-10-01T00:00:00.100001Z",processingDeadlineAt:"2026-10-01T00:15:00.100001Z",expiresAt:"2026-10-02T00:00:00.100001Z"};
   for(const completedAt of ["2026-09-30T23:59:59.999999Z","2026-10-01T00:00:00.100000Z"]) {
    const invalid={...job,completedAt};expect(()=>parseNeutralExtractionJob(invalid)).toThrow();
    expect(()=>parseNeutralExtractionJobList({schemaVersion:"extraction-job-list.v2",profile:"NAVER_V1",dataEpoch:id,items:[invalid],nextCursor:null})).toThrow();
    expect(()=>parseNeutralExtractionJobProgress({schemaVersion:"extraction-job-progress.v2",profile:"NAVER_V1",dataEpoch:id,job:invalid,stage:status==="READY"?"COMPLETE":"TERMINAL"})).toThrow();
   }
   for(const completedAt of [job.createdAt,"2026-10-01T00:00:00.100002Z"])expect(parseNeutralExtractionJob({...job,completedAt}).completedAt).toBe(completedAt);
  }
  const equal={...reviewJob(id),createdAt:"2026-10-01T00:00:00.1Z",processingDeadlineAt:"2026-10-01T00:15:00.100Z",expiresAt:"2026-10-02T00:00:00.100000Z",completedAt:"2026-10-01T00:00:00.100000Z"};
  expect(parseNeutralExtractionJob(equal).completedAt).toBe(equal.completedAt);
  const zero={...reviewJob(id),completedAt:"2026-10-01T00:00:00.000000Z"};expect(parseNeutralExtractionJob(zero).completedAt).toBe(zero.completedAt);
  for(const status of ["QUEUED","PROCESSING"] as const)expect(parseNeutralExtractionJob({...reviewJob(id),status,notificationRevision:1,failureCode:null,completedAt:null}).completedAt).toBeNull();
 });
 it("retains exact microsecond job intervals without changing legacy readers",()=>{
  const job={...reviewJob(id),createdAt:"2026-10-01T00:00:00.000001Z",processingDeadlineAt:"2026-10-01T00:15:00.000001Z",expiresAt:"2026-10-02T00:00:00.000001Z"};
  expect(parseNeutralExtractionJob(job).createdAt).toBe(job.createdAt);
  for(const patch of [{processingDeadlineAt:"2026-10-01T00:15:00.000002Z"},{processingDeadlineAt:"2026-10-01T00:15:00.000000Z"},{expiresAt:"2026-10-02T00:00:00.000002Z"},{expiresAt:"2026-10-02T00:00:00.000000Z"}])expect(()=>parseNeutralExtractionJob({...job,...patch})).toThrow();
  for(const [created,deadline,expires] of [[".1",".100000",".100"],["",".000000",""]]){
   const same={...job,createdAt:`2026-10-01T00:00:00${created}Z`,processingDeadlineAt:`2026-10-01T00:15:00${deadline}Z`,expiresAt:`2026-10-02T00:00:00${expires}Z`};
   expect(parseNeutralExtractionJob(same).expiresAt).toBe(same.expiresAt);
  }
 });

});
function reviewCard(){return {cardId:id,placeId:id,dataEpoch:id,origin:"NAVER",identityStatus:"CONFIRMED",rewardGroupId:id,visitAvailability:"ELIGIBLE",name:candidate.name,roadAddress:candidate.roadAddress,lotAddress:null,providerCategoryRaw:"카페>디저트",category:{name:"카페>디저트",groupCode:null,groupName:null},libraryCategory:"CAFE",displayCategoryLabel:"디저트",categoryPolicyVersion:candidate.categoryPolicyVersion,location:{longitude:"126.987388200000000",latitude:"37.566610300000000"},coordinateKind:"NAVER_POI",mapAction:candidate.mapAction,revision:1};}
function reviewJob(jobId:string){return {schemaVersion:"extraction-job.v2",profile:"NAVER_V1",dataEpoch:id,jobId,status:"FAILED",revision:2,notificationRevision:2,createdAt:"2026-10-01T00:00:00Z",processingDeadlineAt:"2026-10-01T00:15:00Z",expiresAt:"2026-10-02T00:00:00Z",completedAt:"2026-10-01T00:01:00Z",failureCode:"PLACE_PROVIDER_UNAVAILABLE",retryable:false,candidateCount:null,dismissed:false,failureDiagnostic:null};}
