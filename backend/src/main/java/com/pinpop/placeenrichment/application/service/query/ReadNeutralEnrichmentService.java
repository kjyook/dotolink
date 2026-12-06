package com.pinpop.placeenrichment.application.service.query;

import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.BooleanSupplier;
import com.pinpop.placeenrichment.application.port.in.query.ReadNeutralEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase;
import com.pinpop.placeimage.application.port.in.ReadNeutralPlaceImagesUseCase;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;

/** Read-only owner-private composition, with constant-count bulk storage and original-input authority reads. */
public final class ReadNeutralEnrichmentService implements ReadNeutralEnrichmentUseCase {
    private final NeutralEnrichmentConfigurationPort config;
    private final BooleanSupplier ready;
    private final NeutralEnrichmentReadPort store;
    private final ReadNeutralEnrichmentInputUseCase inputs;
    private final NeutralEnrichmentTransactions transactions;
    private final ReadNeutralPlaceImagesUseCase images;
    private final Clock clock;
    public ReadNeutralEnrichmentService(NeutralEnrichmentConfigurationPort config,BooleanSupplier ready,
            NeutralEnrichmentReadPort store,ReadNeutralEnrichmentInputUseCase inputs,NeutralEnrichmentTransactions transactions,
            ReadNeutralPlaceImagesUseCase images,Clock clock){
        this.config=config;this.ready=ready;this.store=store;this.inputs=inputs;this.transactions=transactions;this.images=images;this.clock=clock;
    }
    private boolean enabled(){return config.queryEnabled()&&ready.getAsBoolean();}
    @Override public View read(UUID owner,UUID epoch,UUID binding){
        return transactions.read(()->{
            if(!enabled())return View.absent();var rows=store.latest(owner,epoch,List.of(binding));if(!rows.containsKey(binding))return View.absent();
            var input=authority(owner,epoch,rows.values());Instant now=now();var row=rows.get(binding);
            return permitted(row,input.get(binding),row.sourceUses(),now)?view(result(row),now):View.absent();
        });
    }
    @Override public Map<UUID,List<String>> keywords(UUID owner,UUID epoch,Collection<UUID> requested){
        var bindings=bindings(requested);return transactions.read(()->{
            var result=new LinkedHashMap<UUID,List<String>>();bindings.forEach(id->result.put(id,List.of()));
            if(bindings.isEmpty()||!enabled())return Map.copyOf(result);
            var rows=store.latest(owner,epoch,bindings);var inputs=authority(owner,epoch,rows.values());Instant now=now();
            for(var entry:rows.entrySet()){
                var row=entry.getValue();if(!permitted(row,inputs.get(entry.getKey()),row.sourceUses(),now))continue;
                var value=result(row);var freshness=NeutralEnrichmentFreshness.evaluate(value,now);if(freshness==null)continue;
                var stale=new HashSet<>(freshness.staleCitationIds());
                result.put(entry.getKey(),value.keywords().stream().filter(k->Collections.disjoint(stale,k.citationIds())).map(MapFirstSnapshot.Keyword::text).toList());
            }
            return Map.copyOf(result);
        });
    }
    @Override public Map<UUID,ImageSet> images(UUID owner,UUID epoch,Collection<UUID> requested){
        var bindings=bindings(requested);return transactions.read(()->{
            var result=new LinkedHashMap<UUID,ImageSet>();bindings.forEach(id->result.put(id,ImageSet.skipped()));
            if(bindings.isEmpty()||!enabled()||images==null)return Map.copyOf(result);
            var sets=images.current(owner,epoch,bindings);if(!sets.keySet().equals(new HashSet<>(bindings)))throw new IllegalStateException("image batch scope mismatch");
            var jobIds=sets.values().stream().map(ReadNeutralPlaceImagesUseCase.Current::jobId).filter(Objects::nonNull).distinct().toList();
            var jobs=store.byJob(owner,epoch,jobIds);var input=authority(owner,epoch,jobs.values());Instant now=now();
            sets.forEach((binding,set)->{
                if(set.jobId()==null){
                    if(!set.images().isEmpty())throw new IllegalStateException("image authority absent");
                    result.put(binding,new ImageSet(set.status(),List.of()));return;
                }
                var row=jobs.get(set.jobId());
                if(row==null||!row.job().scope().ownerBindingId().equals(binding)||!row.job().inputObservationId().equals(set.inputObservationId()))throw new IllegalStateException("image job mismatch");
                var used=row.sourceUses().stream().filter(use->set.sourceUseIds().contains(use.id())).toList();
                if(used.size()!=set.sourceUseIds().size()||set.retentionDeadline()==null)throw new IllegalStateException("image source mismatch");
                if(!now.isBefore(set.retentionDeadline())||!inputAllowed(row,input.get(binding),now)||!sourceRights(used,now))return;
                for(var use:used)if(!use.profile().permits(Capability.PERSIST_IMAGE,List.of("photoCandidates"),now)
                    ||used.size()>1&&!use.profile().permits(Capability.COMBINE_SOURCES,List.of("photoCandidates"),now))return;
                if(!set.images().isEmpty()&&used.isEmpty())throw new IllegalStateException("missing image sources");
                result.put(binding,new ImageSet(set.status(),set.images().stream().map(asset->new Image(asset.id(),asset.objectKey(),asset.width(),asset.height(),asset.order())).toList()));
            });return Map.copyOf(result);
        });
    }
    private Map<UUID,ReadNeutralEnrichmentInputUseCase.Result> authority(UUID owner,UUID epoch,Collection<NeutralEnrichmentReadPort.Row> rows){
        if(rows.isEmpty())return Map.of();var observations=new LinkedHashMap<UUID,UUID>();
        for(var row:rows){var job=row.job();if(!job.scope().ownerId().equals(owner)||!job.scope().dataEpoch().equals(epoch)
                ||observations.put(job.scope().ownerBindingId(),job.inputObservationId())!=null)throw new IllegalStateException("neutral reader scope mismatch");}
        return inputs.readBatch(owner,epoch,observations);
    }
    private boolean permitted(NeutralEnrichmentReadPort.Row row,ReadNeutralEnrichmentInputUseCase.Result input,List<NeutralEnrichmentSourceUse> used,Instant now){
        if(!inputAllowed(row,input,now)||!sourceRights(used,now))return false;
        if(!row.job().terminal()&&used.isEmpty()){
            var naver=row.job().pins().profile(Source.NAVER_PUBLIC_HTML).orElseThrow();
            String address=input.input().roadAddress()!=null&&!input.input().roadAddress().isBlank()?"roadAddress":"lotAddress";
            if(!config.profiles().contains(naver)||!naver.permitsQuery(Set.of("name","address"),now)
                    ||!naver.capabilities().contains(Capability.DISPLAY_PROJECTION)
                    ||!input.input().permitsQuery(Set.of("name",address)))return false;
        }
        if(row.snapshot()!=null&&!now.isBefore(row.snapshot().retentionDeadline()))return false;
        return NeutralEnrichmentProjectionRights.permits(result(row),used.stream().map(NeutralEnrichmentSourceUse::profile).toList(),now);
    }
    private static boolean inputAllowed(NeutralEnrichmentReadPort.Row row,ReadNeutralEnrichmentInputUseCase.Result input,Instant now){
        return input!=null&&input.state()==ReadNeutralEnrichmentInputUseCase.State.AVAILABLE&&now.isBefore(input.input().rightsDeadline())&&now.isBefore(row.job().pins().inputRightsDeadline());
    }
    private boolean sourceRights(List<NeutralEnrichmentSourceUse> used,Instant now){
        var registry=config.profiles();return used.stream().allMatch(use->registry.contains(use.profile())&&use.profile().activeAt(now)
            &&use.profile().capabilities().contains(Capability.DISPLAY_PROJECTION));
    }
    private static NeutralEnrichmentResult result(NeutralEnrichmentReadPort.Row row){
        if(row.job().terminal()){
            var value=Objects.requireNonNull(row.snapshot(),"terminal snapshot required");
            if(!value.jobId().equals(row.job().id())||!value.terminalAt().equals(row.job().terminalAt()))throw new IllegalStateException("terminal snapshot binding");
            value.result().requireTerminalAt(row.job().terminalAt());return value.result();
        }
        return NeutralEnrichmentResult.empty(row.job().status(),null,null);
    }
    private Instant now(){return clock.instant().truncatedTo(ChronoUnit.SECONDS);}
    private static List<UUID> bindings(Collection<UUID> values){
        var result=List.copyOf(values);if(result.size()>50||new HashSet<>(result).size()!=result.size())throw new IllegalArgumentException("neutral reader cap");return result;
    }
    public static View view(NeutralEnrichmentResult value,Instant now){
        var fields=new LinkedHashMap<String,FieldState>();value.fields().forEach((field,state)->fields.put(field.name(),new FieldState(state.applicability().name(),state.status().name(),state.factIds())));
        var enrichment=new Enrichment(value.status().name(),value.policyVersion(),value.researchedAt(),value.reason()==null?null:value.reason().name(),fields,
            value.facts().stream().map(f->new Fact(f.id(),f.field().name(),f.value(),f.citationIds())).toList(),
            value.citations().stream().map(c->new Citation(c.id(),c.sourceKind().name(),c.retrievalMethod().name(),c.sourceOrigin(),c.pageDigest(),c.observedAt(),c.publishedAt())).toList(),
            value.keywords().stream().map(k->new Keyword(k.id(),k.text(),k.citationIds())).toList(),
            value.conflicts().stream().map(c->new Conflict(c.field().name(),c.alternatives().stream().map(a->new Alternative(a.value(),a.citationIds())).toList(),c.selectedValue(),c.selectionReason())).toList(),
            value.warnings().stream().map(w->new Warning(w.code().name(),w.field()==null?null:w.field().name())).toList(),
            value.description()==null?null:new Description(value.description().text(),value.description().citationIds()));
        var freshness=NeutralEnrichmentFreshness.evaluate(value,now);
        var summaries=new LinkedHashMap<String,FieldSummary>();value.fieldSummaries().forEach((field,summary)->summaries.put(field.name(),new FieldSummary(summary.text(),summary.factIds())));
        var details=new LinkedHashMap<String,List<PracticalDetail>>();
        value.practicalDetails().fields().forEach((field,rows)->details.put(field.name(),rows.stream().map(row->{
            if(row instanceof NeutralPracticalDetails.Menu menu)return (PracticalDetail)new MenuDetail(menu.factId(),menu.menuName());
            if(row instanceof NeutralPracticalDetails.Price price)return (PracticalDetail)new PriceDetail(price.factId(),price.menuName(),price.priceText());
            var line=(NeutralPracticalDetails.Line)row;return (PracticalDetail)new LineDetail(line.factId(),line.label(),line.value());
        }).toList()));
        return new View(enrichment,freshness==null?null:new Freshness(freshness.evaluatedAt(),freshness.staleCitationIds()),summaries,details);
    }
}
