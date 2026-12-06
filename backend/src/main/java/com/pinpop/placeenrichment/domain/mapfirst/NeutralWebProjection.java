package com.pinpop.placeenrichment.domain.mapfirst;

import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;

/** The existing quote/conflict validator runs first; these checks enforce practical field sufficiency. */
public final class NeutralWebProjection {
    private NeutralWebProjection() { }
    public record SourceStamp(RetrievalMethod method, String origin, String digest, Instant observedAt, Instant publishedAt) { }
    public static void apply(NeutralPracticalCompletion state, MapFirstCompletionPolicy.Assessment assessment,
            Map<String, SourceStamp> stamps, EnrichmentSourceAuthority profile, Instant now, boolean keywordsAllowed) {
        Map<String, Citation> citations = new LinkedHashMap<>();
        stamps.forEach((id, stamp) -> citations.put(id, new Citation(UUID.randomUUID(), SourceKind.GENERAL_WEB_PAGE, stamp.method(), stamp.origin(), stamp.digest(), stamp.observedAt(), stamp.publishedAt())));
        List<CandidateFact> candidates = assessment.candidate().facts().stream().filter(f -> safe(f.value(), f.field() == Field.FEATURE_REVIEW ? 64 : 4096)).toList();
        List<String> menus = new ArrayList<>(state.facts().stream().filter(f -> f.field() == Field.MENU).map(MapFirstSnapshot.Fact::value).toList());
        for (CandidateFact fact : candidates) if (fact.field() == Field.MENU && food(fact.value()) && !refs(fact, citations).isEmpty() && NeutralPracticalCompletion.permitsFact(profile, Field.MENU, now)) menus.add(fact.value());
        if (NeutralPracticalCompletion.permitsFact(profile, Field.MENU, now) && candidates.stream().anyMatch(f -> f.field() == Field.MENU && food(f.value()) && !refs(f, citations).isEmpty())) state.confirmFoodMenus();
        for (var warning : assessment.warnings()) state.warning(WarningCode.valueOf(warning.code().name()), warning.field() == Field.FEATURE_REVIEW ? null : warning.field());
        for (Field field : state.missing().stream().sorted().toList()) {
            if (!NeutralPracticalCompletion.permitsFact(profile, field, now)) continue;
            List<MapFirstSnapshot.Fact> facts = new ArrayList<>(); boolean complete = true, incompleteParking = false;
            for (CandidateFact fact : candidates) if (fact.field() == field) {
                List<UUID> refs = refs(fact, citations); if (refs.isEmpty()) continue;
                if (field == Field.MENU && !food(fact.value()) || field == Field.PRICE && !pricedMenu(fact.value(), menus)
                    || field == Field.PARKING && PracticalParkingEvidence.status(fact.value()) == FieldStatus.UNKNOWN) { state.warning(WarningCode.REJECTED_ITEM, field); continue; }
                facts.add(new MapFirstSnapshot.Fact(UUID.randomUUID(), field, fact.value(), refs));
                // A single quote must support one complete schedule. Multiple weekday fragments cannot combine into PRESENT.
                complete &= field != Field.BUSINESS_HOURS || hours(fact.value()) && fact.evidence().stream().anyMatch(e -> hours(e.quote()));
                incompleteParking |= field == Field.PARKING && PracticalParkingEvidence.status(fact.value()) == FieldStatus.PARTIAL;
            }
            List<MapFirstSnapshot.Conflict> conflicts = new ArrayList<>();
            for (var conflict : assessment.conflicts()) if (conflict.claim().field() == field) {
                List<MapFirstSnapshot.Alternative> alternatives = new ArrayList<>();
                for (var alternative : conflict.claim().alternatives()) {
                    var citation = citations.get(alternative.evidence().sourceId()); if (citation != null && safe(alternative.value(), 4096))
                        alternatives.add(new MapFirstSnapshot.Alternative(alternative.value(), List.of(citation.id())));
                }
                if (alternatives.size() != conflict.claim().alternatives().size()) { complete = false; continue; }
                String selected = conflict.selectedValue();
                if (selected != null && facts.stream().noneMatch(f -> f.value().equals(conflict.selectedValue()))) selected = null;
                String reason = selected == null ? "UNRESOLVED" : switch (conflict.status()) {
                    case OFFICIAL_PRIORITY -> "OFFICIAL"; case LATEST_PRIORITY -> "LATEST"; case SCORE_PRIORITY -> "SCORE";
                    case SINGLETON -> "SINGLETON"; default -> "RETURN_ORDER";
                };
                if (!Set.of("OFFICIAL", "LATEST", "SCORE", "RETURN_ORDER", "SINGLETON").contains(reason)) reason = selected == null ? "UNRESOLVED" : "RETURN_ORDER";
                conflicts.add(new MapFirstSnapshot.Conflict(field, alternatives, selected, reason));
                if (selected == null) complete = false;
            }
            if (!facts.isEmpty()) state.supplement(field, complete && !incompleteParking ? FieldStatus.PRESENT : FieldStatus.PARTIAL, facts, List.copyOf(citations.values()), conflicts);
        }
        if (keywordsAllowed && profile != null && profile.permitsDerived("keywords", now)) {
            List<MapFirstSnapshot.Keyword> keywords = new ArrayList<>();
            for (CandidateFact fact : candidates) if (fact.field() == Field.FEATURE_REVIEW && MapFirstCompletionPolicy.validKeyword(fact.value())) {
                List<UUID> refs = refs(fact, citations); if (!refs.isEmpty()) keywords.add(new MapFirstSnapshot.Keyword(UUID.randomUUID(), fact.value(), refs));
            }
            state.keywords(keywords, List.copyOf(citations.values()));
        }
    }
    private static List<UUID> refs(CandidateFact fact, Map<String, Citation> citations) {
        if (fact.evidence().stream().anyMatch(e -> !citations.containsKey(e.sourceId()))) return List.of();
        return fact.evidence().stream().map(e -> citations.get(e.sourceId()).id()).distinct().toList();
    }
    private static boolean safe(String value, int cap) {
        if (value == null || value.isBlank() || value.indexOf('\0') >= 0 || MapFirstTypes.bytes(value) > cap
                || value.toLowerCase(Locale.ROOT).matches("(?s).*(?:https?://|data:image/|<script|<html).*")) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) { if (++i == value.length() || !Character.isLowSurrogate(value.charAt(i))) return false; }
            else if (Character.isLowSurrogate(c)) return false;
        }
        return true;
    }
    static boolean food(String value) {
        String normalized = NaverDirectIdentity.normalize(value).replaceFirst("^대표\\s+", "");
        return !normalized.matches("(?:소주|맥주|생맥주|막걸리|청하|참이슬|처음처럼|진로|새로|테라|카스)(?:\\s*[0-9.,]+\\s*(?:ml|l|cc|병|잔))?");
    }
    private static boolean pricedMenu(String value, List<String> menus) {
        String normalized = NaverDirectIdentity.normalize(value);
        return menus.stream().map(v -> NaverDirectIdentity.normalize(v).replaceFirst("^대표\\s+", "")).anyMatch(menu -> Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(menu) + "(?![\\p{L}\\p{N}])").matcher(normalized).find())
            && Pattern.compile("[0-9][0-9,.~–-]*\\s*원").matcher(value).find();
    }
    private static final String CLOCK = "(?:[01]?[0-9]|2[0-3]):[0-5][0-9]";
    private static final Pattern PERIOD = Pattern.compile(CLOCK + "\\s*(?:[~〜–—-]|부터)\\s*(?:익일\\s*)?(?:" + CLOCK + "|24:00)(?:\\s*까지)?");
    private static final Pattern DAY = Pattern.compile("(?<![가-힣])([월화수목금토일])(?:요일)?(?![가-힣])");
    private static boolean completePeriod(String value) {
        return PERIOD.matcher(value).find() || value.contains("24시간") || value.contains("휴무") || value.contains("휴관");
    }
    static boolean hours(String value) {
        if (value == null) return false;
        String text = NaverDirectIdentity.normalize(value);
        var daily = Pattern.compile("매일|연중무휴").matcher(text);
        if (daily.find()) {
            String schedule = text.substring(daily.end());
            var nextDay = DAY.matcher(schedule);
            return completePeriod(nextDay.find() ? schedule.substring(0, nextDay.start()) : schedule);
        }
        Set<Integer> complete = new HashSet<>(), pending = new HashSet<>();
        var days = DAY.matcher(text); int previousEnd = -1, previousDay = -1;
        while (days.find()) {
            int day = "월화수목금토일".indexOf(days.group(1));
            if (previousEnd >= 0) {
                String between = text.substring(previousEnd, days.start());
                if (completePeriod(between)) { complete.addAll(pending); pending.clear(); }
                else if (!between.matches("[\\s,、/·~〜–—-]*")) return false;
                else if (between.matches("\\s*[~〜–—-]\\s*")) {
                    for (int i = previousDay; i != day; i = (i + 1) % 7) pending.add(i);
                }
            }
            pending.add(day); previousDay = day; previousEnd = days.end();
        }
        if (previousEnd < 0 || !completePeriod(text.substring(previousEnd))) return false;
        complete.addAll(pending);
        return complete.size() == 7;
    }
}
