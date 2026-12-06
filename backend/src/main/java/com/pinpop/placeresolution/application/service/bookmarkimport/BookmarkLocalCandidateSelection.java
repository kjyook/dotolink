package com.pinpop.placeresolution.application.service.bookmarkimport;

import com.pinpop.placeresolution.application.port.in.NaverPlaceObservation;
import com.pinpop.placeresolution.domain.bookmarkimport.NaverBookmarkPlace;
import com.pinpop.placeresolution.domain.region.NaverAddressEvidence;
import com.pinpop.placeresolution.domain.region.NaverBuildingAddress;
import com.pinpop.placeresolution.domain.region.NaverNamedQueryPlan;
import com.pinpop.placeresolution.domain.region.NaverRegionComparison;
import com.pinpop.placeresolution.domain.region.NaverSourceCandidateMatch;

import java.util.regex.Pattern;

final class BookmarkLocalCandidateSelection {
    private static final Pattern BRANCH = Pattern.compile("(?:^|\\s|\\()([가-힣A-Za-z0-9]+(?:점|지점)|본점)\\)?$");

    private static final Pattern ADDRESS_DETAILS = Pattern.compile("\\s+(?=(?:(?:지하)?[0-9]+층|[0-9]+호)(?:\\s|$))");

    private BookmarkLocalCandidateSelection() {}

    static int rank(NaverBookmarkPlace source, NaverPlaceObservation.Content candidate) {
        if (!compatible(source, candidate)) return 0;
        String address = source.identity().fullAddress();
        String road = candidate.roadAddress();
        String lot = candidate.lotAddress();
        if (NaverAddressEvidence.exactAddressMatch(address, road, lot)) return 2;
        return NaverAddressEvidence.looseAddressMatch(address, road, lot) ? 1 : 0;
    }

    private static boolean compatible(NaverBookmarkPlace source, NaverPlaceObservation.Content candidate) {
        String name = source.identity().title();
        String address = source.identity().fullAddress();
        String road = candidate.roadAddress();
        String lot = candidate.lotAddress();
        var alias = candidate.externalAlias();
        String expectedBranch = branch(name);
        String actualBranch = branch(candidate.name());
        if (alias != null && !source.sid().equals(alias.externalId())
                || expectedBranch != null && actualBranch != null && !expectedBranch.equals(actualBranch)
                || !(NaverSourceCandidateMatch.sourceNameMatches(name, candidate.name())
                    || NaverSourceCandidateMatch.sourceNameMatches(candidate.name(), name))
                || NaverNamedQueryPlan.sourceAdministrativeConflict(address, null, road, lot)
                || NaverAddressEvidence.compare(address, null, road, lot) == NaverRegionComparison.Match.CONFLICTED
                || NaverAddressEvidence.floor(address, road, lot, false) == NaverRegionComparison.Match.CONFLICTED
                || NaverAddressEvidence.floor(address, road, lot, true) == NaverRegionComparison.Match.CONFLICTED) return false;
        var expected = NaverBuildingAddress.parse(address).orElse(null);
        if (expected == null) return false;
        for (String candidateAddress : new String[]{road, lot}) {
            var actual = NaverBuildingAddress.parse(candidateAddress).orElse(null);
            if (actual == null && candidateAddress != null) {
                // Keep the building comparison when a provider writes multiple floor/unit tokens.
                var details = ADDRESS_DETAILS.matcher(candidateAddress);
                if (details.find()) {
                    if (expected.floor() != null || expected.unit() != null) return false;
                    actual = NaverBuildingAddress.parse(candidateAddress.substring(0, details.start())).orElse(null);
                }
            }
            if (actual == null) continue;
            if (expected.contradictsUnit(actual) || expected.road() == actual.road() && !expected.sameBuilding(actual))
                return false;
        }
        return true;
    }

    private static String branch(String name) {
        var matcher = BRANCH.matcher(name.strip());
        return matcher.find() ? matcher.group(1) : null;
    }
}
