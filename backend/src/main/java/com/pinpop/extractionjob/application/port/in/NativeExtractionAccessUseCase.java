package com.pinpop.extractionjob.application.port.in;

import java.time.Instant;
import java.util.UUID;

/** Host and extension credential/device boundary for the async extraction feature. */
public interface NativeExtractionAccessUseCase {

	GrantResult issueGrant(IssueGrantCommand command);

	Reason revokeGrant(RevokeGrantCommand command);

	DeviceResult putDevice(PutDeviceCommand command);

	Reason deleteDevice(DeleteDeviceCommand command);

	GrantAuthentication authenticateGrant(String credential);

	record IssueGrantCommand(UUID ownerId, UUID sessionId, UUID installationId,
			UUID clientRequestId, UUID installationGeneration, long expectedGrantGeneration,
			UUID deviceRegistrationId) {}

	record RevokeGrantCommand(UUID ownerId, UUID sessionId, UUID installationId,
			UUID installationGeneration, long expectedGrantGeneration) {}

	record PutDeviceCommand(UUID ownerId, UUID sessionId, UUID installationId,
			UUID installationGeneration, long clientGeneration, String platform, String token,
			String environment, String bundleId, String permission, boolean hybridCompletion) {
        public PutDeviceCommand(UUID owner,UUID session,UUID installation,UUID installationGeneration,long generation,String platform,String token,String environment,String bundle,String permission){this(owner,session,installation,installationGeneration,generation,platform,token,environment,bundle,permission,false);}
    }

	record DeleteDeviceCommand(UUID ownerId, UUID sessionId, UUID installationId,
			UUID installationGeneration, long clientGeneration) {}

	sealed interface GrantResult permits GrantIssued, AccessRejected {}
	record GrantIssued(String grant, long generation, Instant expiresAt) implements GrantResult {}

	sealed interface DeviceResult permits DeviceRegistered, AccessRejected {}
	record DeviceRegistered(UUID deviceRegistrationId, long clientGeneration)
			implements DeviceResult {}

	record AccessRejected(Reason reason) implements GrantResult, DeviceResult {}

	sealed interface GrantAuthentication permits GrantAuthenticated, GrantDenied {}
	record GrantAuthenticated(UUID ownerId, UUID sessionId, UUID grantRowId,
			long grantGeneration, UUID boundDeviceId, Long boundDeviceGeneration)
			implements GrantAuthentication {}
	record GrantDenied(Reason reason) implements GrantAuthentication {}

	enum Reason {
		OK,
		REQUEST_INVALID,
		INGESTION_GRANT_INVALID,
		IDEMPOTENCY_CONFLICT,
		GRANT_REISSUE_REQUIRED,
		GRANT_GENERATION_CONFLICT,
		DEVICE_GENERATION_CONFLICT,
		DEVICE_BINDING_CONFLICT,
		NOT_FOUND,
		RATE_LIMITED,
		FEATURE_UNAVAILABLE
	}
}
