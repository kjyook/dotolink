package com.pinpop.placeenrichment.application.service.consumer;
import java.util.*;
import java.time.*;
import java.nio.file.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.application.service.query.ReadNeutralEnrichmentService;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.infrastructure.persistence.NeutralEnrichmentJsonCodec;
import com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase;
import com.pinpop.placeimage.application.port.in.ReadNeutralPlaceImagesUseCase;
import org.junit.jupiter.api.*;
import tools.jackson.databind.json.JsonMapper;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.Source.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class NeutralEnrichmentReaderTest {
    final NeutralRuntimeFixture f=new NeutralRuntimeFixture();
    final NeutralEnrichmentReadPort store=mock(NeutralEnrichmentReadPort.class);
    final ReadNeutralPlaceImagesUseCase images=mock(ReadNeutralPlaceImagesUseCase.class);
    final NeutralEnrichmentSourceUse naver=new NeutralEnrichmentSourceUse(UUID.randomUUID(),f.id,f.scope,f.pins.profile(NAVER_PUBLIC_HTML).orElseThrow(),NeutralRuntimeFixture.NOW);
    final NeutralEnrichmentSourceUse tavily=new NeutralEnrichmentSourceUse(UUID.randomUUID(),f.id,f.scope,f.pins.profile(TAVILY_WEB).orElseThrow(),NeutralRuntimeFixture.NOW);
    NeutralEnrichmentResult graph;
    @BeforeEach void ready()throws Exception{
        var json=JsonMapper.builder().build().readTree(Files.readString(Path.of("..","frontend","packages","shared","src","saved-place-card-query","fixtures","naver-direct-result-cases.json")));
        graph=new NeutralEnrichmentJsonCodec().readResult(json.get("ready").toString());
        when(f.config.queryEnabled()).thenReturn(true);
        var input=f.inputs.read(new ReadNeutralEnrichmentInputUseCase.Request(f.scope.ownerId(),f.scope.dataEpoch(),f.scope.ownerBindingId(),f.observation,false));
        when(f.inputs.readBatch(any(),any(),any())).thenReturn(Map.of(f.scope.ownerBindingId(),input));
        row(List.of(naver));
    }
    NeutralEnrichmentReadPort.Row row(List<NeutralEnrichmentSourceUse> uses){
        var snapshot=new NeutralEnrichmentSnapshot(UUID.randomUUID(),f.id,f.scope,f.observation,NeutralRuntimeFixture.NOW,NeutralRuntimeFixture.NOW.plusSeconds(1800),uses,graph);
        var row=new NeutralEnrichmentReadPort.Row(f.job(Status.READY,null,List.of()),snapshot,uses);
        when(store.latest(any(),any(),any())).thenReturn(Map.of(f.scope.ownerBindingId(),row));return row;
    }
    ReadNeutralEnrichmentService reader(){return new ReadNeutralEnrichmentService(f.config,()->true,store,f.inputs,NeutralRuntimeFixture.TX,images,Clock.fixed(NeutralRuntimeFixture.NOW,ZoneOffset.UTC));}
    @Test void unusedOptionalPinAndPaidBudgetHaveNoReadAuthority(){
        when(f.config.profiles()).thenReturn(List.of(naver.profile()));
        assertThat(reader().read(f.scope.ownerId(),f.scope.dataEpoch(),f.scope.ownerBindingId()).enrichment().status()).isEqualTo("READY");
        verify(f.config,never()).budget();verify(f.inputs).readBatch(f.scope.ownerId(),f.scope.dataEpoch(),Map.of(f.scope.ownerBindingId(),f.observation));
    }
    @Test void oneRevokedUsedSourceSuppressesTheWholeTextWithoutRewritingIt(){
        row(List.of(naver,tavily));when(f.config.profiles()).thenReturn(List.of(naver.profile()));
        assertThat(reader().read(f.scope.ownerId(),f.scope.dataEpoch(),f.scope.ownerBindingId()).enrichment()).isNull();
        assertThat(reader().keywords(f.scope.ownerId(),f.scope.dataEpoch(),List.of(f.scope.ownerBindingId())).get(f.scope.ownerBindingId())).isEmpty();
        verifyNoInteractions(f.jobs,f.results,f.execution);
    }
    @Test void invalidCurrentInputSuppressesAllDerivedText(){
        when(f.inputs.readBatch(any(),any(),any())).thenReturn(Map.of(f.scope.ownerBindingId(),new ReadNeutralEnrichmentInputUseCase.Result(ReadNeutralEnrichmentInputUseCase.State.STALE_TARGET,null,NeutralRuntimeFixture.NOW)));
        assertThat(reader().read(f.scope.ownerId(),f.scope.dataEpoch(),f.scope.ownerBindingId()).enrichment()).isNull();
    }
    @Test void oldPublishedCitationKeepsFactsAndReadyButRemovesItsLibraryKeyword(){
        var old=graph.citations().getFirst();graph=new NeutralEnrichmentResult(graph.status(),graph.policyVersion(),graph.researchedAt(),graph.reason(),graph.fields(),graph.facts(),List.of(new Citation(old.id(),old.sourceKind(),old.retrievalMethod(),old.sourceOrigin(),old.pageDigest(),old.observedAt(),old.observedAt().minusSeconds(2592000))),graph.keywords(),graph.conflicts(),graph.warnings(),graph.description());row(List.of(naver));
        var view=reader().read(f.scope.ownerId(),f.scope.dataEpoch(),f.scope.ownerBindingId());
        assertThat(view.enrichment().status()).isEqualTo("READY");assertThat(view.enrichment().keywords()).hasSize(1);assertThat(view.enrichment().facts()).hasSize(2);assertThat(view.freshness().staleCitationIds()).containsExactly(old.id());
        assertThat(reader().keywords(f.scope.ownerId(),f.scope.dataEpoch(),List.of(f.scope.ownerBindingId())).get(f.scope.ownerBindingId())).isEmpty();
        assertThat(NeutralEnrichmentFreshness.evaluate(graph,NeutralRuntimeFixture.NOW.minusSeconds(1)).evaluatedAt()).isEqualTo(graph.researchedAt());
    }
    @Test void imageUsesItsOwnRunEvenWhenLatestTextUsesARevokedSource(){
        var older=row(List.of(naver));row(List.of(naver,tavily));when(f.config.profiles()).thenReturn(List.of(naver.profile()));
        when(store.byJob(any(),any(),any())).thenReturn(Map.of(f.id,older));UUID id=UUID.randomUUID();
        when(images.current(any(),any(),any())).thenReturn(Map.of(f.scope.ownerBindingId(),new ReadNeutralPlaceImagesUseCase.Current("FAILED",f.id,f.observation,NeutralRuntimeFixture.NOW.plusSeconds(120),List.of(naver.id()),List.of(new ReadNeutralPlaceImagesUseCase.Asset(id,"place-images/v1/"+id+".webp",1,640,480)))));
        assertThat(reader().read(f.scope.ownerId(),f.scope.dataEpoch(),f.scope.ownerBindingId()).enrichment()).isNull();
        var result=reader().images(f.scope.ownerId(),f.scope.dataEpoch(),List.of(f.scope.ownerBindingId())).get(f.scope.ownerBindingId());
        assertThat(result.status()).isEqualTo("FAILED");assertThat(result.images()).hasSize(1);
        when(f.config.profiles()).thenReturn(List.of());assertThat(reader().images(f.scope.ownerId(),f.scope.dataEpoch(),List.of(f.scope.ownerBindingId())).get(f.scope.ownerBindingId()).status()).isEqualTo("SKIPPED");
    }
    @Test void capabilityOffAvoidsOptionalReadsButDatabaseFailureIsNotAnEmptySuccess(){
        when(f.config.queryEnabled()).thenReturn(false);clearInvocations(store,f.inputs);
        assertThat(reader().read(f.scope.ownerId(),f.scope.dataEpoch(),f.scope.ownerBindingId()).enrichment()).isNull();verifyNoInteractions(store,f.inputs);
        when(f.config.queryEnabled()).thenReturn(true);when(store.latest(any(),any(),any())).thenThrow(new IllegalStateException("DB unavailable"));
        assertThatThrownBy(()->reader().read(f.scope.ownerId(),f.scope.dataEpoch(),f.scope.ownerBindingId())).isInstanceOf(IllegalStateException.class);
    }
    @Test void preDispatchPendingRequiresPinnedNaverAndCurrentOriginalQueryRights(){
        var pending=new NeutralEnrichmentReadPort.Row(f.job(Status.PENDING,null,List.of()),null,List.of());
        when(store.latest(any(),any(),any())).thenReturn(Map.of(f.scope.ownerBindingId(),pending));
        when(f.config.profiles()).thenReturn(List.of(naver.profile()));
        assertThat(reader().read(f.scope.ownerId(),f.scope.dataEpoch(),f.scope.ownerBindingId()).enrichment().status()).isEqualTo("PENDING");
        when(f.config.profiles()).thenReturn(List.of(tavily.profile()));
        assertThat(reader().read(f.scope.ownerId(),f.scope.dataEpoch(),f.scope.ownerBindingId()).enrichment()).isNull();
        when(f.config.profiles()).thenReturn(List.of(naver.profile()));
        var restricted=new ReadNeutralEnrichmentInputUseCase.Input("합성 식당","서울 종로구 예시로 1",null,"FOOD",NeutralRuntimeFixture.NOW.plusSeconds(1800),Set.of());
        when(f.inputs.readBatch(any(),any(),any())).thenReturn(Map.of(f.scope.ownerBindingId(),new ReadNeutralEnrichmentInputUseCase.Result(ReadNeutralEnrichmentInputUseCase.State.AVAILABLE,restricted,NeutralRuntimeFixture.NOW)));
        assertThat(reader().read(f.scope.ownerId(),f.scope.dataEpoch(),f.scope.ownerBindingId()).enrichment()).isNull();
        verify(f.config,never()).budget();verifyNoInteractions(f.jobs,f.results,f.execution);
    }
    @Test void preDispatchPendingCannotSurvivePinnedProfileExpiryOrRevisionChange(){
        var p=naver.profile();
        var expired=new EnrichmentSourceProfile(p.source(),p.profileId(),p.accountBinding(),p.appBinding(),p.evidenceReference(),p.evidenceDigest(),p.validFrom(),NeutralRuntimeFixture.NOW,p.retentionDeadline(),p.deletionObligation(),p.capabilities(),p.fieldAllowlist(),p.queryInputFieldAllowlist(),p.derivedOutputFieldAllowlist());
        var pins=new NeutralEnrichmentPins(POLICY,NeutralEnrichmentPins.PARSER,NeutralEnrichmentPins.IMAGE,NeutralEnrichmentPins.DESCRIPTION,f.pins.inputRightsDeadline(),List.of(expired),f.pins.budget());
        var job=new NeutralEnrichmentJob(f.id,f.scope,f.observation,null,0,pins,Status.PENDING,NeutralRuntimeFixture.NOW,NeutralRuntimeFixture.NOW,0,0,null,null,null,null,List.of());
        when(store.latest(any(),any(),any())).thenReturn(Map.of(f.scope.ownerBindingId(),new NeutralEnrichmentReadPort.Row(job,null,List.of())));
        when(f.config.profiles()).thenReturn(List.of(expired));
        assertThat(reader().read(f.scope.ownerId(),f.scope.dataEpoch(),f.scope.ownerBindingId()).enrichment()).isNull();
        when(store.latest(any(),any(),any())).thenReturn(Map.of(f.scope.ownerBindingId(),new NeutralEnrichmentReadPort.Row(f.job(Status.PENDING,null,List.of()),null,List.of())));
        assertThat(reader().read(f.scope.ownerId(),f.scope.dataEpoch(),f.scope.ownerBindingId()).enrichment()).isNull();
    }
}
