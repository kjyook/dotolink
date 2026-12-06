package com.pinpop.auth.application.port.in.maintenance;

/** Resumable row-at-a-time PII key rotation reconstructed from persisted key IDs. */
public interface RekeyAuthPiiUseCase {

	boolean rekeyOneIdentity();

	boolean rekeyOneProfile();
}
