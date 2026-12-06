package com.pinpop.placeenrichment.domain.mapfirst;

import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import com.pinpop.placeenrichment.domain.mapfirst.NaverJointModelOutput.MenuContext;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;

/** V3 usable values are locked independently of public field completeness. */
public final class NaverJointPracticalCompletion {
    public enum Rejection { IDENTITY_UNVERIFIED, QUOTE_NOT_IN_SOURCE, SOURCE_NOT_TARGET, VENUE_ADDRESS_CONFLICT, PRICE_NOT_LINKED, RIGHTS_NOT_GRANTED, PARKING_UNKNOWN }
    private final Map<Rejection,Integer> rejections=new EnumMap<>(Rejection.class);
    private final Map<Field,FieldState> fields = new EnumMap<>(Field.class);
    private final List<MapFirstSnapshot.Fact> facts = new ArrayList<>();
    private final List<Citation> citations = new ArrayList<>();
    private final List<MapFirstSnapshot.Keyword> keywords = new ArrayList<>();
    private final List<Warning> warnings = new ArrayList<>();
    private final Set<Field> locked = EnumSet.noneOf(Field.class);
    private final Map<String,MenuContext> menus = new LinkedHashMap<>();
    private final Map<String,Citation> bySource = new LinkedHashMap<>();
    private Description description;
    private final boolean reviewSummaries;
    private final Map<Field,NeutralFieldSummary> summaries=new EnumMap<>(Field.class);
    private final Map<Field,List<NeutralPracticalDetails.Detail>> practicalDetails=new EnumMap<>(Field.class);
    private Map<EnrichmentSourceProfile.Source,Set<String>> descriptionFields=Map.of();
    public Map<EnrichmentSourceProfile.Source,Set<String>> descriptionFields(){return descriptionFields;}
    private final NaverJointIntroduction introduction=new NaverJointIntroduction();
    public List<NaverJointIntroduction.Material> introductionMaterials(){return introduction.materials();}
    public NaverJointPracticalCompletion() { this(false); }
    public NaverJointPracticalCompletion(boolean reviewSummaries) {
        this.reviewSummaries=reviewSummaries;
        for (Field field : PRACTICAL) fields.put(field, new FieldState(field == Field.MENU || field == Field.PRICE
            ? Applicability.UNKNOWN : Applicability.APPLICABLE, FieldStatus.UNKNOWN, List.of()));
    }
    public Set<Field> missing() {
        var missing = EnumSet.noneOf(Field.class);
        fields.forEach((field,state) -> { if (state.applicability() != Applicability.NOT_APPLICABLE && state.factIds().isEmpty()) missing.add(field); });
        return Set.copyOf(missing);
    }
    public List<MenuContext> menus() { return List.copyOf(menus.values()); }
    public List<MapFirstSnapshot.Fact> facts() { return List.copyOf(facts); }
    public List<Citation> citations() { return List.copyOf(citations); }
    public List<MapFirstSnapshot.Keyword> keywords() { return List.copyOf(keywords); }
    public Map<Field,FieldState> fields() { return Map.copyOf(fields); }
    public Map<Rejection,Integer> rejections() { return Map.copyOf(rejections); }
    private void reject(Rejection reason,Field field) { rejections.merge(reason,1,Integer::sum);warning(WarningCode.REJECTED_ITEM,field); }
    public void warning(WarningCode code, Field field) { if (warnings.size() < 512) warnings.add(new Warning(code, field)); }
    public void description(NaverJointDescription.Rendered rendered, NaverJointDescription.Allowed allowed) {
        var value=rendered.description();
        var all=new LinkedHashMap<UUID,Citation>();citations.forEach(c->all.put(c.id(),c));
        allowed.items().values().forEach(item->item.contributors().stream().filter(c->value.citationIds().contains(c.id())).forEach(c->all.put(c.id(),c)));
        if(all.size()>5||!all.keySet().containsAll(value.citationIds()))return;
        citations.clear();citations.addAll(all.values());description=value;descriptionFields=rendered.fields();
    }
    public void naver(NaverJointModelOutput output, NaverJointEvidence evidence, EnrichmentSourceAuthority profile, Instant now, boolean keywordsAllowed) {
        if (!output.identityVerified()) { reject(Rejection.IDENTITY_UNVERIFIED,null);warning(WarningCode.IDENTITY_UNVERIFIED, null); return; }
        var documents = new LinkedHashMap<String,NaverJointEvidence.Document>(); evidence.documents().forEach(d -> documents.put(d.sourceId(), d));
        java.util.function.Predicate<NaverJointModelOutput.Ref> valid = proof -> {
            var doc = documents.get(proof.sourceId()); if (doc == null) return false;
            return doc.values().stream().anyMatch(value -> value.ref().equals(proof.ref()) && value.containsQuote(proof.quote()));
        };
        var candidates = validated(output.facts(), valid);
        applyApplicability(output.applicability(), !output.applicabilityEvidence().isEmpty() && output.applicabilityEvidence().stream().allMatch(valid), candidates);
        for (var doc : evidence.documents()) bySource.put(doc.sourceId(), new Citation(UUID.randomUUID(), SourceKind.NAVER_PLACE_OBSERVATION,
            RetrievalMethod.NAVER_DIRECT_HTTP, doc.origin(), doc.pageDigest(), doc.observedAt(), null));
        apply(candidates, profile, now, keywordsAllowed, true);
        introduction.accept(output.introductionObservations(),bySource,profile,now,proof->{
            var doc=documents.get(proof.sourceId());if(doc==null)return null;
            return doc.values().stream().filter(value->value.ref().equals(proof.ref())&&value.containsQuote(proof.quote())).map(NaverJointEvidence.Value::field).findFirst().orElse(null);
        },evidence.documents().stream().map(NaverJointEvidence.Document::sourceId).toList());
    }
    public void web(NaverJointModelOutput output, Map<String,MapFirstTypes.SourceDocument> documents,
            Map<String,NeutralWebProjection.SourceStamp> stamps, String targetAddress,
            EnrichmentSourceAuthority profile, Instant now, boolean keywordsAllowed) {
        var eligible = new HashSet<String>();
        for (var source : output.sources()) {
            var document = documents.get(source.sourceId());
            if (document == null || source.relation() != NaverJointModelOutput.Relation.TARGET) {reject(Rejection.SOURCE_NOT_TARGET,null);continue;}
            if (source.venueAddress() != null) {
                if (!EvidenceQuoteMatcher.contains(document.searchableText(), source.addressQuote())
                        || !EvidenceQuoteMatcher.contains(source.addressQuote(), source.venueAddress())) continue;
                var observed = NaverJointCoreAddress.read(source.venueAddress()); var target = NaverJointCoreAddress.read(targetAddress);
                if (observed.isPresent() && target.isPresent() && !observed.equals(target)) {reject(Rejection.VENUE_ADDRESS_CONFLICT,null);continue;}
            }
            eligible.add(source.sourceId());
        }
        var candidates = validated(output.facts(), proof -> eligible.contains(proof.sourceId()) && proof.ref().equals("body")
            && documents.containsKey(proof.sourceId()) && EvidenceQuoteMatcher.contains(documents.get(proof.sourceId()).searchableText(), proof.quote()));
        boolean typeProof = !output.applicabilityEvidence().isEmpty() && output.applicabilityEvidence().stream().allMatch(ref -> ref.ref().equals("body")
            && eligible.contains(ref.sourceId()) && documents.containsKey(ref.sourceId()) && EvidenceQuoteMatcher.contains(documents.get(ref.sourceId()).searchableText(), ref.quote()));
        applyApplicability(output.applicability(), typeProof, candidates);
        for (String id : eligible) {
            var stamp = stamps.get(id); if (stamp != null && !bySource.containsKey(id)) bySource.put(id, new Citation(UUID.randomUUID(),
                SourceKind.GENERAL_WEB_PAGE, stamp.method(), stamp.origin(), stamp.digest(), stamp.observedAt(), stamp.publishedAt()));
        }
        apply(candidates, profile, now, keywordsAllowed, false);
        introduction.accept(output.introductionObservations(),bySource,profile,now,proof->eligible.contains(proof.sourceId())&&proof.ref().equals("body")
            &&documents.containsKey(proof.sourceId())&&EvidenceQuoteMatcher.contains(documents.get(proof.sourceId()).searchableText(),proof.quote())?"introduction":null,
            documents.values().stream().sorted(Comparator.comparingInt(MapFirstTypes.SourceDocument::providerOrder)).map(MapFirstTypes.SourceDocument::sourceId).toList());
    }
    /** V4 adoption trusts model meaning, preserves independent rows and checks actual source/rights only. */
    public Set<String> minimal(NaverMinimalModelOutput output,Map<String,NeutralWebProjection.SourceStamp> stamps,
            String targetAddress,String expectedId,EnrichmentSourceAuthority profile,Instant now,boolean keywordsAllowed,
            boolean naver,java.util.function.BiConsumer<NaverMinimalModelOutput.Event,Integer> diagnostic){
        var blocked=new HashSet<String>();var related=new HashSet<String>();var uncertain=new HashSet<String>();
        output.diagnostics().forEach(diagnostic);
        for(var source:output.sources()){
            if(!stamps.containsKey(source.sourceId()))continue;
            var reason=source.relation()==NaverJointModelOutput.Relation.UNRELATED?NaverMinimalModelOutput.Reason.SOURCE_UNRELATED
                :source.relation()==NaverJointModelOutput.Relation.SAME_BRAND_OTHER_BRANCH?NaverMinimalModelOutput.Reason.SOURCE_OTHER_BRANCH:null;
            if(reason==null&&source.venueAddress()!=null){
                var observed=NaverJointCoreAddress.read(source.venueAddress());var expected=NaverJointCoreAddress.read(targetAddress);
                if(observed.isPresent()&&expected.isPresent()&&!observed.equals(expected))reason=NaverMinimalModelOutput.Reason.CORE_CONFLICT;
            }
            if(reason==null&&expectedId!=null&&source.observedId()!=null&&!expectedId.equals(source.observedId()))reason=NaverMinimalModelOutput.Reason.ID_CONFLICT;
            if(reason!=null){blocked.add(source.sourceId());diagnostic.accept(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,reason,null),1);}
            else if(source.relation()==NaverJointModelOutput.Relation.TARGET)related.add(source.sourceId());
        }
        var eligible=new LinkedHashSet<String>();
        for(var entry:stamps.entrySet())if(!blocked.contains(entry.getKey())){
            String id=entry.getKey();var stamp=entry.getValue();
            try{
                bySource.putIfAbsent(id,new Citation(UUID.randomUUID(),naver?SourceKind.NAVER_PLACE_OBSERVATION:SourceKind.GENERAL_WEB_PAGE,
                    stamp.method(),stamp.origin(),stamp.digest(),stamp.observedAt(),stamp.publishedAt()));
                eligible.add(id);
                if(!related.contains(id)&&!(naver&&expectedId!=null))uncertain.add(id);
            }catch(IllegalArgumentException invalid){diagnostic.accept(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.INVALID_METADATA,null),1);}
        }
        if(!uncertain.isEmpty())diagnostic.accept(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.SOURCE_UNKNOWN,null),uncertain.size());
        boolean menu=output.facts().stream().anyMatch(f->f.field()==Field.MENU&&f.sourceIds().stream().anyMatch(eligible::contains));
        if(fields.get(Field.MENU).applicability()==Applicability.UNKNOWN&&!eligible.isEmpty()){
            var type=output.applicability()==NaverPlaceObservation.MenuApplicability.NON_FOOD&&!menu?Applicability.NOT_APPLICABLE
                :output.applicability()==NaverPlaceObservation.MenuApplicability.FOOD||menu?Applicability.APPLICABLE:Applicability.UNKNOWN;
            for(Field field:List.of(Field.MENU,Field.PRICE))if(fields.get(field).factIds().isEmpty())
                fields.put(field,new FieldState(type,type==Applicability.NOT_APPLICABLE?FieldStatus.NOT_APPLICABLE:FieldStatus.UNKNOWN,List.of()));
        }
        if(reviewSummaries&&fields.get(Field.PRICE).applicability()==Applicability.NOT_APPLICABLE)
            fields.put(Field.PRICE,new FieldState(Applicability.UNKNOWN,FieldStatus.UNKNOWN,List.of()));
        Set<Field> requested=missing();
        var before=new EnumMap<Field,List<UUID>>(Field.class);fields.forEach((field,state)->before.put(field,state.factIds()));
        var incoming=reviewSummaries?output.facts().stream().sorted(Comparator.comparingInt(f->f.field()==Field.FEATURE_REVIEW?1:0)).toList():output.facts();
        int adoptedKeywords=0;
        for(var item:incoming){
            Field field=item.field();var sources=item.sourceIds().stream().filter(eligible::contains).distinct().toList();
            if(sources.isEmpty()){if(field==Field.FEATURE_REVIEW)keywordEvent(diagnostic,NaverMinimalModelOutput.Reason.KEYWORD_SOURCE_REJECTED,1);continue;}
            if(!safe(item.value(),field==Field.FEATURE_REVIEW?64:4096)){
                diagnostic.accept(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.INVALID_VALUE,field),1);continue;
            }
            if(field==Field.FEATURE_REVIEW){
                if(!keywordsAllowed){keywordEvent(diagnostic,NaverMinimalModelOutput.Reason.UNREQUESTED_FIELD,1);continue;}
                if(profile==null||!profile.permitsDerived("keywords",now)){keywordEvent(diagnostic,NaverMinimalModelOutput.Reason.KEYWORD_RIGHTS_DENIED,1);continue;}
                if(keywords.stream().anyMatch(k->k.text().equals(item.value()))){keywordEvent(diagnostic,NaverMinimalModelOutput.Reason.KEYWORD_DUPLICATE,1);continue;}
                if(keywords.size()>=16||facts.size()+keywords.size()>=48){diagnostic.accept(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.ITEM_LIMIT,field),1);continue;}
                var refs=minimalCitations(sources);
                if(refs.isEmpty()){keywordEvent(diagnostic,NaverMinimalModelOutput.Reason.KEYWORD_CITATION_LIMIT,1);continue;}
                keywords.add(new MapFirstSnapshot.Keyword(UUID.randomUUID(),item.value(),refs));adoptedKeywords++;
                continue;
            }
            if(!PRACTICAL.contains(field)||locked.contains(field)||!requested.contains(field)&&!naver||fields.get(field).applicability()==Applicability.NOT_APPLICABLE)continue;
            if(!NeutralPracticalCompletion.permitsFact(profile,field,now)){reject(Rejection.RIGHTS_NOT_GRANTED,field);continue;}
            if(field==Field.MENU&&menus.size()>=3||facts.size()>=48||!reviewSummaries&&facts.size()+keywords.size()>=48){diagnostic.accept(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.ITEM_LIMIT,field),1);continue;}
            if(facts.stream().anyMatch(f->f.field()==field&&f.value().equals(item.value())))continue;
            var refs=minimalCitations(sources);if(refs.isEmpty())continue;
            if(reviewSummaries&&facts.size()+keywords.size()>=48&&!keywords.isEmpty()){keywords.removeLast();keywordEvent(diagnostic,NaverMinimalModelOutput.Reason.KEYWORD_DISPLACED,1);}
            try{
                UUID id=UUID.randomUUID();var fact=new MapFirstSnapshot.Fact(id,field,item.value(),refs);
                var old=fields.get(field);var ids=new ArrayList<>(old.factIds());ids.add(id);
                FieldStatus status=old.status()==FieldStatus.PARTIAL||item.status()==FieldStatus.PARTIAL||sources.stream().anyMatch(uncertain::contains)?FieldStatus.PARTIAL:FieldStatus.PRESENT;
                var state=new FieldState(Applicability.APPLICABLE,status,ids);facts.add(fact);fields.put(field,state);
                if(field==Field.MENU)menus.put("menu-"+id,new MenuContext("menu-"+id,item.value()));
                if(reviewSummaries&&item.structure()!=null){
                    var row=item.structure();NeutralPracticalDetails.Detail detail=null;
                    if(field==Field.MENU&&row.menuName()!=null)detail=new NeutralPracticalDetails.Menu(id,row.menuName());
                    else if(field==Field.PRICE&&row.menuName()!=null&&row.priceText()!=null)detail=new NeutralPracticalDetails.Price(id,row.menuName(),row.priceText());
                    else if((field==Field.PARKING||field==Field.BUSINESS_HOURS)&&row.label()!=null&&row.value()!=null)detail=new NeutralPracticalDetails.Line(id,row.label(),row.value());
                    if(detail!=null)practicalDetails.computeIfAbsent(field,key->new ArrayList<>()).add(detail);
                }
            }catch(IllegalArgumentException invalid){diagnostic.accept(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.INVALID_VALUE,field),1);}
        }
        keywordEvent(diagnostic,NaverMinimalModelOutput.Reason.KEYWORD_ADOPTED_COUNT,adoptedKeywords);
        if(reviewSummaries)for(Field field:PRACTICAL){
            var ids=fields.get(field).factIds();int adopted=ids.size()-before.get(field).size();
            diagnostic.accept(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.DETAIL_ADOPTED_COUNT,field),adopted);
            String value=output.fieldSummaries().get(field);
            // A web reply must never replace an already accepted Naver summary.
            if(locked.contains(field)||!requested.contains(field)&&!naver)continue;
            if(adopted==0){
                if(value==null)continue;
                var refs=output.summarySourceIds().get(field);
                if(refs!=null&&(refs.isEmpty()||!eligible.containsAll(refs))){
                    summaryDropped(diagnostic,field,NaverMinimalModelOutput.Reason.SUMMARY_SOURCE_REJECTED);continue;
                }
                // Adopt only an independently sourced summary, after actual fact/rights adoption.
                // This is free-form PARTIAL information, never fabricated structured detail.
                if(ids.isEmpty()&&refs!=null&&!refs.isEmpty()&&safe(value,4096)
                        &&fields.get(field).applicability()!=Applicability.NOT_APPLICABLE
                        &&NeutralPracticalCompletion.permitsFact(profile,field,now)&&facts.size()<48){
                    var citationIds=minimalCitations(refs);
                    if(!citationIds.isEmpty()){
                        UUID id=UUID.randomUUID();
                        if(facts.size()+keywords.size()>=48&&!keywords.isEmpty()){
                            keywords.removeLast();keywordEvent(diagnostic,NaverMinimalModelOutput.Reason.KEYWORD_DISPLACED,1);
                        }
                        facts.add(new MapFirstSnapshot.Fact(id,field,value,citationIds));
                        fields.put(field,new FieldState(Applicability.APPLICABLE,FieldStatus.PARTIAL,List.of(id)));
                        summaries.put(field,new NeutralFieldSummary(value,List.of(id)));
                        if(field==Field.MENU)menus.put("menu-"+id,new MenuContext("menu-"+id,value));
                        diagnostic.accept(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,
                            NaverMinimalModelOutput.Reason.SUMMARY_FALLBACK_ADOPTED,field),1);
                        continue;
                    }
                }
                summaryDropped(diagnostic,field,NaverMinimalModelOutput.Reason.SUMMARY_NO_ADOPTED_FACT);continue;
            }
            summaries.remove(field);if(value==null)continue;
            var usedSources=new HashSet<String>();
            for(var fact:facts)if(fact.field()==field&&ids.contains(fact.id()))
                bySource.forEach((source,citation)->{if(fact.citationIds().contains(citation.id()))usedSources.add(source);});
            var refs=output.summarySourceIds().get(field);
            if(refs!=null&&(refs.isEmpty()||!usedSources.containsAll(refs))){
                summaryDropped(diagnostic,field,NaverMinimalModelOutput.Reason.SUMMARY_SOURCE_REJECTED);continue;
            }
            if(safe(value,4096)){
                try{summaries.put(field,new NeutralFieldSummary(value,ids));}
                catch(IllegalArgumentException invalid){summaryDropped(diagnostic,field,NaverMinimalModelOutput.Reason.SUMMARY_INVALID_SHAPE);}
            }else summaryDropped(diagnostic,field,NaverMinimalModelOutput.Reason.SUMMARY_INVALID_SHAPE);
        }
        if(naver){for(Field field:PRACTICAL)if(!fields.get(field).factIds().isEmpty())locked.add(field);}
        else{for(Field field:PRACTICAL)if(!fields.get(field).factIds().isEmpty()&&!locked.contains(field))warning(WarningCode.SUPPLEMENTED,field);}
        introduction.acceptMinimal(output.observations(),bySource,eligible,profile,now,List.copyOf(stamps.keySet()),diagnostic);
        var used=new HashSet<UUID>();facts.forEach(f->used.addAll(f.citationIds()));keywords.forEach(k->used.addAll(k.citationIds()));
        citations.removeIf(c->!used.contains(c.id()));
        return Set.copyOf(related.stream().filter(eligible::contains).toList());
    }
    private static void summaryDropped(java.util.function.BiConsumer<NaverMinimalModelOutput.Event,Integer> diagnostic,Field field,NaverMinimalModelOutput.Reason reason){
        diagnostic.accept(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,reason,field),1);
        diagnostic.accept(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.SUMMARY_DROPPED,field),1);
    }
    private void keywordEvent(java.util.function.BiConsumer<NaverMinimalModelOutput.Event,Integer> diagnostic,NaverMinimalModelOutput.Reason reason,int count){
        if(reviewSummaries)diagnostic.accept(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,reason,Field.FEATURE_REVIEW),count);
    }
    private List<UUID> minimalCitations(List<String> sources){
        var selected=sources.stream().map(bySource::get).filter(Objects::nonNull).distinct().toList();
        var all=new LinkedHashMap<UUID,Citation>();citations.forEach(c->all.put(c.id(),c));selected.forEach(c->all.put(c.id(),c));
        if(selected.isEmpty()||all.size()>5)return List.of();citations.clear();citations.addAll(all.values());return selected.stream().map(Citation::id).toList();
    }
    private void applyApplicability(NaverPlaceObservation.MenuApplicability type, boolean hasProof, List<NaverJointModelOutput.Fact> candidates) {
        if (fields.get(Field.MENU).applicability() != Applicability.UNKNOWN) return;
        boolean menu = candidates.stream().anyMatch(f -> f.field() == Field.MENU);
        var applicability = type == NaverPlaceObservation.MenuApplicability.NON_FOOD && hasProof && !menu
            ? Applicability.NOT_APPLICABLE : type == NaverPlaceObservation.MenuApplicability.FOOD && hasProof || menu
            ? Applicability.APPLICABLE : Applicability.UNKNOWN;
        for (Field field : List.of(Field.MENU,Field.PRICE)) fields.put(field, new FieldState(applicability,
            applicability == Applicability.NOT_APPLICABLE ? FieldStatus.NOT_APPLICABLE : FieldStatus.UNKNOWN, List.of()));
    }
    private List<NaverJointModelOutput.Fact> validated(List<NaverJointModelOutput.Fact> incoming, java.util.function.Predicate<NaverJointModelOutput.Ref> valid) {
        var result = new ArrayList<NaverJointModelOutput.Fact>();
        for (var fact : incoming) {
            if (!safe(fact.value(), fact.field() == Field.FEATURE_REVIEW ? 64 : 4096) || fact.evidence().stream().anyMatch(valid.negate())) {
                reject(Rejection.QUOTE_NOT_IN_SOURCE, fact.field() == Field.FEATURE_REVIEW ? null : fact.field()); continue;
            }
            if (fact.field() == Field.PARKING && (emptyParking(fact.value()) || fact.evidence().stream().allMatch(ref -> emptyParking(ref.quote())))) {
                reject(Rejection.PARKING_UNKNOWN, Field.PARKING); continue;
            }
            result.add(fact);
        }
        return result;
    }
    private void apply(List<NaverJointModelOutput.Fact> incoming, EnrichmentSourceAuthority profile, Instant now, boolean keywordsAllowed, boolean naver) {
        // A price may only point at an already adopted menu or an adopted menu from this reply.
        var localMenus = new LinkedHashMap<String,MenuContext>(menus);
        Set<Field> requested = missing();
        for (var fact : incoming.stream().sorted(Comparator.comparing(NaverJointModelOutput.Fact::field)).toList()) {
            Field field = fact.field();
            if (field == Field.FEATURE_REVIEW) {
                if (keywordsAllowed && profile != null && profile.permitsDerived("keywords", now) && MapFirstCompletionPolicy.validKeyword(fact.value())) {
                    List<UUID> refs = citations(fact); if (!refs.isEmpty() && keywords.size() < 16 && facts.size()+keywords.size()<48
                        && keywords.stream().noneMatch(k -> k.text().equals(fact.value()))) keywords.add(new MapFirstSnapshot.Keyword(UUID.randomUUID(), fact.value(), refs));
                }
                continue;
            }
            if (locked.contains(field) || !requested.contains(field) && !naver || fields.get(field).applicability() == Applicability.NOT_APPLICABLE) continue;
            if(!NeutralPracticalCompletion.permitsFact(profile,field,now)){reject(Rejection.RIGHTS_NOT_GRANTED,field);continue;}
            if (field == Field.MENU && (!NeutralWebProjection.food(fact.value()) || menus.size() >= 3)) continue;
            if (field == Field.PRICE && !linkedPrice(fact, localMenus)) { reject(Rejection.PRICE_NOT_LINKED,field); continue; }
            List<UUID> refs = citations(fact); if (refs.isEmpty() || facts.size()+keywords.size()>=48) continue;
            if (facts.stream().anyMatch(old -> old.field()==field && old.value().equals(fact.value()))) continue;
            UUID id = UUID.randomUUID(); facts.add(new MapFirstSnapshot.Fact(id, field, fact.value(), refs));
            var old = fields.get(field); var ids = new ArrayList<>(old.factIds()); ids.add(id);
            FieldStatus status = old.status()==FieldStatus.PARTIAL || fact.status()==FieldStatus.PARTIAL ? FieldStatus.PARTIAL : FieldStatus.PRESENT;
            fields.put(field, new FieldState(Applicability.APPLICABLE, status, ids));
            if (field == Field.MENU) {
                var context = new MenuContext("menu-"+id, fact.value()); menus.put(context.ref(), context); localMenus.put(fact.factId(), context);
                if (fields.get(Field.PRICE).applicability()==Applicability.UNKNOWN) fields.put(Field.PRICE,new FieldState(Applicability.APPLICABLE,FieldStatus.UNKNOWN,List.of()));
            }
        }
        if (naver) { for (Field field : PRACTICAL) if (!fields.get(field).factIds().isEmpty()) locked.add(field); }
        else { for (Field field : PRACTICAL) if (!fields.get(field).factIds().isEmpty() && !locked.contains(field)) warning(WarningCode.SUPPLEMENTED,field); }
        var used = new HashSet<UUID>(); facts.forEach(f -> used.addAll(f.citationIds())); keywords.forEach(k -> used.addAll(k.citationIds()));
        citations.removeIf(c -> !used.contains(c.id()));
    }
    private List<UUID> citations(NaverJointModelOutput.Fact fact) {
        if (fact.evidence().stream().anyMatch(ref -> !bySource.containsKey(ref.sourceId()))) return List.of();
        var sources = fact.evidence().stream().map(ref -> bySource.get(ref.sourceId())).distinct().toList();
        var all = new LinkedHashMap<UUID,Citation>(); citations.forEach(c -> all.put(c.id(),c)); sources.forEach(c -> all.put(c.id(),c));
        if (all.size()>5) return List.of();
        citations.clear(); citations.addAll(all.values()); return sources.stream().map(Citation::id).toList();
    }
    private static boolean linkedPrice(NaverJointModelOutput.Fact fact, Map<String,MenuContext> menus) {
        MenuContext menu = fact.menuRef()==null ? null : menus.get(fact.menuRef()); if (menu==null) return false;
        String name = NaverJointCoreAddress.normalize(menu.name()).replaceFirst("^대표\\s+", "");
        Pattern subject = menuSubject(name);
        if (!subject.matcher(NaverJointCoreAddress.normalize(fact.value())).find()) return false;
        String value = subject.matcher(NaverJointCoreAddress.normalize(fact.value())).replaceAll(" ");
        var amounts = numbers(value);
        var terms = List.of("시가", "변동", "무료", "문의").stream().filter(value::contains).toList();
        if (amounts.isEmpty() && terms.isEmpty()) return false;
        return fact.evidence().stream().anyMatch(ref -> {
            String quote = NaverJointCoreAddress.normalize(ref.quote());
            var named = subject.matcher(quote);
            while (named.find()) {
                String afterName = priceScope(quote, named.start(), named.end(), subject, menus.values());
                var observedPrice = PRICE_EXPRESSION.matcher(afterName);
                var statedPrice = PRICE_EXPRESSION.matcher(value);
                if (observedPrice.find() && statedPrice.find()
                        && numbers(observedPrice.group()).equals(numbers(statedPrice.group()))
                        && List.of("시가", "변동", "무료", "문의").stream().allMatch(term -> observedPrice.group().contains(term)==statedPrice.group().contains(term))
                        && numbers(afterName).containsAll(amounts) && terms.stream().allMatch(afterName::contains)) return true;
            }
            return false;
        });
    }
    private static Pattern menuSubject(String name) {
        // A digit-ending name must not match another numbered menu; ordinary 라떼6000 remains valid.
        String boundary=Character.isDigit(name.codePointBefore(name.length()))?"(?![\\p{L}\\p{N}])":"(?![\\p{L}])";
        return Pattern.compile("(?<![\\p{L}\\p{N}])"+Pattern.quote(name)+boundary);
    }
    // A comma is a clause boundary unless it belongs to a numeric thousands group.
    private static final Pattern PLAIN_PRICE_BOUNDARY=Pattern.compile("[;|]|(?<![0-9]),|,(?![0-9]{3}(?![0-9]))");
    // Bind the first price directly to this menu, never search past arbitrary prose or an unknown next menu.
    // Explicit menu options remain part of the adopted menu name; structured JSON item scope is unchanged.
    private static final Pattern PLAIN_PRICE_LINK=Pattern.compile("(?:은|는|이|가|의|에)?(?:(?:가격|금액|단가|판매가|정가|할인가|price)(?:은|는|이|가)?)?");
    private static final Pattern JSON_PRICE_KEY = Pattern.compile("\"(?:price|displaytext)\"\\s*:\\s*");
    /** Keep a quoted JSON menu item together regardless of object key order; never execute or deserialize scripts. */
    private static String priceScope(String quote, int nameStart, int nameEnd, Pattern subject, Collection<MenuContext> menus) {
        var objects = new ArrayDeque<Integer>();boolean string=false, escaped=false;int first=-1,last=-1;
        for(int i=0;i<quote.length();i++) {
            char c=quote.charAt(i);
            if(string) { if(escaped)escaped=false;else if(c=='\\')escaped=true;else if(c=='"')string=false;continue; }
            if(c=='"')string=true;
            else if(c=='{')objects.push(i);
            else if(c=='}'&&!objects.isEmpty()) {
                int start=objects.pop();
                if(start<=nameStart&&i>=nameEnd&&start>first) { first=start;last=i+1; }
            }
        }
        if(first<0) {
            int end=quote.length();
            var boundary=PLAIN_PRICE_BOUNDARY.matcher(quote);boundary.region(nameEnd,end);
            if(boundary.find())end=boundary.start();
            for(var menu:menus) {
                String name=NaverJointCoreAddress.normalize(menu.name()).replaceFirst("^대표\\s+", "");
                var next=menuSubject(name).matcher(quote);next.region(nameEnd,end);
                if(next.find())end=next.start();
            }
            String scope=quote.substring(nameEnd,end);
            var price=PRICE_EXPRESSION.matcher(scope);
            if(!price.find() || !PLAIN_PRICE_LINK.matcher(scope.substring(0,price.start())
                    .replaceAll("[\\p{P}\\p{Sc}\\p{Z}\\s]", "")).matches())return "";
            return scope;
        }
        String item=subject.matcher(quote.substring(first,last)).replaceAll(" ");
        var key=JSON_PRICE_KEY.matcher(item);
        return key.find()?item.substring(key.end()):"";
    }
    // Pair a menu with its first observed price expression; a later menu's amount is not its price.
    private static final Pattern PRICE_EXPRESSION = Pattern.compile("[0-9]+(?:,[0-9]{3})*(?:\\.[0-9]+)?(?:\\s*원?\\s*[~–—-]\\s*[0-9]+(?:,[0-9]{3})*(?:\\.[0-9]+)?)?|시가|변동|무료|문의");
    private static final Pattern NUMBER = Pattern.compile("[0-9]+(?:,[0-9]{3})*(?:\\.[0-9]+)?");
    private static Set<java.math.BigDecimal> numbers(String value) {
        var result = new HashSet<java.math.BigDecimal>();var matcher = NUMBER.matcher(value);
        while(matcher.find()) result.add(new java.math.BigDecimal(matcher.group().replace(",", "")).stripTrailingZeros());
        return result;
    }
    // Reject only a complete empty/inquiry-only answer. No positive-format whitelist for useful locations or conditions.
    private static final Pattern EMPTY_PARKING = Pattern.compile("(?:주차(?:정보|안내|가능여부|여부)?(?:는|은)?)?(?:(?:매장|업체|가게|전화|현장|직원)(?:에|으로|에게)?|직접|별도|사전)*(?:문의(?:하세요|해주세요|해주시기바랍니다|바랍니다|필요|요망)?|확인(?:필요|하세요|해주세요)?|모름|미정|미확인|미기재|알수없음|정보없음|안내없음)");
    private static boolean emptyParking(String value) {
        return EMPTY_PARKING.matcher(NaverJointCoreAddress.normalize(value).replaceAll("[\\p{P}\\p{Z}\\s]", "")).matches();
    }
    private static boolean safe(String value,int cap) {
        return value!=null&&!value.isBlank()&&value.indexOf('\0')<0&&MapFirstTypes.bytes(value)<=cap
            &&!value.toLowerCase(Locale.ROOT).matches("(?s).*(?:https?://|data:image/|<script|<html).*" );
    }
    public NeutralEnrichmentResult finish(Instant at, Reason failure) {
        if (facts.isEmpty()) return NeutralEnrichmentResult.empty(Status.FAILED,
            failure==null||Set.of(Reason.CAPABILITY_EXPIRED,Reason.STALE_TARGET,Reason.OWNER_INACTIVE).contains(failure)?Reason.SOURCE_INCOMPLETE:failure,at);
        boolean ready=fields.values().stream().allMatch(s -> s.applicability()==Applicability.NOT_APPLICABLE || s.status()==FieldStatus.PRESENT);
        var resultWarnings = new ArrayList<>(warnings);
        for (Field field : missing()) resultWarnings.add(new Warning(WarningCode.SOURCE_INCOMPLETE, field));
        if (fields.get(Field.MENU).applicability() == Applicability.UNKNOWN) {
            resultWarnings.add(new Warning(WarningCode.APPLICABILITY_UNKNOWN, Field.MENU));
        }
        return new NeutralEnrichmentResult(ready?Status.READY:Status.PARTIAL,POLICY,at,ready?null:Reason.SOURCE_INCOMPLETE,
            fields,facts,citations,keywords,List.of(),resultWarnings.stream().limit(512).distinct().toList(),
            description,summaries,new NeutralPracticalDetails(practicalDetails));
    }
}
