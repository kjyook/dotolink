package com.pinpop.extractionjob.application.port.out;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Fenced persistence boundary for direct APNs delivery attempts. */
public interface ExtractionPushDeliveryStore {

	List<Lease> claim(int limit);
	/** Revalidate current Job, device and lease immediately before external dispatch. */
	boolean dispatchable(Lease lease);

	void accepted(Lease lease);

	void retry(Lease lease, Instant dueAt);

	void failed(Lease lease);

	void invalidateDevice(Lease lease);

	record Lease(UUID deliveryId, UUID leaseToken, UUID ownerId, UUID sessionId,
			UUID jobId, long notificationRevision, UUID deviceId, long deviceGeneration,
			String eventType, String deviceToken, String resumeId, String environment,
			String bundleId, UUID apnsId, String collapseId, int attemptCount,
			Instant expiresAt,boolean existingOnly) {
        public Lease(UUID delivery,UUID lease,UUID owner,UUID session,UUID job,long revision,UUID device,long generation,String event,String token,String resume,String environment,String bundle,UUID apns,String collapse,int attempts,Instant expiry){this(delivery,lease,owner,session,job,revision,device,generation,event,token,resume,environment,bundle,apns,collapse,attempts,expiry,false);}
    }
}
