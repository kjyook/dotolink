package com.pinpop.placeenrichment.application.service.consumer;

import com.pinpop.placeenrichment.application.port.in.recommendation.PrepareRecommendationInputUseCase;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentReadPort;
import com.pinpop.placeenrichment.application.service.recommendation.PrepareRecommendationInputService;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.*;
import com.pinpop.placeenrichment.infrastructure.persistence.NeutralEnrichmentJsonCodec;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import tools.jackson.databind.json.JsonMapper;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class RecommendationPreparationTest {
    final NeutralRuntimeFixture f=new NeutralRuntimeFixture();
    final NeutralEnrichmentReadPort store=mock(NeutralEnrichmentReadPort.class);
    final UUID publicId=NaverPublicPlaceIdentity.fromProjection("합성 식당","서울 종로구 예시로 1",null).publicId().value();
    final Instant now=NeutralRuntimeFixture.NOW;
    NeutralEnrichmentResult graph;
    @BeforeEach void setup() throws Exception {
        var json=JsonMapper.builder().build().readTree(Files.readString(Path.of("..","frontend","packages","shared","src","saved-place-card-query","fixtures","naver-direct-result-cases.json")));
        graph=new NeutralEnrichmentJsonCodec().readResult(json.get("ready").toString());
        when(f.inputs.read(any())).thenReturn(new ReadNeutralEnrichmentInputUseCase.Result(ReadNeutralEnrichmentInputUseCase.State.AVAILABLE,
                new ReadNeutralEnrichmentInputUseCase.Input("합성 식당","서울 종로구 예시로 1",null,"FOOD",now.plusSeconds(1800),Set.of("name","roadAddress"),
                        new ReadNeutralEnrichmentInputUseCase.Selection(publicId,f.observation,now.minusSeconds(30))),now));
    }
    PrepareRecommendationInputService service(){return new PrepareRecommendationInputService(store,f.inputs,f.config,Clock.fixed(now,ZoneOffset.UTC));}
    PrepareRecommendationInputUseCase.Result prepare(){return service().prepare(new PrepareRecommendationInputUseCase.Request(f.scope.ownerId(),f.scope.dataEpoch(),f.scope.ownerBindingId()));}
    void row(Status state,NeutralEnrichmentResult result){
        row(state,result,List.of(Source.NAVER_PUBLIC_HTML));
    }
    void row(Status state,NeutralEnrichmentResult result,List<Source> sources){
        var job=f.job(state,state==Status.PARTIAL?Reason.SOURCE_INCOMPLETE:state==Status.FAILED?Reason.PROVIDER_UNAVAILABLE:state==Status.SKIPPED?Reason.STALE_TARGET:null,List.of());
        var uses=sources.stream().map(s->new NeutralEnrichmentSourceUse(UUID.randomUUID(),f.id,f.scope,f.pins.profile(s).orElseThrow(),now)).toList();
        var snapshot=job.terminal()?new NeutralEnrichmentSnapshot(UUID.randomUUID(),f.id,f.scope,f.observation,now,now.plusSeconds(1800),uses,result):null;
        when(store.latest(any(),any(),any())).thenReturn(Map.of(f.scope.ownerBindingId(),new NeutralEnrichmentReadPort.Row(job,snapshot,uses)));
    }
    @Test void readyAndPartialExportOnlyAllowedFieldsOfTheSameSettledObservation(){
        row(Status.READY,graph);var prepared=prepare();
        assertThat(prepared.state()).isEqualTo(PrepareRecommendationInputUseCase.State.READY);
        assertThat(prepared.input().publicPlaceId()).isEqualTo(publicId);
        assertThat(prepared.input().observationId()).isEqualTo(f.observation);
        assertThat(prepared.input().observedAt()).isEqualTo(now.minusSeconds(30));
        assertThat(prepared.input().keywords()).isNotEmpty();
        assertThat(service().permissions()).containsAll(prepared.input().permissions().stream().map(p->new PrepareRecommendationInputUseCase.Permission(p.source(),p.profileId(),p.revision(),p.validUntil())).toList());
        assertThat(prepared.input().permissions().getFirst().fields().keywords()).containsExactlyElementsOf(prepared.input().keywords());
        assertThat(prepared.input().toString()).doesNotContain("https:","식당");
        var fields=new EnumMap<>(graph.fields());
        var changed=fields.entrySet().stream().filter(e->e.getValue().status()==FieldStatus.PRESENT).findFirst().orElseThrow();
        fields.put(changed.getKey(),new FieldState(Applicability.APPLICABLE,FieldStatus.PARTIAL,changed.getValue().factIds()));
        var partial=new NeutralEnrichmentResult(Status.PARTIAL,POLICY,now,Reason.SOURCE_INCOMPLETE,fields,graph.facts(),graph.citations(),graph.keywords(),graph.conflicts(),graph.warnings(),graph.description());
        row(Status.PARTIAL,partial);assertThat(prepare().state()).isEqualTo(PrepareRecommendationInputUseCase.State.READY);
        assertThat(service().retained(prepared.input()).state()).isEqualTo(PrepareRecommendationInputUseCase.State.READY);
    }
    @Test void captureKeepsAllContributorsOfDuplicateKeywordsAndWithdrawalRemovesOnlyTheirFields(){
        UUID naver=graph.citations().getFirst().id(),web=UUID.randomUUID();
        var citations=new ArrayList<>(graph.citations());citations.add(new Citation(web,SourceKind.GENERAL_WEB_PAGE,RetrievalMethod.TAVILY_SEARCH,"https://example.invalid","a".repeat(64),now,null));
        var keywords=List.of(new MapFirstSnapshot.Keyword(UUID.randomUUID(),"공통",List.of(naver)),new MapFirstSnapshot.Keyword(UUID.randomUUID(),"공통",List.of(web)),
            new MapFirstSnapshot.Keyword(UUID.randomUUID(),"독립",List.of(naver)),new MapFirstSnapshot.Keyword(UUID.randomUUID(),"웹",List.of(web)));
        var mixed=new NeutralEnrichmentResult(Status.READY,POLICY,now,null,graph.fields(),graph.facts(),citations,keywords,graph.conflicts(),graph.warnings(),new Description("허용된 원본 설명입니다.",List.of(naver)));
        row(Status.READY,mixed,List.of(Source.NAVER_PUBLIC_HTML,Source.TAVILY_WEB));var captured=prepare().input();
        assertThat(captured.permissions()).hasSize(2);assertThat(captured.permissions()).allSatisfy(p->assertThat(p.fields().keywords()).contains("공통"));
        assertThat(service().retained(captured).currentInputValid()).isTrue();
        when(f.config.profiles()).thenReturn(List.of(f.pins.profile(Source.NAVER_PUBLIC_HTML).orElseThrow()));
        var filtered=service().retained(captured);
        assertThat(filtered.state()).isEqualTo(PrepareRecommendationInputUseCase.State.READY);assertThat(filtered.currentInputValid()).isFalse();
        assertThat(filtered.input().description()).isEqualTo("허용된 원본 설명입니다.");assertThat(filtered.input().keywords()).containsExactly("독립");
        assertThat(filtered.input().permissions()).hasSize(1);
        // Fresh capture also cannot treat a duplicate keyword's remaining source as alternative evidence.
        assertThat(prepare().input().keywords()).containsExactly("독립");
    }
    @Test void expiredAggregateDoesNotBlockRecoveryFromAnUnexpiredContributorAndNoEnrichmentMeansNoInput(){
        var naver=f.pins.profile(Source.NAVER_PUBLIC_HTML).orElseThrow();var web=f.pins.profile(Source.TAVILY_WEB).orElseThrow();
        var permissions=List.of(new PrepareRecommendationInputUseCase.Permission(naver.source().name(),naver.profileId(),naver.revisionDigest(),now.plusSeconds(1000),new PrepareRecommendationInputUseCase.FieldUse(true,List.of())),
            new PrepareRecommendationInputUseCase.Permission(web.source().name(),web.profileId(),web.revisionDigest(),now.minusSeconds(1),new PrepareRecommendationInputUseCase.FieldUse(false,List.of("웹"))));
        var old=new PrepareRecommendationInputUseCase.Prepared(publicId,null,null,f.observation,now.minusSeconds(30),"식당","서울","FOOD","허용 설명",List.of("웹"),"READY",UUID.randomUUID(),permissions,now.minusSeconds(1));
        var filtered=service().retained(old);
        assertThat(filtered.state()).isEqualTo(PrepareRecommendationInputUseCase.State.READY);assertThat(filtered.currentInputValid()).isFalse();
        assertThat(filtered.input().description()).isEqualTo("허용 설명");assertThat(filtered.input().keywords()).isEmpty();assertThat(filtered.input().permittedUntil()).isEqualTo(now.plusSeconds(1000));
        when(f.config.profiles()).thenReturn(List.of());assertThat(service().retained(old).state()).isEqualTo(PrepareRecommendationInputUseCase.State.INELIGIBLE);
        verifyNoInteractions(store,f.inputs,f.execution);
    }
    @Test void originalCompletedJobCanBePreparedWhileTheLatestJobIsWaiting(){
        row(Status.READY,graph);
        var original=store.latest(f.scope.ownerId(),f.scope.dataEpoch(),List.of(f.scope.ownerBindingId())).get(f.scope.ownerBindingId());
        when(store.byJob(f.scope.ownerId(),f.scope.dataEpoch(),List.of(f.id))).thenReturn(Map.of(f.id,original));
        row(Status.PROCESSING,null);
        assertThat(prepare().state()).isEqualTo(PrepareRecommendationInputUseCase.State.WAITING);
        var request=new PrepareRecommendationInputUseCase.Request(f.scope.ownerId(),f.scope.dataEpoch(),f.scope.ownerBindingId(),f.id);
        assertThat(service().prepare(request).input().observationId()).isEqualTo(f.observation);
        row(Status.FAILED,NeutralEnrichmentResult.empty(Status.FAILED,Reason.PROVIDER_UNAVAILABLE,now));
        assertThat(prepare().state()).isEqualTo(PrepareRecommendationInputUseCase.State.INELIGIBLE);
        assertThat(service().prepare(request).input().observationId()).isEqualTo(f.observation);
        assertThat(service().prepare(new PrepareRecommendationInputUseCase.Request(UUID.randomUUID(),f.scope.dataEpoch(),f.scope.ownerBindingId(),f.id)).input()).isNull();
        when(store.byJob(any(),any(),any())).thenReturn(Map.of(f.id,original));
        assertThat(service().prepare(new PrepareRecommendationInputUseCase.Request(UUID.randomUUID(),f.scope.dataEpoch(),f.scope.ownerBindingId(),f.id)).state()).isEqualTo(PrepareRecommendationInputUseCase.State.UNAVAILABLE);
        assertThat(service().prepare(new PrepareRecommendationInputUseCase.Request(f.scope.ownerId(),f.scope.dataEpoch(),UUID.randomUUID(),f.id)).state()).isEqualTo(PrepareRecommendationInputUseCase.State.UNAVAILABLE);
    }
    @Test void sharedPreparationWalksExistingPredecessorsSoReadyAIsNotBlockedByWaitingB(){
        row(Status.READY,graph);var a=store.latest(f.scope.ownerId(),f.scope.dataEpoch(),List.of(f.scope.ownerBindingId())).get(f.scope.ownerBindingId());
        UUID b=UUID.randomUUID();var original=a.job();
        var pending=new NeutralEnrichmentJob(b,f.scope,UUID.randomUUID(),original.id(),1,f.pins,Status.PENDING,now,now,0,0,null,null,null,null,List.of());
        when(store.latest(any(),any(),any())).thenReturn(Map.of(f.scope.ownerBindingId(),new NeutralEnrichmentReadPort.Row(pending,null,List.of())));
        when(f.jobs.find(original.id(),false)).thenReturn(Optional.of(original));when(store.byJob(f.scope.ownerId(),f.scope.dataEpoch(),List.of(original.id()))).thenReturn(Map.of(original.id(),a));
        var result=service().withJobs(f.jobs).prepare(new PrepareRecommendationInputUseCase.Request(f.scope.ownerId(),f.scope.dataEpoch(),f.scope.ownerBindingId()));
        assertThat(result.state()).isEqualTo(PrepareRecommendationInputUseCase.State.READY);assertThat(result.input().observationId()).isEqualTo(f.observation);
        verify(f.inputs).read(argThat(r->r.inputObservationId().equals(f.observation)));verify(f.inputs,never()).read(argThat(r->r.inputObservationId().equals(pending.inputObservationId())));
    }
    @Test void noJobPendingRetryFailureSkipAndUnavailableNeverBecomeBasicOnlyInputs(){
        when(store.latest(any(),any(),any())).thenReturn(Map.of());assertThat(prepare().input()).isNull();
        for(Status state:List.of(Status.PENDING,Status.PROCESSING,Status.RETRY_WAIT)){
            row(state,null);assertThat(prepare().state()).isEqualTo(PrepareRecommendationInputUseCase.State.WAITING);
        }
        for(Status state:List.of(Status.FAILED,Status.SKIPPED)){
            row(state,NeutralEnrichmentResult.empty(state,state==Status.FAILED?Reason.PROVIDER_UNAVAILABLE:Reason.STALE_TARGET,state==Status.FAILED?now:null));
            assertThat(prepare().state()).isEqualTo(PrepareRecommendationInputUseCase.State.INELIGIBLE);
        }
        when(store.latest(any(),any(),any())).thenThrow(new IllegalStateException("synthetic DB failure"));
        assertThat(prepare().state()).isEqualTo(PrepareRecommendationInputUseCase.State.UNAVAILABLE);
        verifyNoInteractions(f.execution);
    }
    @Test void legacySourceProfilesAndSuccessfulResultsWithoutUsableEnrichmentDoNotExport(){
        var empty=new NeutralEnrichmentResult(Status.READY,POLICY,now,null,graph.fields(),graph.facts(),graph.citations(),List.of(),graph.conflicts(),graph.warnings(),null);
        row(Status.READY,empty);assertThat(prepare().input()).isNull();
        row(Status.READY,graph);
        var p=f.pins.profile(Source.NAVER_PUBLIC_HTML).orElseThrow();
        var legacy=new EnrichmentSourceProfile(p.source(),p.profileId(),p.accountBinding(),p.appBinding(),p.evidenceReference(),p.evidenceDigest(),p.validFrom(),p.validUntil(),p.retentionDeadline(),p.deletionObligation(),
                p.capabilities().stream().filter(c->c!=Capability.RECOMMENDATION_PUBLIC_INPUT).toList(),p.fieldAllowlist(),p.queryInputFieldAllowlist(),p.derivedOutputFieldAllowlist());
        when(f.config.profiles()).thenReturn(List.of(legacy));assertThat(prepare().input()).isNull();
        assertThat(legacy.permitsRecommendation("keywords",now)).isFalse();
        assertThat(service().permissions()).isEmpty();
    }
    @Test void legacyDetachedMixedSourceDocumentCannotGuessWhichFieldsSurviveAWithdrawnSource(){
        var permissions=f.pins.prospectiveAuthorizations().stream().map(p->new PrepareRecommendationInputUseCase.Permission(p.source().name(),p.profileId(),p.revisionDigest(),p.validUntil())).toList();
        var retained=new PrepareRecommendationInputUseCase.Prepared(publicId,null,null,f.observation,now.minusSeconds(30),"합성 식당","서울","FOOD","보존 설명",List.of("조용함"),"READY",UUID.randomUUID(),permissions,now.plusSeconds(900));
        assertThat(service().retained(retained).state()).isEqualTo(PrepareRecommendationInputUseCase.State.READY);
        when(f.config.profiles()).thenReturn(List.of(f.pins.profile(Source.NAVER_PUBLIC_HTML).orElseThrow()));
        var denied=service().retained(retained);
        assertThat(denied.state()).isEqualTo(PrepareRecommendationInputUseCase.State.INELIGIBLE);assertThat(denied.input()).isNull();
        verifyNoInteractions(store,f.inputs,f.execution);
    }
}
