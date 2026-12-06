package com.pinpop.savedplacecard.application.port.in.query;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public final class SavedPlaceCardQueryTypes {

	private SavedPlaceCardQueryTypes() {
	}

	public enum RegionCode {
		SEOUL, BUSAN, DAEGU, INCHEON, GWANGJU, DAEJEON, ULSAN, SEJONG,
		GYEONGGI, GANGWON, CHUNGBUK, CHUNGNAM, JEONBUK, JEONNAM,
		GYEONGBUK, GYEONGNAM, JEJU
	}

	public enum RegionStatus {
		AVAILABLE,
		NOT_AVAILABLE
	}

	public enum RegionReason {
		ADDRESS_REGION_UNRECOGNIZED,
		ADDRESS_REGION_CONFLICT
	}

	public record Region(
			RegionStatus status,
			RegionCode code,
			String label,
			RegionReason reason) {
		public Region {
			Objects.requireNonNull(status, "status");
			if (status == RegionStatus.AVAILABLE) {
				Objects.requireNonNull(code, "code");
				Objects.requireNonNull(label, "label");
				if (reason != null) {
					throw new IllegalArgumentException("available region cannot have a reason");
				}
			}
			else if (code != null || label != null || reason == null) {
				throw new IllegalArgumentException("unavailable region shape is invalid");
			}
		}
	}

	public record Preview(String url, Instant observedAt, String retentionClass) {
		public Preview {
			Objects.requireNonNull(url, "url");
			Objects.requireNonNull(observedAt, "observedAt");
			if (!"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1".equals(retentionClass)) {
				throw new IllegalArgumentException("invalid retentionClass");
			}
		}
	}

	public enum SourcePlatform {
		INSTAGRAM,
        KAKAO_MAP
	}

	public enum ResolvedContentType {
		POST,
		REEL,
		UNKNOWN,
        PLACE
	}

	public record Source(
			UUID id,
			SourcePlatform platform,
			ResolvedContentType resolvedContentType,
			String openUrl,
			Preview preview,
			Instant linkedAt,
			boolean representative) {
		public Source {
			Objects.requireNonNull(id, "id");
			Objects.requireNonNull(platform, "platform");
			Objects.requireNonNull(resolvedContentType, "resolvedContentType");
			Objects.requireNonNull(openUrl, "openUrl");
			Objects.requireNonNull(linkedAt, "linkedAt");
		}
	}

	public record Category(String name, String groupCode, String groupName) {
	}

	public record Address(String lot, String road) {
	}

	public record DisplayAddress(String displayLabel, String road, String lot, String kind) {
        public DisplayAddress(String displayLabel, String road, String lot) { this(displayLabel, road, lot, "KAKAO"); }
        public DisplayAddress {
            if (!java.util.List.of("KAKAO", "USER_CONFIRMED").contains(kind) || kind.equals("USER_CONFIRMED") && (road != null || lot != null)) throw new IllegalArgumentException("Invalid collection address origin");
            if (kind.equals("USER_CONFIRMED")) com.pinpop.savedplacecard.domain.UserConfirmedPlace.text(displayLabel,1024,false);
        }
    }

	public record DisplayCategory(
			String displayLabel, String name, String groupCode, String groupName) {
	}

	public enum ThumbnailKind {
		SOURCE_PREVIEW
	}

	public record DetailThumbnail(ThumbnailKind kind, String url, String clickUrl) {
		public DetailThumbnail {
			Objects.requireNonNull(kind, "kind");
			Objects.requireNonNull(url, "url");
			Objects.requireNonNull(clickUrl, "clickUrl");
		}
	}

	public record ListThumbnail(ThumbnailKind kind, String url) {
		public ListThumbnail {
			Objects.requireNonNull(kind, "kind");
			Objects.requireNonNull(url, "url");
		}
	}

	public enum AvailabilityStatus {
		NOT_AVAILABLE
	}

	public enum AvailabilityReason {
		NOT_STORED
	}

	public record Unavailable(AvailabilityStatus status, AvailabilityReason reason) {
		public Unavailable {
			Objects.requireNonNull(status, "status");
			Objects.requireNonNull(reason, "reason");
		}
	}
}
