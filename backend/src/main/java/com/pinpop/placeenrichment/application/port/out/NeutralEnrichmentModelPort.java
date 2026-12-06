package com.pinpop.placeenrichment.application.port.out;

import java.util.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation;

/** Prepared requests are local and immutable; invoke dispatches exactly those bytes after authorization. */
public interface NeutralEnrichmentModelPort {
    String RESOURCE_ROOT = "place-enrichment/naver-direct-v1/";
    interface Prepared<T> { int requestBytes(); T invoke(NeutralEnrichmentCallAccess.Reservation reservation); }
    Prepared<ModelOutput> prepare(Generation input);
    Prepared<MapFirstSelectionRecovery.Reply> prepare(Selection input);
    Prepared<List<Sentence>> prepare(Description input);
    record Document(String sourceId, String title, String text) {
        public Document {
            MapFirstTypes.token(sourceId, "sourceId", 96); Objects.requireNonNull(title); Objects.requireNonNull(text);
            if (MapFirstTypes.bytes(title) + MapFirstTypes.bytes(text) > MapFirstTypes.INPUT_BYTE_CAP
                || title.matches("(?is).*https?://.*") || text.matches("(?is).*https?://.*")) throw new IllegalArgumentException("invalid model document");
        }
        @Override public String toString() { return "NeutralModelDocument[<redacted>]"; }
    }
    record Generation(Operation operation, TargetProfile target, Set<Field> missing, Set<Field> requestedFields,
            List<Document> documents, boolean keywordsAllowed, String group) {
        public Generation {
            if (operation != Operation.MODEL_MAP && operation != Operation.MODEL_WEB) throw new IllegalArgumentException("invalid generation operation");
            missing = Set.copyOf(missing); requestedFields = Set.copyOf(requestedFields); documents = List.copyOf(documents);
            if (documents.isEmpty() || documents.size() > 5 || !Set.of("PRIMARY", "FEATURES_REVIEWS", "MENU_PRICES", "PARKING_HOURS").contains(group)
                || operation == Operation.MODEL_WEB && target == null || requestedFields.contains(Field.FEATURE_REVIEW) != keywordsAllowed
                || operation == Operation.MODEL_MAP && !requestedFields.equals(Set.of(Field.FEATURE_REVIEW))) throw new IllegalArgumentException("invalid generation input");
        }
        @Override public String toString() { return "NeutralGeneration[" + operation + ",<redacted>]"; }
    }
    record Selection(TargetProfile target, List<Document> documents, List<MapFirstSourceSelection.SearchSource> validationSources) {
        public Selection {
            Objects.requireNonNull(target); documents=List.copyOf(documents); validationSources=List.copyOf(validationSources);
            if(documents.isEmpty()||documents.size()>10||!documents.stream().map(Document::sourceId).toList().equals(
                    validationSources.stream().map(s->s.document().sourceId()).toList()))throw new IllegalArgumentException("selection input mismatch");
        }
        // Local validation only. Provider serialization uses the authorized documents, never these URLs.
        public void validate(MapFirstSelectionRecovery.Reply reply){MapFirstSelectionRecovery.validate(target,validationSources,reply);}
        @Override public String toString() { return "NeutralSelection[<redacted>]"; }
    }
    record Description(Map<UUID, MapFirstDescription.Material> materials) {
        public Description { materials = Collections.unmodifiableMap(new LinkedHashMap<>(materials)); if (materials.isEmpty() || materials.size() > 48) throw new IllegalArgumentException("description material cap"); }
        @Override public String toString() { return "NeutralDescriptionInput[<redacted>]"; }
    }
    record Sentence(String text, List<UUID> itemRefs) {
        public Sentence { itemRefs = List.copyOf(itemRefs); }
        @Override public String toString() { return "NeutralDescriptionSentence[<redacted>]"; }
    }
    /** The only retryable model result: the same material may be split into the three existing groups. */
    final class OutputLimit extends RuntimeException {
        public OutputLimit() { super("MODEL_OUTPUT_LIMIT", null, false, false); }
    }
}
