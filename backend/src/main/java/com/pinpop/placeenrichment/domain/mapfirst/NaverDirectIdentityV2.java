package com.pinpop.placeenrichment.domain.mapfirst;

import java.util.*;
import java.util.regex.Pattern;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;

/** Presentation compatibility using only one primary record; no geocoding or fuzzy identity. */
public final class NaverDirectIdentityV2 {
    private static final Set<String> REGIONS = Set.of("서울", "부산", "대구", "인천", "광주", "대전", "울산", "세종",
        "경기", "강원", "충북", "충남", "전북", "전남", "경북", "경남", "제주");
    private static final Pattern CORE = Pattern.compile("^(.+?(?:대로|로|길|동|가|읍|면|리))\\s*(\\d+(?:-\\d+)?)(?:\\s+(.*))?$");
    private static final Pattern DETAIL = Pattern.compile("(?<![가-힣a-z0-9])((?:지하|b)?\\d+(?:\\s*,\\s*\\d+)*)(층|호)(?![가-힣a-z0-9])");
    private static final Pattern EXPLICIT_DETAIL = Pattern.compile("(?:지하|b)?\\d+(?:\\s*,\\s*\\d+)*(?:층|호)(?![가-힣a-z])");
    private NaverDirectIdentityV2() { }
    public static boolean matches(TargetProfile target, String name, String road, String lot, String common) {
        if (!nameMatches(target, name)) return false;
        String scopedRoad = withObservedRegion(road, common), scopedLot = withObservedRegion(lot, common);
        if (road != null && !road.isBlank() && scopedRoad == null || lot != null && !lot.isBlank() && scopedLot == null) return false;
        if (!compatibleRegions(target.target().roadAddress(), target.target().lotAddress(), scopedRoad, scopedLot, common)) return false;
        Set<String> names = new HashSet<>(List.of(NaverDirectIdentity.normalize(target.target().name()), plainName(name),
            NaverDirectIdentity.normalize(target.baseName())));
        boolean roadMatch = addressMatches(target.target().roadAddress(), scopedRoad, names);
        boolean lotMatch = addressMatches(target.target().lotAddress(), scopedLot, names);
        // A second address representation cannot hide a floor/unit explicitly supplied on the first.
        if (EXPLICIT_DETAIL.matcher(NaverDirectIdentity.address(target.target().roadAddress())).find() && !roadMatch
            || EXPLICIT_DETAIL.matcher(NaverDirectIdentity.address(target.target().lotAddress())).find() && !lotMatch) return false;
        return roadMatch || lotMatch;
    }
    public static boolean nameMatches(TargetProfile target, String name) {
        if (NaverDirectIdentity.nameMatches(target, name)) return true;
        String requested = NaverDirectIdentity.normalize(target.target().name()), observed = plainName(name);
        int split = requested.lastIndexOf(' ');
        if (split <= 0) return false;
        String branch = requested.substring(split + 1);
        if (!branch.matches("[가-힣a-z0-9]{2,30}점") || branch.equals("본점") || branch.endsWith("지점") || branch.endsWith("호점")) return false;
        if (target.branchName() != null && !NaverDirectIdentity.normalize(target.branchName()).equals(branch)) return false;
        return observed.equals(requested.substring(0, requested.length() - 1));
    }
    public static String withObservedRegion(String value, String common) {
        if (value == null || value.isBlank()) return null;
        String normalized = NaverDirectIdentity.address(common);
        String[] parts = normalized.split(" ");
        if (parts.length == 0 || parts.length > 6 || !REGIONS.contains(parts[0])) return value;
        int end = 1;
        while (end < parts.length && end < 3 && parts[end].matches("[가-힣]+(?:시|군|구)")) end++;
        for (int i = end; i < parts.length; i++)
            if (!parts[i].matches("[가-힣0-9]+(?:동|읍|면|리|가)")) return value;
        return NaverDirectIdentity.withObservedRegion(value, String.join(" ", Arrays.copyOf(parts, end)));
    }
    /** Negative consistency only: partial prefixes and raw common never supply missing address evidence. */
    private static boolean compatibleRegions(String... values) {
        var regions = new HashMap<String, String>();
        for (String value : values) {
            String[] parts = NaverDirectIdentity.address(value).split(" ");
            int cursor = 0;
            if (REGIONS.contains(parts[0])) {
                if (conflicts(regions, "province", parts[0])) return false;
                cursor++;
            }
            for (; cursor < parts.length && cursor < 3; cursor++) {
                String part = parts[cursor];
                if (!part.matches("[가-힣]+(?:시|군|구)")) break;
                String level = part.endsWith("구") ? "district" : "cityOrCounty";
                if (conflicts(regions, level, part)) return false;
            }
        }
        return true;
    }
    private static boolean conflicts(Map<String, String> regions, String level, String value) {
        String previous = regions.putIfAbsent(level, value);
        return previous != null && !previous.equals(value);
    }
    private record Address(String core, Tail tail) { }
    private record Tail(List<String> floors, List<String> units, List<String> labels) { }
    private static boolean addressMatches(String requested, String observed, Set<String> names) {
        String left = NaverDirectIdentity.address(requested), right = NaverDirectIdentity.address(observed);
        if (left.isBlank() || right.isBlank()) return false;
        if (left.equals(right)) return true;
        Address a = parse(left, names), b = parse(right, names);
        if (a == null || b == null || !a.core.equals(b.core)) return false;
        return (a.tail.floors.isEmpty() || a.tail.floors.equals(b.tail.floors))
            && (a.tail.units.isEmpty() || a.tail.units.equals(b.tail.units))
            && (a.tail.labels.isEmpty() || a.tail.labels.equals(b.tail.labels));
    }
    private static Address parse(String value, Set<String> names) {
        var matcher = CORE.matcher(value);
        if (!matcher.matches()) return null;
        String head = matcher.group(1).strip();
        if (!REGIONS.contains(head.split(" ")[0])) return null;
        Tail tail = tail(Objects.toString(matcher.group(3), ""), names);
        return tail == null ? null : new Address(head + " " + matcher.group(2), tail);
    }
    private static Tail tail(String value, Set<String> names) {
        String remaining = value.strip();
        for (String name : names.stream().filter(v -> !v.isBlank()).sorted(Comparator.comparingInt(String::length).reversed()).toList())
            if (remaining.equals(name) || remaining.endsWith(" " + name)) { remaining = remaining.substring(0, remaining.length() - name.length()).strip(); break; }
        var floors = new ArrayList<String>(); var units = new ArrayList<String>();
        var detail = DETAIL.matcher(remaining); StringBuffer labels = new StringBuffer();
        while (detail.find()) {
            String token = detail.group(1).replaceAll("\\s+", "").replace("지하", "b");
            (detail.group(2).equals("층") ? floors : units).add(token);
            detail.appendReplacement(labels, " ");
        }
        detail.appendTail(labels);
        List<String> rest = Arrays.stream(labels.toString().strip().split("\\s+")).filter(v -> !v.isBlank()).toList();
        if (rest.stream().anyMatch(v -> !v.matches("[가-힣a-z0-9]{1,80}(?:빌딩|건물|센터|타워|아파트|상가|시장|백화점|마트|호텔|빌라|오피스텔)"))) return null;
        return new Tail(List.copyOf(floors), List.copyOf(units), rest);
    }
    private static String plainName(String name) {
        if (name == null) return "";
        var tags = Pattern.compile("<(/?)(mark|b)>", Pattern.CASE_INSENSITIVE).matcher(name);
        var opened = new ArrayDeque<String>(); var plain = new StringBuilder(); int cursor = 0;
        while (tags.find()) {
            plain.append(name, cursor, tags.start()); String tag = tags.group(2).toLowerCase(Locale.ROOT);
            if (tags.group(1).isEmpty()) opened.push(tag);
            else if (opened.isEmpty() || !opened.pop().equals(tag)) return "";
            cursor = tags.end();
        }
        plain.append(name, cursor, name.length());
        return !opened.isEmpty() || plain.indexOf("<") >= 0 || plain.indexOf(">") >= 0 ? "" : NaverDirectIdentity.normalize(plain.toString());
    }
}
