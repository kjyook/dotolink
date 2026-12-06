package com.pinpop.placeresolution.application.service.proof;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.placeresolution.bootstrap.PlaceResolutionSourcePolicyAdapter;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority;
import com.pinpop.placeresolution.application.service.*;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase.*;

class NaverSelectionProofServiceTest {
    static final Instant NOW=Instant.parse("2026-10-15T06:00:00Z");
    static final UUID OWNER=UUID.randomUUID(),EPOCH=UUID.randomUUID(),JOB=UUID.randomUUID();
    static final String URL="https://www.instagram.com/p/ABCDE/";
    static final Clock CLOCK=Clock.fixed(NOW,ZoneOffset.UTC);
    @Test void highResolutionClockKeepsSourceInventoryAndCompositionExpiryWithinCanonicalWirePrecision() {
        var fixture=new Fixture();var precise=Clock.fixed(NOW.plusNanos(123456789),ZoneOffset.UTC);var service=fixture.service(precise);
        var candidate=observed("candidate","pc-1",false,false);
        var inventory=service.issue(new Inventory(OWNER,EPOCH,new Context(ContextKind.SOURCE_RESULT,JOB,1),Origin.AUTO,URL,fixture.binding(),List.of(candidate),NOW.plusSeconds(3600)),deadline());
        assertThat(inventory.expiresAt().getNano()%1000).isZero();
        var composed=service.compose(new Command(OWNER,new Context(ContextKind.SOURCE_RESULT,JOB,1),URL,null,inventory.saveProof(),List.of(),List.of(new Input("candidate","pc-1","AUTO",null,null)),deadline()));
        assertThat(composed.expiresAt().getNano()%1000).isZero();
        assertThat(composed.expiresAt()).isBeforeOrEqualTo(precise.instant().plusSeconds(900));
        assertThat(service.verify(OWNER,composed.saveProof(),List.of("candidate"),deadline()).expiresAt()).isEqualTo(composed.expiresAt());
    }
    @Test void originalMapObservationSurvivesAnotherReplicaButCannotBeSavedBeforeExplicitComposition() {
        var fixture=new Fixture();var first=fixture.service();var second=fixture.service();var search=UUID.randomUUID();
        var observed=observed("map-candidate",null,false,false);var inventory=first.issue(map(search,observed),deadline());
        assertThatThrownBy(()->second.verify(OWNER,inventory.saveProof(),List.of("map-candidate"),deadline())).isInstanceOf(Rejected.class);
        var composed=second.compose(mapCommand(search,inventory.saveProof(),"map-candidate",null));
        var verified=first.verify(OWNER,composed.saveProof(),List.of("map-candidate"),deadline());
        assertThat(verified.context().revision()).isZero();assertThat(verified.selections().getFirst().observation().observation()).isEqualTo(observed.observation());
        assertThat(verified.selections().getFirst().observation().exactPlaceId()).isNull();
        assertThat(verified.expiresAt()).isEqualTo(NOW.plusSeconds(600));
        assertThatThrownBy(()->second.compose(mapCommand(UUID.randomUUID(),inventory.saveProof(),"map-candidate",null))).isInstanceOf(Rejected.class);
        assertThatThrownBy(()->second.verify(UUID.randomUUID(),composed.saveProof(),List.of("map-candidate"),deadline())).isInstanceOf(Rejected.class);
    }
    @Test void predecessorAeadPurposesCannotBeComposedOrUsedForANewWrite()throws Exception {
        var f=new Fixture();var service=f.service();UUID search=UUID.randomUUID();var inventory=service.issue(map(search,observed("candidate",null,false,false)),deadline());
        var codec=new PlaceSaveProofWireCodec(new SecureRandom());
        byte[] observation=open(inventory.saveProof(),"MAP_SEARCH_OBSERVATION_V3");
        String oldObservation=codec.encryptForPurpose(keys().activeKid(),keys().activeKey(),observation,"MAP_SEARCH_OBSERVATION_V2");Arrays.fill(observation,(byte)0);
        assertThatThrownBy(()->service.compose(mapCommand(search,oldObservation,"candidate",null))).isInstanceOf(Rejected.class);
        var current=service.compose(mapCommand(search,inventory.saveProof(),"candidate",null));byte[] plaintext=open(current.saveProof(),"MAP_PLACE_SELECTION_V3");
        for(String oldPurpose:List.of("MAP_PLACE_SELECTION_V2","PLACE_SAVE_SELECTION_V5")) {
            String old=codec.encryptForPurpose(keys().activeKid(),keys().activeKey(),plaintext,oldPurpose);
            assertThatThrownBy(()->service.verify(OWNER,old,List.of("candidate"),deadline())).isInstanceOf(Rejected.class);
        }
        Arrays.fill(plaintext,(byte)0);assertThat(service.verify(OWNER,current.saveProof(),List.of("candidate"),deadline()).selections()).hasSize(1);
    }
    @Test void issuingProofChecksEachObservationsActualFieldsBeforeUnion(){
        var f=new Fixture();var service=f.service();var original=observed("candidate",null,false,false);var old=original.rightsBindings().getFirst();
        var reduced=new NeutralPlaceAccessUseCase.Binding(old.source(),old.rightsProfileId(),old.rightsProfileDigest(),List.of("name"),old.validUntil(),old.retentionDeadline());
        var invalid=new Observed(original.candidateId(),original.sourceEntryId(),original.observation(),original.regionMatch(),original.floorUnitMatch(),original.identitySelection(),original.exactPlaceId(),original.exactCardId(),original.exactRevision(),original.identityOptionsSnapshotDigest(),List.of(reduced));
        assertThatThrownBy(()->service.issue(new Inventory(OWNER,EPOCH,new Context(ContextKind.MAP_SEARCH,UUID.randomUUID(),0),Origin.MAP,null,null,List.of(invalid),NOW.plusSeconds(600)),deadline())).isInstanceOf(NeutralPlaceAccessUseCase.Rejected.class);
    }
    @Test void tiktokProofBindsAutomaticAndManualInventoriesToTheSameResult() {
        var fixture = new Fixture();
        String url = "https://www.tiktok.com/@sample/photo/7694871619164032276";
        fixture.sourceUrl.set(url);
        var service = fixture.service();
        var context = new Context(ContextKind.SOURCE_RESULT, JOB, 1);
        var auto = new Input("auto", "pc-1", "AUTO", null, null);
        var manual = new Input("manual", "pc-2", "MANUAL", null, null);
        var base = service.issueTikTokInventory(new Inventory(OWNER, EPOCH, context, Origin.AUTO, url,
                fixture.binding(), List.of(observed("auto", "pc-1", false, false)), NOW.plusSeconds(900)), deadline());
        var search = new Context(ContextKind.MANUAL_SEARCH, UUID.randomUUID(), 0);
        var manualInventory = service.issueTikTokInventory(new Inventory(OWNER, EPOCH, search, Origin.MANUAL,
                url, fixture.binding(), List.of(observed("manual", null, false, false)), NOW.plusSeconds(900)), deadline());

        var command = new Command(OWNER, context, url, null, base.saveProof(),
                List.of(manualInventory.saveProof()), List.of(auto, manual), deadline());
        assertThatThrownBy(() -> service.compose(command, false)).isInstanceOf(Rejected.class);
        var result = service.compose(command, true);
        var verified = service.verifyTikTok(OWNER, result.saveProof(), List.of("auto", "manual"), deadline());
        assertThat(verified.proofVersion()).isEqualTo(8);
        assertThat(verified.sourceBinding()).isEqualTo(fixture.binding());
        assertThat(verified.selections()).extracting(Selected::sourceAssociation)
                .containsExactly(SourceAssociation.AUTO_SOURCE, SourceAssociation.MANUAL_DETACHED);
        assertThatThrownBy(() -> service.verify(OWNER, result.saveProof(), List.of("auto", "manual"), deadline()))
                .isInstanceOf(Rejected.class);
        assertThatThrownBy(() -> service.verifyTikTok(OWNER, base.saveProof(), List.of("auto"), deadline()))
                .isInstanceOf(Rejected.class);

        var wrongBinding = new SourceBinding(JOB, 1, "c".repeat(64), fixture.binding().expiresAt());
        var other = service.issueTikTokInventory(new Inventory(OWNER, EPOCH, search, Origin.MANUAL, url,
                wrongBinding, List.of(observed("manual", null, false, false)), NOW.plusSeconds(900)), deadline());
        assertThatThrownBy(() -> service.composeTikTok(new Command(OWNER, context, url, null, base.saveProof(),
                List.of(other.saveProof()), List.of(auto, manual), deadline()))).isInstanceOf(Rejected.class);
        fixture.sourceUrl.set(URL);
        assertThatThrownBy(() -> service.verifyTikTok(OWNER, result.saveProof(), List.of("auto", "manual"), deadline()))
                .isInstanceOf(Rejected.class);
    }

    @Test void compatibilitySelectorKeepsInstagramAndMapProofVersions() {
        var fixture = new Fixture();
        var service = fixture.service();
        var context = new Context(ContextKind.SOURCE_RESULT, JOB, 1);
        var inventory = service.issue(new Inventory(OWNER, EPOCH, context, Origin.AUTO, URL,
                fixture.binding(), List.of(observed("instagram", "pc-1", false, false)), NOW.plusSeconds(900)), deadline());
        var sourceProof = service.compose(new Command(OWNER, context, URL, null, inventory.saveProof(),
                List.of(), List.of(new Input("instagram", "pc-1", "AUTO", null, null)), deadline()), true);
        assertThat(service.verify(OWNER, sourceProof.saveProof(), List.of("instagram"), deadline()).proofVersion()).isEqualTo(7);
        assertThatThrownBy(() -> service.verifyTikTok(OWNER, sourceProof.saveProof(), List.of("instagram"), deadline()))
                .isInstanceOf(Rejected.class);
        UUID search = UUID.randomUUID();
        var mapInventory = service.issue(map(search, observed("map", null, false, false)), deadline());
        var mapProof = service.compose(mapCommand(search, mapInventory.saveProof(), "map", null), true);
        assertThat(service.verify(OWNER, mapProof.saveProof(), List.of("map"), deadline()).context().kind())
                .isEqualTo(ContextKind.MAP_SEARCH);
    }

    @Test void legacyCompletedSourceHasAnExplicitV6AuthorityAndIsNotReinterpretedAsV7()throws Exception{
        var f=new Fixture();var service=f.service();var candidate=observed("automatic","pc-1",false,false);
        var inventory=service.issue(new Inventory(OWNER,EPOCH,new Context(ContextKind.SOURCE_RESULT,JOB,1),Origin.AUTO,URL,f.binding(),List.of(candidate),NOW.plusSeconds(900)),deadline());
        var current=service.compose(new Command(OWNER,new Context(ContextKind.SOURCE_RESULT,JOB,1),URL,null,inventory.saveProof(),List.of(),List.of(new Input(candidate.candidateId(),"pc-1","AUTO",null,null)),deadline()));
        var verified=service.verify(OWNER,current.saveProof(),List.of(candidate.candidateId()),deadline());
        var legacy=service.verify(OWNER,NaverSourceProofTestCodec.legacyCompletedSource(current.saveProof(),keys()),List.of(candidate.candidateId()),deadline());
        assertThat(verified.proofVersion()).isEqualTo(7);assertThat(legacy.proofVersion()).isEqualTo(6);
        assertThat(legacy.selections().getFirst().sourceAssociation()).isNull();
        assertThat(legacy.selections().getFirst().candidateSelectionDigest()).isEqualTo(verified.selections().getFirst().candidateSelectionDigest());
        assertThat(legacy.selectionDigest()).isNotEqualTo(verified.selectionDigest());
    }
    @Test void tenMixedSourceSelectionsFitTheExistingWireCapWithoutNestedProofsOrNewPlaceIds() {
        var f=new Fixture();var service=f.service();var automatic=new ArrayList<Observed>();var manualTokens=new ArrayList<String>();var selected=new ArrayList<Input>();
        for(int i=1;i<=10;i++) {
            var observation=observed("candidate-"+i,i<=5?"pc-"+i:null,i%2==0,true);
            if(i<=5){automatic.add(observation);selected.add(new Input(observation.candidateId(),"pc-"+i,"AUTO",null,null));}
            else {var issued=service.issue(new Inventory(OWNER,EPOCH,new Context(ContextKind.MANUAL_SEARCH,UUID.randomUUID(),0),Origin.MANUAL,URL,null,List.of(observation),NOW.plusSeconds(900)),deadline());manualTokens.add(issued.saveProof());selected.add(new Input(observation.candidateId(),"pc-"+i,"MANUAL",new SourceContext(JOB,1,"pc-"+i),null));}
        }
        var base=service.issue(new Inventory(OWNER,EPOCH,new Context(ContextKind.SOURCE_RESULT,JOB,1),Origin.AUTO,URL,f.binding(),automatic,NOW.plusSeconds(900)),deadline());
        var issued=service.compose(new Command(OWNER,new Context(ContextKind.SOURCE_RESULT,JOB,1),URL,null,base.saveProof(),manualTokens,selected,deadline()));
        assertThat(issued.saveProof().length()).isLessThanOrEqualTo(135168);
        var ids=selected.stream().map(Input::candidateId).toList();var verified=service.verify(OWNER,issued.saveProof(),ids,deadline());
        assertThat(verified.selections()).hasSize(10);assertThat(verified.selections()).allSatisfy(s->assertThat(s.observation().exactPlaceId()).isNull());
        assertThat(verified.selections().stream().map(s->s.observation().sourceEntryId()).toList()).containsExactly("pc-1","pc-2","pc-3","pc-4","pc-5","pc-6","pc-7","pc-8","pc-9","pc-10");
        var plaintext=open(issued.saveProof(),"PLACE_SAVE_SELECTION_V7");
        try{String text=new String(plaintext,java.nio.charset.StandardCharsets.UTF_8);assertThat(text).doesNotContain(base.saveProof());for(String manual:manualTokens)assertThat(text).doesNotContain(manual);}
        finally{Arrays.fill(plaintext,(byte)0);}
        var reversed=new ArrayList<>(ids);Collections.reverse(reversed);
        assertThatThrownBy(()->service.verify(OWNER,issued.saveProof(),reversed,deadline())).isInstanceOf(Rejected.class);
    }
    @Test void realTenMixedProofsCrossTheHttpBoundaryAtExactly512KiBAndRejectOneExtraByteWithoutAProof() throws Exception {
        var f=new Fixture();var service=f.service();var automatic=new ArrayList<Observed>();var manualTokens=new ArrayList<String>();var inputs=new ArrayList<Map<String,Object>>();
        for(int i=1;i<=10;i++){
            var observed=observed("candidate-"+i,i<=5?"pc-"+i:null,i%2==0,true);
            var input=new LinkedHashMap<String,Object>();input.put("candidateId",observed.candidateId());input.put("sourceEntryId","pc-"+i);input.put("origin",i<=5?"AUTO":"MANUAL");
            if(i<=5)automatic.add(observed);else{manualTokens.add(service.issue(new Inventory(OWNER,EPOCH,new Context(ContextKind.MANUAL_SEARCH,UUID.randomUUID(),0),Origin.MANUAL,URL,null,List.of(observed),NOW.plusSeconds(900)),deadline()).saveProof());input.put("sourceContext",Map.of("jobId",JOB,"resultRevision",1,"placeContextId","pc-"+i));}inputs.add(input);
        }
        var base=service.issue(new Inventory(OWNER,EPOCH,new Context(ContextKind.SOURCE_RESULT,JOB,1),Origin.AUTO,URL,f.binding(),automatic,NOW.plusSeconds(900)),deadline());
        var json=tools.jackson.databind.json.JsonMapper.builder().build();byte[] original=json.writeValueAsBytes(Map.of("selectionContext",Map.of("kind","SOURCE_RESULT","jobId",JOB,"resultRevision",1),"url",URL,"baseSaveProof",base.saveProof(),"manualSearchProofs",manualTokens,"selections",inputs));
        assertThat(original.length).isLessThan(524288);byte[] max=Arrays.copyOf(original,524288);Arrays.fill(max,original.length,max.length,(byte)' ');
        var counted=org.mockito.Mockito.spy(service);var controller=new com.pinpop.placeresolution.api.NaverSelectionProofController(counted,new BoundedPlaceSelectionProofAdmission(),ignored->OWNER,new com.pinpop.placeresolution.api.PlaceResolutionRequestBodyReader(), new PlaceResolutionSourcePolicyAdapter());
        var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).defaultRequest(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/").header("X-PinPop-Place-Contract","neutral-v2")).build();
        var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v3/place-selection-proofs").contentType("application/json").content(max)).andReturn();response.getAsyncResult(10000);response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(response)).andReturn();
        assertThat(response.getResponse().getStatus()).isEqualTo(200);assertThat(response.getResponse().getContentAsByteArray().length).isLessThanOrEqualTo(163840);
        var proof=json.readTree(response.getResponse().getContentAsByteArray());var ids=inputs.stream().map(i->(String)i.get("candidateId")).toList();
        assertThat(service.verify(OWNER,proof.path("saveProof").asString(),ids,deadline()).selections()).hasSize(10).allSatisfy(i->assertThat(i.observation().exactPlaceId()).isNull());
        byte[] extra=Arrays.copyOf(max,524289);extra[extra.length-1]=' ';
        var rejected=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v3/place-selection-proofs").contentType("application/json").content(extra)).andReturn();rejected.getAsyncResult(10000);rejected=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(rejected)).andReturn();
        assertThat(rejected.getResponse().getStatus()).isEqualTo(413);assertThat(json.readTree(rejected.getResponse().getContentAsByteArray()).has("saveProof")).isFalse();
        var unknown=new org.springframework.mock.web.MockHttpServletRequest("POST","/api/v3/place-selection-proofs"){@Override public long getContentLengthLong(){return -1;}@Override public int getContentLength(){return -1;}};unknown.setContentType("application/json");unknown.addHeader("X-PinPop-Place-Contract","neutral-v2");unknown.setContent(extra);
        var unknownResponse=(org.springframework.http.ResponseEntity<byte[]>)controller.compose(unknown,null).getCallable().call();assertThat(unknownResponse.getStatusCode().value()).isEqualTo(413);assertThat(json.readTree(unknownResponse.getBody()).has("saveProof")).isFalse();
        org.mockito.Mockito.verify(counted,org.mockito.Mockito.times(1)).compose(org.mockito.ArgumentMatchers.any());
    }
    @Test void stalledRequestBodyUsesTheSameThreeSecondBudgetAndOversizeResponseNeverLeaksPartialProof() throws Exception {
        var invoked=new AtomicInteger();var proofs=new NaverSelectionProofUseCase(){
            public boolean available(){return true;}public Issued issue(Inventory inventory,long deadline){throw new AssertionError();}
            public Verified verify(UUID owner,String proof,List<String> ids,long deadline){throw new AssertionError();}
            public Issued compose(Command command){invoked.incrementAndGet();return new Issued("x".repeat(163841),List.of("candidate"),NOW.plusSeconds(60));}
        };
        var controller=new com.pinpop.placeresolution.api.NaverSelectionProofController(proofs,new BoundedPlaceSelectionProofAdmission(),ignored->OWNER,new com.pinpop.placeresolution.api.PlaceResolutionRequestBodyReader(), new PlaceResolutionSourcePolicyAdapter());
        var body="{\"selectionContext\":{\"kind\":\"MAP_SEARCH\",\"requestId\":\""+UUID.randomUUID()+"\"},\"selections\":[{\"candidateId\":\"candidate\"}],\"mapSearchSelectionProof\":\"token\"}";
        var request=new org.springframework.mock.web.MockHttpServletRequest("POST","/api/v3/place-selection-proofs");request.setContentType("application/json");request.addHeader("X-PinPop-Place-Contract","neutral-v2");request.setContent(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var capped=(org.springframework.http.ResponseEntity<byte[]>)controller.compose(request,null).getCallable().call();assertThat(capped.getStatusCode().value()).isEqualTo(502);assertThat(new String(capped.getBody(),java.nio.charset.StandardCharsets.UTF_8)).doesNotContain("saveProof","xxx");assertThat(invoked).hasValue(1);
        var cancelled=new java.util.concurrent.CountDownLatch(1);
        var slow=new org.springframework.mock.web.MockHttpServletRequest("POST","/api/v3/place-selection-proofs"){
            @Override public long getContentLengthLong(){return -1;}
            @Override public jakarta.servlet.ServletInputStream getInputStream(){return new jakarta.servlet.ServletInputStream(){
                public boolean isFinished(){return false;}public boolean isReady(){return true;}public void setReadListener(jakarta.servlet.ReadListener listener){throw new UnsupportedOperationException();}
                public int read() throws java.io.IOException{try{new java.util.concurrent.CountDownLatch(1).await();throw new AssertionError();}catch(InterruptedException interrupted){cancelled.countDown();Thread.currentThread().interrupt();throw new java.io.IOException("cancelled");}}
            };}
        };slow.setContentType("application/json");slow.addHeader("X-PinPop-Place-Contract","neutral-v2");long before=System.nanoTime();var timeout=(org.springframework.http.ResponseEntity<byte[]>)controller.compose(slow,null).getCallable().call();
        assertThat(timeout.getStatusCode().value()).isEqualTo(503);assertThat(System.nanoTime()-before).isBetween(2_800_000_000L,4_000_000_000L);assertThat(cancelled.await(1,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        assertThat(new String(timeout.getBody(),java.nio.charset.StandardCharsets.UTF_8)).doesNotContain("saveProof");assertThat(invoked).hasValue(1);
    }
    @Test void committedSelectionAllowsReissuedProofAfterOwnSaveWithoutChangingStableCandidateDigest() {
        var f=new Fixture();var service=f.service();var search=UUID.randomUUID();var observed=observed("candidate",null,false,false);
        var original=service.issue(map(search,observed),deadline());var command=mapCommand(search,original.saveProof(),"candidate",null);
        var first=service.compose(command);var saved=service.verify(OWNER,first.saveProof(),List.of("candidate"),deadline());
        f.committed.set(saved.selections().getFirst().candidateSelectionDigest());int before=f.inspections.get();f.rejectInspection.set(true);
        var again=service.compose(command);var verified=service.verify(OWNER,again.saveProof(),List.of("candidate"),deadline());
        assertThat(verified.selections().getFirst().candidateSelectionDigest()).isEqualTo(saved.selections().getFirst().candidateSelectionDigest());assertThat(f.inspections).hasValue(before);
    }
    @Test void ownerEpochRightsExpiryTamperAndPurposeStayBoundAcrossCompositionAndVerification() {
        var f=new Fixture();var service=f.service();UUID search=UUID.randomUUID();var inventory=service.issue(map(search,observed("candidate",null,false,false)),deadline());
        String token=inventory.saveProof();String tampered=token.substring(0,token.length()-1)+(token.endsWith("A")?"B":"A");
        assertThatThrownBy(()->service.compose(mapCommand(search,tampered,"candidate",null))).isInstanceOf(Rejected.class);
        f.rightsAllowed.set(false);assertThatThrownBy(()->service.compose(mapCommand(search,token,"candidate",null))).isInstanceOf(NeutralPlaceAccessUseCase.Rejected.class);
        f.rightsAllowed.set(true);f.epoch.set(UUID.randomUUID());assertThatThrownBy(()->service.compose(mapCommand(search,token,"candidate",null))).isInstanceOf(NeutralPlaceAccessUseCase.Rejected.class);
        f.epoch.set(EPOCH);var expired=f.service(Clock.fixed(NOW.plusSeconds(601),ZoneOffset.UTC));
        assertThatThrownBy(()->expired.compose(mapCommand(search,token,"candidate",null))).isInstanceOfSatisfying(Rejected.class,r->assertThat(r.code()).isEqualTo(Code.PROOF_EXPIRED));
        assertThatThrownBy(()->service.compose(new Command(OWNER,new Context(ContextKind.MAP_SEARCH,search,0),URL,token,null,List.of(),List.of(new Input("candidate",null,null,null,null)),deadline()))).isInstanceOf(Rejected.class);
    }
    @Test void manualProofKeepsAllAlreadySupportedCanonicalInstagramHostsAndRoutes(){
        for(String host:List.of("instagram.com","www.instagram.com","m.instagram.com"))for(String route:List.of("p","reel","reels")){
            String url="https://"+host+"/"+route+"/Boundary1/";var f=new Fixture();f.sourceUrl.set(url);f.entries.set(List.of(new NeutralProofAuthority.Entry("pc-1","카페든",null,null,null,null)));var service=f.service();var o=observed("manual",null,false,false);
            var issued=service.issue(new Inventory(OWNER,EPOCH,new Context(ContextKind.MANUAL_SEARCH,UUID.randomUUID(),0),Origin.MANUAL,url,null,List.of(o),NOW.plusSeconds(900)),deadline());
            var proof=service.compose(new Command(OWNER,new Context(ContextKind.SOURCE_RESULT,JOB,1),url,null,null,List.of(issued.saveProof()),List.of(new Input("manual","pc-1","MANUAL",new SourceContext(JOB,1,"pc-1"),null)),deadline()));
            assertThat(service.verify(OWNER,proof.saveProof(),List.of("manual"),deadline()).sourceUrl()).isEqualTo(url);
        }
    }
    @Test void manualSaveDoesNotRequireSourceNameOrAddressButOnlyExactOriginalAddressAttachesInformation(){
        var f=new Fixture();var service=f.service();var o=observed("manual",null,false,false);
        var inventory=service.issue(new Inventory(OWNER,EPOCH,new Context(ContextKind.MANUAL_SEARCH,UUID.randomUUID(),0),Origin.MANUAL,URL,null,List.of(o),NOW.plusSeconds(900)),deadline());
        var command=new Command(OWNER,new Context(ContextKind.SOURCE_RESULT,JOB,1),URL,null,null,List.of(inventory.saveProof()),List.of(new Input("manual","pc-1","MANUAL",new SourceContext(JOB,1,"pc-1"),null)),deadline());
        for(String address:List.of("대구 중구 동성로4길 113-8","대구광역시 중구 공평동 82-8")){
            f.entries.set(List.of(new NeutralProofAuthority.Entry("pc-1","완전히 다른 이름","다른지점",address,null,null)));
            var issued=service.compose(command);var verified=service.verify(OWNER,issued.saveProof(),List.of("manual"),deadline());
            assertThat(verified.proofVersion()).isEqualTo(7);var selected=verified.selections().getFirst();
            assertThat(selected.sourceAssociation()).isEqualTo(SourceAssociation.MANUAL_ADDRESS_MATCHED);
            assertThat(selected.observation().observation()).isEqualTo(o.observation());
            assertThat(selected.observation().regionMatch()).isEqualTo(NaverPlaceCandidate.Match.MATCHED);
        }
        String detachedDigest=null;
        for(String address:Arrays.asList(null,"","대구 중구","대구 중구 공평동","대구 중구 동성로4길","대구 중구 동성로4길 1","대구 중구 동성로4길 113-8 2층","대구 중구 동성로4길 113-8 201호","서울 중구 동성로4길 113-8","주소를 확인할 수 없음")){
            f.entries.set(List.of(new NeutralProofAuthority.Entry("pc-1","카페든",null,address,null,null)));
            var issued=service.compose(command);var selected=service.verify(OWNER,issued.saveProof(),List.of("manual"),deadline()).selections().getFirst();
            assertThat(selected.sourceAssociation()).as("address %s",address).isEqualTo(SourceAssociation.MANUAL_DETACHED);
            assertThat(selected.observation().observation()).isEqualTo(o.observation());detachedDigest=selected.candidateSelectionDigest();
        }
        f.committed.set(detachedDigest);f.rejectInspection.set(true);assertThat(service.compose(command).selectedCandidateIds()).containsExactly("manual");
        f.entries.set(List.of(new NeutralProofAuthority.Entry("pc-1","카페든",null,o.observation().content().roadAddress(),null,null)));
        assertThatThrownBy(()->service.compose(command)).isInstanceOfSatisfying(Rejected.class,r->assertThat(r.code()).isEqualTo(Code.IDENTITY_SELECTION_CHANGED));
    }
    @Test void exactManualAddressCannotAttachToAnOcrRowOrForgeAnEntry() {
        var f = new Fixture();
        var candidate = observed("manual",null,false,false);
        f.entries.set(List.of(new NeutralProofAuthority.Entry("pc-1","카페든",null,
                candidate.observation().content().roadAddress(),null,null,true)));
        var service = f.service();
        var inventory = service.issue(new Inventory(OWNER,EPOCH,new Context(ContextKind.MANUAL_SEARCH,UUID.randomUUID(),0),
                Origin.MANUAL,URL,null,List.of(candidate),NOW.plusSeconds(900)),deadline());
        var context = new Context(ContextKind.SOURCE_RESULT,JOB,1);
        var command = new Command(OWNER,context,URL,null,null,List.of(inventory.saveProof()),
                List.of(new Input("manual","pc-1","MANUAL",new SourceContext(JOB,1,"pc-1"),null)),deadline());
        var issued = service.compose(command);
        assertThat(service.verify(OWNER,issued.saveProof(),List.of("manual"),deadline()).selections().getFirst().sourceAssociation())
                .isEqualTo(SourceAssociation.MANUAL_DETACHED);
        var forged = new Command(OWNER,context,URL,null,null,List.of(inventory.saveProof()),
                List.of(new Input("manual","pc-2","MANUAL",new SourceContext(JOB,1,"pc-2"),null)),deadline());
        assertThatThrownBy(() -> service.compose(forged)).isInstanceOf(Rejected.class);
    }

    @Test void extraManualSlotHasNoSourceAuthorityAndInvalidRealSourceContextsRemainRejected(){
        var f=new Fixture();f.entries.set(List.of(new NeutralProofAuthority.Entry("pc-1","카페든",null,"대구 중구 동성로4길 113-8",null,null)));
        var service=f.service();var candidate=observed("manual",null,false,false);
        var inventory=service.issue(new Inventory(OWNER,EPOCH,new Context(ContextKind.MANUAL_SEARCH,UUID.randomUUID(),0),Origin.MANUAL,URL,null,List.of(candidate),NOW.plusSeconds(900)),deadline());
        for(String slot:List.of("pc-1","pc-2")){
            var command=new Command(OWNER,new Context(ContextKind.SOURCE_RESULT,JOB,1),URL,null,null,List.of(inventory.saveProof()),List.of(new Input("manual",slot,"MANUAL",null,null)),deadline());
            assertThat(service.verify(OWNER,service.compose(command).saveProof(),List.of("manual"),deadline()).selections().getFirst().sourceAssociation()).isEqualTo(SourceAssociation.MANUAL_DETACHED);
        }
        for(var context:List.of(new SourceContext(UUID.randomUUID(),1,"pc-1"),new SourceContext(JOB,2,"pc-1"),new SourceContext(JOB,1,"pc-2"))){
            var command=new Command(OWNER,new Context(ContextKind.SOURCE_RESULT,JOB,1),URL,null,null,List.of(inventory.saveProof()),List.of(new Input("manual",context.placeContextId(),"MANUAL",context,null)),deadline());
            assertThatThrownBy(()->service.compose(command)).isInstanceOf(Rejected.class);
        }
    }
    @Test void signedAssociationIsBoundToEachCandidateAndTheOrderedRoot()throws Exception{
        var f=new Fixture();f.entries.set(List.of(new NeutralProofAuthority.Entry("pc-1","카페든",null,null,null,null)));var service=f.service();
        var inventory=service.issue(new Inventory(OWNER,EPOCH,new Context(ContextKind.MANUAL_SEARCH,UUID.randomUUID(),0),Origin.MANUAL,URL,null,List.of(observed("manual",null,false,false)),NOW.plusSeconds(900)),deadline());
        var proof=service.compose(new Command(OWNER,new Context(ContextKind.SOURCE_RESULT,JOB,1),URL,null,null,List.of(inventory.saveProof()),List.of(new Input("manual","pc-1","MANUAL",new SourceContext(JOB,1,"pc-1"),null)),deadline()));
        var c=RecoveryJson.convert(RecoveryJson.parse(open(proof.saveProof(),NaverSourceSelectionClaimsV7.PURPOSE)),NaverSourceSelectionClaimsV7.class);
        for(var association:List.of(SourceAssociation.MANUAL_ADDRESS_MATCHED,SourceAssociation.AUTO_SOURCE)){
            var altered=new NaverSourceSelectionClaimsV7(c.version(),c.purpose(),c.mode(),c.owner(),c.dataEpoch(),c.context(),c.sourceUrl(),c.sourceBinding(),c.rights(),c.candidates(),List.of(association),c.selectionDigest(),c.issuedAt(),c.expiresAt());
            String token=new PlaceSaveProofWireCodec(new SecureRandom()).encryptForPurpose(keys().activeKid(),keys().activeKey(),RecoveryJson.encode(altered,98304),NaverSourceSelectionClaimsV7.PURPOSE);
            assertThatThrownBy(()->service.verify(OWNER,token,List.of("manual"),deadline())).isInstanceOf(Rejected.class);
        }
        assertThatThrownBy(()->f.service(Clock.fixed(NOW.plusSeconds(901),ZoneOffset.UTC)).verify(OWNER,proof.saveProof(),List.of("manual"),deadline())).isInstanceOfSatisfying(Rejected.class,r->assertThat(r.code()).isEqualTo(Code.PROOF_EXPIRED));
    }
    @Test void alreadyDecodedNameAndCategoryAreNotDecodedAgainWhenCreatingKeys() {
        var place=new PlaceDiscovery.Place("A &amp;", "대구 중구 동성로4길 1",null,"카페&gt;디저트",null,null,null,null);
        var observation=NaverCandidateFactory.observation(place,NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL,NOW);
        assertThat(observation.content().providerCategoryRaw()).isEqualTo("카페&gt;디저트");
        assertThat(observation.content().libraryCategory()).isEqualTo(NaverPlaceCandidate.LibraryCategory.OTHER);
        assertThat(com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection(observation.content().name(),observation.content().roadAddress(),observation.content().lotAddress()).title()).isEqualTo("A &amp;");
    }
    static Inventory map(UUID search,Observed observed){return new Inventory(OWNER,EPOCH,new Context(ContextKind.MAP_SEARCH,search,0),Origin.MAP,null,null,List.of(observed),NOW.plusSeconds(600));}
    static Command mapCommand(UUID search,String proof,String candidate,Choice choice){return new Command(OWNER,new Context(ContextKind.MAP_SEARCH,search,0),null,proof,null,List.of(),List.of(new Input(candidate,null,null,null,choice)),deadline());}
    static Observed observed(String id,String entry,boolean serp,boolean large) {
        String name=large?"가".repeat(330):"카페든";
        String road=large?"대구 중구 "+"가".repeat(320)+"길 60":"대구 중구 동성로4길 113-8";
        String lot=large?"대구 중구 "+"나".repeat(320)+"동 237":"대구 중구 공평동 82-8";
        String category=large?"다".repeat(330):"카페,디저트";
        var place=new PlaceDiscovery.Place(name,road,lot,category,null,serp?null:"https://example.test/"+(large?"a".repeat(1900):"home"),serp?"https://map.naver.com/p/entry/place/2050558048":null,serp?"2050558048":null);
        var observation=NaverCandidateFactory.observation(place,NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL,NOW);
        var binding=new NeutralPlaceAccessUseCase.Binding(NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,"profile","a".repeat(64),NaverCandidateFactory.fields(observation),NOW.plusSeconds(3600),NOW.plusSeconds(7200));
        return new Observed(id,entry,observation,NaverPlaceCandidate.Match.NOT_CONSTRAINED,new NaverPlaceCandidate.FloorUnitMatch(NaverPlaceCandidate.Match.NOT_CONSTRAINED,NaverPlaceCandidate.Match.NOT_CONSTRAINED),NaverPlaceCandidate.IdentitySelection.NEW,null,null,0,"d".repeat(64),List.of(binding));
    }
    static long deadline(){return System.nanoTime()+3_000_000_000L;}
    static PlaceSaveProofKeyring keys(){return PlaceSaveProofKeyring.parse("test="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),"test");}
    static byte[] open(String token,String purpose){try{var wire=PlaceSaveProofWireCodec.parse(token);return PlaceSaveProofWireCodec.decryptForPurpose(wire,keys().key(wire.kid()),purpose);}catch(Exception impossible){throw new AssertionError(impossible);}}
    static class Fixture {
        final AtomicReference<List<NeutralProofAuthority.Entry>> entries=new AtomicReference<>(java.util.stream.IntStream.rangeClosed(1,10).mapToObj(i->new NeutralProofAuthority.Entry("pc-"+i,"가".repeat(330),null,"대구 중구 "+"나".repeat(320)+"동 237",null,null)).toList());
        final AtomicReference<String> sourceUrl=new AtomicReference<>(URL);
        final AtomicReference<UUID> epoch=new AtomicReference<>(EPOCH);final AtomicReference<String> committed=new AtomicReference<>();
        final AtomicBoolean rightsAllowed=new AtomicBoolean(true),rejectInspection=new AtomicBoolean(false);final AtomicInteger inspections=new AtomicInteger();
        SourceBinding binding(){return new SourceBinding(JOB,1,"b".repeat(64),NOW.plusSeconds(3600));}
        NaverSelectionProofService service(){return service(CLOCK);}
        NaverSelectionProofService service(Clock clock) {
            var access=new NeutralPlaceAccessUseCase(){
                public State state(UUID owner){return new State(epoch.get(),0,true,false);}
                public Binding bind(UUID owner,UUID expected,Source source,List<String> fields){throw new AssertionError();}
                public State require(UUID owner,UUID expected,List<Binding> bindings,boolean producer){if(!epoch.get().equals(expected))throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED);if(!rightsAllowed.get())throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE);return state(owner);}
            };
            NaverCandidateAuthorityUseCase identities=(owner,expected,observation,floor,deadline)->{inspections.incrementAndGet();if(rejectInspection.get())throw new AssertionError("committed binding must be reused before identity reinspection");return new NaverCandidateAuthorityUseCase.Decision(NaverPlaceCandidate.IdentitySelection.NEW,null,null,0,List.of(),"d".repeat(64));};
            var authority=new NeutralProofAuthority(){
                public Optional<String> committedSelectionDigest(UUID owner,UUID epoch,String kind,UUID id,long revision,String candidate,long deadline){return Optional.ofNullable(committed.get());}
                public NeutralProofAuthority.Source source(UUID owner,UUID epoch,UUID job,long revision,long deadline){return job.equals(JOB)&&revision==1?new NeutralProofAuthority.Source(sourceUrl.get(),binding().resultDigest(),binding().expiresAt(),entries.get()):null;}
            };
            return new NaverSelectionProofService(keys(),clock,new SecureRandom(),access,identities,authority);
        }
    }
}
