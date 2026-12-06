package com.pinpop.placeenrichment.domain.persistence;
import java.time.*;
import java.util.*;
import static com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile.*;
/** Clock-pure shared rules. Ninety days is freshness, never a product deletion deadline. */
public final class SharedEnrichmentPolicy {
    public static final String ALGORITHM="shared-place-enrichment.v1";
    public static final Duration FRESHNESS=Duration.ofSeconds(7776000),EMPTY=Duration.ofDays(1),FAILURE=Duration.ofSeconds(60),TOTAL=Duration.ofSeconds(300),TEXT=Duration.ofSeconds(240),IMAGES=Duration.ofSeconds(40);
    private SharedEnrichmentPolicy(){}
    public enum Decision {CACHE_HIT,COOLDOWN,SKIPPED,SCHEDULED,JOINED}
    public record Use(SharedEnrichmentSourceProfile profile,Set<String> fields,boolean image,Instant usedAt,Instant displayUntil,boolean revoked,boolean joint) {
        public Use(SharedEnrichmentSourceProfile profile,Set<String> fields,boolean image,Instant usedAt,Instant displayUntil,boolean revoked){this(profile,fields,image,usedAt,displayUntil,revoked,false);}
        public EnrichmentSourceAuthority authority(){return joint?new SharedJointSourceAuthority(profile):profile;}
        public Use {Objects.requireNonNull(profile);Objects.requireNonNull(usedAt);fields=Set.copyOf(fields);if(fields.isEmpty())throw new IllegalArgumentException("empty source use");}
        public Instant effectiveUntil(Collection<SharedEnrichmentSourceProfile> current){Instant end=displayUntil;for(var p:current)if(p.source()==profile.source())end=min(end,(image?p.images():p.information()).displayUntil(usedAt));return end;}
        public boolean displayable(Collection<SharedEnrichmentSourceProfile> current,Instant now){
            return !revoked&&before(now,displayUntil)&&(!joint||(!image||!fields.contains("introduction"))&&authority().fieldAllowlist().containsAll(fields))
                &&current.stream().anyMatch(p->p.source()==profile.source()&&(image?p.images():p.information()).permitsExisting(image?profile.images():profile.information(),usedAt,now)
                    &&(!joint||(new SharedJointSourceAuthority(p)).fieldAllowlist().containsAll(fields)));
        }
    }
    public static Instant displayUntil(Collection<Use> uses){if(uses.isEmpty())throw new IllegalArgumentException("missing source use");Instant end=null;for(var u:uses)end=min(end,u.displayUntil());return end;}
    public static Instant freshUntil(Instant anchor,Collection<Use> uses){return min(anchor.plus(FRESHNESS),displayUntil(uses));}
    public static boolean displayable(Collection<Use> uses,Collection<SharedEnrichmentSourceProfile> current,Instant now){return !uses.isEmpty()&&uses.stream().allMatch(u->u.displayable(current,now));}
    public static Instant rootFreshness(Instant text,Collection<Instant> images){return text!=null?text:images.stream().min(Instant::compareTo).orElse(null);}
    public static Instant cooldown(String text,String image,Instant terminal){
        if("FAILED".equals(text)||"FAILED".equals(image))return terminal.plus(FAILURE);
        return "EMPTY".equals(text)||"EMPTY".equals(image)?terminal.plus(EMPTY):null;
    }
    public static Decision decide(boolean active,Instant fresh,Instant retry,boolean authorized,Instant now){if(active)return Decision.JOINED;if(fresh!=null&&now.isBefore(fresh))return Decision.CACHE_HIT;if(!authorized)return Decision.SKIPPED;if(retry!=null&&now.isBefore(retry))return Decision.COOLDOWN;return Decision.SCHEDULED;}
    public static Duration remaining(Instant requested,Instant now,Duration stage){Duration r=Duration.between(now,requested.plus(TOTAL));return r.isNegative()?Duration.ZERO:r.compareTo(stage)<0?r:stage;}
}
