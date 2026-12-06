package com.pinpop.placeenrichment.infrastructure.naver;

import java.util.*;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import com.pinpop.placeenrichment.domain.mapfirst.NaverDirectIdentity;
import com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.FieldStatus;

/** Closed field shapes keep unsupported conditions local to the affected field. */
final class NaverPracticalFields {
    record Value(Evidence evidence, boolean unverified) { }
    record Menus(Value menus, Value prices) { }
    private static final Pattern PRICE = Pattern.compile("(?:[0-9][0-9,.]*\\s*(?:~|-)\\s*)?[0-9][0-9,.]*\\s*원");
    private static final Pattern TIME = Pattern.compile("(?:[01][0-9]|2[0-3]):[0-5][0-9]");
    private static final Pattern ALCOHOL = Pattern.compile("(?iu)^(?:소주|맥주|생맥주|막걸리|청하|참이슬|처음처럼|진로|새로|테라|카스|하이트|beer|soju)(?:\\s*[0-9.,]+\\s*(?:ml|l|cc|병|잔))?$");
    private NaverPracticalFields() { }

    static Menus menus(NaverApolloState graph, JsonNode raw) {
        if (absent(raw)) return new Menus(unknown(false), unknown(false));
        List<Menu> valid = new ArrayList<>(); boolean badMenu = false, badPrice = false;
        try {
            JsonNode items = items(graph, raw);
            for (JsonNode row : items) {
                try {
                    JsonNode menu = graph.object(row);
                    String name = text(graph.resolve(menu.get("name")), 512);
                    if (name == null) { badMenu = true; continue; }
                    if (ALCOHOL.matcher(NaverDirectIdentity.normalize(name)).matches()) continue;
                    boolean representative = false;
                    JsonNode badges = graph.resolve(menu.get("badges"));
                    if (!absent(badges)) {
                        if (!badges.isArray()) badMenu = true;
                        else for (var badge : badges) if (badge.isString() && "repr".equals(badge.asString())) representative = true;
                    }
                    String price = null; boolean incompletePrice = false;
                    try {
                        JsonNode p = graph.resolve(menu.get("price"));
                        if (!absent(p)) {
                            if (!p.isObject()) throw NaverApolloState.invalid();
                            String type = text(p.get("priceType"), 32), display = text(p.get("displayText"), 512);
                            if (type != null && !Set.of("fixed", "amountRange").contains(type)) incompletePrice = true;
                            else if (display != null && PRICE.matcher(display).find()) price = name + ": " + display;
                            else incompletePrice = true;
                        }
                    } catch (IllegalArgumentException invalidPrice) { incompletePrice = true; }
                    valid.add(new Menu(name, representative, price, incompletePrice));
                } catch (IllegalArgumentException invalidMenu) { badMenu = true; badPrice = true; }
            }
        } catch (IllegalArgumentException malformed) { badMenu = true; badPrice = true; }
        valid.sort(Comparator.comparing(Menu::representative).reversed());
        List<Menu> selected = valid.stream().limit(3).toList();
        List<String> names = selected.stream().map(m -> (m.representative ? "대표 " : "") + m.name).toList();
        List<String> prices = selected.stream().map(Menu::price).filter(Objects::nonNull).toList();
        badPrice |= selected.stream().anyMatch(Menu::incompletePrice);
        return new Menus(value(names, badMenu), value(prices, badPrice || badMenu));
    }
    private record Menu(String name, boolean representative, String price, boolean incompletePrice) { }

    static Value parking(JsonNode raw) {
        if (absent(raw)) return unknown(false);
        if (!raw.isObject()) return unknown(true);
        List<String> values = new ArrayList<>(); boolean bad = false;
        try {
            String description = text(raw.get("description"), 4096);
            if (description != null) for (String paragraph : description.split("(?:\\r?\\n){2,}")) {
                var status = com.pinpop.placeenrichment.domain.mapfirst.PracticalParkingEvidence.status(paragraph);
                if (status != FieldStatus.UNKNOWN) values.add(paragraph.strip());
                if (status != FieldStatus.PRESENT) bad = true;
            }
            for (String key : List.of("basicParking", "valetParking")) {
                JsonNode parking = raw.get(key); if (absent(parking)) continue;
                if (!parking.isObject()) { bad = true; continue; }
                String label = key.equals("basicParking") ? "주차" : "발렛 주차";
                List<String> conditions = new ArrayList<>();
                JsonNode free = parking.get("isFree");
                if (!absent(free)) { if (!free.isBoolean()) bad = true; else conditions.add(free.asBoolean() ? "무료" : "유료"); }
                for (String field : List.of("normalFeeDescription", "extraFeeDescription", "description")) {
                    try { String condition = text(parking.get(field), 2048); if (condition != null) conditions.add(condition); }
                    catch (IllegalArgumentException invalid) { bad = true; }
                }
                if (!conditions.isEmpty()) {
                    String value = label + ": " + String.join("; ", conditions);
                    var status = com.pinpop.placeenrichment.domain.mapfirst.PracticalParkingEvidence.status(value);
                    if (status != FieldStatus.UNKNOWN) values.add(value);
                    if (status != FieldStatus.PRESENT) bad = true;
                }
                for (var property : parking.properties()) if (!Set.of("__typename", "isFree", "normalFeeDescription", "extraFeeDescription", "description").contains(property.getKey())
                        && !absent(property.getValue())) bad = true;
            }
        } catch (IllegalArgumentException invalid) { bad = true; }
        return value(values, bad);
    }

    static Value hours(NaverApolloState graph, JsonNode raw) {
        if (absent(raw)) return unknown(false);
        List<String> values = new ArrayList<>(); boolean bad = false;
        try {
            JsonNode groups = graph.resolve(raw);
            if (!groups.isArray()) return unknown(true);
            for (var group : groups) {
                try {
                    if (!group.isObject()) throw NaverApolloState.invalid();
                    List<String> conditions = new ArrayList<>(); Set<Integer> covered = new HashSet<>(); boolean incomplete = false;
                    String name = text(group.get("name"), 256);
                    JsonNode days = group.get("businessHours");
                    if (absent(days)) { if (group.has("businessStatusDescription")) { bad = true; continue; } throw NaverApolloState.invalid(); }
                    if (!days.isArray()) throw NaverApolloState.invalid();
                    for (var day : days) {
                        try {
                            if (!day.isObject()) throw NaverApolloState.invalid();
                            String dayName = text(day.get("day"), 64); Set<Integer> weekdays = days(dayName);
                            String description = text(day.get("description"), 512);
                            JsonNode schedule = day.get("businessHours");
                            String line;
                            if (absent(schedule)) {
                                if (description == null || !description.matches("(?s).*(?:휴무|휴점|휴관|정기휴일).*")) throw NaverApolloState.invalid();
                                line = dayName + " " + description;
                            } else {
                                line = dayName + " " + interval(schedule);
                                JsonNode nextDay = day.get("showEndsNextDay");
                                if (absent(nextDay) || !nextDay.isBoolean()) incomplete = true;
                                else if (nextDay.asBoolean()) line += " (익일 종료)";
                                else if (text(schedule.get("end"), 5).compareTo(text(schedule.get("start"), 5)) < 0) incomplete = true;
                                if (description != null) line += " (" + description + ")";
                            }
                            if (weekdays.stream().anyMatch(covered::contains)) incomplete = true;
                            covered.addAll(weekdays);
                            if (!day.has("breakHours") || !day.has("lastOrderTimes")) incomplete = true;
                            JsonNode breaks = day.get("breakHours");
                            if (!absent(breaks)) {
                                if (!breaks.isArray()) throw NaverApolloState.invalid();
                                for (var pause : breaks) line += "; 휴게 " + interval(pause);
                            }
                            JsonNode orders = day.get("lastOrderTimes");
                            if (!absent(orders)) {
                                if (!orders.isArray()) throw NaverApolloState.invalid();
                                for (var order : orders) {
                                    String type = text(order.get("type"), 128), time = text(order.get("time"), 5);
                                    if (type == null || time == null || !TIME.matcher(time).matches()) throw NaverApolloState.invalid();
                                    line += "; " + type + " 라스트오더 " + time;
                                }
                            }
                            conditions.add(line);
                        } catch (IllegalArgumentException malformedDay) { incomplete = true; }
                    }
                    if (covered.size() != 7) incomplete = true;
                    for (String key : List.of("comingRegularClosedDays", "freeText")) {
                        String condition = text(group.get(key), 1024); if (condition != null) conditions.add(condition);
                    }
                    JsonNode irregular = group.get("comingIrregularClosedDays");
                    if (!absent(irregular)) {
                        if (!irregular.isArray()) incomplete = true;
                        else for (var closed : irregular) {
                            if (closed.isString()) conditions.add(Objects.requireNonNull(text(closed, 512)));
                            else if (closed.isObject() && text(closed.get("date"), 64) != null && text(closed.get("description"), 512) != null)
                                conditions.add(text(closed.get("date"), 64) + " " + text(closed.get("description"), 512));
                            else incomplete = true;
                        }
                    }
                    if (!conditions.isEmpty()) values.add((name == null ? "" : name + ": ") + String.join("; ", conditions));
                    bad |= incomplete;
                } catch (IllegalArgumentException | NullPointerException invalidGroup) { bad = true; }
            }
        } catch (IllegalArgumentException invalid) { bad = true; }
        return value(values, bad);
    }
    private static String interval(JsonNode node) {
        if (!node.isObject()) throw NaverApolloState.invalid();
        String start = text(node.get("start"), 5), end = text(node.get("end"), 5);
        if (start == null || end == null || !TIME.matcher(start).matches() || !TIME.matcher(end).matches()) throw NaverApolloState.invalid();
        return start + "–" + end;
    }
    private static Set<Integer> days(String value) {
        if (value == null) throw NaverApolloState.invalid();
        String normalized = NaverDirectIdentity.normalize(value).replace("요일", "").replace(" ", "");
        if (normalized.equals("매일")) return Set.of(0, 1, 2, 3, 4, 5, 6);
        String names = "월화수목금토일";
        if (normalized.length() == 1 && names.indexOf(normalized) >= 0) return Set.of(names.indexOf(normalized));
        if (normalized.matches("[월화수목금토일][~-][월화수목금토일]")) {
            Set<Integer> days = new LinkedHashSet<>(); int start = names.indexOf(normalized.charAt(0)), end = names.indexOf(normalized.charAt(2));
            for (int i = start; ; i = (i + 1) % 7) { days.add(i); if (i == end) return days; }
        }
        throw NaverApolloState.invalid();
    }
    static JsonNode items(NaverApolloState graph, JsonNode value) {
        JsonNode result = value.isArray() ? value : graph.object(value).get("items");
        if (result == null || !result.isArray()) throw NaverApolloState.invalid();
        return result;
    }
    static Value value(List<String> values, boolean unverified) {
        List<String> clean = new ArrayList<>();
        for (String value : values) {
            try { clean.add(Objects.requireNonNull(textValue(value, 4096))); }
            catch (RuntimeException invalid) { unverified = true; }
        }
        clean = clean.stream().distinct().limit(48).toList();
        return new Value(clean.isEmpty() ? Evidence.unknown() : new Evidence(unverified ? FieldStatus.PARTIAL : FieldStatus.PRESENT, clean), unverified);
    }
    static Value unknown(boolean unverified) { return new Value(Evidence.unknown(), unverified); }
    static boolean absent(JsonNode value) { return value == null || value.isNull(); }
    static String text(JsonNode value, int cap) {
        if (absent(value)) return null;
        if (!value.isString()) throw NaverApolloState.invalid();
        return textValue(value.asString(), cap);
    }
    static String textValue(String value, int cap) {
        if (value == null || value.isBlank()) return null;
        if (value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > cap || value.indexOf('\0') >= 0
            || value.toLowerCase(Locale.ROOT).matches("(?s).*(?:https?://|data:image/|<script|<html).*")) throw NaverApolloState.invalid();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) { if (++i == value.length() || !Character.isLowSurrogate(value.charAt(i))) throw NaverApolloState.invalid(); }
            else if (Character.isLowSurrogate(c)) throw NaverApolloState.invalid();
        }
        return value.strip();
    }
}
