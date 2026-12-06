package com.pinpop.placeresolution.application.service.proof;

/** Local-only issuer used by the Place Resolution response composition in the next work item. */
@FunctionalInterface
public interface PlaceSaveProofIssuer {

	PlaceSaveProofIssueResult issue(PlaceSaveProofClaims.Input input);
}
