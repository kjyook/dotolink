package com.pinpop.placeresolution.application.service.proof;

/** Dormant proof-v2 issuer selected only by the public v2 work. */
@FunctionalInterface
public interface PlaceSaveProofV2Issuer {

	PlaceSaveProofIssueResult issueV2(PlaceSaveProofClaimsV2.Input input);
}
