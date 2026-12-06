package com.pinpop.placeenrichment.domain.mapfirst;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Target;

/** The automatic enrichment match is stricter than interactive place discovery. */
public final class NaverDirectIdentity {
    // Explicit administrative aliases identify the same region, never a region
    // borrowed from the request or a separate record.
    private static final Map<String,String> ADMINISTRATIVE_PREFIXES = Map.ofEntries(
        Map.entry("서울특별시", "서울"), Map.entry("부산광역시", "부산"), Map.entry("대구광역시", "대구"),
        Map.entry("인천광역시", "인천"), Map.entry("광주광역시", "광주"), Map.entry("대전광역시", "대전"),
        Map.entry("울산광역시", "울산"), Map.entry("세종특별자치시", "세종"), Map.entry("세종시", "세종"),
        Map.entry("경기도", "경기"), Map.entry("강원도", "강원"), Map.entry("강원특별자치도", "강원"),
        Map.entry("충청북도", "충북"), Map.entry("충청남도", "충남"), Map.entry("전라북도", "전북"),
        Map.entry("전북특별자치도", "전북"), Map.entry("전라남도", "전남"), Map.entry("경상북도", "경북"),
        Map.entry("경상남도", "경남"), Map.entry("제주도", "제주"), Map.entry("제주특별자치도", "제주"));
    private static final Pattern DETAIL = Pattern.compile("(?:^| )(?:(?:지하|b)?[0-9]+층|[0-9]+호)(?: |$)");
    private static final Pattern BRANCH = Pattern.compile("[가-힣a-z0-9][가-힣a-z0-9 -]{0,60}(?:지점|점)");
    private NaverDirectIdentity() { }

    public static String normalize(String value) {
        if (value == null) return "";
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC)
            .replaceAll("[\\u200B\\u200C\\u200D\\uFEFF]", "");
        return normalized.replaceAll("[\\p{Z}\\s]+", " ").strip().toLowerCase(Locale.ROOT);
    }
    public static String address(String value) {
        return String.join(" ", Arrays.stream(normalize(value).split(" "))
            .map(token -> ADMINISTRATIVE_PREFIXES.getOrDefault(token, token)).toList());
    }
    public static boolean nameMatches(TargetProfile target, String observedName) {
        String requested = normalize(target.target().name()), observed = observedName(observedName);
        if (requested.isEmpty() || observed.isEmpty()) return false;
        if (requested.equals(observed)) return true;
        // A branch supplied by the caller is never removed or matched fuzzily.
        if (target.branchName() != null || requested.matches(".* (?:[^ ]*지점|[^ ]*점)$")) return false;
        if (!observed.startsWith(requested + " ")) return false;
        return BRANCH.matcher(observed.substring(requested.length() + 1)).matches();
    }
    /** Negative summary classification only; never an alias or positive place binding. */
    public static boolean knownOtherName(TargetProfile target, String name) {
        String observed = observedName(name);
        return !observed.isEmpty() && !nameMatches(target, name)
            && !MapFirstSourceSelection.containsBaseName(observed, normalize(target.baseName()));
    }
    /** Only balanced, attribute-free search emphasis is removable name markup. */
    private static String observedName(String value) {
        if (value == null) return "";
        var tags = Pattern.compile("<(/?)(mark|b)>", Pattern.CASE_INSENSITIVE).matcher(value);
        var open = new ArrayDeque<String>();
        var plain = new StringBuilder(); int cursor = 0;
        while (tags.find()) {
            plain.append(value, cursor, tags.start());
            String tag = tags.group(2).toLowerCase(Locale.ROOT);
            if (tags.group(1).isEmpty()) open.push(tag);
            else if (open.isEmpty() || !open.pop().equals(tag)) return "";
            cursor = tags.end();
        }
        plain.append(value, cursor, value.length());
        if (!open.isEmpty() || plain.indexOf("<") >= 0 || plain.indexOf(">") >= 0) return "";
        return normalize(plain.toString());
    }

    /** An abbreviated address gains a prefix only from this record's own commonAddress. */
    public static String withObservedRegion(String observedAddress, String observedRegion) {
        String value = address(observedAddress), region = address(observedRegion);
        if (value.isEmpty()) return null;
        if (region.isEmpty()) return observedAddress;
        String[] parts = region.split(" ");
        boolean explicitRegion = parts.length >= 1 && parts.length <= 3
            && ADMINISTRATIVE_PREFIXES.containsValue(parts[0])
            && Arrays.stream(parts).allMatch(NaverDirectIdentity::administrativePart)
            && (parts.length == 1 || parts[parts.length - 1].matches("[가-힣]+(?:시|군|구)"));
        if (!explicitRegion) return observedAddress;
        String[] observed = value.split(" ");
        int prefix = 0;
        while (prefix < observed.length && administrativePart(observed[prefix])) prefix++;
        if (prefix == 0) return region + " " + value;
        if (value.startsWith(region + " ")) return observedAddress;
        // An observed district/city prefix can overlap only a suffix of this
        // record's complete region. Never replace a conflicting explicit prefix.
        if (prefix >= parts.length) return null;
        String partial = String.join(" ", Arrays.copyOf(observed, prefix));
        String suffix = String.join(" ", Arrays.copyOfRange(parts, parts.length - prefix, parts.length));
        return partial.equals(suffix)
            ? String.join(" ", Arrays.copyOf(parts, parts.length - prefix)) + " " + value : null;
    }
    private static boolean administrativePart(String value) {
        return ADMINISTRATIVE_PREFIXES.containsValue(value) || ADMINISTRATIVE_PREFIXES.containsKey(value)
            || value.matches("[가-힣]+(?:특별시|광역시|특별자치시|도|시|군|구)");
    }
    public static boolean addressMatches(String requested, String observed) {
        String left = address(requested), right = address(observed);
        if (left.isEmpty() || right.isEmpty()) return false;
        if (left.equals(right)) return true;
        // An explicitly supplied floor/unit must be present and equal. An unspecified
        // floor may be learned from the one uniquely matched record, never guessed.
        if (DETAIL.matcher(left).find()) return false;
        var detail = DETAIL.matcher(right);
        return detail.find() && left.equals(right.substring(0, detail.start()).strip());
    }
    public static boolean matches(TargetProfile target, String name, String roadAddress, String lotAddress) {
        if (!nameMatches(target, name)) return false;
        Target input = target.target();
        // Crossing road/lot representations is only justified by both addresses on
        // this same record; a separately discovered address cannot supply this proof.
        return addressMatches(input.roadAddress(), roadAddress)
            || addressMatches(input.lotAddress(), lotAddress);
    }
    public static boolean containsAddress(String expected, String observedText) {
        String address = address(expected); if (address.isBlank()) return false;
        return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(address) + "(?![\\p{L}\\p{N}-])")
            .matcher(address(observedText)).find();
    }
    public static String queryAddressField(Target target) {
        return target.roadAddress() != null ? "roadAddress" : "lotAddress";
    }
    public static String queryAddress(Target target) {
        return target.roadAddress() != null ? target.roadAddress() : target.lotAddress();
    }
    public static String query(Target target) {
        List<String> administrative = new ArrayList<>();
        for (String part : normalize(queryAddress(target)).split(" ")) {
            if (administrative.size() == 3) break;
            boolean cityAlias = Set.of("서울", "부산", "대전").contains(part);
            if (cityAlias || part.matches("[^0-9]+(?:특별시|광역시|특별자치시|시|군|구)")) administrative.add(part);
            else if (!part.endsWith("도") && !administrative.isEmpty()) break;
        }
        return target.name().strip() + (administrative.isEmpty() ? "" : " " + String.join(" ", administrative));
    }
    public static URI searchUri(Target target) {
        return URI.create("https://search.naver.com/search.naver?query="
            + URLEncoder.encode(query(target), StandardCharsets.UTF_8));
    }
}
