package com.pinpop.placeenrichment.application.service.recommendation;

import com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase;
import com.pinpop.recommendation.application.port.in.*;
import java.time.*;
import java.util.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.Source;
import static com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile.*;

/** One source-owned preparation path for text completion, saved cards and manual repair. */
public final class SharedRecommendationService implements SharedRecommendationUseCase {
    private static final String KIND="shared-recommendation-v1";
    private static final int DOCUMENT_PAGE_SIZE = 20;
    private final SharedRecommendationStore source;
    private final SharedEnrichmentStore shared;
    private final SharedEnrichmentConfiguration config;
    private final ReadSharedPlaceInputUseCase inputs;
    private final MaintainRecommendationPlacesUseCase places;
    private final EmbedRecommendationPlacesUseCase embeddings;
    private final Clock clock;
    private final RecommendationRetentionUseCase retention;
    private final SharedUsePolicyState policies;
    public SharedRecommendationService(SharedRecommendationStore source,SharedEnrichmentStore shared,SharedEnrichmentConfiguration config,
            ReadSharedPlaceInputUseCase inputs,MaintainRecommendationPlacesUseCase places,EmbedRecommendationPlacesUseCase embeddings,
            RecommendationRetentionUseCase retention,SharedUsePolicyState policies,Clock clock){
        this.source=source;this.shared=shared;this.config=config;this.inputs=inputs;this.places=places;this.embeddings=embeddings;this.clock=clock;this.retention=retention;
        this.policies=policies;
    }
    public boolean enabled(){return config.queryEnabled();}
    public Lease beginRead(){var lease=shared.beginRead();return lease::close;}
    public List<UUID> page(UUID after,int limit){return enabled()&&source.ready()?source.page(after,limit):List.of();}
    public Update prepare(UUID publicId,Preparation purpose){
        boolean afterCommit=purpose==Preparation.TEXT_PUBLISHED;
        if(places==null||embeddings==null||!enabled()||!source.ready()||config.readPolicyMismatch())return none();
        var snapshot=source.current(publicId,true).orElse(null);
        if(snapshot==null)return reuse(publicId,purpose);
        if(!rootAllowed(snapshot.root()))return none();
        var result=snapshot.result();if(!Set.of("READY","PARTIAL").contains(result.status().name()))return none();
        var descriptionSources=Set.<Source>of();String description=null;boolean unavailableContributor=false;
        if(result.description()!=null&&!result.description().text().isBlank()){
            var sources=contributors(result.description().citationIds(),snapshot);
            if(allowed(sources,"description",snapshot)){description=result.description().text().strip();descriptionSources=sources;}
            else unavailableContributor=true;
        }
        var keywords=new TreeMap<String,Set<Source>>();
        for(var keyword:result.keywords()){
            var sources=contributors(keyword.citationIds(),snapshot);String text=keyword.text().strip();
            if(!text.isEmpty()){
                if(allowed(sources,"keywords",snapshot))keywords.merge(text,sources,(a,b)->{var union=new HashSet<>(a);union.addAll(b);return Set.copyOf(union);});
                else unavailableContributor=true;
            }
        }
        // Cached saves cannot turn a revoked document into an automatically rebuilt subset.
        if(purpose==Preparation.SAVED&&unavailableContributor)return reuse(publicId,purpose);
        if(description==null&&keywords.isEmpty())return afterCommit?none():reuse(publicId,purpose);
        var contributing=new TreeSet<Source>(descriptionSources);keywords.values().forEach(contributing::addAll);
        var permissions=new ArrayList<MaintainRecommendationPlacesUseCase.Permission>();var query=snapshot.root().input().queryRights();
        Instant until=min(query.useUntil(),query.retentionUntil());
        until=min(until,config.policy().map(p->p.localQueryInput().displayUntil(query.usedAt())).orElse(null));
        for(var kind:contributing){
            var entry=use(kind,snapshot);var use=entry.getValue();Instant deadline=use.effectiveUntil(config.profiles());until=min(until,deadline);
            var metadata=Map.of("kind",KIND,"epoch",snapshot.root().epoch().toString(),"root",snapshot.root().id().toString(),
                "incarnation",snapshot.root().incarnation().toString(),"generation",Long.toString(snapshot.generation()),"snapshot",snapshot.id().toString(),"sourceUse",entry.getKey().toString());
            // The export policy revision is independent of per-use MAX_AGE timestamps.
            permissions.add(new MaintainRecommendationPlacesUseCase.Permission(kind.name(),KIND+":"+kind.name(),digest(KIND+":"+kind.name()),deadline,
                new MaintainRecommendationPlacesUseCase.FieldUse(descriptionSources.contains(kind),keywords.entrySet().stream().filter(e->e.getValue().contains(kind)).map(Map.Entry::getKey).toList()),metadata));
        }
        var current=places.current(publicId).orElse(null);
        var expected=current==null?null:new MaintainRecommendationPlacesUseCase.ExpectedCurrent(current.input().observedAt(),current.input().observationId(),current.inputHash(),false);
        var root=snapshot.root();var update=places.accept(new MaintainRecommendationPlacesUseCase.Input("NAVER",publicId,null,null,null,
            root.input().name(),root.input().address(),inputs.category(root.epoch(),publicId).orElse("OTHER"),description,List.copyOf(keywords.keySet()),snapshot.collectedAt(),snapshot.id(),
            result.status().name(),snapshot.id(),permissions,until),expected);
        if(update.placeId()!=null)places.linkPublic(root.epoch(),publicId,update.placeId());
        if(afterCommit)embeddings.afterCommit(List.of(update));return new Update(update.placeId(),update.inputHash(),update.document(),update.needsEmbedding(),update.applied());
    }
    private Update reuse(UUID publicId,Preparation purpose){
        var current=places.current(publicId).orElse(null);
        if(current==null||current.input().permissions().stream().anyMatch(p->p.shared()==null)||!accessible(proof(current)))return none();
        var update=places.pending(publicId).orElse(null);if(update==null)return none();
        places.linkPublic(UUID.fromString(current.input().permissions().getFirst().shared().get("epoch")),publicId,update.placeId());
        return new Update(update.placeId(),update.inputHash(),update.document(),purpose==Preparation.MANUAL&&update.needsEmbedding(),false);
    }
    public Map<UUID,Proof> eligible(Optional<UUID> savedBy) {
        if (!enabled()) return Map.of();
        try (var scope = policies.recommendationReadScope()) {
            if (!source.ready() || config.readPolicyMismatch()) throw new RecommendationUseCase.Unavailable();
            var result = new HashMap<UUID,Proof>();
            UUID after = null;
            while (true) {
                var page = savedBy.isPresent() ? retention.savedPage(savedBy.orElseThrow(), after, DOCUMENT_PAGE_SIZE)
                        : retention.page(after, DOCUMENT_PAGE_SIZE);
                var proofs = page.stream().filter(SharedRecommendationService::sharedDocument)
                        .map(SharedRecommendationService::proof).toList();
                eligibleBatch(proofs).forEach(proof -> result.put(proof.placeId(), proof));
                if (page.size() < DOCUMENT_PAGE_SIZE) return Map.copyOf(result);
                after = page.getLast().placeId();
            }
        }
    }
    public Set<UUID> accessible(Collection<Proof> frozen) {
        if (!enabled()) return Set.of();
        try (var scope = policies.recommendationReadScope()) {
            if (!source.ready() || config.readPolicyMismatch()) return Set.of();
            var result = new HashSet<UUID>();
            var proofs = List.copyOf(frozen);
            for (int start = 0; start < proofs.size(); start += DOCUMENT_PAGE_SIZE) {
                eligibleBatch(proofs.subList(start, Math.min(start + DOCUMENT_PAGE_SIZE, proofs.size())))
                        .forEach(proof -> result.add(proof.placeId()));
            }
            return Set.copyOf(result);
        }
    }
    private List<Proof> eligibleBatch(List<Proof> proofs) {
        var candidates = proofs.stream().filter(proof -> !proof.contributors().isEmpty()
                && before(clock.instant(), proof.permittedUntil())).toList();
        if (candidates.isEmpty()) return List.of();

        var sourceUses = new HashSet<UUID>();
        for (var proof : candidates) {
            for (var pin : proof.contributors()) sourceUses.add(sourceUseId(pin));
        }
        var epoch = source.epoch();
        var authorizations = source.authorizations(epoch, sourceUses);
        var rootInputs = authorizations.values().stream().map(SharedRecommendationStore.Authorization::root)
                .filter(root -> root.suppressedAt() == null && root.input() != null)
                .map(SharedEnrichmentStore.Root::input).distinct().toList();
        var publicIds = rootInputs.stream().map(ReadSharedPlaceInputUseCase.Input::publicPlaceId).toList();
        try (var scope = policies.inputReadScope(epoch, publicIds)) {
            var validInputs = inputs.currentBatch(epoch, rootInputs);
            var profiles = config.profiles();
            var allowed = new ArrayList<Proof>();
            for (var proof : candidates) {
                Instant now = clock.instant();
                if (!before(now, proof.permittedUntil())) continue;
                boolean valid = proof.contributors().stream().allMatch(pin -> {
                    var authorization = authorizations.get(sourceUseId(pin));
                    return authorization != null && authorization.root().suppressedAt() == null
                            && authorization.root().input() != null
                            && Boolean.TRUE.equals(validInputs.get(authorization.root().input().publicPlaceId()))
                            && contributorAllowed(proof, pin, authorization, profiles, now);
                });
                if (valid) allowed.add(proof);
            }
            return allowed;
        }
    }
    public Set<UUID> retainedSources(){return source.ready()?retention.retainedSources():Set.of();}
    public void cleanup(){
        if(!source.ready())return;
        for(var row:documents())if(!accessible(proof(row)))retention.remove(row.input().publicPlaceId(),
            new MaintainRecommendationPlacesUseCase.ExpectedCurrent(row.input().observedAt(),row.input().observationId(),row.inputHash(),true));
    }
    private List<MaintainRecommendationPlacesUseCase.Current> documents(){
        var all=new ArrayList<MaintainRecommendationPlacesUseCase.Current>();UUID after=null;
        while(true){var page=retention.page(after,20);for(var row:page)if(sharedDocument(row))all.add(row);
            if(page.size()<20)break;after=page.getLast().placeId();}return all;
    }
    private boolean accessible(Proof input){
        if(input.contributors().isEmpty())return false;
        Instant now=clock.instant();if(!before(now,input.permittedUntil()))return false;
        for(var pin:input.contributors()){
            var authorization=source.authorization(sourceUseId(pin)).orElse(null);
            if(authorization==null||!rootAllowed(authorization.root())
                    ||!contributorAllowed(input,pin,authorization,config.profiles(),now))return false;
        }return true;
    }
    private static boolean sharedDocument(MaintainRecommendationPlacesUseCase.Current row) {
        return row.input().permissions().stream().allMatch(permission -> permission.shared() != null);
    }
    private static UUID sourceUseId(Contributor pin) {
        return UUID.fromString(pin.metadata().get("sourceUse"));
    }
    private static boolean contributorAllowed(Proof proof, Contributor pin, SharedRecommendationStore.Authorization authorization,
                                              List<SharedEnrichmentSourceProfile> profiles, Instant now) {
        var metadata = pin.metadata();
        var root = authorization.root();
        var use = authorization.use();
        if (!KIND.equals(metadata.get("kind")) || !root.incarnation().toString().equals(metadata.get("incarnation"))
                || !root.epoch().toString().equals(metadata.get("epoch")) || !root.id().toString().equals(metadata.get("root"))
                || !proof.snapshotId().toString().equals(metadata.get("snapshot"))
                || !Long.toString(authorization.generation()).equals(metadata.get("generation"))
                || !before(now, pin.validUntil()) || !use.profile().source().name().equals(pin.source())
                || !use.displayable(profiles, now)) return false;
        return (!pin.description() || allowed(use, "description", profiles, now))
                && (pin.keywords().isEmpty() || allowed(use, "keywords", profiles, now));
    }
    private static Proof proof(MaintainRecommendationPlacesUseCase.Current row){
        var input=row.input();return new Proof(row.placeId(),input.resultId(),input.permittedUntil(),input.permissions().stream()
            .map(p->new Contributor(p.source(),p.validUntil(),p.fields()!=null&&p.fields().description(),p.fields()==null?List.of():p.fields().keywords(),p.shared())).toList());
    }
    private boolean rootAllowed(SharedEnrichmentStore.Root root){
        return root.suppressedAt()==null&&root.input()!=null&&inputs.current(root.epoch(),root.input());
    }
    private Set<Source> contributors(Collection<UUID> citations,SharedRecommendationStore.Snapshot snapshot){
        var result=EnumSet.noneOf(Source.class);
        for(UUID id:citations){var citation=snapshot.result().citations().stream().filter(c->c.id().equals(id)).findFirst().orElse(null);
            if(citation==null)return Set.of();result.add(citation.sourceKind()==NeutralEnrichmentResult.SourceKind.NAVER_PLACE_OBSERVATION?Source.NAVER_PUBLIC_HTML:Source.TAVILY_WEB);}
        return Set.copyOf(result);
    }
    private boolean allowed(Set<Source> sources,String field,SharedRecommendationStore.Snapshot snapshot){
        return !sources.isEmpty()&&sources.stream().allMatch(kind->{var entry=use(kind,snapshot);return entry!=null&&allowed(entry.getValue(),field);});
    }
    private boolean allowed(SharedEnrichmentPolicy.Use use,String field){
        return allowed(use, field, config.profiles(), clock.instant());
    }
    private static boolean allowed(SharedEnrichmentPolicy.Use use, String field, List<SharedEnrichmentSourceProfile> profiles, Instant now) {
        return use.profile().permitsRecommendation(field, now) && use.displayable(profiles, now)
                && profiles.stream().anyMatch(p -> p.source() == use.profile().source() && p.permitsRecommendation(field, now));
    }
    private static Map.Entry<UUID,SharedEnrichmentPolicy.Use> use(Source kind,SharedRecommendationStore.Snapshot snapshot){
        return snapshot.uses().entrySet().stream().filter(e->!e.getValue().image()&&e.getValue().profile().source()==kind).findFirst().orElse(null);
    }
    private static Update none(){return new Update(null,null,null,false,false);}
}
