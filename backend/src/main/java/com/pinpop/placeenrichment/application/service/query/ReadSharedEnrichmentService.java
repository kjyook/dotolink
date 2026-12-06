package com.pinpop.placeenrichment.application.service.query;
import com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import java.time.Instant;
import java.util.*;
import java.util.function.BooleanSupplier;
/** Pure composition within the caller's repeatable-read transaction; never schedules work. */
public final class ReadSharedEnrichmentService implements ReadSharedEnrichmentUseCase {
    private final SharedEnrichmentStore store;private final SharedEnrichmentReadStore reads;
    private final SharedEnrichmentConfiguration config;private final BooleanSupplier imagesReady;
    public ReadSharedEnrichmentService(SharedEnrichmentStore store,SharedEnrichmentReadStore reads,SharedEnrichmentConfiguration config,BooleanSupplier imagesReady){
        this.store=store;this.reads=reads;this.config=config;this.imagesReady=imagesReady;
    }
    public ReadLease beginRead(){return store.beginRead();}
    public List<String> libraryProfileRevisions(){
        if(!config.queryEnabled()||config.readPolicyMismatch()||!store.ready())throw new IllegalStateException("shared library unavailable");
        return config.profiles().stream().filter(p->p.information().active(store.now())).map(p->p.source().name()+":"+p.revisionDigest()).sorted().toList();
    }
    public Batch read(UUID epoch,List<UUID> ids){
        if(ids.size()>50 || new HashSet<>(ids).size()!=ids.size())throw new IllegalArgumentException("shared batch scope");
        if(!config.queryEnabled() || config.readPolicyMismatch() || !store.ready())throw new IllegalStateException("shared read unavailable");
        var materials=ids.isEmpty()?Map.<UUID,SharedEnrichmentReadStore.Material>of():reads.readBatch(epoch,ids);
        Instant now=store.now();var profiles=config.profiles();boolean photos=imagesReady.getAsBoolean();
        var result=new LinkedHashMap<UUID,Content>();
        for(UUID id:ids){var material=materials.get(id);result.put(id,material==null?Content.absent(id):project(material,profiles,photos,now));}
        return new Batch(now,Map.copyOf(result));
    }
    private Content project(SharedEnrichmentReadStore.Material m,List<SharedEnrichmentSourceProfile> current,boolean photos,Instant now){
        var root=m.root();var latest=m.latest();
        var graph=m.displayComponents().isEmpty()?m.graph():SharedPublishedGraph.compose(m.displayComponents(),m.uses(),current,now);
        boolean suppressed=root.suppressedAt()!=null;
        if(graph!=null && (suppressed || !SharedEnrichmentSourceProfile.before(now,graph.displayUntil()) || !allowed(graph.sourceUses(),m.uses(),current,now)))graph=null;
        if(graph!=null){Instant until=graph.displayUntil();for(UUID use:graph.sourceUses())until=SharedEnrichmentSourceProfile.min(until,m.uses().get(use).effectiveUntil(current));graph=new SharedEnrichmentReadStore.Graph(graph.result(),SharedEnrichmentSourceProfile.min(graph.freshUntil(),until),until,graph.collectedAt(),graph.sourceUses());}
        var images=new ArrayList<Image>();var fresh=new ArrayList<Instant>();var display=new ArrayList<Instant>();var researched=new ArrayList<Instant>();
        if(graph!=null){fresh.add(graph.freshUntil());if(graph.displayUntil()!=null)display.add(graph.displayUntil());researched.add(graph.collectedAt());}
        if(photos && !suppressed)for(var asset:m.images()){
            if(SharedEnrichmentSourceProfile.before(now,asset.displayUntil()) && allowed(List.of(asset.sourceUse()),m.uses(),current,now)){
                Instant until=SharedEnrichmentSourceProfile.min(asset.displayUntil(),m.uses().get(asset.sourceUse()).effectiveUntil(current));images.add(new Image(asset.id(),asset.width(),asset.height(),images.size(),until,asset.version()));
                Instant f=asset.freshUntil();
                if(graph==null)fresh.add(SharedEnrichmentSourceProfile.min(f,until));if(until!=null)display.add(until);researched.add(asset.collectedAt());
            }
        }
        boolean textRights=!suppressed && attemptPermitted(latest,current,false,now);
        boolean imageRights=photos && !suppressed && attemptPermitted(latest,current,true,now);
        String text=latest==null?"NOT_COLLECTED":latest.textStatus(),image=latest==null?"NOT_COLLECTED":latest.imageStatus();
        if(!textRights || (graph==null && !Set.of("PENDING","PROCESSING","RETRY_WAIT").contains(text) && (m.graph()!=null || Set.of("READY","PARTIAL").contains(text))))text="SKIPPED";
        if(!imageRights || (images.isEmpty() && !Set.of("PENDING","PROCESSING").contains(image) && (!m.images().isEmpty() || image.equals("READY"))))image="SKIPPED";
        if(latest!=null&&latest.deferredExecution()&&latest.deadline()==null){
            text=graph==null?(textRights?"NOT_COLLECTED":"SKIPPED"):graph.result().status().name();
            image=images.isEmpty()?(imageRights?"NOT_COLLECTED":"SKIPPED"):"READY";
        }
        boolean active=Set.of("PENDING","PROCESSING","RETRY_WAIT").contains(text)||Set.of("PENDING","PROCESSING").contains(image);
        Instant freshUntil=fresh.stream().min(Instant::compareTo).orElse(null),displayUntil=display.stream().min(Instant::compareTo).orElse(null);
        Instant researchedAt=graph!=null?graph.collectedAt():researched.stream().min(Instant::compareTo).orElse(null);
        String state=active?"REFRESHING":freshUntil!=null?(now.isBefore(freshUntil)?"FRESH":"STALE"):
            !textRights&&!imageRights?"SKIPPED":text.equals("FAILED")||image.equals("FAILED")?"FAILED":
            text.equals("EMPTY")&&Set.of("EMPTY","SKIPPED").contains(image)?"EMPTY":
            text.equals("SKIPPED")||image.equals("SKIPPED")?"SKIPPED":"NOT_COLLECTED";
        Instant retry=!active && !state.equals("SKIPPED") && root.retryAfter()!=null && now.isBefore(root.retryAfter())?root.retryAfter():null;
        var view=graph==null?null:ReadNeutralEnrichmentService.view(graph.result(),now);
        var old=view==null?null:view.enrichment();
        var projected=old==null?null:new com.pinpop.placeenrichment.application.port.in.query.ReadNeutralEnrichmentUseCase.Enrichment(
            old.status(),SharedEnrichmentPolicy.ALGORITHM,old.researchedAt(),old.reason(),old.fields(),old.facts(),old.citations(),old.keywords(),old.conflicts(),old.warnings(),old.description());
        return new Content(root.publicPlaceId(),root.incarnation(),Long.toString(root.generation()),Long.toString(root.revision()),state,text,image,
            graph==null?null:graph.displayUntil(),researchedAt,freshUntil,displayUntil,retry,active?latest.deadline():null,images,projected,graph==null?null:new com.pinpop.placeenrichment.application.port.in.query.ReadNeutralEnrichmentUseCase.Freshness(now,graph.result().citations().stream().filter(c->!now.isBefore((c.publishedAt()!=null?c.publishedAt():c.observedAt()).plus(SharedEnrichmentPolicy.FRESHNESS))).map(NeutralEnrichmentResult.Citation::id).toList()),view==null?Map.of():view.fieldSummaries(),view==null?Map.of():view.practicalDetails());
    }
    private static boolean attemptPermitted(SharedEnrichmentStore.Job job,List<SharedEnrichmentSourceProfile> current,boolean image,Instant now){
        var pinned=job==null?current:job.profiles();
        return pinned.stream().anyMatch(p->p.permits(image?List.of("photoCandidates"):List.of("name","address"),image,now)
            && current.stream().anyMatch(c->c.source()==p.source()&&c.permits(image?List.of("photoCandidates"):List.of("name","address"),image,now)));
    }
    private static boolean allowed(List<UUID> ids,Map<UUID,SharedEnrichmentPolicy.Use> uses,List<SharedEnrichmentSourceProfile> current,Instant now){
        return !ids.isEmpty() && ids.stream().allMatch(id->uses.containsKey(id)&&uses.get(id).displayable(current,now));
    }
}
