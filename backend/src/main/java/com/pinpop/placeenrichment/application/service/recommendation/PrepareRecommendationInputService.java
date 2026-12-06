package com.pinpop.placeenrichment.application.service.recommendation;

import com.pinpop.placeenrichment.application.port.in.recommendation.PrepareRecommendationInputUseCase;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentReadPort;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;

/** Called inside the source's short snapshot/transaction, never by recommendation. */
public final class PrepareRecommendationInputService implements PrepareRecommendationInputUseCase {
    private final NeutralEnrichmentReadPort store;
    private final ReadNeutralEnrichmentInputUseCase inputs;
    private final NeutralEnrichmentConfigurationPort configuration;
    private final Clock clock;
    private com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentJobPort jobs;
    public PrepareRecommendationInputService withJobs(com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentJobPort value){jobs=Objects.requireNonNull(value);return this;}
    public PrepareRecommendationInputService(NeutralEnrichmentReadPort store,ReadNeutralEnrichmentInputUseCase inputs,
            NeutralEnrichmentConfigurationPort configuration,Clock clock) {
        this.store=store;this.inputs=inputs;this.configuration=configuration;this.clock=clock;
    }
    @Override public Result prepare(Request request) {
        try {
            var row=request.jobId()==null
                    ?store.latest(request.ownerId(),request.dataEpoch(),List.of(request.ownerBindingId())).get(request.ownerBindingId())
                    :store.byJob(request.ownerId(),request.dataEpoch(),List.of(request.jobId())).get(request.jobId());
            if(row==null)return denied(State.INELIGIBLE);
            var first=prepareRow(new Request(request.ownerId(),request.dataEpoch(),request.ownerBindingId(),row.job().id()),row);
            var eligible=new ArrayList<Prepared>();if(first.state()==State.READY)eligible.add(first.input());
            if(jobs!=null){
                var job=row.job();
                while(job.predecessorJobId()!=null){
                    var previous=jobs.find(job.predecessorJobId(),false).orElse(null);
                    if(previous==null||!previous.scope().equals(job.scope())||previous.generation()>=job.generation())break;
                    job=previous;
                    var prior=store.byJob(request.ownerId(),request.dataEpoch(),List.of(job.id())).get(job.id());
                    var result=prepareRow(new Request(request.ownerId(),request.dataEpoch(),request.ownerBindingId(),job.id()),prior);
                    if(result.state()==State.READY)eligible.add(result.input());
                }
            }
            return eligible.stream().max(Comparator.comparing(Prepared::observedAt).thenComparing(p->p.observationId().toString()))
                .map(p->new Result(State.READY,p)).orElse(first);
        }catch(RuntimeException unavailable){return denied(State.UNAVAILABLE);}
    }
    private Result prepareRow(Request request,NeutralEnrichmentReadPort.Row row){
        try {
            if(row==null)return denied(State.INELIGIBLE);
            var job=row.job();
            if(request.jobId()!=null&&!request.jobId().equals(job.id())||!job.scope().ownerId().equals(request.ownerId())||!job.scope().dataEpoch().equals(request.dataEpoch())
                    ||!job.scope().ownerBindingId().equals(request.ownerBindingId()))return denied(State.UNAVAILABLE);
            if(!job.terminal())return denied(State.WAITING);
            if(!success(job.status().name())||row.snapshot()==null)return denied(State.INELIGIBLE);
            var snapshot=row.snapshot();
            if(!snapshot.jobId().equals(job.id())||!snapshot.inputObservationId().equals(job.inputObservationId())
                    ||!snapshot.terminalAt().equals(job.terminalAt()))return denied(State.UNAVAILABLE);
            snapshot.result().requireTerminalAt(job.terminalAt());
            Instant now=now();
            if(!now.isBefore(snapshot.retentionDeadline())||!now.isBefore(job.pins().inputRightsDeadline()))return denied(State.INELIGIBLE);
            var authority=inputs.read(new ReadNeutralEnrichmentInputUseCase.Request(request.ownerId(),request.dataEpoch(),request.ownerBindingId(),job.inputObservationId(),false));
            if(authority.state()!=ReadNeutralEnrichmentInputUseCase.State.AVAILABLE)return denied(State.INELIGIBLE);
            var input=authority.input();
            if(input.selection()==null)return denied(State.LEGACY_ID_MISSING);
            if(!now.isBefore(input.rightsDeadline())||!input.permitsRecommendation(Set.of("name","address","category")))return denied(State.INELIGIBLE);
            var result=snapshot.result();
            var profiles=new EnumMap<Source,EnrichmentSourceProfile>(Source.class);
            for(var used:row.sourceUses()) {
                if(used.jobId().equals(job.id())&&used.scope().equals(job.scope())&&configuration.profiles().contains(used.profile())) profiles.put(used.profile().source(),used.profile());
            }
            var citations=new HashMap<UUID,Source>();
            result.citations().forEach(c->citations.put(c.id(),c.sourceKind()==NeutralEnrichmentResult.SourceKind.NAVER_PLACE_OBSERVATION?Source.NAVER_PUBLIC_HTML:Source.TAVILY_WEB));
            var descriptionSources=EnumSet.noneOf(Source.class);
            String description=null;
            if(result.description()!=null && permitted(result.description().citationIds(),"description",citations,profiles,now)) {
                description=clean(result.description().text());if(description!=null)contribute(result.description().citationIds(),citations,descriptionSources);
            }
            var keywordSources=new TreeMap<String,Set<Source>>();
            for(var keyword:result.keywords()) {
                String text=clean(keyword.text());if(text!=null)contribute(keyword.citationIds(),citations,keywordSources.computeIfAbsent(text,k->EnumSet.noneOf(Source.class)));
            }
            keywordSources.entrySet().removeIf(e->e.getValue().isEmpty()||e.getValue().stream().anyMatch(s->profiles.get(s)==null||!profiles.get(s).permitsRecommendation("keywords",now)));
            var keywords=List.copyOf(keywordSources.keySet());
            var contributing=EnumSet.copyOf(descriptionSources);keywordSources.values().forEach(contributing::addAll);
            if(description==null&&keywords.isEmpty()||contributing.isEmpty())return denied(State.INELIGIBLE);
            if(contributing.size()>1&&contributing.stream().anyMatch(s->!profiles.get(s).capabilities().contains(Capability.COMBINE_SOURCES)))return denied(State.INELIGIBLE);
            var permissions=contributing.stream().sorted().map(s->{var p=profiles.get(s);return new Permission(s.name(),p.profileId(),p.revisionDigest(),earlier(p.validUntil(),p.retentionDeadline()),
                new FieldUse(descriptionSources.contains(s),keywords.stream().filter(k->keywordSources.get(k).contains(s)).toList()));}).toList();
            // The explicit public-copy capability owns the projection's lifetime; input execution windows are checked above.
            Instant until=permissions.stream().map(Permission::validUntil).min(Instant::compareTo).orElseThrow();
            var selection=input.selection();
            return new Result(State.READY,new Prepared(selection.publicPlaceId(),request.ownerId(),request.ownerBindingId(),selection.observationId(),selection.observedAt(),input.name(),
                    input.roadAddress()!=null?input.roadAddress():input.lotAddress(),input.category(),description,keywords,job.status().name(),snapshot.id(),permissions,until));
        } catch(RuntimeException unavailable) { return denied(State.UNAVAILABLE); }
    }
    @Override public Result retained(Prepared input) {
        try {
            Instant now=now();
            if(input.publicPlaceId()==null||input.observationId()==null||input.observedAt()==null||input.resultId()==null
                    ||!success(input.status())||input.permissions().isEmpty()||input.permittedUntil()==null
                    ||clean(input.description())==null&&input.keywords().stream().noneMatch(s->clean(s)!=null))return denied(State.INELIGIBLE);
            var current=configuration.profiles();var profiles=new HashMap<Permission,EnrichmentSourceProfile>();
            for(var pin:input.permissions())current.stream().filter(p->p.source().name().equals(pin.source())&&p.profileId().equals(pin.profileId())&&p.revisionDigest().equals(pin.revision()))
                .findFirst().ifPresent(p->profiles.put(pin,p));
            if(input.permissions().stream().anyMatch(p->p.fields()==null)){
                // Legacy aggregate provenance cannot prove which fields survive a partial withdrawal.
                if(!now.isBefore(input.permittedUntil()))return denied(State.INELIGIBLE);
                for(var pin:input.permissions()){
                    var p=profiles.get(pin);
                    if(p==null||!now.isBefore(pin.validUntil())||input.permittedUntil().isAfter(pin.validUntil())
                        ||!p.permitsRecommendation("description",now)&&!p.permitsRecommendation("keywords",now)
                        ||input.permissions().size()>1&&!p.capabilities().contains(Capability.COMBINE_SOURCES))return denied(State.INELIGIBLE);
                }
                return new Result(State.READY,copy(input,clean(input.description()),input.keywords(),input.permissions(),input.permittedUntil()));
            }
            String description=clean(input.description());
            if(description!=null&&!allowed(input.permissions().stream().filter(p->p.fields().description()).toList(),"description",profiles,now))description=null;
            var keywords=input.keywords().stream().map(PrepareRecommendationInputService::clean).filter(Objects::nonNull).distinct().sorted()
                .filter(k->allowed(input.permissions().stream().filter(p->p.fields().keywords().contains(k)).toList(),"keywords",profiles,now)).toList();
            if(description==null&&keywords.isEmpty())return denied(State.INELIGIBLE);
            boolean hasDescription=description!=null;
            var survivors=input.permissions().stream().filter(p->hasDescription&&p.fields().description()||p.fields().keywords().stream().anyMatch(keywords::contains)).toList();
            if(survivors.size()>1&&survivors.stream().anyMatch(p->!profiles.get(p).capabilities().contains(Capability.COMBINE_SOURCES)))return denied(State.INELIGIBLE);
            var permissions=survivors.stream().map(pin->{var p=profiles.get(pin);return new Permission(pin.source(),pin.profileId(),pin.revision(),earlier(pin.validUntil(),earlier(p.validUntil(),p.retentionDeadline())),
                    new FieldUse(hasDescription&&pin.fields().description(),pin.fields().keywords().stream().filter(keywords::contains).toList()));}).toList();
            Instant until=permissions.stream().map(Permission::validUntil).min(Instant::compareTo).orElseThrow();
            boolean unchanged=Objects.equals(description,clean(input.description()))&&keywords.equals(input.keywords())&&permissions.equals(input.permissions())&&until.equals(input.permittedUntil());
            return new Result(State.READY,copy(input,description,keywords,permissions,until),unchanged);
        } catch(RuntimeException unavailable){return denied(State.UNAVAILABLE);}
    }
    private static boolean allowed(List<Permission> contributors,String output,Map<Permission,EnrichmentSourceProfile> profiles,Instant now){
        return !contributors.isEmpty()&&contributors.stream().allMatch(pin->{var p=profiles.get(pin);return p!=null&&now.isBefore(pin.validUntil())&&p.permitsRecommendation(output,now);});
    }
    private static Prepared copy(Prepared p,String description,List<String> keywords,List<Permission> permissions,Instant until){
        return new Prepared(p.publicPlaceId(),null,null,p.observationId(),p.observedAt(),p.name(),p.address(),p.category(),description,
            keywords.stream().map(PrepareRecommendationInputService::clean).filter(Objects::nonNull).distinct().sorted().toList(),p.status(),p.resultId(),permissions,until);
    }
    @Override public List<Permission> permissions() {
        Instant now=now();
        return configuration.profiles().stream()
                .filter(p->p.permitsRecommendation("description",now)||p.permitsRecommendation("keywords",now))
                .map(p->new Permission(p.source().name(),p.profileId(),p.revisionDigest(),earlier(p.validUntil(),p.retentionDeadline())))
                .toList();
    }
    private static boolean permitted(List<UUID> ids,String output,Map<UUID,Source> citations,Map<Source,EnrichmentSourceProfile> profiles,Instant now) {
        if(ids.isEmpty())return false;
        for(UUID id:ids){var source=citations.get(id);var profile=profiles.get(source);if(profile==null||!profile.permitsRecommendation(output,now))return false;}
        return true;
    }
    private static void contribute(List<UUID> ids,Map<UUID,Source> citations,Set<Source> sources){ids.forEach(id->sources.add(citations.get(id)));}
    private static String clean(String text){return text==null||text.isBlank()?null:text.strip();}
    private static boolean success(String state){return "READY".equals(state)||"PARTIAL".equals(state);}
    private static Instant earlier(Instant a,Instant b){return a.isBefore(b)?a:b;}
    private Instant now(){return clock.instant().truncatedTo(ChronoUnit.SECONDS);}
    private static Result denied(State state){return new Result(state,null);}
}
