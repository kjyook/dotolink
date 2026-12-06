package com.pinpop.placeresolution.domain.region;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** One named query. Observed administrative levels remain separate from town/address evidence. */
public record NaverNamedQueryPlan(String query, String addressEvidence, String regionEvidence) {
    public NaverNamedQueryPlan {
        if (query == null || query.isBlank() || query.getBytes(StandardCharsets.UTF_8).length > 512)
            throw new IllegalArgumentException("QUERY_TOO_LONG");
    }

    public static NaverNamedQueryPlan entry(String name, String address, String region) {
        String normalized = normalize(name);
        if (normalized == null) throw new IllegalArgumentException("SOURCE_INCOMPLETE");
        Prefix selected = combine(prefix(address), prefix(region));
        String suffix = String.join(" ", selected.tokens());
        return new NaverNamedQueryPlan(normalized + (suffix.isEmpty() ? "" : " " + suffix), address, region);
    }

    /** Source retrieval only: address admin tokens, otherwise explicit city/province, then the whole name. */
    public static NaverNamedQueryPlan sourceEntry(String name, String address, String region) {
        String normalized = normalize(name);
        if (normalized == null) throw new IllegalArgumentException("SOURCE_INCOMPLETE");
        Prefix observed = prefix(address);
        List<String> tokens;
        if (observed.administrative()) tokens = observed.tokens();
        else {
            Prefix fallback = prefix(region);
            tokens = new ArrayList<>();
            if (fallback.province() != null && RegionConstraintV1.canonicalizeFirstLevel(fallback.province())
                    .filter(value -> value.endsWith("시")).isPresent()) tokens.add(fallback.province());
            if (fallback.city() != null && fallback.city().endsWith("시")) tokens.add(fallback.city());
        }
        String selected = String.join(" ", tokens);
        return new NaverNamedQueryPlan((selected.isEmpty() ? "" : selected + " ") + normalized, address, region);
    }

    /** Reject explicit same-level disagreements even when a province was not stated.
     * Missing levels remain unknown; this never infers a province from a city or town. */
    public static boolean sourceAdministrativeConflict(String address, String region,
            String candidateRoad, String candidateLot) {
        for (Prefix expected : List.of(prefix(address), prefix(region))) {
            for (Prefix actual : List.of(prefix(candidateRoad), prefix(candidateLot))) {
                if (different(expected.city(), actual.city())
                        || different(expected.district(), actual.district())) return true;
            }
        }
        return false;
    }

    public static String administrativePrefix(String address,String region) {
        return String.join(" ",combine(prefix(address),prefix(region)).tokens());
    }

    /** Query classification only: no source text is included in lookup diagnostics. */
    public static String sourceQueryBasis(String name,String address,String region) {
        if (prefix(address).administrative()) return "ADDRESS_ADMIN";
        return sourceEntry(name,address,region).query().equals(normalize(name)) ? "NAME_ONLY" : "EXPLICIT_CITY";
    }

    private record Prefix(String province, String city, String district, String town) {
        boolean administrative() { return province != null || city != null || district != null; }
        List<String> tokens() {
            var result = new ArrayList<String>();
            if (province != null) result.add(province);
            if (city != null) result.add(city);
            if (district != null) result.add(district);
            if (result.isEmpty() && town != null) result.add(town);
            return result;
        }
    }

    private static Prefix combine(Prefix address, Prefix region) {
        if (!address.administrative())
            return region.administrative() || address.town() == null ? region : address;
        if (!region.administrative()) return address;
        if (address.province() != null && region.province() != null
                && !RegionConstraintV1.canonicalizeFirstLevel(address.province())
                        .equals(RegionConstraintV1.canonicalizeFirstLevel(region.province()))
                || different(address.city(), region.city()) || different(address.district(), region.district()))
            return address;
        boolean addsLevel = address.province() == null && region.province() != null
                || address.city() == null && region.city() != null
                || address.district() == null && region.district() != null;
        if (!addsLevel) return address;
        // Every emitted token was observed in this entry; no missing province is inferred.
        return new Prefix(region.province() != null ? region.province() : address.province(),
                address.city() != null ? address.city() : region.city(),
                address.district() != null ? address.district() : region.district(), null);
    }

    private static boolean different(String first, String second) {
        return first != null && second != null && !Objects.equals(first, second);
    }

    private static Prefix prefix(String evidence) {
        String basis = normalize(evidence);
        if (basis == null) return new Prefix(null, null, null, null);
        String[] parts = basis.split(" ");
        int index = 0;
        String province = null, city = null, district = null;
        if (RegionConstraintV1.canonicalizeFirstLevel(parts[0]).isPresent()) province = parts[index++];
        if (index < parts.length && parts[index].matches("[가-힣0-9]+(?:시|군)")) city = parts[index++];
        if (index < parts.length && parts[index].matches("[가-힣0-9]+구")) district = parts[index];
        String town = province == null && city == null && district == null && parts.length == 1
                && parts[0].matches("[가-힣0-9]+(?:동|읍|면)") ? parts[0] : null;
        return new Prefix(province, city, district, town);
    }

    private static String normalize(String value) {
        if (value == null) return null;
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFC)
                .replaceAll("[\\p{Z}\\s]+", " ").strip();
        return normalized.isEmpty() ? null : normalized;
    }
    @Override public String toString() { return "NaverNamedQueryPlan[redacted]"; }
}
