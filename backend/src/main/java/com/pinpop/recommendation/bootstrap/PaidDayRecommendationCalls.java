package com.pinpop.recommendation.bootstrap;

import com.pinpop.recommendation.application.port.in.RecommendationUseCase;
import com.pinpop.recommendation.application.port.out.*;
import com.pinpop.recommendation.infrastructure.DayModelJson;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.paidadmission.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.placeresolution.application.port.in.*;
import java.time.*;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;
import static com.pinpop.recommendation.application.port.out.DayRecommendationCalls.*;

/** One user admission and coordinator request cover interpretation, batched embeddings, Local and final generation. */
public final class PaidDayRecommendationCalls implements DayRecommendationCalls {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private final SyncExtractionAdmission admission;private final PaidProviderBudgetReservation budgets;private final ProviderConcurrencyCoordinator coordinator;
    private final RecommendationModelPolicy policy;private final CheckModelInferenceReadinessUseCase readiness;private final RunStructuredPromptUseCase generation;
    private final EmbeddingPort embedding;private final NaverRecommendationSearchUseCase search;private final StructuredPromptProfile interpretation,selection;
    private final DayModelJson codec=new DayModelJson();
    public PaidDayRecommendationCalls(SyncExtractionAdmission admission,PaidProviderBudgetReservation budgets,ProviderConcurrencyCoordinator coordinator,
            RecommendationModelPolicy policy,CheckModelInferenceReadinessUseCase readiness,RunStructuredPromptUseCase generation,EmbeddingPort embedding,
            NaverRecommendationSearchUseCase search,StructuredPromptProfile interpretation,StructuredPromptProfile selection){
        this.admission=admission;this.budgets=budgets;this.coordinator=coordinator;this.policy=policy;this.readiness=readiness;this.generation=generation;this.embedding=embedding;this.search=search;this.interpretation=interpretation;this.selection=selection;
    }
    public Session open(UUID owner,UUID epoch,long deadline){
        if(admission==null||budgets==null||coordinator==null||policy==null||!policy.permitsRecommendationInputs()||readiness==null||generation==null)throw new RecommendationUseCase.Unavailable();
        var ready=readiness.check();if(!(ready instanceof ModelInferenceReadiness.Ready model))throw new RecommendationUseCase.Unavailable();
        SyncExtractionAdmission.Lease paid=null;SyncExtractionAdmission.ProviderBoundary boundary=null;AdmissionLease lease=null;
        try{
            paid=admission.admit(owner,PaidExtractionOperation.DAY_RECOMMENDATION,Thread.currentThread()::isInterrupted);boundary=paid.enterProviderBoundary();
            var acquired=coordinator.acquireRequest(new RequestAdmissionCommand(ProviderRoute.DAY_RECOMMENDATION,deadline,Thread.currentThread()::isInterrupted));
            if(!(acquired instanceof AdmissionResult.Granted granted))throw new RecommendationUseCase.Unavailable();
            lease=granted.lease();return new Calls(owner,epoch,paid,boundary,lease,model.session(),deadline);
        }catch(RuntimeException failure){
            if(lease!=null)lease.close();if(boundary!=null)boundary.close();if(paid!=null)paid.close();
            if(failure instanceof SyncExtractionAdmissionException rejected&&rejected.code().status()==429)
                throw new RecommendationUseCase.Rejected(RecommendationUseCase.Rejection.valueOf(rejected.code().name()),rejected.retryAfterSeconds());
            throw failure;
        }
    }
    private final class Calls implements Session {
        private final UUID owner,epoch;private final SyncExtractionAdmission.Lease paid;private final SyncExtractionAdmission.ProviderBoundary boundary;
        private final AdmissionLease lease;private final ModelInferenceSession model;private final long deadline;
        private boolean localReserved;private int localCalls;
        private final Map<UUID,List<NeutralPlaceAccessUseCase.Binding>> rights=new HashMap<>();
        Calls(UUID owner,UUID epoch,SyncExtractionAdmission.Lease paid,SyncExtractionAdmission.ProviderBoundary boundary,AdmissionLease lease,ModelInferenceSession model,long deadline){this.owner=owner;this.epoch=epoch;this.paid=paid;this.boundary=boundary;this.lease=lease;this.model=model;this.deadline=deadline;}
        public Interpretation interpret(String query,String preference){return codec.interpretation(run(interpretation,Map.of("query",query,"preference",preference)));}
        public List<Selection> generate(Generation input){return codec.selections(run(selection,input));}
        private String run(StructuredPromptProfile profile,Object input){
            var result=generation.run(new RunStructuredPromptCommand("day-recommendation",model,profile,new StructuredPromptInput("UNTRUSTED_DAY_ITINERARY_INPUT_JSON\n"+JSON.writeValueAsString(input)),remaining(15),Thread.currentThread()::isInterrupted,lease));
            if(result instanceof RunStructuredPromptResult.Succeeded success)return success.json();throw new RecommendationUseCase.Unavailable();
        }
        public EmbeddingPort.Result embed(List<String> inputs){if(inputs.isEmpty()||inputs.size()>2)throw new IllegalArgumentException("Day query embedding count");return PaidRecommendationCalls.guardedEmbedding(coordinator,lease,embedding,inputs,remaining(15));}
        public Search search(String query){
            remaining(8);if(search==null||localCalls>=3)throw new RecommendationUseCase.Unavailable();
            if(!localReserved){
                var reserved=budgets.reserve(PaidExtractionOperation.DAY_RECOMMENDATION_SEARCH);
                if(!reserved.accepted())throw new RecommendationUseCase.Rejected(RecommendationUseCase.Rejection.SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED,reserved.retryAfterSeconds());
                localReserved=true;
            }
            localCalls++;
            return mapped(search.searchAdmitted(new NaverRecommendationSearchUseCase.Command(owner,epoch,query,lease.admissionId(),System.nanoTime()+remaining(8).toNanos(),Thread.currentThread()::isInterrupted)));
        }
        public Search restore(Confirmation place,Context context){
            remaining(8);if(search==null||!epoch.equals(context.dataEpoch()))throw new RecommendationUseCase.Invalid();
            var choice=place.identityChoice()==null?null:new NaverSelectionProofUseCase.Choice(place.identityChoice().kind(),place.identityChoice().placeId(),place.identityChoice().cardId(),place.identityChoice().expectedRevision());
            return mapped(search.restore(new NaverRecommendationSearchUseCase.Confirmation(owner,epoch,context.searchId(),context.selectionProof(),place.candidateId(),choice,Math.min(deadline,System.nanoTime()+remaining(8).toNanos()))));
        }
        private Search mapped(NaverRecommendationSearchUseCase.Snapshot snapshot){
            var response=snapshot.response();if(!epoch.equals(response.dataEpoch()))throw new RecommendationUseCase.Unavailable();
            if(response.results().isEmpty())return new Search(List.of(),null);
            if(response.results().size()>5||response.selectionProof()==null||response.selectionProof().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>32768)throw new RecommendationUseCase.Unavailable();
            var context=new Context(response.searchId(),response.selectionProof(),response.expiresAt(),epoch);rights.merge(context.searchId(),snapshot.bindings(),(a,b)->{var both=new ArrayList<>(a);both.addAll(b);return both.stream().distinct().toList();});
            var candidates=response.results().stream().map(item->{if(!(item instanceof NaverPlaceCandidate p))throw new RecommendationUseCase.Unavailable();
                Map<String,Object> wire=JSON.convertValue(p,new tools.jackson.core.type.TypeReference<Map<String,Object>>(){});
                var coordinate=p.coordinate()==null?null:new Point(p.coordinate().lat().doubleValue(),p.coordinate().lng().doubleValue(),p.coordinate().kind().name());
                return new External(p.candidateId(),p.savedCardId(),p.placeId(),p.name(),p.roadAddress()==null?p.lotAddress():p.roadAddress(),p.libraryCategory().name(),p.providerCategoryRaw(),coordinate,Collections.unmodifiableMap(wire));}).toList();
            return new Search(candidates,context);
        }
        public boolean accessible(Context context){
            remaining(15);try{search.requireAccess(owner,epoch,rights.getOrDefault(context.searchId(),List.of()));return true;}catch(NeutralPlaceAccessUseCase.Rejected denied){return false;}
        }
        private Duration remaining(int cap){if(!lease.isActive()||lease.isCancellationRequested()||Thread.currentThread().isInterrupted()||!policy.permitsRecommendationInputs())throw new RecommendationUseCase.Unavailable();long left=Math.min(Duration.ofSeconds(cap).toNanos(),deadline-System.nanoTime());if(left<=0)throw new RecommendationUseCase.Unavailable();return Duration.ofNanos(left);}
        public void close(){try{lease.close();}finally{try{boundary.close();}finally{paid.close();}}}
    }
}
