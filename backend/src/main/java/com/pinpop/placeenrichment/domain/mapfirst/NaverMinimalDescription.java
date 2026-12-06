package com.pinpop.placeenrichment.domain.mapfirst;

import java.text.Normalizer;
import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.Source;

/** V3 writer for V4 jobs: normalize/deduplicate/drop one sentence, never all valid siblings. */
public final class NaverMinimalDescription {
    private NaverMinimalDescription(){}
    public static NaverJointDescription.Rendered render(List<NaverJointDescription.Sentence> sentences,NaverJointDescription.Allowed allowed){
        return render(sentences,allowed,(event,count)->{});
    }
    public static NaverJointDescription.Rendered render(List<NaverJointDescription.Sentence> sentences,NaverJointDescription.Allowed allowed,
            java.util.function.BiConsumer<NaverMinimalModelOutput.Event,Integer> diagnostic){
        if(sentences==null)return null;
        int dropped=0;
        var texts=new ArrayList<String>();var seen=new HashSet<String>();var citations=new LinkedHashSet<UUID>();
        var fields=new EnumMap<Source,Set<String>>(Source.class);
        for(var sentence:sentences){
            if(texts.size()==5){dropped++;continue;}
            if(sentence==null||sentence.text()==null){dropped++;continue;}
            String text=Normalizer.normalize(sentence.text(),Normalizer.Form.NFC).strip();
            try{NaverJointDescription.requireText(text);}catch(IllegalArgumentException invalid){dropped++;continue;}
            String key=NaverJointDescription.normalized(text);
            if(seen.contains(key)||allowed.practicalExclusions().stream().anyMatch(value->NaverJointDescription.normalized(value).equals(key))){dropped++;continue;}
            var refs=sentence.itemRefs().stream().filter(allowed.items()::containsKey).distinct().limit(28).toList();if(refs.isEmpty()){dropped++;continue;}
            var proposedCitations=new LinkedHashSet<>(citations);
            for(UUID ref:refs)allowed.items().get(ref).contributors().forEach(c->proposedCitations.add(c.id()));
            if(proposedCitations.size()>5){dropped++;continue;}
            String joined=String.join(" ",texts)+(texts.isEmpty()?"":" ")+text;
            try{NaverJointDescription.requireText(joined);}catch(IllegalArgumentException full){dropped++;continue;}
            texts.add(text);seen.add(key);citations=proposedCitations;
            for(UUID ref:refs)allowed.items().get(ref).fields().forEach((source,used)->{
                var combined=new TreeSet<>(fields.getOrDefault(source,Set.of()));combined.addAll(used);fields.put(source,Set.copyOf(combined));
            });
        }
        if(dropped>0)diagnostic.accept(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.DESCRIPTION,NaverMinimalModelOutput.Reason.DESCRIPTION_ITEM_DROPPED,null),dropped);
        if(texts.isEmpty()||citations.isEmpty())return null;
        return new NaverJointDescription.Rendered(new NeutralEnrichmentResult.Description(String.join(" ",texts),List.copyOf(citations)),fields);
    }
}
