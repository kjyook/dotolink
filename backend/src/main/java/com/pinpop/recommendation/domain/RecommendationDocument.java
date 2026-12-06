package com.pinpop.recommendation.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;

/** Only the source-prepared allowlist can enter this document; no note, URL or raw source field exists. */
public record RecommendationDocument(UUID placeId, Origin origin, UUID publicPlaceId, UUID ownerId, UUID sourceCardId,
        String name, String address, String category, String description, List<String> keywords,
        String text, String inputHash, Instant observedAt, UUID observationId, Provenance provenance) {
    public static final String MODEL = "gemini-embedding-2";
    public static final String POLICY = "recommendation-input-v1";
    public static final String FORMAT = "recommendation-document-v1";
    public enum Origin { NAVER, USER_CONFIRMED }
    public record FieldUse(boolean description,List<String> keywords) {
        public FieldUse { keywords=List.copyOf(keywords); }
        @Override public String toString(){return "RecommendationFieldUse[redacted]";}
    }
    public record SourcePermission(String source, String profileId, String revision, Instant validUntil,FieldUse fields,Map<String,String> shared) {
        public SourcePermission(String source,String profileId,String revision,Instant validUntil,FieldUse fields){this(source,profileId,revision,validUntil,fields,null);}
        public SourcePermission(String source,String profileId,String revision,Instant validUntil){this(source,profileId,revision,validUntil,null);}
        public SourcePermission {
            Objects.requireNonNull(source); Objects.requireNonNull(profileId);
            if(shared!=null)shared=Map.copyOf(shared);
            if(validUntil==null&&(shared==null||!"shared-recommendation-v1".equals(shared.get("kind"))))throw invalid();
            if (revision == null || !revision.matches("[0-9a-f]{64}")) throw invalid();
        }
        @Override public String toString() { return "RecommendationSourcePermission[redacted]"; }
    }
    public record Provenance(String status, UUID resultId, List<SourcePermission> sources, Instant permittedUntil) {
        public Provenance {
            if (!Set.of("READY", "PARTIAL").contains(status)) throw invalid();
            Objects.requireNonNull(resultId);
            sources = List.copyOf(sources);
            if (sources.isEmpty() || sources.size() > 2 || sources.stream().map(SourcePermission::source).distinct().count() != sources.size()) throw invalid();
            if (permittedUntil==null&&sources.stream().anyMatch(p->p.shared()==null||p.validUntil()!=null))throw invalid();
            if (sources.stream().anyMatch(p -> p.validUntil()!=null&&(permittedUntil==null||permittedUntil.isAfter(p.validUntil())))) throw invalid();
        }
        public boolean shared(){return sources.stream().allMatch(s->s.shared()!=null);}
        public boolean validAt(Instant now) { return before(now,permittedUntil) && sources.stream().allMatch(s -> before(now,s.validUntil())); }
        @Override public String toString() { return "RecommendationProvenance[redacted]"; }
    }
    public record Selection(Instant observedAt, UUID observationId, String inputHash) {
        public Selection { Objects.requireNonNull(observedAt); Objects.requireNonNull(observationId); Objects.requireNonNull(inputHash); }
        @Override public String toString() { return "RecommendationSelection[redacted]"; }
    }
    public RecommendationDocument {
        Objects.requireNonNull(placeId); Objects.requireNonNull(origin); Objects.requireNonNull(observedAt);
        Objects.requireNonNull(observationId); Objects.requireNonNull(provenance); keywords = List.copyOf(keywords);
        if (origin == Origin.NAVER ? publicPlaceId == null || ownerId != null || sourceCardId != null
                : publicPlaceId != null || ownerId == null || sourceCardId == null) throw invalid();
        if (blank(name) || blank(address) || blank(text) || text.codePointCount(0,text.length()) > 2000
                || inputHash == null || !inputHash.matches("[0-9a-f]{64}") || blank(description) && keywords.isEmpty()) throw invalid();
    }
    public static RecommendationDocument compose(UUID placeId, Origin origin, UUID publicId, UUID owner, UUID card,
            String name, String address, String category, String description, List<String> keywords,
            Instant observedAt, UUID observationId, Provenance provenance) {
        name = required(name); address = required(address);
        category = category != null && Set.of("CAFE", "FOOD", "EXHIBITION", "POPUP", "OTHER").contains(category) ? category : "OTHER";
        description = optional(description);
        keywords = keywords.stream().map(RecommendationDocument::optional).filter(Objects::nonNull).distinct().sorted().toList();
        if (description == null && keywords.isEmpty()) throw invalid();
        String text = "title: " + name + " | text: " + category + " " + address;
        if (description != null) text += " / " + description;
        if (!keywords.isEmpty()) text += " / " + String.join(", ", keywords);
        text = truncate(text, 2000);
        var parts = new ArrayList<String>(List.of(MODEL, "768", FORMAT, POLICY));
        provenance.sources().stream().sorted(Comparator.comparing(SourcePermission::source))
                .forEach(p -> parts.add(p.source() + ":" + p.profileId() + ":" + p.revision()));
        parts.add(text);
        return new RecommendationDocument(placeId, origin, publicId, owner, card, name, address, category,
                description, keywords, text, digest(parts), observedAt, observationId, provenance);
    }
    public Selection selection() { return new Selection(observedAt, observationId, inputHash); }
    public static String query(String text) { return "task: search result | query: " + required(text); }
    public static String preferenceHash(String text) { return digest(List.of(MODEL,"768","recommendation-query-v1",query(text))); }
    public static boolean before(Instant now,Instant deadline){return deadline==null||now.isBefore(deadline);}
    public static String required(String value) { String result = optional(value); if (result == null) throw invalid(); return result; }
    public static String optional(String value) {
        if (value == null) return null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == 0 || Character.isLowSurrogate(c)) throw invalid();
            if (Character.isHighSurrogate(c) && (++i == value.length() || !Character.isLowSurrogate(value.charAt(i)))) throw invalid();
        }
        value = value.strip(); return value.isEmpty() ? null : value;
    }
    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static String truncate(String text,int cap) { return text.codePointCount(0,text.length()) <= cap ? text : text.substring(0,text.offsetByCodePoints(0,cap)); }
    private static String digest(List<String> values) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (String value : values) { byte[] bytes=value.getBytes(StandardCharsets.UTF_8); digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array()); digest.update(bytes); }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 unavailable"); }
    }
    @Override public String toString() { return "RecommendationDocument[redacted]"; }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid prepared recommendation input"); }
}
