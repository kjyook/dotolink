package com.pinpop.extractionjob.application.service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

import com.pinpop.extractionjob.application.port.out.ExtractionDigestKeys;
import com.pinpop.extractionjob.application.port.out.ExtractionJobStore.Cursor;
import com.pinpop.extractionjob.domain.CanonicalSlotFrame;
import com.pinpop.extractionjob.domain.ExtractionJobRequestDigests;

/** Owner-bound authenticated keyset cursor; no query or identifier is trusted from plaintext. */
public final class ExtractionJobCursorCodec {

	private static final String PURPOSE = "pinpop.extraction-job.cursor.v1";
	private final ExtractionDigestKeys keys;
	private final Query query;

	public enum Query { JOBS_BY_CREATED_AT, NOTIFICATIONS_BY_OCCURRED_AT }
    public static final class EpochExpired extends IllegalArgumentException { public EpochExpired(){super("cursor data epoch expired");} }

	public ExtractionJobCursorCodec(ExtractionDigestKeys keys, Query query) {
		this.keys = java.util.Objects.requireNonNull(keys, "keys");
		this.query = java.util.Objects.requireNonNull(query, "query");
	}

	public String encode(UUID ownerId,Cursor cursor){return encode(ownerId,cursor,null);}
    public String encode(UUID ownerId, Cursor cursor,String context) {
		String keyId = this.keys.activeKeyId();
        if(context!=null&&!epochContext(context))throw new IllegalArgumentException("invalid cursor context");
		String payload = (context==null?"":context+"|")+cursor.createdAt().toString() + "." + cursor.jobId();
		byte[] tag = tag(keyId, ownerId, payload,context);
		return keyId + "." + Base64.getUrlEncoder().withoutPadding()
				.encodeToString(payload.getBytes(StandardCharsets.US_ASCII)) + "."
				+ Base64.getUrlEncoder().withoutPadding().encodeToString(tag);
	}

	public Cursor decode(UUID ownerId,String value){return decode(ownerId,value,null);}
    public Cursor decode(UUID ownerId, String value,String context) {
		if (value == null || value.length() > 4_096) {
			throw new IllegalArgumentException("invalid cursor");
		}
		String[] segments = value.split("\\.", -1);
		if (segments.length != 3 || !segments[0].matches("[a-z0-9][a-z0-9_-]{0,31}")) {
			throw new IllegalArgumentException("invalid cursor");
		}
		try {
			String payload = new String(Base64.getUrlDecoder().decode(segments[1]),
					StandardCharsets.US_ASCII);
            String signedContext=null;
            int contextEnd=payload.indexOf('|');
            if(contextEnd>=0){signedContext=payload.substring(0,contextEnd);if(!epochContext(signedContext))throw new IllegalArgumentException("invalid cursor context");}
			byte[] supplied = Base64.getUrlDecoder().decode(segments[2]);
			if (!ExtractionJobRequestDigests.constantTimeEquals(
					tag(segments[0], ownerId, payload,signedContext), supplied)) {
				throw new IllegalArgumentException("invalid cursor");
			}
            if(!java.util.Objects.equals(context,signedContext)){
                if (!projectionSuffix(context).equals(projectionSuffix(signedContext)))
                    throw new IllegalArgumentException("invalid cursor projection");
                if(context!=null&&epochContext(context))throw new EpochExpired();
                throw new IllegalArgumentException("invalid cursor context");
            }
            if(signedContext!=null)payload=payload.substring(contextEnd+1);
			int separator = payload.lastIndexOf('.');
			if (separator < 1) throw new IllegalArgumentException("invalid cursor");
			return new Cursor(Instant.parse(payload.substring(0, separator)),
					UUID.fromString(payload.substring(separator + 1)));
		}
        catch(EpochExpired expired){throw expired;}
		catch (RuntimeException exception) {
			throw new IllegalArgumentException("invalid cursor", exception);
		}
	}

    private static boolean epochContext(String value){
        if (value == null || !value.startsWith("NAVER_V1:") || value.length() - projectionSuffix(value).length() != 45) return false;
        String epoch = value.substring(9, 45);
        try{return UUID.fromString(epoch).toString().equals(epoch);}catch(IllegalArgumentException invalid){return false;}
    }
    private static String projectionSuffix(String context) {
        if (context == null) return "";
        if (context.endsWith(":tiktok-v1")) return ":tiktok-v1";
        return context.endsWith(":social-v2") ? ":social-v2" : "";
    }

	private byte[] tag(String keyId, UUID ownerId, String payload,String context) {
		return hmac(this.keys.key(keyId), CanonicalSlotFrame.encodeNonNull(
				context==null?PURPOSE:PURPOSE+":"+context, this.query.name(), ownerId.toString(), payload));
	}

	private static byte[] hmac(byte[] key, byte[] input) {
		try {
			javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
			mac.init(new javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"));
			return mac.doFinal(input);
		}
		catch (java.security.GeneralSecurityException exception) {
			throw new IllegalStateException(exception);
		}
	}
}
