package com.pinpop.placeresolution.application.port.in;

/**
 * Opens one server-issued, client-held place save handoff without trusting client-supplied place
 * or source fields.
 */
@FunctionalInterface
public interface VerifyPlaceSaveProofUseCase {

	VerifyPlaceSaveProofResult verify(VerifyPlaceSaveProofCommand command);
}
