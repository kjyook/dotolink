package com.pinpop.savedplacecard.domain;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Bounded, trusted persistence projection. Request-local proof fields cannot be represented here. */
public record SavedPlaceCardBatch(
		UUID ownerId,
		Source source,
		List<Selection> selections,
		byte[] idempotencyDigest,
		byte[] requestFingerprint,
		SourceContextReference sourceContextReference, boolean userConfirmedRoute,
        java.util.Map<Integer, SourceInformationChoice> sourceInformationChoices, MapAuthority mapAuthority) {

    public SavedPlaceCardBatch(UUID ownerId, Source source,List<Selection> selections,byte[] key,byte[] fingerprint,
            SourceContextReference reference,boolean privateRoute,java.util.Map<Integer,SourceInformationChoice> choices) {
        this(ownerId,source,selections,key,fingerprint,reference,privateRoute,choices,null);
    }
    /** Transient digest-only map authority; no raw token or query reaches persistence. */
    public record MapAuthority(String resultId,byte[] proofDigest) {
        public MapAuthority{Objects.requireNonNull(resultId);proofDigest=digestCopy(proofDigest,"proofDigest");}
        @Override public byte[] proofDigest(){return proofDigest.clone();}
        @Override public String toString(){return "MapAuthority[redacted]";}
    }

    public SavedPlaceCardBatch(UUID ownerId, Source source, List<Selection> selections, byte[] idempotencyDigest,
            byte[] requestFingerprint, SourceContextReference reference, boolean userConfirmedRoute) {
        this(ownerId, source, selections, idempotencyDigest, requestFingerprint, reference, userConfirmedRoute, java.util.Map.of());
    }

    public SavedPlaceCardBatch(UUID ownerId, Source source, List<Selection> selections,
            byte[] idempotencyDigest, byte[] requestFingerprint, SourceContextReference reference) {
        this(ownerId, source, selections, idempotencyDigest, requestFingerprint, reference, false);
    }

	public SavedPlaceCardBatch(
			UUID ownerId,
			Source source,
			List<Selection> selections,
			byte[] idempotencyDigest,
			byte[] requestFingerprint) {
		this(ownerId, source, selections, idempotencyDigest, requestFingerprint, null);
	}

	private static final Pattern DIRECT_INSTAGRAM_PATH = Pattern.compile(
			"/(p|reel|reels)/[A-Za-z0-9_-]{5,64}/");

	private static final Set<String> INSTAGRAM_HOSTS =
			Set.of("instagram.com", "www.instagram.com", "m.instagram.com");

	public SavedPlaceCardBatch {
        sourceInformationChoices = java.util.Map.copyOf(sourceInformationChoices);
        if (!userConfirmedRoute && !sourceInformationChoices.isEmpty()) throw new IllegalArgumentException("legacy choice");
		Objects.requireNonNull(ownerId, "ownerId");
		Objects.requireNonNull(source, "source");
        if("KAKAO_MAP".equals(source.platform())) {
            if(mapAuthority==null||userConfirmedRoute||sourceContextReference!=null||!sourceInformationChoices.isEmpty()||selections==null||selections.size()!=1)
                throw new IllegalArgumentException("invalid map batch");
            var selected=selections.getFirst();
            if(selected.userConfirmed()!=null||!"MANUAL_USER_SELECTED".equals(selected.sourceOrigin())||!mapAuthority.resultId().endsWith(":place:"+selected.providerPlaceId())
                ||!source.normalizedUrl().equals(selected.placeUrl())||!java.security.MessageDigest.isEqual(requestFingerprint,MapPlaceVisitDigests.mapSaveHashedProof(ownerId,mapAuthority.resultId(),mapAuthority.proofDigest())))
                throw new IllegalArgumentException("invalid map batch authority");
        } else if(mapAuthority!=null) throw new IllegalArgumentException("unexpected map authority");
		Objects.requireNonNull(selections, "selections");
		selections = List.copyOf(selections);
		if (selections.isEmpty() || selections.size() > 10) {
			throw new IllegalArgumentException("selections must contain between one and ten values");
		}
		idempotencyDigest = digestCopy(idempotencyDigest, "idempotencyDigest");
		requestFingerprint = digestCopy(requestFingerprint, "requestFingerprint");
        if (!userConfirmedRoute && selections.stream().anyMatch(s -> s.userConfirmed() != null))
            throw new IllegalArgumentException("Private selection requires mixed route");
		boolean v2 = sourceContextReference != null;
		if (selections.stream().anyMatch(selection ->
				selection.sourceOrigin() == null && (selection.placeContextId() != null) != v2)) {
			throw new IllegalArgumentException(
					"source context reference and selection context IDs must share mode");
		}
	}

	@Override
	public byte[] idempotencyDigest() {
		return this.idempotencyDigest.clone();
	}

	@Override
	public byte[] requestFingerprint() {
		return this.requestFingerprint.clone();
	}

	@Override
	public String toString() {
		return "SavedPlaceCardBatch[fields=<redacted>]";
	}

	public record Source(
			String normalizedUrl,
			String platform,
			String resolvedContentType,
			Preview preview) {

		public Source {
			Objects.requireNonNull(normalizedUrl, "normalizedUrl");
			Objects.requireNonNull(platform, "platform");
			Objects.requireNonNull(resolvedContentType, "resolvedContentType");
			if("KAKAO_MAP".equals(platform)) {
                if(!"PLACE".equals(resolvedContentType)||preview!=null||!normalizedUrl.matches("https://place[.]map[.]kakao[.]com/[1-9][0-9]{0,31}"))
                    throw new IllegalArgumentException("invalid map source");
            } else {
                requireCanonicalInstagramUrl(normalizedUrl);
                if (preview != null && isTikTokPreviewHost(URI.create(preview.url()).getHost())) throw invalidUrl();
            }
		}

		@Override
		public String toString() {
			return "Source[fields=<redacted>]";
		}
	}

	public record Preview(String url, Instant observedAt, long observedAtEpochSecond,
			String retentionClass) {

		public Preview {
			Objects.requireNonNull(url, "url");
			Objects.requireNonNull(observedAt, "observedAt");
			Objects.requireNonNull(retentionClass, "retentionClass");
			requireValidatedPreviewUrl(url);
		}

		@Override
		public String toString() {
			return "Preview[fields=<redacted>]";
		}
	}

	public record Selection(
			int ordinal,
			String provider,
			String providerPlaceId,
			Instant providerObservedAt,
			long providerObservedAtEpochSecond,
			int handoffSnapshotRevision,
			String placeName,
			String categoryName,
			String categoryGroupCode,
			String categoryGroupName,
			String phone,
			String addressName,
			String roadAddressName,
			BigDecimal longitude,
			BigDecimal latitude,
			String placeUrl,
			String captionPlaceName,
			byte[] observationDigest,
            String placeContextId,
            String sourceOrigin,
            SourceContextReference sourceContextReference, UserConfirmedPlace userConfirmed) {

        public Selection(int ordinal, String provider, String providerPlaceId, Instant providerObservedAt,
                long providerObservedAtEpochSecond, int handoffSnapshotRevision, String placeName,
                String categoryName, String categoryGroupCode, String categoryGroupName, String phone,
                String addressName, String roadAddressName, BigDecimal longitude, BigDecimal latitude,
                String placeUrl, String captionPlaceName, byte[] observationDigest, String placeContextId,
                String sourceOrigin, SourceContextReference reference) {
            this(ordinal, provider, providerPlaceId, providerObservedAt, providerObservedAtEpochSecond,
                handoffSnapshotRevision, placeName, categoryName, categoryGroupCode, categoryGroupName, phone,
                addressName, roadAddressName, longitude, latitude, placeUrl, captionPlaceName, observationDigest,
                placeContextId, sourceOrigin, reference, null);
        }
        public static Selection userConfirmed(int ordinal, UserConfirmedPlace place) {
            return new Selection(ordinal, null, null, null, 0, 0, null, null, null, null, null,
                null, null, null, null, null, null, null, null, "USER_CONFIRMED", null, Objects.requireNonNull(place));
        }
        public Selection withOrdinal(int ordinal) {
            return new Selection(ordinal, provider, providerPlaceId, providerObservedAt, providerObservedAtEpochSecond,
                handoffSnapshotRevision, placeName, categoryName, categoryGroupCode, categoryGroupName, phone,
                addressName, roadAddressName, longitude, latitude, placeUrl, captionPlaceName, observationDigest,
                placeContextId, sourceOrigin, sourceContextReference, userConfirmed);
        }
        public Selection(int ordinal, String provider, String providerPlaceId, Instant providerObservedAt,
                long providerObservedAtEpochSecond, int handoffSnapshotRevision, String placeName,
                String categoryName, String categoryGroupCode, String categoryGroupName, String phone,
                String addressName, String roadAddressName, BigDecimal longitude, BigDecimal latitude,
                String placeUrl, String captionPlaceName, byte[] observationDigest, String placeContextId) {
            this(ordinal, provider, providerPlaceId, providerObservedAt, providerObservedAtEpochSecond,
                    handoffSnapshotRevision, placeName, categoryName, categoryGroupCode, categoryGroupName,
                    phone, addressName, roadAddressName, longitude, latitude, placeUrl, captionPlaceName,
                    observationDigest, placeContextId, null, null);
        }

        public Selection(
				int ordinal,
				String provider,
				String providerPlaceId,
				Instant providerObservedAt,
				long providerObservedAtEpochSecond,
				int handoffSnapshotRevision,
				String placeName,
				String categoryName,
				String categoryGroupCode,
				String categoryGroupName,
				String phone,
				String addressName,
				String roadAddressName,
				BigDecimal longitude,
				BigDecimal latitude,
				String placeUrl,
				String captionPlaceName,
				byte[] observationDigest) {
			this(ordinal, provider, providerPlaceId, providerObservedAt,
					providerObservedAtEpochSecond, handoffSnapshotRevision, placeName,
					categoryName, categoryGroupCode, categoryGroupName, phone, addressName,
					roadAddressName, longitude, latitude, placeUrl, captionPlaceName,
					observationDigest, null);
		}

        public Selection {
            if (userConfirmed != null) {
                if (!"USER_CONFIRMED".equals(sourceOrigin) || provider != null || providerPlaceId != null
                    || providerObservedAt != null || providerObservedAtEpochSecond != 0 || handoffSnapshotRevision != 0
                    || placeName != null || categoryName != null || categoryGroupCode != null || categoryGroupName != null
                    || phone != null || addressName != null || roadAddressName != null || longitude != null
                    || latitude != null || placeUrl != null || captionPlaceName != null || observationDigest != null
                    || placeContextId != null || sourceContextReference != null) throw new IllegalArgumentException("Private selection contains provider data");
            } else {
			Objects.requireNonNull(provider, "provider");
			Objects.requireNonNull(providerPlaceId, "providerPlaceId");
			Objects.requireNonNull(providerObservedAt, "providerObservedAt");
			Objects.requireNonNull(placeName, "placeName");
			Objects.requireNonNull(longitude, "longitude");
			Objects.requireNonNull(latitude, "latitude");
			Objects.requireNonNull(placeUrl, "placeUrl");
            if (sourceOrigin == null || "AUTO_CONTEXT".equals(sourceOrigin)) {
                Objects.requireNonNull(captionPlaceName, "captionPlaceName");
            } else if ("ADDRESS_ONLY".equals(sourceOrigin)) {
                if (captionPlaceName != null || placeContextId == null || sourceContextReference == null)
                    throw new IllegalArgumentException("invalid address-only source");
            } else if ("MANUAL_USER_SELECTED".equals(sourceOrigin)) {
                boolean absent = captionPlaceName == null && placeContextId == null && sourceContextReference == null;
                boolean matched = captionPlaceName != null && !captionPlaceName.isBlank()
                        && placeContextId != null && sourceContextReference != null;
                if (!absent && !matched) throw new IllegalArgumentException("partial manual context");
            } else throw new IllegalArgumentException("invalid source origin");
			if (placeContextId != null && !placeContextId.matches("pc-(?:[1-9]|10)")) {
				throw new IllegalArgumentException("placeContextId must be pc-1..pc-10");
			}
			requireExactKakaoPlaceUrl(placeUrl, providerPlaceId);
			observationDigest = digestCopy(observationDigest, "observationDigest");
            }
		}

		@Override
		public byte[] observationDigest() {
			return this.observationDigest == null ? null : this.observationDigest.clone();
		}

		@Override
		public String toString() {
			return "Selection[fields=<redacted>]";
		}
	}

	public record SourceContextReference(
			UUID snapshotId,
			byte[] sourceContentSha256,
			byte[] extractionContractSha256,
			byte[] extractionOutputSha256) {

		public SourceContextReference {
			Objects.requireNonNull(snapshotId, "snapshotId");
			sourceContentSha256 = digestCopy(sourceContentSha256, "sourceContentSha256");
			extractionContractSha256 = digestCopy(
					extractionContractSha256, "extractionContractSha256");
			extractionOutputSha256 = digestCopy(
					extractionOutputSha256, "extractionOutputSha256");
		}

		@Override
		public byte[] sourceContentSha256() {
			return this.sourceContentSha256.clone();
		}

		@Override
		public byte[] extractionContractSha256() {
			return this.extractionContractSha256.clone();
		}

		@Override
		public byte[] extractionOutputSha256() {
			return this.extractionOutputSha256.clone();
		}

		@Override
		public String toString() {
			return "SourceContextReference[fields=<redacted>]";
		}
	}

	public static boolean digestEquals(byte[] left, byte[] right) {
		return Arrays.equals(left, right);
	}

	private static byte[] digestCopy(byte[] digest, String field) {
		Objects.requireNonNull(digest, field);
		if (digest.length != 32) {
			throw new IllegalArgumentException(field + " must contain 32 bytes");
		}
		return digest.clone();
	}

	private static void requireCanonicalInstagramUrl(String value) {
		try {
			URI uri = new URI(value);
			String host = uri.getHost() == null
					? null : uri.getHost().toLowerCase(Locale.ROOT);
			if (!uri.isAbsolute() || uri.isOpaque() || !"https".equals(uri.getScheme())
					|| !INSTAGRAM_HOSTS.contains(host) || uri.getRawUserInfo() != null
					|| uri.getPort() != -1 || uri.getRawQuery() != null
					|| uri.getRawFragment() != null || uri.getRawPath() == null
					|| !DIRECT_INSTAGRAM_PATH.matcher(uri.getRawPath()).matches()
					|| !value.equals("https://" + host + uri.getRawPath())) {
				throw invalidUrl();
			}
		}
		catch (URISyntaxException exception) {
			throw invalidUrl();
		}
	}

	private static void requireValidatedPreviewUrl(String value) {
		try {
			URI uri = new URI(value);
			String host = uri.getHost();
			String path = uri.getRawPath();
			String normalizedHost = host == null ? null : host.toLowerCase(Locale.ROOT);
			if (!uri.isAbsolute() || uri.isOpaque()
					|| !"https".equalsIgnoreCase(uri.getScheme())
					|| uri.getRawUserInfo() != null || uri.getRawFragment() != null
					|| (uri.getPort() != -1 && uri.getPort() != 443)
					|| host == null || !host.chars().allMatch(character -> character < 128)
					|| host.endsWith(".") || uri.getRawAuthority() == null
					|| uri.getRawAuthority().contains("%")
					|| (!allowedPreviewHost(normalizedHost) && !isTikTokPreviewHost(normalizedHost))
                    || path == null || (path.isEmpty() ? !isTikTokPreviewHost(normalizedHost) : path.charAt(0) != '/')) {
				throw invalidUrl();
			}
		}
		catch (URISyntaxException exception) {
			throw invalidUrl();
		}
	}

    private static boolean isTikTokPreviewHost(String host) {
        if (host == null) return false;
        return host.equalsIgnoreCase("p16-common-sign.tiktokcdn.com") || host.equalsIgnoreCase("p19-common-sign.tiktokcdn.com")
                || host.toLowerCase(Locale.ROOT).matches("[a-z0-9-]+(?:[.][a-z0-9-]+)*[.]tiktokcdn-(?:eu|us)[.]com");
    }

	private static boolean allowedPreviewHost(String host) {
		return host != null && (host.equals("cdninstagram.com")
				|| host.endsWith(".cdninstagram.com")
				|| host.equals("fbcdn.net") || host.endsWith(".fbcdn.net"));
	}

	private static void requireExactKakaoPlaceUrl(String value, String providerPlaceId) {
		try {
			URI uri = new URI(value);
			if (!uri.isAbsolute() || uri.isOpaque() || !"https".equals(uri.getScheme())
					|| !"place.map.kakao.com".equals(uri.getHost())
					|| uri.getRawUserInfo() != null || uri.getPort() != -1
					|| uri.getRawQuery() != null || uri.getRawFragment() != null
					|| !("/" + providerPlaceId).equals(uri.getRawPath())) {
				throw invalidUrl();
			}
		}
		catch (URISyntaxException exception) {
			throw invalidUrl();
		}
	}

	private static IllegalArgumentException invalidUrl() {
		return new IllegalArgumentException("trusted URL is outside the persistence contract");
	}
}
