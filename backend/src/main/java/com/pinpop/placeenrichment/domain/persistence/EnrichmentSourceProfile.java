package com.pinpop.placeenrichment.domain.persistence;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;

/** Separate enrichment permissions; candidate PlaceRightsProfile never grants these capabilities. */
public record EnrichmentSourceProfile(Source source, String profileId, String accountBinding, String appBinding,
        String evidenceReference, String evidenceDigest, Instant validFrom, Instant validUntil, Instant retentionDeadline,
        String deletionObligation, List<Capability> capabilities, List<String> fieldAllowlist,
        List<String> queryInputFieldAllowlist, List<String> derivedOutputFieldAllowlist) implements EnrichmentSourceAuthority {
    public enum Source { NAVER_PUBLIC_HTML, TAVILY_WEB }
    public enum Capability { QUERY_INPUT, FETCH_PUBLIC_DOCUMENT, PARSE_STRUCTURED_FACTS, PERSIST_FACT_PROJECTION,
        MODEL_INPUT, PERSIST_DERIVED_PROJECTION, FETCH_IMAGE, PERSIST_IMAGE, DISPLAY_PROJECTION, COMBINE_SOURCES, RECOMMENDATION_PUBLIC_INPUT }
    private static final Set<String> FIELDS = Set.of("name", "address", "category", "menus", "prices", "parking", "businessHours", "keywords", "photoCandidates", "introduction", "htmlDocument");
    private static final Set<String> QUERY_FIELDS = Set.of("name", "address", "missingFields", "selectedUrls");
    public EnrichmentSourceProfile {
        Objects.requireNonNull(source); safeText(profileId,128); safeText(accountBinding,256); safeText(appBinding,256);
        safeText(evidenceReference,4096); digest(evidenceDigest); safeText(deletionObligation,4096);
        second(validFrom); second(validUntil); second(retentionDeadline);
        require(validUntil.isAfter(validFrom) && retentionDeadline.isAfter(validFrom));
        capabilities = List.copyOf(capabilities);
        require(capabilities.stream().map(Enum::name).toList().equals(capabilities.stream().map(Enum::name).distinct().sorted().toList()));
        fieldAllowlist = sorted(fieldAllowlist, FIELDS);
        queryInputFieldAllowlist = sorted(queryInputFieldAllowlist, QUERY_FIELDS);
        derivedOutputFieldAllowlist = sorted(derivedOutputFieldAllowlist, Set.of("keywords", "description"));
        if (source == Source.NAVER_PUBLIC_HTML) require(queryInputFieldAllowlist.equals(List.of("address", "name")));
        if (fieldAllowlist.contains("htmlDocument")) require(source == Source.NAVER_PUBLIC_HTML && capabilities.contains(Capability.MODEL_INPUT));
    }
    private static List<String> sorted(List<String> fields, Set<String> allowed) {
        fields = List.copyOf(fields); require(allowed.containsAll(fields) && fields.equals(fields.stream().distinct().sorted().toList())); return fields;
    }
    public boolean rawPersistence() { return false; }
    public boolean modelInput() { return capabilities.contains(Capability.MODEL_INPUT) && !fieldAllowlist.isEmpty(); }
    public boolean activeAt(Instant now) { second(now); return !now.isBefore(validFrom) && now.isBefore(validUntil) && now.isBefore(retentionDeadline); }
    public boolean permits(Capability capability, Collection<String> fields, Instant now) {
        return (!fields.contains("htmlDocument") || source == Source.NAVER_PUBLIC_HTML && capability == Capability.MODEL_INPUT)
            && activeAt(now) && capabilities.contains(capability) && fieldAllowlist.containsAll(fields);
    }
    public boolean permitsQuery(Collection<String> fields, Instant now) {
        return activeAt(now) && capabilities.contains(Capability.QUERY_INPUT) && queryInputFieldAllowlist.containsAll(fields);
    }
    public boolean permitsDerived(String output, Instant now) {
        return activeAt(now) && capabilities.containsAll(List.of(Capability.PERSIST_DERIVED_PROJECTION, Capability.DISPLAY_PROJECTION))
            && derivedOutputFieldAllowlist.contains(output);
    }
    /** Explicit opt-in for the durable recommendation projection; existing source profiles do not gain it. */
    public boolean permitsRecommendation(String output, Instant now) {
        return activeAt(now) && capabilities.containsAll(List.of(Capability.RECOMMENDATION_PUBLIC_INPUT,
                Capability.MODEL_INPUT, Capability.PERSIST_DERIVED_PROJECTION, Capability.DISPLAY_PROJECTION))
                && derivedOutputFieldAllowlist.contains(output);
    }
    /** Length-prefixed, sorted immutable metadata; no query values enter this digest. */
    public String revisionDigest() {
        try {
            var bytes = new ByteArrayOutputStream(); var out = new DataOutputStream(bytes);
            for (String value : List.of("naver-direct-source-profile.v1", source.name(), profileId, accountBinding,
                    appBinding, evidenceReference, evidenceDigest, validFrom.toString(), validUntil.toString(),
                    retentionDeadline.toString(), deletionObligation)) field(out,value);
            values(out,capabilities.stream().map(Enum::name).toList()); values(out,fieldAllowlist);
            values(out,queryInputFieldAllowlist); values(out,derivedOutputFieldAllowlist);
            out.writeBoolean(modelInput()); out.writeBoolean(false); out.flush();
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()));
        } catch (IOException | java.security.NoSuchAlgorithmException failure) { throw new IllegalStateException("profile digest unavailable"); }
    }
    public void requireRevision(String supplied) { digest(supplied); require(revisionDigest().equals(supplied)); }
    private static void field(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8); out.writeInt(bytes.length); out.write(bytes);
    }
    private static void values(DataOutputStream out, List<String> values) throws IOException {
        out.writeInt(values.size()); for (String value : values) field(out,value);
    }
    @Override public String toString() { return "EnrichmentSourceProfile[<redacted>]"; }
}
