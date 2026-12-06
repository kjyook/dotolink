package com.pinpop.placeenrichment.domain.mapfirst;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Instant;
import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import static com.pinpop.placeenrichment.domain.mapfirst.NaverJointModelOutput.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;

/** V2 writer bounds; the v1 writer and generic MapFirstDescription remain unchanged. */
public final class NaverJointDescription {
    public static final String POLICY="naver-direct-description.v2";
    private NaverJointDescription(){}
    public record Sentence(String text,List<UUID> itemRefs){
        public Sentence {itemRefs=List.copyOf(itemRefs);}
        @Override public String toString(){return "JointDescriptionSentence[<redacted>]";}
    }
    public record Allowed(Map<UUID,NaverJointIntroduction.Material> items,Map<Source,Set<String>> fields,List<String> practicalExclusions){
        public Allowed {
            items=Collections.unmodifiableMap(new LinkedHashMap<>(items));
            var copy=new EnumMap<Source,Set<String>>(Source.class);fields.forEach((s,f)->copy.put(s,Set.copyOf(f)));fields=Map.copyOf(copy);
            practicalExclusions=List.copyOf(practicalExclusions);
            if(items.size()>28||practicalExclusions.size()>48)throw new IllegalArgumentException("description material cap");
        }
        @Override public String toString(){return "JointDescriptionInput[<redacted>]";}
    }
    public static Allowed select(NaverJointPracticalCompletion state,Map<Source,? extends EnrichmentSourceAuthority> profiles,Instant now){
        var candidates=new ArrayList<>(state.introductionMaterials());var citations=new LinkedHashMap<UUID,NeutralEnrichmentResult.Citation>();
        state.citations().forEach(c->citations.put(c.id(),c));
        for(var keyword:state.keywords()){
            var refs=keyword.citationIds().stream().map(citations::get).filter(Objects::nonNull).toList();var fields=new EnumMap<Source,Set<String>>(Source.class);
            refs.forEach(c->fields.put(source(c),Set.of("keywords")));
            if(!refs.isEmpty())candidates.add(new NaverJointIntroduction.Material(keyword.id(),ObservationKind.VENUE_FACT,
                ObservationTopic.DISTINCTIVE_FEATURE,keyword.text(),refs,fields));
        }
        var items=new LinkedHashMap<UUID,NaverJointIntroduction.Material>();var fields=new EnumMap<Source,Set<String>>(Source.class);
        var citationIds=new HashSet<>(citations.keySet());var practical=state.facts().stream().map(f->normalized(f.value())).collect(java.util.stream.Collectors.toSet());
        for(var item:candidates){
            if(practical.contains(normalized(item.value()))||!permitted(item.fields(),fields.keySet(),profiles,now))continue;
            var ids=new HashSet<>(citationIds);item.contributors().forEach(c->ids.add(c.id()));if(ids.size()>5)continue;
            items.putIfAbsent(item.id(),item);citationIds=ids;merge(fields,item.fields());
        }
        var exclusions=new ArrayList<String>();
        if(!items.isEmpty())for(var fact:state.facts()){
            var used=new EnumMap<Source,Set<String>>(Source.class);boolean known=true;
            for(UUID id:fact.citationIds()){var c=citations.get(id);if(c==null){known=false;break;}used.put(source(c),Set.of(NeutralPracticalCompletion.fieldName(fact.field())));}
            if(known&&permitted(used,fields.keySet(),profiles,now)){exclusions.add(fact.value());merge(fields,used);}
        }
        return new Allowed(items,fields,exclusions);
    }
    private static boolean permitted(Map<Source,Set<String>> used,Set<Source> existing,Map<Source,? extends EnrichmentSourceAuthority> profiles,Instant now){
        var all=EnumSet.noneOf(Source.class);all.addAll(existing);all.addAll(used.keySet());
        for(Source source:all){var p=profiles.get(source);if(p==null||!p.permitsDerived("description",now)
            ||all.size()>1&&!p.capabilities().contains(Capability.COMBINE_SOURCES))return false;}
        for(var entry:used.entrySet())if(!profiles.get(entry.getKey()).permits(Capability.MODEL_INPUT,entry.getValue(),now))return false;
        return !used.isEmpty();
    }
    private static void merge(Map<Source,Set<String>> target,Map<Source,Set<String>> added){
        added.forEach((s,f)->{var all=new TreeSet<>(target.getOrDefault(s,Set.of()));all.addAll(f);target.put(s,Set.copyOf(all));});
    }
    private static Source source(NeutralEnrichmentResult.Citation c){return c.sourceKind()==NeutralEnrichmentResult.SourceKind.NAVER_PLACE_OBSERVATION?Source.NAVER_PUBLIC_HTML:Source.TAVILY_WEB;}
    /** Value-free provenance of only the material actually referenced by accepted sentences. */
    public record Rendered(NeutralEnrichmentResult.Description description,Map<Source,Set<String>> fields){
        public Rendered {
            Objects.requireNonNull(description);
            var copy=new EnumMap<Source,Set<String>>(Source.class);fields.forEach((source,value)->copy.put(source,Set.copyOf(value)));fields=Map.copyOf(copy);
        }
        @Override public String toString(){return "JointDescription[<redacted>]";}
    }
    public static NeutralEnrichmentResult.Description render(List<Sentence> sentences,Allowed allowed){
        var rendered=renderWithFields(sentences,allowed);return rendered==null?null:rendered.description();
    }
    public static Rendered renderWithFields(List<Sentence> sentences,Allowed allowed){
        if(sentences==null||sentences.isEmpty()||sentences.size()>5)return null;
        try{
            var text=new ArrayList<String>();var citations=new LinkedHashSet<UUID>();var fields=new EnumMap<Source,Set<String>>(Source.class);
            for(var sentence:sentences){
                requireText(sentence.text());
                if(sentence.itemRefs().isEmpty()||sentence.itemRefs().size()>28||new HashSet<>(sentence.itemRefs()).size()!=sentence.itemRefs().size())return null;
                if(allowed.practicalExclusions().stream().anyMatch(value->normalized(value).equals(normalized(sentence.text()))))return null;
                for(UUID ref:sentence.itemRefs()){var material=allowed.items().get(ref);if(material==null)return null;material.contributors().forEach(c->citations.add(c.id()));merge(fields,material.fields());}
                text.add(sentence.text());
            }
            String joined=String.join(" ",text);requireText(joined);if(citations.isEmpty()||citations.size()>5)return null;
            return new Rendered(new NeutralEnrichmentResult.Description(joined,List.copyOf(citations)),fields);
        }catch(IllegalArgumentException invalid){return null;}
    }
    public static String normalized(String text){return Normalizer.normalize(text,Normalizer.Form.NFKC).replaceAll("[\\s\\p{Z}\\p{Cf}]+"," ").strip().toLowerCase(Locale.ROOT);}
    public static void requireText(String text){require(text,500,2000);}
    public static void requireMaterial(String text){require(text,512,512);}
    private static void require(String text,int codepoints,int bytes){
        if(text==null||text.isBlank()||text.indexOf('\0')>=0||text.codePointCount(0,text.length())>codepoints
            ||text.getBytes(StandardCharsets.UTF_8).length>bytes||!Normalizer.isNormalized(text,Normalizer.Form.NFC)
            ||text.matches("(?is).*(?:[a-z][a-z0-9+.-]*://|www\\.|data:|mailto:|<script|<html).*"))throw new IllegalArgumentException("invalid joint description");
        for(int i=0;i<text.length();i++){char c=text.charAt(i);if(Character.isHighSurrogate(c)){if(++i>=text.length()||!Character.isLowSurrogate(text.charAt(i)))throw new IllegalArgumentException("invalid description Unicode");}
            else if(Character.isLowSurrogate(c))throw new IllegalArgumentException("invalid description Unicode");}
    }
}
