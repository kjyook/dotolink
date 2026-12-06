package com.pinpop.placeenrichment.domain.mapfirst;

import java.net.URI;
import java.time.Instant;
import java.util.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.FieldStatus;

/** Verified practical evidence and delivery-local photos; never a retained provider document. */
public final class NaverPlaceObservation implements AutoCloseable {
    public static final String PARSER = "naver-public-html.v1";
    public enum Layout { NONE, LIST_ONLY, DETAIL_ONLY, LIST_AND_DETAIL }
    public enum ParseStatus { VALID, PARTIAL, UNKNOWN, BLOCKED }
    public enum Failure { NONE, NOT_FOUND, IDENTITY_UNVERIFIED, ACCESS_BLOCKED, UNAVAILABLE, INVALID_RESPONSE }
    public enum MenuApplicability { FOOD, NON_FOOD, UNKNOWN }
    public static final Set<Field> FIELDS = Set.of(Field.MENU, Field.PRICE, Field.PARKING, Field.BUSINESS_HOURS);

    public record Evidence(FieldStatus status, List<String> values) {
        public Evidence {
            Objects.requireNonNull(status); values = List.copyOf(values);
            require(status != FieldStatus.NOT_APPLICABLE);
            require((status == FieldStatus.UNKNOWN) == values.isEmpty());
            require(values.size() <= 48);
            values.forEach(value -> text(value, 4096));
        }
        public static Evidence unknown() { return new Evidence(FieldStatus.UNKNOWN, List.of()); }
        @Override public String toString() { return "Evidence[" + status + ",<redacted>]"; }
    }
    public record Variant(URI url, boolean original, Integer width, Integer height, boolean dimensionsBoundToUrl) {
        public Variant(URI url, boolean original, Integer width, Integer height) {
            this(url, original, width, height, width != null && height != null);
        }

        public Variant {
            Objects.requireNonNull(url);
            require("https".equalsIgnoreCase(url.getScheme()) && url.getHost() != null && url.getRawUserInfo() == null);
            require(url.toString().length() <= 16384);
            require(width == null && height == null || width != null && height != null && width > 0 && height > 0);
            require(!dimensionsBoundToUrl || width != null && height != null);
        }
        @Override public String toString() { return "Variant[<redacted>]"; }
    }
    public record Photo(List<Variant> variants, String description, int order) {
        public Photo {
            variants = List.copyOf(variants); require(!variants.isEmpty() && variants.size() <= 20000 && order >= 0);
            if (description != null) text(description, 4096);
        }
        @Override public String toString() { return "Photo[<redacted>]"; }
    }
    /** Actual observed aliases and explicit media rejection; independent of photo eligibility. */
    public record ObservedVariantGroup(List<Variant> variants, boolean rejected, Set<ImageExclusionReason> rejectionReasons) {
        public ObservedVariantGroup(List<Variant> variants, boolean rejected) {
            this(variants, rejected, rejected ? Set.of(ImageExclusionReason.MOVING_MEDIA) : Set.of());
        }
        public ObservedVariantGroup {
            variants = List.copyOf(variants);
            rejectionReasons = Set.copyOf(rejectionReasons);
            require(rejected == !rejectionReasons.isEmpty());
            require(!variants.isEmpty() && variants.size() <= 20000);
        }
        @Override public String toString() { return "ObservedVariantGroup[<redacted>]"; }
    }
    private final Layout layout;
    private final ParseStatus parseStatus;
    private final Failure failure;
    private final List<Field> unverifiedFields;
    private final Map<Field,Evidence> fields;
    private final MenuApplicability menuApplicability;
    private final List<String> keywords;
    private final Instant observedAt;
    private final String pageDigest;
    private final String photoOrigin;
    private List<Photo> photos;
    private List<ObservedVariantGroup> observedVariantGroups;

    public NaverPlaceObservation(Layout layout, ParseStatus parseStatus, Failure failure,
            List<Field> unverifiedFields, Map<Field,Evidence> fields, MenuApplicability menuApplicability,
            List<String> keywords, List<Photo> photos, Instant observedAt, String pageDigest) {
        this(layout, parseStatus, failure, unverifiedFields, fields, menuApplicability, keywords, photos,
            List.of(), observedAt, pageDigest);
    }
    public NaverPlaceObservation(Layout layout, ParseStatus parseStatus, Failure failure,
            List<Field> unverifiedFields, Map<Field,Evidence> fields, MenuApplicability menuApplicability,
            List<String> keywords, List<Photo> photos, List<ObservedVariantGroup> observedVariantGroups,
            Instant observedAt, String pageDigest) {
        this(layout,parseStatus,failure,unverifiedFields,fields,menuApplicability,keywords,photos,observedVariantGroups,
            observedAt,pageDigest,"https://search.naver.com");
    }
    public NaverPlaceObservation(Layout layout, ParseStatus parseStatus, Failure failure,
            List<Field> unverifiedFields, Map<Field,Evidence> fields, MenuApplicability menuApplicability,
            List<String> keywords, List<Photo> photos, List<ObservedVariantGroup> observedVariantGroups,
            Instant observedAt, String pageDigest, String photoOrigin) {
        this.layout = Objects.requireNonNull(layout); this.parseStatus = Objects.requireNonNull(parseStatus);
        this.failure = Objects.requireNonNull(failure); this.menuApplicability = Objects.requireNonNull(menuApplicability);
        this.unverifiedFields = List.copyOf(unverifiedFields); this.fields = Map.copyOf(fields);
        this.keywords = List.copyOf(keywords); this.photos = List.copyOf(photos);
        this.observedVariantGroups = List.copyOf(observedVariantGroups);
        this.observedAt = Objects.requireNonNull(observedAt); this.pageDigest = pageDigest;
        require(Set.of("https://search.naver.com","https://m.place.naver.com").contains(photoOrigin));this.photoOrigin=photoOrigin;
        require(observedAt.getNano() == 0 && !observedAt.isBefore(Instant.EPOCH));
        require(this.fields.keySet().equals(FIELDS));
        require(FIELDS.containsAll(this.unverifiedFields) && this.unverifiedFields.equals(this.unverifiedFields.stream()
            .distinct().sorted(Comparator.comparing(Enum::name)).toList()));
        require(this.keywords.size() <= 16 && this.photos.size() <= 20000 && this.observedVariantGroups.size() <= 20000);
        this.keywords.forEach(value -> text(value, 64));
        boolean usable = parseStatus == ParseStatus.VALID || parseStatus == ParseStatus.PARTIAL;
        require(usable == (failure == Failure.NONE));
        require(usable == (layout != Layout.NONE));
        require((parseStatus == ParseStatus.BLOCKED) == (failure == Failure.ACCESS_BLOCKED));
        if (usable) {
            require(pageDigest != null && pageDigest.matches("[0-9a-f]{64}"));
            require((parseStatus == ParseStatus.PARTIAL) == !this.unverifiedFields.isEmpty());
            for (Field field : this.unverifiedFields) require(this.fields.get(field).status() != FieldStatus.PRESENT);
            require(this.fields.get(Field.MENU).values().size() <= 3);
        } else {
            require(pageDigest == null && this.unverifiedFields.isEmpty() && this.keywords.isEmpty() && this.photos.isEmpty() && this.observedVariantGroups.isEmpty());
            require(this.fields.values().stream().allMatch(Evidence.unknown()::equals));
            require(menuApplicability == MenuApplicability.UNKNOWN);
        }
    }
    public static NaverPlaceObservation empty(Failure reason, Instant observedAt) {
        require(reason != Failure.NONE);
        var fields = new EnumMap<Field,Evidence>(Field.class); FIELDS.forEach(field -> fields.put(field, Evidence.unknown()));
        return new NaverPlaceObservation(Layout.NONE, reason == Failure.ACCESS_BLOCKED ? ParseStatus.BLOCKED : ParseStatus.UNKNOWN,
            reason, List.of(), fields, MenuApplicability.UNKNOWN, List.of(), List.of(), observedAt, null);
    }
    public boolean usable() { return failure == Failure.NONE; }
    public Layout layout() { return layout; }
    public ParseStatus parseStatus() { return parseStatus; }
    public Failure failure() { return failure; }
    public List<Field> unverifiedFields() { return unverifiedFields; }
    public Map<Field,Evidence> fields() { return fields; }
    public MenuApplicability menuApplicability() { return menuApplicability; }
    public List<String> keywords() { return keywords; }
    public List<Photo> photos() { return photos; }
    public List<ObservedVariantGroup> observedVariantGroups() { return observedVariantGroups; }
    public Instant observedAt() { return observedAt; }
    public String pageDigest() { return pageDigest; }
    public String photoOrigin() { return photoOrigin; }
    @Override public void close() { photos = List.of(); observedVariantGroups = List.of(); }
    @Override public String toString() { return "NaverPlaceObservation[" + layout + "," + parseStatus + ",<redacted>]"; }
    private static void text(String value, int limit) {
        require(value != null && !value.isBlank() && value.indexOf('\0') < 0 && MapFirstTypes.bytes(value) <= limit);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) require(++i < value.length() && Character.isLowSurrogate(value.charAt(i)));
            else require(!Character.isLowSurrogate(c));
        }
    }
    private static void require(boolean valid) { if (!valid) throw new IllegalArgumentException("invalid direct-place observation"); }
}
