package com.pinpop.extractionjob.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** The only five purpose-specific encrypted-column AAD shapes in V11. */
public final class ExtractionEnvelopeAad {

	private ExtractionEnvelopeAad() {
	}

	public static byte[] jobUrl(UUID ownerId, UUID jobId, ExtractionJobOperation operation,
			UUID clientRequestId) {
		return CanonicalSlotFrame.encodeNonNull("pinpop.extraction-job.url.v1",
				id(ownerId), id(jobId), Objects.requireNonNull(operation).name(),
				id(clientRequestId));
	}

	public static byte[] result(UUID ownerId, UUID jobId, long resultRevision,
			byte[] resultDigest, UUID sourceContextSnapshotId) {
		return CanonicalSlotFrame.encodeNonNull(
				"pinpop.extraction-job.result-envelope.v1", id(ownerId), id(jobId),
				positive(resultRevision), ExtractionJobRequestDigests.lowercaseHex(width32(resultDigest)),
				id(sourceContextSnapshotId));
	}

    public static byte[] jobUrl(UUID ownerId, UUID jobId, ExtractionJobOperation operation, UUID clientRequestId,
            ExtractionResultProfile profile) {
        return profile == ExtractionResultProfile.LEGACY_V1 ? jobUrl(ownerId, jobId, operation, clientRequestId)
                : CanonicalSlotFrame.encodeNonNull("pinpop.extraction-job.url.v2", profile.name(), id(ownerId), id(jobId), operation.name(), id(clientRequestId));
    }
    public static byte[] qualityResult(UUID ownerId, UUID jobId, long revision, byte[] digest, UUID snapshot) {
        return CanonicalSlotFrame.encode(java.util.Arrays.asList("pinpop.extraction-job.result-envelope.v2", "QUALITY_V2", id(ownerId), id(jobId),
                positive(revision), ExtractionJobRequestDigests.lowercaseHex(width32(digest)), snapshot == null ? null : id(snapshot)));
    }

    public static byte[] naverResult(UUID owner, UUID job, long revision, byte[] digest, UUID snapshot, UUID epoch,
            String sourcePlatform) {
        return switch (sourcePlatform) {
            case "INSTAGRAM" -> naverResult(owner, job, revision, digest, snapshot, epoch);
            case "TIKTOK" -> {
                if (snapshot != null) throw new IllegalArgumentException("TikTok results cannot reference a source snapshot");
                yield CanonicalSlotFrame.encodeNonNull("pinpop.extraction-job.result-envelope.naver.tiktok.v1",
                        "NAVER_V1", id(owner), id(job), positive(revision),
                        ExtractionJobRequestDigests.lowercaseHex(width32(digest)), id(epoch));
            }
            default -> throw new IllegalArgumentException("Invalid extraction source platform");
        };
    }

    public static byte[] naverResult(UUID owner, UUID job, long revision, byte[] digest, UUID snapshot, UUID epoch,
            String sourcePlatform, Instant expiry) {
        if (!"YOUTUBE".equals(sourcePlatform)) return naverResult(owner, job, revision, digest, snapshot, epoch, sourcePlatform);
        if (snapshot != null) throw new IllegalArgumentException("YouTube results cannot reference a source snapshot");
        return CanonicalSlotFrame.encodeNonNull("pinpop.extraction-job.result-envelope.naver.youtube.v1",
                "NAVER_V1", id(owner), id(job), positive(revision), ExtractionJobRequestDigests.lowercaseHex(width32(digest)),
                id(epoch), Objects.requireNonNull(expiry).toString());
    }

    public static byte[] naverResult(UUID owner,UUID job,long revision,byte[] digest,UUID snapshot,UUID epoch) {
        return CanonicalSlotFrame.encode(java.util.Arrays.asList("pinpop.extraction-job.result-envelope.naver.v1","NAVER_V1",id(owner),id(job),
                positive(revision),ExtractionJobRequestDigests.lowercaseHex(width32(digest)),snapshot==null?null:id(snapshot),id(epoch)));
    }

	public static byte[] grantReplay(UUID ownerId, UUID grantRowId, UUID installationId,
			UUID installationGeneration, long grantGeneration, UUID clientRequestId) {
		return CanonicalSlotFrame.encodeNonNull(
				"pinpop.native-share-grant.replay-envelope.v1", id(ownerId), id(grantRowId),
				id(installationId), id(installationGeneration), positive(grantGeneration),
				id(clientRequestId));
	}

	public static byte[] deviceToken(UUID ownerId, UUID deviceRegistrationId,
			UUID installationId, UUID installationGeneration, long clientGeneration,
			String environment, String bundleId) {
		return CanonicalSlotFrame.encodeNonNull(
				"pinpop.native-notification-device.token.v1", id(ownerId),
				id(deviceRegistrationId), id(installationId), id(installationGeneration),
				positive(clientGeneration), Objects.requireNonNull(environment),
				Objects.requireNonNull(bundleId));
	}

	public static byte[] pushResume(UUID ownerId, UUID deliveryId, UUID jobId,
			long notificationRevision, UUID deviceRegistrationId, long deviceGeneration) {
		return CanonicalSlotFrame.encodeNonNull("pinpop.extraction-push.resume.v1",
				id(ownerId), id(deliveryId), id(jobId), positive(notificationRevision),
				id(deviceRegistrationId), positive(deviceGeneration));
	}

	private static String id(UUID value) {
		return Objects.requireNonNull(value, "UUID").toString();
	}

	private static String positive(long value) {
		if (value < 1 || value > 9_007_199_254_740_991L) {
			throw new IllegalArgumentException("generation/revision out of range");
		}
		return Long.toString(value);
	}

	private static byte[] width32(byte[] value) {
		if (value == null || value.length != 32) {
			throw new IllegalArgumentException("digest must be 32 bytes");
		}
		return value;
	}
}
