package com.pinpop.placeenrichment.domain.mapfirst;

import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.FieldStatus;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;

/** Meaning from one strict model reply; evidence and authority are still checked by the server. */
public record NaverJointModelOutput(boolean identityVerified, NaverPlaceObservation.MenuApplicability applicability,
        List<Ref> applicabilityEvidence, List<Fact> facts, List<SourceDecision> sources, List<IntroductionObservation> introductionObservations) {
    public NaverJointModelOutput(boolean identityVerified, NaverPlaceObservation.MenuApplicability applicability,
            List<Ref> applicabilityEvidence, List<Fact> facts, List<SourceDecision> sources) {
        this(identityVerified, applicability, applicabilityEvidence, facts, sources, List.of());
    }
    public enum ObservationKind { VENUE_FACT, REVIEW_OBSERVATION }
    public enum ObservationTopic { AMENITY, SEATING, ATMOSPHERE, USAGE, VISIT_EXPERIENCE, DISTINCTIVE_FEATURE }
    public record IntroductionObservation(String id, ObservationKind kind, ObservationTopic topic, String value, List<Ref> evidence) {
        public IntroductionObservation {
            token(id, "observation id", 96); Objects.requireNonNull(kind); Objects.requireNonNull(topic);
            bounded(value, "observation value", 512, false); evidence=List.copyOf(evidence);
            require(!evidence.isEmpty() && evidence.size()<=3, "observation evidence cap");
            evidence.forEach(ref -> bounded(ref.quote(), "observation quote", 1024, false));
        }
        @Override public String toString() { return "IntroductionObservation["+kind+","+topic+",<redacted>]"; }
    }
    public enum Relation { TARGET, SAME_BRAND_OTHER_BRANCH, UNRELATED, UNKNOWN }
    public record MenuContext(String ref, String name) {
        public MenuContext { token(ref, "menu ref", 96); bounded(name, "menu name", 4096, false); }
        @Override public String toString() { return "MenuContext[" + ref + ",<redacted>]"; }
    }
    public record Ref(String sourceId, String ref, String quote) {
        public Ref { token(sourceId, "sourceId", 96); token(ref, "evidence ref", 96); bounded(quote, "quote", 4096, false); }
        @Override public String toString() { return "JointRef[" + sourceId + "," + ref + ",<redacted>]"; }
    }
    public record Fact(String factId, Field field, FieldStatus status, String value, String menuRef, List<Ref> evidence) {
        public Fact {
            token(factId, "factId", 96); Objects.requireNonNull(field);
            require(status == FieldStatus.PRESENT || status == FieldStatus.PARTIAL, "only useful facts are emitted");
            bounded(value, "value", field == Field.FEATURE_REVIEW ? 64 : 4096, false);
            if (menuRef != null) token(menuRef, "menuRef", 96);
            require(field == Field.PRICE || menuRef == null, "only prices reference menus");
            evidence = List.copyOf(evidence); require(!evidence.isEmpty() && evidence.size() <= 3, "evidence cap");
        }
        @Override public String toString() { return "JointFact[" + field + ",<redacted>]"; }
    }
    public record SourceDecision(String sourceId, Relation relation, String venueAddress, String addressQuote) {
        public SourceDecision {
            token(sourceId, "sourceId", 96); Objects.requireNonNull(relation);
            require((venueAddress == null) == (addressQuote == null), "address proof pair");
            if (venueAddress != null) { bounded(venueAddress, "venue address", 1024, false); bounded(addressQuote, "address quote", 4096, false); }
        }
        @Override public String toString() { return "JointSourceDecision[" + sourceId + "," + relation + ",<redacted>]"; }
    }
    public NaverJointModelOutput {
        Objects.requireNonNull(applicability); applicabilityEvidence = List.copyOf(applicabilityEvidence);
        facts = List.copyOf(facts); sources = List.copyOf(sources); introductionObservations=List.copyOf(introductionObservations);
        require(introductionObservations.size()<=12 && introductionObservations.stream().map(IntroductionObservation::id).distinct().count()==introductionObservations.size(), "observation cap");
        require(facts.size() <= 48 && applicabilityEvidence.size() <= 3 && sources.size() <= 3, "joint reply cap");
        require(facts.stream().map(Fact::factId).distinct().count() == facts.size(), "duplicate fact id");
        require(facts.stream().filter(f -> f.field == Field.MENU).count() <= 3
            && facts.stream().filter(f -> f.field == Field.FEATURE_REVIEW).count() <= 16, "item cap");
        require(sources.stream().map(SourceDecision::sourceId).distinct().count() == sources.size(), "duplicate source decision");
    }
    @Override public String toString() { return "JointModelOutput[<redacted>]"; }
}
