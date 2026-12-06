package com.pinpop.placeenrichment.domain.mapfirst;

import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceAuthority;
import java.time.Instant;
import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;

/** Value-free authorization envelope. Query, model, combination and optional-output rights never imply one another. */
public record NeutralEnrichmentDispatch(Operation operation, Map<Source, Set<String>> materialFields,
        Set<String> queryFields, Set<String> inputModelFields, Set<String> derivedOutputs, Purpose purpose) {
    public enum Purpose { LEGACY, JOINT_NAVER, JOINT_WEB, JOINT_DESCRIPTION }
    private static final Set<String> MODEL_FIELDS = Set.of("name", "address", "category", "menus", "prices", "parking", "businessHours", "keywords");
    public NeutralEnrichmentDispatch(Operation operation, Map<Source, Set<String>> materialFields,
            Set<String> queryFields, Set<String> inputModelFields, Set<String> derivedOutputs) {
        this(operation, materialFields, queryFields, inputModelFields, derivedOutputs, Purpose.LEGACY);
    }
    public NeutralEnrichmentDispatch {
        Objects.requireNonNull(operation); Objects.requireNonNull(purpose);
        var copy = new EnumMap<Source, Set<String>>(Source.class);
        materialFields.forEach((source, fields) -> copy.put(Objects.requireNonNull(source), Set.copyOf(fields)));
        materialFields = Collections.unmodifiableMap(copy); queryFields = Set.copyOf(queryFields);
        inputModelFields = Set.copyOf(inputModelFields); derivedOutputs = Set.copyOf(derivedOutputs);
        require(!materialFields.isEmpty() && materialFields.size() <= 2);
        require(Set.of("name", "address", "category").containsAll(inputModelFields));
        require(Set.of("keywords", "description").containsAll(derivedOutputs));
        if (operation.model()) {
            require(queryFields.isEmpty());
            for (Set<String> fields : materialFields.values()) require(fields.stream().allMatch(field -> MODEL_FIELDS.contains(field)
                || purpose != Purpose.LEGACY && field.equals("introduction")
                || purpose == Purpose.JOINT_NAVER && field.equals("htmlDocument")));
            if (operation == Operation.MODEL_MAP && purpose == Purpose.LEGACY) require(derivedOutputs.equals(Set.of("keywords")));
            if (operation == Operation.MODEL_SELECTION) require(derivedOutputs.isEmpty());
            if (operation == Operation.MODEL_DESCRIPTION) require(derivedOutputs.equals(Set.of("description")));
            if (purpose == Purpose.JOINT_DESCRIPTION) {
                require(operation == Operation.MODEL_DESCRIPTION && inputModelFields.isEmpty());
            } else if (purpose != Purpose.LEGACY) {
                require(inputModelFields.containsAll(Set.of("name", "address")));
                require(derivedOutputs.isEmpty() || derivedOutputs.equals(Set.of("keywords")));
                if (purpose == Purpose.JOINT_NAVER) require(operation == Operation.MODEL_MAP && materialFields.keySet().equals(Set.of(Source.NAVER_PUBLIC_HTML)));
                else require(operation == Operation.MODEL_WEB && materialFields.containsKey(Source.TAVILY_WEB));
            }
        } else {
            require(purpose == Purpose.LEGACY);
            require(inputModelFields.isEmpty() && derivedOutputs.isEmpty());
            Set<String> expected = switch (operation) {
                case NAVER_DIRECT_HTTP -> Set.of("name", "address");
                case TAVILY_SEARCH -> Set.of("name", "address", "missingFields");
                case TAVILY_EXTRACT_BASIC, TAVILY_EXTRACT_ADVANCED -> Set.of("selectedUrls");
                default -> throw new IllegalArgumentException("invalid query operation");
            };
            require(queryFields.equals(expected));
            require(materialFields.containsKey(operation == Operation.NAVER_DIRECT_HTTP ? Source.NAVER_PUBLIC_HTML : Source.TAVILY_WEB));
        }
    }
    public boolean permits(Map<Source, ? extends EnrichmentSourceAuthority> profiles, Instant now) {
        for (var entry : materialFields.entrySet()) {
            var profile = profiles.get(entry.getKey()); if (profile == null || profile.source() != entry.getKey() || !profile.activeAt(now)) return false;
            if (!profile.capabilities().contains(Capability.DISPLAY_PROJECTION)) return false;
            if (materialFields.size() > 1 && !profile.permits(Capability.COMBINE_SOURCES, entry.getValue(), now)) return false;
            if (operation.model()) {
                if (!profile.permits(Capability.MODEL_INPUT, entry.getValue(), now)) return false;
                for (String output : derivedOutputs) if (!profile.permitsDerived(output, now)) return false;
            }
        }
        if (!operation.model()) {
            Source destination = operation == Operation.NAVER_DIRECT_HTTP ? Source.NAVER_PUBLIC_HTML : Source.TAVILY_WEB;
            var profile = profiles.get(destination);
            if (!profile.permitsQuery(queryFields, now) || !profile.permits(Capability.FETCH_PUBLIC_DOCUMENT, List.of("name", "address"), now)) return false;
            if (operation == Operation.NAVER_DIRECT_HTTP && !profile.permits(Capability.PARSE_STRUCTURED_FACTS, List.of("name", "address"), now)) return false;
        }
        return true;
    }
    private static void require(boolean valid) { if (!valid) throw new IllegalArgumentException("invalid dispatch authorization"); }
    @Override public String toString() { return "NeutralEnrichmentDispatch[" + operation + ",<redacted>]"; }
}
