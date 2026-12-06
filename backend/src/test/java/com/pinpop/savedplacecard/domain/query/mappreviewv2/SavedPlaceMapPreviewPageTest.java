package com.pinpop.savedplacecard.domain.query.mappreviewv2;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.SavedPlaceMapPreviewPage;
import org.junit.jupiter.api.Test;

class SavedPlaceMapPreviewPageTest {

	@Test
	void acceptsPersistedCoordinateEdgesAndClosedPresentationBounds() {
		assertThatCode(() -> new SavedPlaceMapPreviewPage.Item(
				UUID.fromString("15600000-0000-4000-8000-000000000001"),
				"장소", "-180.000000000000000", "90.000000000000000",
				SavedPlaceMapPreviewPage.LibraryCategory.OTHER, "기타",
				List.of("키워드"))).doesNotThrowAnyException();
	}

	@Test
	void rejectsMalformedCoordinatesTextKeywordsAndTermination() {
		for (String longitude : List.of(
				"126.978", "1e2", "018.000000000000000",
				"180.000000000000001", "-0.000000000000000")) {
			assertThatThrownBy(() -> item(longitude, "37.566500000000000", List.of()))
					.as(longitude).isInstanceOf(IllegalArgumentException.class);
		}
		assertThatThrownBy(() -> item("126.978000000000000",
				"90.000000000000001", List.of()))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> item("126.978000000000000",
				"37.566500000000000", List.of("\u3000")))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new SavedPlaceMapPreviewPage(
				SavedPlaceMapPreviewPage.SCHEMA_VERSION, List.of(item(
						"126.978000000000000", "37.566500000000000", List.of())),
				new SavedPlaceMapPreviewPage.Page(100, "more")))
				.isInstanceOf(IllegalArgumentException.class);
	}

	private static SavedPlaceMapPreviewPage.Item item(
			String longitude, String latitude, List<String> keywords) {
		return new SavedPlaceMapPreviewPage.Item(
				UUID.fromString("15600000-0000-4000-8000-000000000001"),
				"장소", longitude, latitude,
				SavedPlaceMapPreviewPage.LibraryCategory.CAFE, "카페", keywords);
	}
}
