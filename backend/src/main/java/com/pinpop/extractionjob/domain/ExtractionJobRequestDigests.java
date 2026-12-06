package com.pinpop.extractionjob.domain;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.extraction.application.port.in.YoutubeVideoUrl;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Purpose-separated caller-wire and effective-input HMAC material. */
public final class ExtractionJobRequestDigests {

	public static final String CALLER_PURPOSE = "pinpop.extraction-job.caller-request.v1";
	public static final String EFFECTIVE_PURPOSE = "pinpop.extraction-job.effective-input.v1";
    public static final String YOUTUBE_ASK_POLICY_VERSION = "youtube-ask-v1";

	private ExtractionJobRequestDigests() {
	}

	public static byte[] caller(byte[] key, CallerInput input) {
        return caller(key, input, false);
    }

    public static byte[] caller(byte[] key, CallerInput input, boolean tiktokContract) {
        return caller(key, input, SocialSourceContract.tiktok(tiktokContract));
    }

    public static byte[] caller(byte[] key, CallerInput input, SocialSourceContract contract) {
		Objects.requireNonNull(input, "input");
		return hmac(key, CanonicalSlotFrame.encode(Arrays.asList(
				purpose(CALLER_PURPOSE, input.resultProfile(), input.hybridCompletion()) + (contract.wire() == null ? "" : ":" + contract.wire()),
				canonical(input.ownerId()),
				canonical(input.clientRequestId()),
				input.operation().name(),
				canonicalNullable(input.parentJobId()),
				input.submittedUrl(),
				canonicalNullable(input.submittedDeviceRegistrationId()),
				canonicalNullable(input.presentedGrantRowId()),
				input.presentedGrantGeneration() == null
						? null : Long.toString(input.presentedGrantGeneration()))));
	}

	public static byte[] effective(byte[] key, EffectiveInput input) {
        return effective(key, input, false);
    }

    public static byte[] effective(byte[] key, EffectiveInput input, boolean tiktokContract) {
        return effective(key, input, SocialSourceContract.tiktok(tiktokContract));
    }

    public static byte[] effective(byte[] key, EffectiveInput input, SocialSourceContract contract) {
		Objects.requireNonNull(input, "input");
		String policy = contract.includesYoutube() && YoutubeVideoUrl.parseCanonical(input.normalizedUrl()).isPresent()
				? ":" + YOUTUBE_ASK_POLICY_VERSION : "";
		return hmac(key, CanonicalSlotFrame.encode(Arrays.asList(
				purpose(EFFECTIVE_PURPOSE, input.resultProfile(), input.hybridCompletion())
						+ (contract.wire() == null ? "" : ":" + contract.wire()) + policy,
				canonical(input.ownerId()),
				canonical(input.clientRequestId()),
				input.operation().name(),
				canonicalNullable(input.parentJobId()),
				input.normalizedUrl(),
				canonicalNullable(input.frozenDeviceRegistrationId()),
				input.frozenDeviceGeneration() == null
						? null : Long.toString(input.frozenDeviceGeneration()),
				canonicalNullable(input.frozenGrantRowId()),
				input.frozenGrantGeneration() == null
						? null : Long.toString(input.frozenGrantGeneration()))));
	}

    private static String purpose(String legacy, ExtractionResultProfile profile, boolean hybrid) {
        if (hybrid && profile != ExtractionResultProfile.NAVER_V1) throw new IllegalArgumentException("hybrid profile");
        return hybrid ? legacy + ":NAVER_V1:hybrid-v1" : profile == ExtractionResultProfile.LEGACY_V1 ? legacy : legacy + ":" + profile.name();
    }

	public static boolean constantTimeEquals(byte[] first, byte[] second) {
		return first != null && second != null && java.security.MessageDigest.isEqual(first, second);
	}

	public static String lowercaseHex(byte[] bytes) {
		return HexFormat.of().formatHex(bytes);
	}

	private static byte[] hmac(byte[] key, byte[] message) {
		if (key == null || key.length != 32) {
			throw new IllegalArgumentException("digest key must be exactly 32 bytes");
		}
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(key, "HmacSHA256"));
			return mac.doFinal(message);
		}
		catch (GeneralSecurityException exception) {
			throw new IllegalStateException("HmacSHA256 unavailable", exception);
		}
	}

	private static String canonical(UUID value) {
		return Objects.requireNonNull(value, "UUID").toString();
	}

	private static String canonicalNullable(UUID value) {
		return value == null ? null : value.toString();
	}

	public record CallerInput(
			UUID ownerId,
			UUID clientRequestId,
			ExtractionJobOperation operation,
			UUID parentJobId,
			String submittedUrl,
			UUID submittedDeviceRegistrationId,
			UUID presentedGrantRowId,
			Long presentedGrantGeneration, ExtractionResultProfile resultProfile, boolean hybridCompletion) {
        public CallerInput withHybrid(boolean hybrid){return new CallerInput(ownerId,clientRequestId,operation,parentJobId,submittedUrl,submittedDeviceRegistrationId,presentedGrantRowId,presentedGrantGeneration,resultProfile,hybrid);}
        public CallerInput(UUID owner,UUID request,ExtractionJobOperation operation,UUID parent,String url,UUID device,UUID grant,Long generation,ExtractionResultProfile profile){this(owner,request,operation,parent,url,device,grant,generation,profile,false);}
        public CallerInput(
			UUID ownerId,
			UUID clientRequestId,
			ExtractionJobOperation operation,
			UUID parentJobId,
			String submittedUrl,
			UUID submittedDeviceRegistrationId,
			UUID presentedGrantRowId,
			Long presentedGrantGeneration) {
            this(ownerId, clientRequestId, operation, parentJobId, submittedUrl, submittedDeviceRegistrationId, presentedGrantRowId, presentedGrantGeneration, ExtractionResultProfile.LEGACY_V1);
        }

	}

	public record EffectiveInput(
			UUID ownerId,
			UUID clientRequestId,
			ExtractionJobOperation operation,
			UUID parentJobId,
			String normalizedUrl,
			UUID frozenDeviceRegistrationId,
			Long frozenDeviceGeneration,
			UUID frozenGrantRowId,
			Long frozenGrantGeneration, ExtractionResultProfile resultProfile, boolean hybridCompletion) {
        public EffectiveInput withHybrid(boolean hybrid){return new EffectiveInput(ownerId,clientRequestId,operation,parentJobId,normalizedUrl,frozenDeviceRegistrationId,frozenDeviceGeneration,frozenGrantRowId,frozenGrantGeneration,resultProfile,hybrid);}
        public EffectiveInput(UUID owner,UUID request,ExtractionJobOperation operation,UUID parent,String url,UUID device,Long deviceGeneration,UUID grant,Long generation,ExtractionResultProfile profile){this(owner,request,operation,parent,url,device,deviceGeneration,grant,generation,profile,false);}
        public EffectiveInput(
			UUID ownerId,
			UUID clientRequestId,
			ExtractionJobOperation operation,
			UUID parentJobId,
			String normalizedUrl,
			UUID frozenDeviceRegistrationId,
			Long frozenDeviceGeneration,
			UUID frozenGrantRowId,
			Long frozenGrantGeneration) {
            this(ownerId, clientRequestId, operation, parentJobId, normalizedUrl, frozenDeviceRegistrationId, frozenDeviceGeneration, frozenGrantRowId, frozenGrantGeneration, ExtractionResultProfile.LEGACY_V1);
        }

	}
}
