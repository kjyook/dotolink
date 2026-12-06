package com.pinpop.placeenrichment.domain.persistence;
import java.time.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
/** Shared-only policy. No fabricated legacy account, evidence or finite expiry. */
public record SharedEnrichmentSourceProfile(Source source, Grant information, Grant images) implements EnrichmentSourceAuthority {
    public enum Use { UNCONFIRMED, ENABLED, STOPPED }
    public enum Mode { NONE, UNTIL, MAX_AGE }
    public record Retention(Mode mode, Instant at, Long seconds) {
        public Retention {
            Objects.requireNonNull(mode);
            if(mode==Mode.NONE && (at!=null||seconds!=null) || mode==Mode.UNTIL && (at==null||seconds!=null) || mode==Mode.MAX_AGE && (at!=null||seconds==null||seconds<=0||seconds>253402300799L))throw invalid();
            if(at!=null)second(at);
        }
        public Instant deadline(Instant usedAt){Instant end=mode==Mode.NONE?null:mode==Mode.UNTIL?at:usedAt.plusSeconds(seconds);if(end!=null)second(end);return end;}
    }
    public record Grant(Use use, boolean collect, Instant useUntil, Retention retentionLimit) {
        public Grant {
            Objects.requireNonNull(use);
            if(useUntil!=null)second(useUntil);
            if(use==Use.ENABLED ? retentionLimit==null : collect||useUntil!=null||retentionLimit!=null)throw invalid();
        }
        public boolean active(Instant now){try{return use==Use.ENABLED&&before(now,useUntil)&&before(now,retentionLimit.deadline(now));}catch(java.time.DateTimeException invalid){return false;}}
        public Instant displayUntil(Instant usedAt){return min(useUntil,retentionLimit==null?null:retentionLimit.deadline(usedAt));}
        public Grant pin(Instant usedAt){return retentionLimit!=null&&retentionLimit.mode()==Mode.MAX_AGE?new Grant(use,collect,useUntil,new Retention(Mode.UNTIL,retentionLimit.deadline(usedAt),null)):this;}
        public boolean permitsExisting(Grant old,Instant usedAt,Instant now){return active(now)&&old.active(now)&&before(now,displayUntil(usedAt))&&before(now,old.displayUntil(usedAt));}
    }
    public SharedEnrichmentSourceProfile {Objects.requireNonNull(source);Objects.requireNonNull(information);Objects.requireNonNull(images);}
    public SharedEnrichmentSourceProfile pin(Instant now){return new SharedEnrichmentSourceProfile(source,information.pin(now),images.pin(now));}
    public boolean permits(Collection<String> fields,boolean image,Instant now){return (image?images:information).active(now)&&fieldAllowlist().containsAll(fields);}
    public boolean collects(boolean image,Instant now){var g=image?images:information;return g.collect()&&g.active(now);}
    public boolean activeAt(Instant now){return information.active(now);}
    public boolean permitsRecommendation(String field,Instant now){return information.active(now)&&Set.of("description","keywords").contains(field);}
    public List<Capability> capabilities(){return information.use()==Use.ENABLED?Arrays.stream(Capability.values()).filter(c->c!=Capability.RECOMMENDATION_PUBLIC_INPUT).toList():List.of();}
    public List<String> fieldAllowlist(){return List.of("name","address","category","menus","prices","parking","businessHours","keywords","photoCandidates");}
    public boolean permits(Capability op,Collection<String> fields,Instant now){boolean image=op==Capability.FETCH_IMAGE||op==Capability.PERSIST_IMAGE;return op!=Capability.RECOMMENDATION_PUBLIC_INPUT&&collects(image,now)&&permits(fields,image,now);}
    public boolean permitsQuery(Collection<String> fields,Instant now){return collects(false,now)&&Set.of("name","address","missingFields","selectedUrls").containsAll(fields);}
    public boolean permitsPlaceEnrichment(boolean photos,Instant now){
        return source==Source.NAVER_PUBLIC_HTML && permits(List.of("name","address"),false,now)
            && permitsQuery(List.of("name","address"),now)
            && (!photos || permits(Capability.FETCH_IMAGE,List.of("photoCandidates"),now));
    }
    public boolean permitsDerived(String output,Instant now){return collects(false,now)&&Set.of("description","keywords").contains(output);}
    public String revisionDigest(){return digest(source+"|"+information.use()+"|"+information.collect()+"|"+information.useUntil()+"|"+information.retentionLimit()+"|"+images.use()+"|"+images.collect()+"|"+images.useUntil()+"|"+images.retentionLimit());}
    public String profileId(){return source.name();}
    public Instant displayUntil(){return information.displayUntil(Instant.EPOCH);}
    public static boolean before(Instant now,Instant deadline){return deadline==null||now.isBefore(deadline);}
    public static Instant min(Instant a,Instant b){return a==null?b:b==null?a:a.isBefore(b)?a:b;}
    public static String digest(String raw){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException("digest unavailable");}}
    private static void second(Instant at){if(at.getNano()!=0||at.isBefore(Instant.parse("0001-01-01T00:00:00Z"))||at.isAfter(Instant.parse("9999-12-31T23:59:59Z")))throw invalid();}
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("invalid shared use policy");}
    @Override public String toString(){return "SharedEnrichmentSourceProfile[redacted]";}
}
