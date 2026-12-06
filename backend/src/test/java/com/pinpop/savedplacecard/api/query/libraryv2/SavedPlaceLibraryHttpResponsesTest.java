package com.pinpop.savedplacecard.api.query.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.DisplayAddress;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.DisplayCategory;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.ListThumbnail;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.Region;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.RegionCode;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.RegionStatus;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.ThumbnailKind;
import com.pinpop.savedplacecard.application.port.in.query.libraryv2.SavedPlaceLibraryPage;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class SavedPlaceLibraryHttpResponsesTest {

	@Test
	void encodesTheCanonicalEmptyPageAndEveryProblemTupleByteForByte() {
		SavedPlaceLibraryPage page = new SavedPlaceLibraryPage(
				"pinpop-saved-place-card-list.v2",
				new SavedPlaceLibraryPage.Query(
						SavedPlaceLibraryPage.Category.ALL,
						SavedPlaceLibraryPage.Execution.ALL,
						"Asia/Seoul", LocalDate.of(2026, 9, 7),
						LocalDate.of(2026, 9, 14)),
				new SavedPlaceLibraryPage.Counts(0, 0, 0, 0), List.of(),
				new SavedPlaceLibraryPage.Page(20, null));
		ResponseEntity<byte[]> response = SavedPlaceLibraryHttpResponses.success(page);
		assertThat(body(response)).isEqualTo("{\"schemaVersion\":\"pinpop-saved-place-card-list.v2\","
				+ "\"query\":{\"category\":\"ALL\",\"execution\":\"ALL\","
				+ "\"timeZone\":\"Asia/Seoul\",\"weekStart\":\"2026-09-07\","
				+ "\"weekEndExclusive\":\"2026-09-14\"},"
				+ "\"counts\":{\"total\":0,\"pending\":0,\"thisWeek\":0,\"visited\":0},"
				+ "\"items\":[],\"page\":{\"limit\":20,\"nextCursor\":null}}");
		assertHeaders(response, "application/json");

		for (SavedPlaceLibraryProblemCode code : SavedPlaceLibraryProblemCode.values()) {
			ResponseEntity<byte[]> problem = SavedPlaceLibraryHttpResponses.problem(code);
			assertThat(problem.getStatusCode().value()).isEqualTo(code.status());
			assertThat(body(problem)).isEqualTo("{\"type\":"
					+ "\"https://pinpop.example/problems/saved-place-card-query\","
					+ "\"title\":\"Saved place card query failed\",\"status\":"
					+ code.status() + ",\"code\":\"" + code.name()
					+ "\",\"retryable\":" + code.retryable() + "}");
			assertHeaders(problem, "application/problem+json");
		}
	}

	@Test
	void buffersTheCompleteFiftyItemWorstEscapingShapeWithinTheFourMibCap() {
		String maximumText = "\u0001".repeat(1_024);
		String maximumCode = "\u0001".repeat(64);
		String maximumPreview = "https://cdninstagram.com/" + "a".repeat(4_070);
		String maximumKeyword = "\u0001".repeat(64);
		List<SavedPlaceLibraryPage.Item> items = new ArrayList<>();
		Instant first = Instant.parse("2026-09-07T00:00:00.000000Z");
		for (int index = 0; index < 50; index++) {
			items.add(new SavedPlaceLibraryPage.Item(
					UUID.fromString("10000000-0000-4000-8000-"
							+ String.format("%012d", 191 + index)),
					maximumText,
					new Region(RegionStatus.AVAILABLE, RegionCode.SEOUL,
							maximumText, null),
					new DisplayAddress(maximumText, maximumText, maximumText),
					new DisplayCategory(maximumText, maximumText, maximumCode, maximumText),
					first.minusSeconds(index),
					new ListThumbnail(ThumbnailKind.SOURCE_PREVIEW, maximumPreview),
					SavedPlaceLibraryPage.LibraryCategory.CAFE, maximumText,
					List.of(maximumKeyword, maximumKeyword, maximumKeyword),
					SavedPlaceLibraryPage.ExecutionStatus.PENDING,
					0, null, null));
		}
		SavedPlaceLibraryPage page = new SavedPlaceLibraryPage(
				"pinpop-saved-place-card-list.v2",
				new SavedPlaceLibraryPage.Query(
						SavedPlaceLibraryPage.Category.ALL,
						SavedPlaceLibraryPage.Execution.ALL,
						"Asia/Seoul", LocalDate.of(2026, 9, 7),
						LocalDate.of(2026, 9, 14)),
				new SavedPlaceLibraryPage.Counts(50, 50, 0, 0), items,
				new SavedPlaceLibraryPage.Page(50, "next"));

		ResponseEntity<byte[]> response = SavedPlaceLibraryHttpResponses.success(page);

		assertThat(response.getBody()).hasSizeLessThanOrEqualTo(4_194_304)
				.hasSizeGreaterThan(2_000_000);
		assertHeaders(response, "application/json");
		assertThat(body(response)).endsWith(
				"\"page\":{\"limit\":50,\"nextCursor\":\"next\"}}");
	}

	private static void assertHeaders(ResponseEntity<byte[]> response, String media) {
		assertThat(response.getHeaders().getFirst("Content-Type")).isEqualTo(media);
		assertThat(response.getHeaders().getContentLength())
				.isEqualTo(response.getBody().length);
		assertThat(response.getHeaders().getFirst("Cache-Control"))
				.isEqualTo("private, no-store, max-age=0");
		assertThat(response.getHeaders().getFirst("Pragma")).isEqualTo("no-cache");
		assertThat(response.getHeaders().getFirst("X-Content-Type-Options"))
				.isEqualTo("nosniff");
		assertThat(response.getHeaders().getFirst("ETag")).isNull();
		assertThat(response.getHeaders().getFirst("Location")).isNull();
	}

	private static String body(ResponseEntity<byte[]> response) {
		return new String(response.getBody(), StandardCharsets.UTF_8);
	}
}
