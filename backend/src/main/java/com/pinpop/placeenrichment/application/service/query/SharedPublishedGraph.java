package com.pinpop.placeenrichment.application.service.query;

import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentReadStore.DisplayComponent;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentReadStore.Graph;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.persistence.*;
import java.time.Instant;
import java.util.*;

import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;

final class SharedPublishedGraph {
    private final Map<UUID, SharedEnrichmentPolicy.Use> uses;
    private final List<SharedEnrichmentSourceProfile> policy;
    private final Instant now;
    private final Map<Field, FieldState> fields = new EnumMap<>(Field.class);
    private final Map<Field, NeutralFieldSummary> summaries = new EnumMap<>(Field.class);
    private final Map<Field, List<NeutralPracticalDetails.Detail>> details = new EnumMap<>(Field.class);
    private final List<MapFirstSnapshot.Fact> facts = new ArrayList<>();
    private final List<MapFirstSnapshot.Keyword> keywords = new ArrayList<>();
    private final Map<UUID, Citation> citations = new LinkedHashMap<>();
    private final Set<UUID> provenance = new LinkedHashSet<>();
    private Instant researched;
    private Instant earliest;
    private Instant freshUntil;
    private Instant displayUntil;
    private Description description;
    private long latestFactGeneration;

    private SharedPublishedGraph(Map<UUID,SharedEnrichmentPolicy.Use> uses, List<SharedEnrichmentSourceProfile> policy,
            Instant now) {
        this.uses=uses;
        this.policy=policy;
        this.now=now;
        PRACTICAL.forEach(field -> fields.put(field, FieldState.unknown()));
    }

    static Graph compose(Map<String,DisplayComponent> components, Map<UUID,SharedEnrichmentPolicy.Use> uses,
            List<SharedEnrichmentSourceProfile> policy, Instant now) {
        var output = new SharedPublishedGraph(uses, policy, now);
        components.entrySet().stream().filter(entry -> !Set.of("KEYWORDS","DESCRIPTION").contains(entry.getKey()))
            .sorted(Comparator.<Map.Entry<String,DisplayComponent>>comparingLong(entry->entry.getValue().generation()).reversed()
                .thenComparing(Map.Entry::getKey))
            .forEach(entry->output.appendField(Field.valueOf(entry.getKey()),entry.getValue()));
        if (output.facts.isEmpty()) return null;
        DisplayComponent keywords = components.get("KEYWORDS");
        if (keywords != null) output.appendKeywords(keywords.graph());
        DisplayComponent description = components.get("DESCRIPTION");
        if (description != null) output.appendDescription(description);

        boolean complete = output.fields.values().stream().allMatch(value ->
            value.status()==FieldStatus.PRESENT || value.status()==FieldStatus.NOT_APPLICABLE);
        var graph = new NeutralEnrichmentResult(complete?Status.READY:Status.PARTIAL,POLICY,output.researched,
            complete?null:Reason.SOURCE_INCOMPLETE,output.fields,output.facts,List.copyOf(output.citations.values()),
            output.keywords,List.of(),List.of(),output.description,output.summaries,new NeutralPracticalDetails(output.details));
        return new Graph(graph,output.freshUntil,output.displayUntil,output.earliest,List.copyOf(output.provenance));
    }

    private void appendField(Field field, DisplayComponent component) {
        var graph=component.graph();
        var state=graph.result().fields().get(field);
        if(state.status()==FieldStatus.UNKNOWN) return;
        var rows=graph.result().facts().stream().filter(f->f.field()==field).toList();
        var refs=rows.stream().flatMap(f->f.citationIds().stream()).toList();
        if (facts.size()+rows.size()>48 || !accept(graph,refs)) return;
        fields.put(field,state);
        facts.addAll(rows);
        latestFactGeneration=Math.max(latestFactGeneration,component.generation());
        if (graph.result().fieldSummaries().containsKey(field)) summaries.put(field,graph.result().fieldSummaries().get(field));
        if (graph.result().practicalDetails().fields().containsKey(field)) details.put(field,graph.result().practicalDetails().fields().get(field));
    }

    private void appendKeywords(Graph graph) {
        for (var row:graph.result().keywords()) {
            if (keywords.size()==16 || facts.size()+keywords.size()==48) break;
            if (accept(graph,row.citationIds())) keywords.add(row);
        }
    }

    private void appendDescription(DisplayComponent component) {
        var graph=component.graph();
        var value=graph.result().description();
        if(value==null) return;
        // Sharing one page citation across several fields must not keep a contradicted introduction.
        boolean supported = graph.result().facts().stream()
            .filter(fact->fact.citationIds().stream().anyMatch(value.citationIds()::contains))
            .allMatch(facts::contains);
        boolean currentObservation = component.generation()==latestFactGeneration
            || value.citationIds().stream().allMatch(citations::containsKey);
        if (supported && currentObservation && accept(graph,value.citationIds())) description=value;
    }

    private boolean accept(Graph graph,List<UUID> refs) {
        var selected=graph.result().citations().stream().filter(c->refs.contains(c.id())).toList();
        if (selected.stream().filter(c->!citations.containsKey(c.id())).count()+citations.size()>5) return false;
        Set<EnrichmentSourceProfile.Source> sources=new HashSet<>();
        selected.forEach(c->sources.add(c.sourceKind()==SourceKind.NAVER_PLACE_OBSERVATION
            ? EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML : EnrichmentSourceProfile.Source.TAVILY_WEB));
        var ids=graph.sourceUses().stream().filter(id->uses.containsKey(id)
            && (sources.isEmpty() || sources.contains(uses.get(id).profile().source()))).toList();
        if(ids.isEmpty() || ids.stream().anyMatch(id->!uses.get(id).displayable(policy,now))) return false;
        var combined=new HashSet<>(provenance);
        combined.addAll(ids);
        var combinedSources=combined.stream().map(id->uses.get(id).profile().source()).collect(java.util.stream.Collectors.toSet());
        var capability=EnrichmentSourceProfile.Capability.COMBINE_SOURCES;
        if(combinedSources.size()>1 && (combined.stream().anyMatch(id->!uses.get(id).authority().capabilities().contains(capability))
                || policy.stream().filter(p->combinedSources.contains(p.source())).anyMatch(p->!p.capabilities().contains(capability)))) return false;
        selected.forEach(c->citations.putIfAbsent(c.id(),c));
        provenance.addAll(ids);
        researched=researched==null||researched.isBefore(graph.result().researchedAt())?graph.result().researchedAt():researched;
        earliest=SharedEnrichmentSourceProfile.min(earliest,graph.collectedAt());
        freshUntil=SharedEnrichmentSourceProfile.min(freshUntil,graph.freshUntil());
        for(UUID id:ids) displayUntil=SharedEnrichmentSourceProfile.min(displayUntil,uses.get(id).effectiveUntil(policy));
        freshUntil=SharedEnrichmentSourceProfile.min(freshUntil,displayUntil);
        return true;
    }
}
