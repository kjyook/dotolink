package com.pinpop.savedplacecard.domain.query;

import java.util.Map;
import java.util.Objects;

public record SavedPlaceCardRegion(Status status, Code code, String label, Reason reason) {

	public static final String POLICY = "kakao-address-region-v1";

	private static final Map<String, Code> TOKENS = Map.ofEntries(
			Map.entry("서울", Code.SEOUL), Map.entry("서울특별시", Code.SEOUL),
			Map.entry("부산", Code.BUSAN), Map.entry("부산광역시", Code.BUSAN),
			Map.entry("대구", Code.DAEGU), Map.entry("대구광역시", Code.DAEGU),
			Map.entry("인천", Code.INCHEON), Map.entry("인천광역시", Code.INCHEON),
			Map.entry("광주", Code.GWANGJU), Map.entry("광주광역시", Code.GWANGJU),
			Map.entry("대전", Code.DAEJEON), Map.entry("대전광역시", Code.DAEJEON),
			Map.entry("울산", Code.ULSAN), Map.entry("울산광역시", Code.ULSAN),
			Map.entry("세종", Code.SEJONG), Map.entry("세종특별자치시", Code.SEJONG),
			Map.entry("경기", Code.GYEONGGI), Map.entry("경기도", Code.GYEONGGI),
			Map.entry("강원", Code.GANGWON), Map.entry("강원도", Code.GANGWON),
			Map.entry("강원특별자치도", Code.GANGWON),
			Map.entry("충북", Code.CHUNGBUK), Map.entry("충청북도", Code.CHUNGBUK),
			Map.entry("충남", Code.CHUNGNAM), Map.entry("충청남도", Code.CHUNGNAM),
			Map.entry("전북", Code.JEONBUK), Map.entry("전라북도", Code.JEONBUK),
			Map.entry("전북특별자치도", Code.JEONBUK),
			Map.entry("전남", Code.JEONNAM), Map.entry("전라남도", Code.JEONNAM),
			Map.entry("경북", Code.GYEONGBUK), Map.entry("경상북도", Code.GYEONGBUK),
			Map.entry("경남", Code.GYEONGNAM), Map.entry("경상남도", Code.GYEONGNAM),
			Map.entry("제주", Code.JEJU), Map.entry("제주도", Code.JEJU),
			Map.entry("제주특별자치도", Code.JEJU));

	public SavedPlaceCardRegion {
		Objects.requireNonNull(status, "status");
		if (status == Status.AVAILABLE) {
			Objects.requireNonNull(code, "code");
			if (!code.label().equals(label) || reason != null) {
				throw new IllegalArgumentException("invalid available region");
			}
		}
		else if (code != null || label != null || reason == null) {
			throw new IllegalArgumentException("invalid unavailable region");
		}
	}

	public static SavedPlaceCardRegion resolve(String roadAddress, String lotAddress) {
		Code road = code(roadAddress);
		Code lot = code(lotAddress);
		if (road != null && lot != null && road != lot) {
			return unavailable(Reason.ADDRESS_REGION_CONFLICT);
		}
		Code resolved = road != null ? road : lot;
		return resolved == null
				? unavailable(Reason.ADDRESS_REGION_UNRECOGNIZED)
				: new SavedPlaceCardRegion(
						Status.AVAILABLE, resolved, resolved.label(), null);
	}

	public static SavedPlaceCardRegion fromDatabase(String code, String reason) {
		if (code != null) {
			return new SavedPlaceCardRegion(
					Status.AVAILABLE, Code.valueOf(code), Code.valueOf(code).label(), null);
		}
		return unavailable(Reason.valueOf(reason));
	}

	private static SavedPlaceCardRegion unavailable(Reason reason) {
		return new SavedPlaceCardRegion(Status.NOT_AVAILABLE, null, null, reason);
	}

	private static Code code(String address) {
		if (address == null) {
			return null;
		}
		int separator = address.indexOf(' ');
		String token = separator < 0 ? address : address.substring(0, separator);
		return TOKENS.get(token);
	}

	public enum Status { AVAILABLE, NOT_AVAILABLE }

	public enum Reason { ADDRESS_REGION_UNRECOGNIZED, ADDRESS_REGION_CONFLICT }

	public enum Code {
		SEOUL("서울"), BUSAN("부산"), DAEGU("대구"), INCHEON("인천"),
		GWANGJU("광주"), DAEJEON("대전"), ULSAN("울산"), SEJONG("세종"),
		GYEONGGI("경기"), GANGWON("강원"), CHUNGBUK("충북"),
		CHUNGNAM("충남"), JEONBUK("전북"), JEONNAM("전남"),
		GYEONGBUK("경북"), GYEONGNAM("경남"), JEJU("제주");

		private final String label;

		Code(String label) { this.label = label; }

		public String label() { return this.label; }
	}
}
