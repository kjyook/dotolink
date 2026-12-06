package com.pinpop.placeenrichment.domain.mapfirst;

import java.util.*;
import java.util.regex.Pattern;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.persistence.MapFirstSnapshot;

/** Local checks only: a web completion must not silently contradict retained structured facts. */
final class NeutralSupplementConsistency {
    private static final Pattern AMOUNT = Pattern.compile("[0-9][0-9,.~–-]*\\s*원");
    private static final Pattern DAY = Pattern.compile("매일|연중무휴|(?<![가-힣])([월화수목금토일])(?:요일)?(?![가-힣])");
    private static final Pattern PERIOD = Pattern.compile("(?:[01]?[0-9]|2[0-3]):[0-5][0-9]\\s*~\\s*(?:익일\\s*)?(?:[0-2]?[0-9]):[0-5][0-9]|24시간|휴무|휴관");
    private NeutralSupplementConsistency() { }

    record Result(boolean incomplete, MapFirstSnapshot.Conflict conflict) { }
    static Result assess(Field field, List<MapFirstSnapshot.Fact> retained, List<MapFirstSnapshot.Fact> additions) {
        if (field == Field.MENU) return new Result(false, null); // Distinct menu items are not competing values.
        boolean incomplete = false;
        for (var old : retained) {
            if (old.field() != field) continue;
            var related = additions.stream().filter(next -> field != Field.PRICE || priceLabel(old.value()).equals(priceLabel(next.value()))).toList();
            if (field == Field.BUSINESS_HOURS) {
                var oldSchedule = schedule(old.value());
                if (oldSchedule == null) {
                    if (related.stream().noneMatch(next -> normalize(next.value()).equals(normalize(old.value())))) incomplete = true;
                    continue;
                }
                related = related.stream().filter(next -> {
                    var candidate = schedule(next.value()); return candidate != null && candidate.group.equals(oldSchedule.group);
                }).toList();
                if (related.isEmpty()) { incomplete = true; continue; } // A different floor cannot complete this floor.
            }
            if (related.isEmpty() || related.stream().allMatch(next -> compatible(field, old.value(), next.value()))) continue;
            var next = related.stream().filter(value -> !compatible(field, old.value(), value.value())).findFirst().orElseThrow();
            return new Result(true, new MapFirstSnapshot.Conflict(field, List.of(
                new MapFirstSnapshot.Alternative(old.value(), old.citationIds()),
                new MapFirstSnapshot.Alternative(next.value(), next.citationIds())), null, "UNRESOLVED"));
        }
        // Model conflict reporting is not exhaustive. Accepted web facts also need local reconciliation.
        for (int i = 0; i < additions.size(); i++) for (int j = i + 1; j < additions.size(); j++) {
            var left = additions.get(i); var right = additions.get(j);
            if (field == Field.PRICE && !priceLabel(left.value()).equals(priceLabel(right.value()))) continue;
            if (field == Field.BUSINESS_HOURS) {
                var leftSchedule = schedule(left.value()); var rightSchedule = schedule(right.value());
                if (leftSchedule == null || rightSchedule == null) { incomplete = true; continue; }
                if (!leftSchedule.group.equals(rightSchedule.group)) continue;
            }
            // Refinement can arrive in either source order; different subjects are handled above.
            if (!compatible(field, left.value(), right.value()) && !compatible(field, right.value(), left.value()))
                return new Result(true, new MapFirstSnapshot.Conflict(field, List.of(
                    new MapFirstSnapshot.Alternative(left.value(), left.citationIds()),
                    new MapFirstSnapshot.Alternative(right.value(), right.citationIds())), null, "UNRESOLVED"));
        }
        return new Result(incomplete, null);
    }
    private static boolean compatible(Field field, String before, String after) {
        if (normalize(before).equals(normalize(after))) return true;
        if (field == Field.BUSINESS_HOURS) return hoursRefine(before, after);
        if (field == Field.PRICE) {
            var oldAmount = AMOUNT.matcher(before); var nextAmount = AMOUNT.matcher(after);
            if (!oldAmount.find() || !nextAmount.find() || !normalize(oldAmount.group()).replace(",", "").equals(normalize(nextAmount.group()).replace(",", ""))) return false;
            return contains(normalize(after.substring(nextAmount.end())), normalize(before.substring(oldAmount.end())));
        }
        // Unknown conditions are not assertions. All known clauses, including fees/locations, must survive.
        var known = Arrays.stream(normalize(before).split("[;\\n]|[.!?](?=\\s|$)"))
            .map(String::strip).filter(value -> !value.isBlank() && !value.matches(".*(?:미확인|문의|여부|확인 필요).*")).toList();
        return !known.isEmpty() && known.stream().allMatch(value -> contains(normalize(after), value));
    }
    private static String priceLabel(String value) {
        var amount = AMOUNT.matcher(value);
        return amount.find() ? normalize(value.substring(0, amount.start())).replaceFirst("^대표\\s+", "").replaceFirst("[:\\s]+$", "") : normalize(value);
    }
    private static boolean contains(String value, String part) {
        if (part.isBlank()) return true;
        var literal = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(part) + "(?![\\p{L}\\p{N}])").matcher(value);
        boolean found = false;
        while (literal.find()) {
            if (value.substring(literal.end()).matches("^\\s*(?:아님|아니(?:다|고|며|에요)|불가|불가능|안\\s*됨).*")) return false;
            found = true;
        }
        return found;
    }
    private record Schedule(String group, Map<Integer, String> days) { }
    private static boolean hoursRefine(String before, String after) {
        var old = schedule(before); var next = schedule(after);
        return old != null && next != null && old.group.equals(next.group)
            && old.days.entrySet().stream().allMatch(day -> next.days.containsKey(day.getKey()) && contains(next.days.get(day.getKey()), day.getValue()));
    }
    private static Schedule schedule(String value) {
        String text = normalize(value); var matcher = DAY.matcher(text);
        var days = new LinkedHashMap<Integer, String>(); var pending = new LinkedHashSet<Integer>();
        int end = -1, previous = -1; String group = null;
        while (matcher.find()) {
            int day = matcher.group(1) == null ? -1 : "월화수목금토일".indexOf(matcher.group(1));
            if (group == null) group = text.substring(0, matcher.start()).replaceFirst("[:\\s]+$", "");
            if (end >= 0) {
                String part = text.substring(end, matcher.start()).strip();
                if (PERIOD.matcher(part).find()) {
                    if (!put(days, pending, part)) return null;
                    pending.clear();
                } else if (part.matches("[\\s,、/·~]*")) {
                    if (part.equals("~")) {
                        if (previous < 0 || day < 0) return null;
                        for (int i = previous; i != day; i = (i + 1) % 7) pending.add(i);
                    }
                } else return null;
            }
            if (day < 0) for (int i = 0; i < 7; i++) pending.add(i); else pending.add(day);
            previous = day; end = matcher.end();
        }
        if (end < 0 || !PERIOD.matcher(text.substring(end)).find() || !put(days, pending, text.substring(end))) return null;
        return new Schedule(group, Map.copyOf(days));
    }
    private static boolean put(Map<Integer, String> days, Set<Integer> pending, String detail) {
        String value = detail.strip().replaceAll("^[;,:\\s]+|[;,:\\s]+$", "");
        for (int day : pending) if (days.putIfAbsent(day, value) != null) return false;
        return true;
    }
    private static String normalize(String value) {
        return NaverDirectIdentity.normalize(value).replaceAll("[〜–—-]", "~").replaceAll("\\s*~\\s*", "~");
    }
}
