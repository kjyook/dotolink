package com.pinpop.placeresolution.application.service.proof;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.pinpop.placeresolution.application.port.in.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class NaverAutomaticEligibilityTest {
    static class Article {
        final PrepareNaverPlaceCandidatesUseCase.SourceProjection projection=mock(PrepareNaverPlaceCandidatesUseCase.SourceProjection.class);
        final NaverPlaceCandidateResolutionResponse.Place row=mock(NaverPlaceCandidateResolutionResponse.Place.class);
        final NaverPlaceCandidateResolutionResponse.Lookup lookup=mock(NaverPlaceCandidateResolutionResponse.Lookup.class);
        final NaverPlaceCandidate candidate=mock(NaverPlaceCandidate.class);
        Article(){
            when(projection.status()).thenReturn("READY");when(projection.contextStatus()).thenReturn("SUCCEEDED");
            when(projection.warningCodes()).thenReturn(List.of());when(projection.recovery()).thenReturn(PlaceCandidateResolutionResponseV4.Recovery.NONE);
            when(projection.places()).thenReturn(List.of(row));
            when(row.lookup()).thenReturn(lookup);when(row.identityKind()).thenReturn("NAMED");when(row.recovery()).thenReturn(PlaceCandidateResolutionResponseV4.Recovery.NONE);
            var field=mock(PlaceCandidateResolutionResponse.NullableStringField.class);when(field.warningCodes()).thenReturn(List.of());
            when(row.placeName()).thenReturn(field);when(row.branchHint()).thenReturn(field);when(row.regionHint()).thenReturn(field);when(row.addressHint()).thenReturn(field);when(row.contextHint()).thenReturn(field);
            when(lookup.status()).thenReturn(NaverPlaceLookup.Status.SINGLE_CANDIDATE);when(lookup.requiresSelection()).thenReturn(true);
            when(lookup.candidates()).thenReturn(List.of(candidate));when(lookup.warningCodes()).thenReturn(List.of());
            when(lookup.rejectionReasonCounts()).thenReturn(new NaverPlaceCandidateResolutionResponse.RejectionReasonCounts(0,0,0,0,0,0,0));
            when(candidate.candidateId()).thenReturn("pc-1:naver:1");
            when(candidate.sourceEntryId()).thenReturn("pc-1");
            when(candidate.regionMatch()).thenReturn(NaverPlaceCandidate.Match.NOT_CONSTRAINED);
            when(candidate.floorUnitMatch()).thenReturn(new NaverPlaceCandidate.FloorUnitMatch(NaverPlaceCandidate.Match.NOT_CONSTRAINED,NaverPlaceCandidate.Match.NOT_CONSTRAINED));
            when(candidate.identitySelection()).thenReturn(NaverPlaceCandidate.IdentitySelection.NEW);
        }
        String decision(){return NaverDurableSourceService.automaticDecision(projection).name();}
    }
    @Test void allSingleRowsAreEligibleEvenWithExistingRequiresSelectionFlag(){
        for(int count:List.of(1,2,10)){var a=new Article();when(a.projection.places()).thenReturn(Collections.nCopies(count,a.row));assertThat(a.decision()).isEqualTo("ELIGIBLE");}
    }
    @Test void confirmationCandidateNeverAutoSavesEvenWithoutPrivateConfirmationRows() {
        var a = new Article();
        when(a.candidate.candidateId()).thenReturn("pc-1:naver:confirmation:1");
        when(a.projection.verifiedNamedPlaceCoverage()).thenReturn(true);
        assertThat(a.projection.confirmations()).isEmpty();
        assertThat(a.decision()).isEqualTo("IDENTITY_REVIEW");
    }
    @Test void partialWinsOverEmptyAndMultipleAndAnEmptyRowWinsOverMultiple(){
        var a=new Article();when(a.projection.contextStatus()).thenReturn("PARTIAL");when(a.lookup.candidates()).thenReturn(List.of());assertThat(a.decision()).isEqualTo("PARTIAL_RESULT");
        when(a.projection.contextStatus()).thenReturn("SUCCEEDED");assertThat(a.decision()).isEqualTo("NO_CANDIDATE");
        when(a.lookup.candidates()).thenReturn(List.of(a.candidate,a.candidate));assertThat(a.decision()).isEqualTo("MULTIPLE_CANDIDATES");
        var empty=new Article();when(empty.lookup.candidates()).thenReturn(List.of());when(a.projection.places()).thenReturn(List.of(a.row,empty.row));assertThat(a.decision()).isEqualTo("NO_CANDIDATE");
    }
    @Test void verifiedCoverageStillRequiresEveryCandidateAndAcceptsOnlyAdvisoryRegionWarning(){
        var a=new Article();
        when(a.projection.status()).thenReturn("PARTIAL");
        when(a.projection.contextStatus()).thenReturn("PARTIAL");
        when(a.projection.reasonCode()).thenReturn("MIXED_PLACE_RESULTS");
        when(a.projection.warningCodes()).thenReturn(List.of(PlaceCandidateResolutionResponse.ResolutionWarningCode.SOME_CANDIDATES_UNVERIFIED));
        assertThat(a.decision()).isEqualTo("PARTIAL_RESULT"); // Legacy or otherwise unproven partial.
        when(a.projection.verifiedNamedPlaceCoverage()).thenReturn(true);
        assertThat(a.decision()).isEqualTo("ELIGIBLE");
        when(a.candidate.regionMatch()).thenReturn(NaverPlaceCandidate.Match.UNVERIFIABLE);
        assertThat(a.decision()).isEqualTo("PARTIAL_RESULT");
        when(a.candidate.regionMatch()).thenReturn(NaverPlaceCandidate.Match.MATCHED);
        when(a.lookup.candidates()).thenReturn(List.of(a.candidate,a.candidate));
        assertThat(a.decision()).isEqualTo("MULTIPLE_CANDIDATES");
        when(a.lookup.candidates()).thenReturn(List.of());
        assertThat(a.decision()).isEqualTo("NO_CANDIDATE");
        when(a.projection.warningCodes()).thenReturn(List.of(PlaceCandidateResolutionResponse.ResolutionWarningCode.CANDIDATE_LIMIT_REACHED));
        when(a.lookup.warningCodes()).thenReturn(List.of("CANDIDATE_LIMIT_REACHED"));
        assertThat(a.decision()).isEqualTo("NO_CANDIDATE");
        when(a.lookup.candidates()).thenReturn(List.of(a.candidate));
        assertThat(a.decision()).isEqualTo("ELIGIBLE");
        when(a.lookup.rejectionReasonCounts()).thenReturn(new NaverPlaceCandidateResolutionResponse.RejectionReasonCounts(0,0,0,0,0,0,1));
        assertThat(a.decision()).isEqualTo("IDENTITY_REVIEW");
    }
    @Test void verifiedCoverageDoesNotDependOnAnOptionalQualityReasonButKeepsIncompleteWorkClosed() {
        for (String reason : List.of("MIXED_PLACE_RESULTS", "EVIDENCE_MISMATCH")) {
            var a = new Article();
            when(a.projection.contextStatus()).thenReturn("PARTIAL");
            when(a.projection.status()).thenReturn("PARTIAL");
            when(a.projection.reasonCode()).thenReturn(reason);
            when(a.projection.verifiedNamedPlaceCoverage()).thenReturn(true);
            assertThat(a.decision()).isEqualTo("ELIGIBLE");
            when(a.projection.incompletePlaceCoverage()).thenReturn(true);
            assertThat(a.decision()).isEqualTo("PARTIAL_RESULT");
            when(a.projection.incompletePlaceCoverage()).thenReturn(false);
            when(a.projection.status()).thenReturn("TIMED_OUT");
            assertThat(a.decision()).isEqualTo("RECOVERY_REQUIRED");
        }
    }
    @Test void confirmsTheRetainedCandidateEvenWhenADifferentRegionWasFilteredOut() {
        var a = new Article();
        when(a.lookup.rejectionReasonCounts()).thenReturn(
                new NaverPlaceCandidateResolutionResponse.RejectionReasonCounts(1, 0, 0, 0, 0, 0, 0));
        assertThat(a.decision()).isEqualTo("ELIGIBLE");

        when(a.candidate.regionMatch()).thenReturn(NaverPlaceCandidate.Match.CONFLICTED);
        assertThat(a.decision()).isEqualTo("IDENTITY_REVIEW");
        when(a.candidate.regionMatch()).thenReturn(NaverPlaceCandidate.Match.MATCHED);
        when(a.projection.incompletePlaceCoverage()).thenReturn(true);
        assertThat(a.decision()).isEqualTo("PARTIAL_RESULT");
    }

    @Test void onlyAnAttributedDescriptionCanDischargeASelectionRecovery() {
        var a = new Article();
        var manual = new PlaceCandidateResolutionResponseV4.Recovery("NEEDS_USER_INPUT", "SELECT");
        when(a.row.placeContextId()).thenReturn("pc-1");
        when(a.row.recovery()).thenReturn(manual);
        when(a.projection.recovery()).thenReturn(manual);
        assertThat(a.decision()).isEqualTo("RECOVERY_REQUIRED");
        when(a.projection.optionalAttributionRows()).thenReturn(Set.of("pc-1"));
        assertThat(a.decision()).isEqualTo("ELIGIBLE");
        when(a.row.recovery()).thenReturn(PlaceCandidateResolutionResponseV4.Recovery.NONE);
        assertThat(a.decision()).isEqualTo("RECOVERY_REQUIRED"); // An unrelated root-level recovery is not optional.
        when(a.row.recovery()).thenReturn(manual);
        when(a.candidate.identitySelection()).thenReturn(NaverPlaceCandidate.IdentitySelection.CHOOSE_EXISTING_OR_NEW);
        assertThat(a.decision()).isEqualTo("IDENTITY_REVIEW");
    }

    @Test void entirelyFailedLookupsRemainRecoveryAndMixedPartialRemainsActionRequired(){
        for(String status:List.of("FAILED","TIMED_OUT","RATE_LIMITED","PARTIAL")){
            var a=new Article();when(a.projection.status()).thenReturn(status);
            when(a.projection.warningCodes()).thenReturn(List.of(PlaceCandidateResolutionResponse.ResolutionWarningCode.SOME_LOOKUPS_FAILED));
            when(a.lookup.candidates()).thenReturn(List.of());when(a.lookup.status()).thenReturn(NaverPlaceLookup.Status.FAILED);
            assertThat(a.decision()).isEqualTo(status.equals("PARTIAL")?"PARTIAL_RESULT":"RECOVERY_REQUIRED");
        }
    }
    @Test void onlyTheExactFreshAddressCandidateCanDischargeAddressSelection() {
        var a = new Article();
        var select = new PlaceCandidateResolutionResponseV4.Recovery("NEEDS_USER_INPUT", "SELECT");
        when(a.row.identityKind()).thenReturn("ADDRESS_ONLY");
        when(a.row.placeContextId()).thenReturn("pc-1");
        when(a.row.recovery()).thenReturn(select);
        when(a.row.addressHint().value()).thenReturn("대구 중구 경상감영길 190");
        when(a.projection.recovery()).thenReturn(select);
        when(a.candidate.candidateId()).thenReturn("pc-1:naver:1");
        when(a.candidate.sourceEntryId()).thenReturn("pc-1");
        when(a.candidate.roadAddress()).thenReturn("대구 중구 경상감영길 190");
        when(a.candidate.regionMatch()).thenReturn(NaverPlaceCandidate.Match.MATCHED);
        when(a.candidate.evidenceKind()).thenReturn(NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL);
        when(a.candidate.providerCategoryRaw()).thenReturn("숙박>펜션");
        assertThat(a.decision()).isEqualTo("RECOVERY_REQUIRED");
        when(a.projection.verifiedAddressCandidateId()).thenReturn("pc-1:naver:1");
        for (String category : List.of("숙박>펜션", "문화,예술>미술관", "팝업스토어", "스포츠,오락>볼링장", "여행,명소>전망대")) {
            when(a.candidate.providerCategoryRaw()).thenReturn(category);
            assertThat(a.decision()).as(category).isEqualTo("ELIGIBLE");
        }
        when(a.candidate.providerCategoryRaw()).thenReturn("카페");
        assertThat(a.decision()).isEqualTo("RECOVERY_REQUIRED");
        when(a.candidate.providerCategoryRaw()).thenReturn("숙박>펜션");
        when(a.candidate.roadAddress()).thenReturn("대구 중구 경상감영길 191");
        assertThat(a.decision()).isEqualTo("RECOVERY_REQUIRED");
        when(a.candidate.roadAddress()).thenReturn("대구 중구 경상감영길 190");
        when(a.projection.incompletePlaceCoverage()).thenReturn(true);
        assertThat(a.decision()).isEqualTo("PARTIAL_RESULT");
        when(a.projection.incompletePlaceCoverage()).thenReturn(false);
        when(a.projection.places()).thenReturn(List.of(a.row, a.row));
        assertThat(a.decision()).isEqualTo("RECOVERY_REQUIRED");
    }

    @Test void addressOnlyConflictUnverifiableAndCandidateLimitNeverAutoSave(){
        var address=new Article();when(address.row.identityKind()).thenReturn("ADDRESS_ONLY");assertThat(address.decision()).isEqualTo("IDENTITY_REVIEW");
        for(var match:List.of(NaverPlaceCandidate.Match.CONFLICTED,NaverPlaceCandidate.Match.UNVERIFIABLE)){
            var region=new Article();when(region.candidate.regionMatch()).thenReturn(match);assertThat(region.decision()).isEqualTo("IDENTITY_REVIEW");
            var floor=new Article();when(floor.candidate.floorUnitMatch()).thenReturn(new NaverPlaceCandidate.FloorUnitMatch(match,NaverPlaceCandidate.Match.NOT_CONSTRAINED));assertThat(floor.decision()).isEqualTo("IDENTITY_REVIEW");
        }
        var limit=new Article();when(limit.lookup.rejectionReasonCounts()).thenReturn(new NaverPlaceCandidateResolutionResponse.RejectionReasonCounts(0,0,0,0,0,0,1));assertThat(limit.decision()).isEqualTo("IDENTITY_REVIEW");
        var diagnostic=new Article();when(diagnostic.lookup.diagnostic()).thenReturn(mock(PlaceProviderDiagnostic.class));assertThat(diagnostic.decision()).isEqualTo("IDENTITY_REVIEW");
        var unknown=new Article();when(unknown.projection.contextStatus()).thenReturn("FAILED");assertThat(unknown.decision()).isEqualTo("PARTIAL_RESULT");
    }
}
