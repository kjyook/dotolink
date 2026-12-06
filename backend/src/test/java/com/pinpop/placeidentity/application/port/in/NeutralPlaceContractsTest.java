package com.pinpop.placeidentity.application.port.in;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.*;
class NeutralPlaceContractsTest {
    final UUID owner=UUID.randomUUID(),epoch=UUID.randomUUID();
    final Instant now=Instant.parse("2026-10-01T00:00:00Z"),until=now.plusSeconds(600);
    RightsBinding rights(){return new RightsBinding(Source.NAVER_LOCAL,"naver-place-v1","a".repeat(64),List.of("name"),until,until);}
    Selection selection(String candidate,SelectionContext context,IdentityChoice choice){return selection(candidate,context,choice,"pc-1");}
    Selection selection(String candidate,SelectionContext context,IdentityChoice choice,String entry){return new Selection(owner,epoch,context,candidate,context.kind()==ContextKind.MAP_SEARCH?null:entry,choice==null?IdentitySelection.NEW:IdentitySelection.CHOOSE_EXISTING_OR_NEW,choice,"b".repeat(64),Match.MATCHED,Match.NOT_CONSTRAINED,Match.NOT_CONSTRAINED,"d".repeat(64),List.of(rights()));}
    @Test void stableCandidateIsIndependentOfRootOrderAndOtherSelections(){
        var ctx=new SelectionContext(ContextKind.SOURCE_RESULT,UUID.randomUUID(),1);var a=selection("a",ctx,null);var b=selection("b",ctx,null,"pc-2");
        var first=new Composition(ctx,List.of(a,b));var reordered=new Composition(ctx,List.of(b,a));
        assertThat(NeutralSelectionDigests.candidate(first.selections().getFirst())).isEqualTo(NeutralSelectionDigests.candidate(reordered.selections().getLast()));
        assertThat(NeutralSelectionDigests.root(first)).isNotEqualTo(NeutralSelectionDigests.root(reordered));
        assertThat(NeutralSelectionDigests.candidate(a)).isNotEqualTo(NeutralSelectionDigests.candidate(selection("a",ctx,new NewPlace())));
    }
    @Test void MapZeroSourcePositiveAndChoiceCapsFailClosed(){
        var map=new SelectionContext(ContextKind.MAP_SEARCH,UUID.randomUUID(),0);
        assertThatThrownBy(()->new SelectionContext(ContextKind.MAP_SEARCH,UUID.randomUUID(),1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new SelectionContext(ContextKind.SOURCE_RESULT,UUID.randomUUID(),0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new Composition(map,List.of(selection("a",map,null),selection("b",map,null)))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new Selection(owner,epoch,map,"a",null,IdentitySelection.EXACT,new NewPlace(),"b".repeat(64),Match.MATCHED,Match.NOT_CONSTRAINED,Match.NOT_CONSTRAINED,"d".repeat(64),List.of(rights()))).isInstanceOf(IllegalArgumentException.class);
        assertThat(eligibility(IdentityStatus.PROVISIONAL,true,false,false,false,null)).isEqualTo(RewardEligibility.IDENTITY_NOT_CONFIRMED);
        assertThat(eligibility(IdentityStatus.CONFIRMED,true,false,false,true,CoordinateKind.ADDRESS_GEOCODE)).isEqualTo(RewardEligibility.LOCATION_UNVERIFIED);
        assertThat(eligibility(IdentityStatus.CONFIRMED,true,false,false,false,null)).isEqualTo(RewardEligibility.ELIGIBLE);
    }
    @Test void sourceCompositionRejectsCrossJobRevisionAndPlaceContext() {
        var job=UUID.randomUUID();var context=new SelectionContext(ContextKind.SOURCE_RESULT,job,1);
        var good=new NeutralProofCompositionUseCase.SourceContext(job,1,"pc-1");
        var selection=new NeutralProofCompositionUseCase.Input("manual","pc-1","MANUAL",good,null);
        assertThat(new NeutralProofCompositionUseCase.SourceRequest(context,List.of(selection),"https://www.instagram.com/p/Test123/",null,List.of("ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA")).selections()).hasSize(1);
        for(var nested:List.of(new NeutralProofCompositionUseCase.SourceContext(UUID.randomUUID(),1,"pc-1"),new NeutralProofCompositionUseCase.SourceContext(job,2,"pc-1"),new NeutralProofCompositionUseCase.SourceContext(job,1,"pc-2"))) {
            var wrong=new NeutralProofCompositionUseCase.Input("manual","pc-1","MANUAL",nested,null);
            assertThatThrownBy(()->new NeutralProofCompositionUseCase.SourceRequest(context,List.of(wrong),"https://www.instagram.com/p/Test123/",null,List.of("ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA"))).isInstanceOf(IllegalArgumentException.class);
        }
        for(var entry:List.of("pc-0","pc-11","manual-1"))assertThatThrownBy(()->new NeutralProofCompositionUseCase.Input("auto",entry,"AUTO",null,null)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void sourceSelectionsRejectRepeatedEntriesAcrossOriginsAndAcceptTenDistinctEntries() {
        String proof="ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA",url="https://www.instagram.com/p/Test123/";
        var context=new SelectionContext(ContextKind.SOURCE_RESULT,UUID.randomUUID(),1);
        for(var origins:List.of(List.of("AUTO","AUTO"),List.of("MANUAL","MANUAL"),List.of("AUTO","MANUAL"))) {
            var inputs=List.of(new NeutralProofCompositionUseCase.Input("one","pc-1",origins.getFirst(),null,null),new NeutralProofCompositionUseCase.Input("two","pc-1",origins.getLast(),null,null));
            String base=origins.contains("AUTO")?proof:null;var manual=origins.contains("MANUAL")?List.of(proof):List.<String>of();
            assertThatThrownBy(()->new NeutralProofCompositionUseCase.SourceRequest(context,inputs,url,base,manual)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(()->new Composition(context,List.of(selection("a",context,null),selection("b",context,null)))).isInstanceOf(IllegalArgumentException.class);
        var inputs=new ArrayList<NeutralProofCompositionUseCase.Input>();var selected=new ArrayList<Selection>();
        for(int i=1;i<=10;i++) {String entry="pc-"+i;inputs.add(new NeutralProofCompositionUseCase.Input("candidate-"+i,entry,i%2==0?"MANUAL":"AUTO",null,null));selected.add(selection("candidate-"+i,context,null,entry));}
        assertThat(new NeutralProofCompositionUseCase.SourceRequest(context,inputs,url,proof,List.of(proof)).selections()).containsExactlyElementsOf(inputs);
        assertThat(new Composition(context,selected).selections()).containsExactlyElementsOf(selected);
    }
    @Test void EvidenceProfileRevisionBindingAndExpiryAreExact(){
        var profile=new PlaceRightsProfile(Source.NAVER_LOCAL,"naver-place-v1","account","app","fixture:permission","c".repeat(64),Set.of(Capability.DISPLAY),List.of("name"),now,until,until,"purge",false,false);
        var binding=profile.bind(List.of("name"),now);
        assertThat(profile.permits(binding,Set.of(Capability.DISPLAY),now,"account","app")).isTrue();
        assertThat(profile.permits(binding,Set.of(Capability.SELECTED_PROJECTION_PERSISTENCE),now,"account","app")).isFalse();
        assertThat(profile.permits(binding,Set.of(Capability.DISPLAY),until,"account","app")).isFalse();
        assertThat(profile.permits(binding,Set.of(Capability.DISPLAY),now,"other","app")).isFalse();
        assertThatThrownBy(()->new RightsBinding(Source.NAVER_LOCAL,"id","a".repeat(64),List.of("z","a"),until,until)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void selectionCannotReintroduceRegionConflictsButFloorUnitDifferencesRemainSelectable() {
        var ctx=new SelectionContext(ContextKind.SOURCE_RESULT,UUID.randomUUID(),1);
        for(var match:List.of(Match.MATCHED,Match.UNVERIFIABLE,Match.NOT_CONSTRAINED))assertThat(new Selection(owner,epoch,ctx,"a","pc-1",IdentitySelection.NEW,null,"b".repeat(64),match,Match.CONFLICTED,Match.CONFLICTED,"d".repeat(64),List.of(rights())).regionMatch()).isEqualTo(match);
        assertThatThrownBy(()->new Selection(owner,epoch,ctx,"a","pc-1",IdentitySelection.NEW,null,"b".repeat(64),Match.CONFLICTED,Match.NOT_CONSTRAINED,Match.NOT_CONSTRAINED,"d".repeat(64),List.of(rights()))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void compositionRequestAndResponseRequireCanonicalOpaqueEnvelopesWithTheirOwnCaps() {
        String proof="ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA",url="https://www.instagram.com/p/Test123/";
        var source=new SelectionContext(ContextKind.SOURCE_RESULT,UUID.randomUUID(),1);var input=new NeutralProofCompositionUseCase.Input("a","pc-1","AUTO",null,null);
        var map=new SelectionContext(ContextKind.MAP_SEARCH,UUID.randomUUID(),0);var mapInput=new NeutralProofCompositionUseCase.Input("a",null,null,null,null);
        assertThat(new NeutralProofCompositionUseCase.SourceRequest(source,List.of(input),url,proof,List.of()).baseSaveProof()).isEqualTo(proof);
        assertThatThrownBy(()->new NeutralProofCompositionUseCase.SourceRequest(source,List.of(input),url,proof,List.of(proof))).isInstanceOf(IllegalArgumentException.class).hasMessage("unused manual proof");
        var manual=new NeutralProofCompositionUseCase.Input("manual","pc-2","MANUAL",null,null);
        assertThat(new NeutralProofCompositionUseCase.SourceRequest(source,List.of(input,manual),url,proof,List.of(proof)).selections()).containsExactly(input,manual);
        assertThatThrownBy(()->new NeutralProofCompositionUseCase.SourceRequest(source,List.of(input),url,null,List.of())).isInstanceOf(IllegalArgumentException.class).hasMessage("missing selection proof");
        assertThatThrownBy(()->new NeutralProofCompositionUseCase.SourceRequest(source,List.of(manual),url,null,List.of())).isInstanceOf(IllegalArgumentException.class).hasMessage("missing selection proof");
        String secondProof=proof.replace("fixture","fixture2");
        assertThatThrownBy(()->new NeutralProofCompositionUseCase.SourceRequest(source,List.of(manual),url,null,List.of(proof,secondProof))).isInstanceOf(IllegalArgumentException.class).hasMessage("unused manual proof");
        var otherManual=new NeutralProofCompositionUseCase.Input("other-manual","pc-3","MANUAL",null,null);
        assertThat(new NeutralProofCompositionUseCase.SourceRequest(source,List.of(manual,otherManual),url,null,List.of(proof)).selections()).hasSize(2);
        assertThat(new NeutralProofCompositionUseCase.SourceRequest(source,List.of(input,manual,otherManual),url,proof,List.of(proof,secondProof)).selections()).hasSize(3);
        assertThat(new NeutralProofCompositionUseCase.MapRequest(map,List.of(mapInput),proof).mapSearchSelectionProof()).isEqualTo(proof);
        assertThat(new NeutralProofCompositionUseCase.Response(proof,List.of("a"),until).saveProof()).isEqualTo(proof);
        for(String invalid:List.of("한글","ppsp1.invalid",proof+"=",proof.substring(0,proof.length()-1)+"B",proof.replace("fixture","x".repeat(33)),proof.replaceAll("A+$","A".repeat(131095)))) {
            assertThatThrownBy(()->new NeutralProofCompositionUseCase.SourceRequest(source,List.of(input),url,invalid,List.of())).isInstanceOf(IllegalArgumentException.class).hasNoCause();
            assertThatThrownBy(()->new NeutralProofCompositionUseCase.SourceRequest(source,List.of(manual),url,null,List.of(invalid))).isInstanceOf(IllegalArgumentException.class).hasNoCause();
            assertThatThrownBy(()->new NeutralProofCompositionUseCase.MapRequest(map,List.of(mapInput),invalid)).isInstanceOf(IllegalArgumentException.class).hasNoCause();
            assertThatThrownBy(()->new NeutralProofCompositionUseCase.Response(invalid,List.of("a"),until)).isInstanceOf(IllegalArgumentException.class).hasNoCause();
        }
        String large=proof.replaceAll("A+$","A".repeat(44000));assertThat(new NeutralProofCompositionUseCase.SourceRequest(source,List.of(input),url,large,List.of()).baseSaveProof()).isEqualTo(large);
        assertThatThrownBy(()->new NeutralProofCompositionUseCase.MapRequest(map,List.of(mapInput),large)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void SourceCompositionRequiresTheSameCanonicalPublicInstagramUrlAsShared(){
        var context=new SelectionContext(ContextKind.SOURCE_RESULT,UUID.randomUUID(),1);
        var input=new NeutralProofCompositionUseCase.Input("candidate","pc-1","AUTO",null,null);
        String proof="ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA";
        for(String host:List.of("instagram.com","www.instagram.com","m.instagram.com"))for(String route:List.of("p","reel","reels"))for(String code:List.of("Ab_-5","A".repeat(64))){
            String url="https://"+host+"/"+route+"/"+code+"/";
            assertThat(new NeutralProofCompositionUseCase.SourceRequest(context,List.of(input),url,proof,List.of()).url()).isEqualTo(url);
        }
        for(String url:List.of("https://example.com/","http://www.instagram.com/p/Test123/","https://www.instagram.com/p/Test123","https://www.instagram.com/p/Test123/?q=1","https://www.instagram.com/p/Test123/#part","https://www.instagram.com:443/p/Test123/","https://name@www.instagram.com/p/Test123/","https://www.instagram.com.evil.test/p/Test123/","https://www.instagram.com/stories/Test123/","https://www.instagram.com/p/abcd/","https://www.instagram.com/p/"+"A".repeat(65)+"/","https://WWW.instagram.com/p/Test123/","https://www.instagram.com/p/%54est123/")){
            assertThatThrownBy(()->new NeutralProofCompositionUseCase.SourceRequest(context,List.of(input),url,proof,List.of())).isInstanceOf(IllegalArgumentException.class).hasMessage("invalid source proof URL");
        }
    }

}
