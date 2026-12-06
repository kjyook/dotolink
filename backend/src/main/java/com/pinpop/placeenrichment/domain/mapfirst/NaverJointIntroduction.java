package com.pinpop.placeenrichment.domain.mapfirst;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import com.pinpop.placeenrichment.domain.persistence.*;
import static com.pinpop.placeenrichment.domain.mapfirst.NaverJointModelOutput.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;

/** Request-local material only. Quotes and raw paths never enter the stored result graph. */
public final class NaverJointIntroduction {
    public record Material(UUID id, ObservationKind kind, ObservationTopic topic, String value,
            List<NeutralEnrichmentResult.Citation> contributors, Map<Source,Set<String>> fields) {
        public Material {
            Objects.requireNonNull(id);Objects.requireNonNull(kind);Objects.requireNonNull(topic);
            NaverJointDescription.requireMaterial(value);contributors=List.copyOf(contributors);
            if(contributors.isEmpty()||contributors.size()>5)throw new IllegalArgumentException("introduction contributors");
            var copy=new EnumMap<Source,Set<String>>(Source.class);fields.forEach((s,f)->copy.put(s,Set.copyOf(f)));fields=Map.copyOf(copy);
        }
        @Override public String toString(){return "IntroductionMaterial["+kind+","+topic+",<redacted>]";}
    }
    private final List<Material> materials=new ArrayList<>();
    private final Set<String> seen=new HashSet<>();
    public List<Material> materials(){return List.copyOf(materials);}
    public void accept(List<IntroductionObservation> incoming, Map<String,NeutralEnrichmentResult.Citation> citations,
            EnrichmentSourceAuthority profile, Instant now, Function<Ref,String> verifiedField, List<String> sourceOrder){
        if(profile==null||!profile.permits(Capability.MODEL_INPUT,Set.of("introduction"),now)||!profile.permitsDerived("description",now))return;
        var order=new HashMap<String,Integer>();for(int i=0;i<sourceOrder.size();i++)order.put(sourceOrder.get(i),i);
        var sorted=new ArrayList<>(incoming);
        sorted.sort(Comparator.comparingInt(o->o.evidence().stream().mapToInt(ref->order.getOrDefault(ref.sourceId(),Integer.MAX_VALUE)).min().orElse(Integer.MAX_VALUE)));
        for(var item:sorted){
            if(materials.size()==12)break;
            var fields=new TreeSet<String>();fields.add("introduction");var refs=new LinkedHashMap<UUID,NeutralEnrichmentResult.Citation>();boolean valid=true;
            for(var proof:item.evidence()){
                String field=verifiedField.apply(proof);var citation=citations.get(proof.sourceId());
                if(field==null||citation==null){valid=false;break;}fields.add(field);refs.put(citation.id(),citation);
            }
            if(!valid||!profile.permits(Capability.MODEL_INPUT,fields,now))continue;
            String key=item.kind()+":"+NaverJointDescription.normalized(item.value());if(seen.contains(key))continue;
            try{
                UUID id=UUID.nameUUIDFromBytes((String.join(",",item.evidence().stream().map(Ref::sourceId).toList())+":"+item.id()+":"+key).getBytes(StandardCharsets.UTF_8));
                var material=new Material(id,item.kind(),item.topic(),item.value(),List.copyOf(refs.values()),Map.of(profile.source(),fields));
                materials.add(material);seen.add(key);
            }catch(IllegalArgumentException unsafe){/* Optional prose cannot discard practical information. */}
        }
    }
    public void acceptMinimal(List<NaverMinimalModelOutput.Observation> incoming,Map<String,NeutralEnrichmentResult.Citation> citations,
            Set<String> eligible,EnrichmentSourceAuthority profile,Instant now,List<String> sourceOrder,java.util.function.BiConsumer<NaverMinimalModelOutput.Event,Integer> diagnostic){
        if(profile==null||!profile.permits(Capability.MODEL_INPUT,Set.of("introduction"),now)||!profile.permitsDerived("description",now))return;
        for(var item:incoming){
            var refs=item.sourceIds().stream().filter(eligible::contains).map(citations::get).filter(Objects::nonNull).distinct().toList();
            if(refs.isEmpty())continue;
            String key=item.kind()+":"+NaverJointDescription.normalized(item.value());if(seen.contains(key))continue;
            if(materials.size()==12){diagnostic.accept(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.ITEM_LIMIT,null),1);continue;}
            try{var material=new Material(UUID.randomUUID(),item.kind(),item.topic(),java.text.Normalizer.normalize(item.value(),java.text.Normalizer.Form.NFC),refs,
                Map.of(profile.source(),Set.of("introduction")));materials.add(material);seen.add(key);}
            catch(IllegalArgumentException invalid){/* Optional material cannot invalidate practical siblings. */}
        }
    }

}
