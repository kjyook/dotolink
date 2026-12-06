package com.pinpop.placeresolution.domain.region;

import java.util.regex.Pattern;

/** Bounded source-name alternatives. Never rewrites stored name/address/evidence. */
public final class NaverEmptySearchRecovery {
    private static final Pattern MIXED_NAME = Pattern.compile(
            "^([가-힣][가-힣0-9 ]{1,63})\\s+[A-Za-z][A-Za-z0-9 &'’.-]{1,63}$");
    private static final Pattern ATTACHED_CITY = Pattern.compile(
            "^[가-힣]+(서울|부산|대구|인천|광주|대전|울산|세종)\\s+([가-힣]+구)(?:\\s|$)");
    private static final Pattern NUMBERED_LOCATOR = Pattern.compile(
            "^.+(?:대로|로|길|동|읍|면|리|가) [0-9]+(?:-[0-9]+)?(?: (?:[0-9]+층|[0-9]+호))*$");
    private NaverEmptySearchRecovery() { }

    private static String koreanAlias(String name) {
        if (name == null) return null;
        var match = MIXED_NAME.matcher(name.strip());
        return match.matches() ? match.group(1).strip() : null;
    }

    public static String zeroResultsQuery(String name, String original) {
        String fullName = NaverNamedQueryPlan.sourceEntry(name, null, null).query();
        String alias = koreanAlias(fullName);
        String selected = alias == null ? fullName : alias;
        if (selected.matches("[가-힣0-9 ]+")) selected = selected.replace(" ", "");
        String next = new NaverNamedQueryPlan(selected, null, null).query();
        return next.equals(original) ? null : next;
    }

    /** Filtered results alone are insufficient. Only a copied alias/building or attached city qualifies. */
    public static String filteredResultsQuery(String name, String address, String original) {
        if (koreanAlias(name) != null)
            return NaverBuildingAddress.parse(address).isPresent() ? zeroResultsQuery(name, original) : null;
        if (address == null || !NaverNamedQueryPlan.administrativePrefix(address, null).isEmpty()) return null;
        var match = ATTACHED_CITY.matcher(address);
        if (!match.find()) return null;
        // Inspect the explicitly attached city suffix only to qualify retrieval. Keep the
        // original address for every candidate/address/evidence check.
        if (!NUMBERED_LOCATOR.matcher(address).matches()) return null;
        String next = new NaverNamedQueryPlan(match.group(1) + " " + match.group(2) + " "
                + NaverNamedQueryPlan.sourceEntry(name, null, null).query(), address, null).query();
        return next.equals(original) ? null : next;
    }

    public static boolean exactBuildingAliasMatches(String name, String branch, String observed) {
        String alias = koreanAlias(name);
        return alias != null && NaverSourceCandidateMatch.matches(alias, branch, observed);
    }

    /** The existing exact-building alias exception, without AUTO branch eligibility. */
    public static boolean sourceExactBuildingAliasMatches(String name, String observed) {
        String alias = koreanAlias(name);
        return alias != null && NaverSourceCandidateMatch.sourceNameMatches(alias, observed);
    }
}
