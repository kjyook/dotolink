package com.pinpop.placeresolution.domain.region;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Exact building evidence for an address module; floor/unit omissions never become matches. */
public record NaverBuildingAddress(String building, String floor, String unit, boolean road) {
    private static final Pattern LOCATOR = Pattern.compile("^(.+(?:대로|로|길|동|읍|면|리|가)) ([0-9]+(?:-[0-9]+)?)(?: (.*))?$");
    private static final Pattern FLOOR = Pattern.compile("(?:^| )((?:지하)?[0-9]+층)(?= |$)");
    private static final Pattern UNIT = Pattern.compile("(?:^| )([0-9]+호)(?= |$)");
    private static final Pattern EXPLICIT_UNIT = Pattern.compile(
            "(?<![0-9])(?:(지하\\h*|[Bb])?([0-9]+)\\h*층(?![가-힣])|([0-9]+)\\h*호(?![가-힣]))");
    // Recognize an attached annotation without separating a building subnumber.
    private static final Pattern ATTACHED_ANNOTATION = Pattern.compile(
            "(?<=[0-9])(?=[(,]|(?![\\p{Pd}.][0-9])[\\p{P}\\p{S}]+\\h*(?:\\p{L}|[0-9]+\\h*[층호]))");

    public static boolean hasExplicitUnit(String text) {
        return EXPLICIT_UNIT.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).find();
    }

    public static boolean addressAndUnitsOnly(String raw) {
        var locator = locate(raw, true);
        return locator != null && nonUnitAnnotations(locator.group(3)).isEmpty();
    }

    public static List<String> addressAnnotations(String raw) {
        var locator = locate(raw, true);
        return locator == null ? List.of() : nonUnitAnnotations(locator.group(3));
    }

    private static List<String> nonUnitAnnotations(String tail) {
        if (tail == null) return List.of();
        // NFKC converts the Korean interpunct ㆍ into the Hangul vowel araea.
        String text = normalizeAnnotationText(tail);
        return Arrays.stream(EXPLICIT_UNIT.matcher(text).replaceAll(",").split("[\\p{P}\\p{S}]+"))
                .map(String::strip).filter(part -> !part.isEmpty()).toList();
    }

    private static String normalizeAnnotationText(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).replace('\u119e', '·');
    }

    /** Require agreement across the OCR, road and lot address even when units are punctuated or joined. */
    public static boolean compatibleExplicitUnits(String... addresses) {
        String floor = null, unit = null;
        for (String address : addresses) {
            if (address == null) continue;
            var found = EXPLICIT_UNIT.matcher(Normalizer.normalize(address, Normalizer.Form.NFKC));
            while (found.find()) {
                if (found.group(2) != null) {
                    String value = (found.group(1) == null ? "" : "-") + found.group(2);
                    if (floor != null && !floor.equals(value)) return false;
                    floor = value;
                } else {
                    String value = found.group(3);
                    if (unit != null && !unit.equals(value)) return false;
                    unit = value;
                }
            }
        }
        return true;
    }

    public static Optional<NaverBuildingAddress> parse(String raw) {
        return fromLocator(locate(raw, false));
    }

    public static Optional<NaverBuildingAddress> parseAnnotated(String raw) {
        return fromLocator(locate(raw, true));
    }

    private static Optional<NaverBuildingAddress> fromLocator(Matcher match) {
        if (match == null) return Optional.empty();
        String tail = match.group(3) == null ? "" : match.group(3);
        var floor = FLOOR.matcher(tail); var unit = UNIT.matcher(tail);
        String floorValue = floor.find() ? floor.group(1) : null;
        String unitValue = unit.find() ? unit.group(1) : null;
        if (floor.find() || unit.find()) return Optional.empty();
        String street = match.group(1);
        return Optional.of(new NaverBuildingAddress(street + " " + match.group(2), floorValue, unitValue,
                street.matches(".*(?:대로|로|길)$")));
    }

    private static Matcher locate(String raw, boolean allowAttachedAnnotation) {
        if (raw == null || raw.length() > 1024) return null;
        String normalized = allowAttachedAnnotation ? normalizeAnnotationText(raw)
                : Normalizer.normalize(raw, Normalizer.Form.NFC);
        String text = normalized.replaceAll("[\\s\\p{Z}]+", " ").strip()
                .replaceAll("\\s*-\\s*", "-").replaceAll("(대로|로) ([0-9]+(?:번)?길)", "$1$2");
        if (allowAttachedAnnotation) text = ATTACHED_ANNOTATION.matcher(text).replaceAll(" ");
        String[] prefix = text.split(" ", 2);
        var first = RegionConstraintV1.canonicalizeFirstLevel(prefix[0]);
        if (first.isEmpty() || prefix.length != 2) return null;
        var match = LOCATOR.matcher(first.orElseThrow() + " " + prefix[1]);
        return match.matches() ? match : null;
    }
    public static boolean addressOnly(String raw) {
        if(raw==null)return false;
        String normalized=Normalizer.normalize(raw,Normalizer.Form.NFC).replaceAll("[\\s\\p{Z}]+"," ").strip();
        return parse(normalized).isPresent()&&normalized.matches(".+(?:대로|로|길|동|읍|면|리|가) [0-9]+(?:-[0-9]+)?(?: (?:(?:지하)?[0-9]+층|[0-9]+호))*");
    }
    public boolean sameBuilding(NaverBuildingAddress other) { return other != null && building.equals(other.building); }
    public boolean contradictsUnit(NaverBuildingAddress other) {
        return other != null && (floor != null && other.floor != null && !floor.equals(other.floor)
                || unit != null && other.unit != null && !unit.equals(other.unit));
    }
    @Override public String toString() { return "NaverBuildingAddress[redacted]"; }
}
