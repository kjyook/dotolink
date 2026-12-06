package com.pinpop.savedplacecard.api.query.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class SavedPlaceLibraryRequestDecoderTest {

	@Test
	void decodesBareAndCanonicalQueriesWithoutInventingResponseQueryState() {
		assertThat(SavedPlaceLibraryRequestDecoder.decode(request(null))).isEqualTo(
				new SavedPlaceLibraryRequestDecoder.Accepted(null, "ALL", "ALL", null, 20));
		assertThat(SavedPlaceLibraryRequestDecoder.decode(request(
				"q=%EF%BC%A1%EF%BC%A2%EF%BC%A3%E3%80%80%EC%B9%B4%ED%8E%98"
						+ "&category=CAFE&execution=THIS_WEEK&cursor=opaque&limit=50")))
				.isEqualTo(new SavedPlaceLibraryRequestDecoder.Accepted(
						"ＡＢＣ　카페", "CAFE", "THIS_WEEK", "opaque", 50));
	}

	@Test
	void rejectsTheCompleteStaticEnvelopeBeforeAvailabilityOrCursorWork() {
		for (String raw : List.of(
				"", "q=a", "q=%00a", "q=%C0%AF", "q=a+b", "q=ab&",
				"%71=ab", "q=ab&q=cd", "unknown=ab", "q", "q=", "q=a=b",
				"category=OTHER", "category=cafe", "execution=READY",
				"limit=0", "limit=01", "limit=51", "cursor=")) {
			assertThat(SavedPlaceLibraryRequestDecoder.decode(request(raw))).as(raw)
					.isInstanceOf(SavedPlaceLibraryRequestDecoder.Rejected.class);
		}
		MockHttpServletRequest contentType = request("q=ab");
		contentType.addHeader("Content-Type", "application/json");
		assertThat(SavedPlaceLibraryRequestDecoder.decode(contentType))
				.isInstanceOf(SavedPlaceLibraryRequestDecoder.Rejected.class);
		MockHttpServletRequest body = request("q=ab");
		body.setContent("x".getBytes(StandardCharsets.UTF_8));
		assertThat(SavedPlaceLibraryRequestDecoder.decode(body))
				.isInstanceOf(SavedPlaceLibraryRequestDecoder.Rejected.class);
	}

	@Test
	void enforcesTheRawAsciiCapAndExactNormalizationBounds() {
		String atCap = "cursor=" + "a".repeat(2_048 - "cursor=".length());
		assertThat(SavedPlaceLibraryRequestDecoder.decode(request(atCap)))
				.isInstanceOf(SavedPlaceLibraryRequestDecoder.Accepted.class);
		assertThat(SavedPlaceLibraryRequestDecoder.decode(request(atCap + "a")))
				.isInstanceOf(SavedPlaceLibraryRequestDecoder.Rejected.class);
		assertThat(SavedPlaceLibraryRequestDecoder.decode(request("q=" + "%20".repeat(3))))
				.isInstanceOf(SavedPlaceLibraryRequestDecoder.Rejected.class);
		assertThat(SavedPlaceLibraryRequestDecoder.decode(request("q=Stra%C3%9Fe")))
				.isInstanceOf(SavedPlaceLibraryRequestDecoder.Accepted.class);
	}

	private static MockHttpServletRequest request(String rawQuery) {
		MockHttpServletRequest request = new MockHttpServletRequest(
				"GET", SavedPlaceLibraryRequestDecoder.COLLECTION);
		request.setQueryString(rawQuery);
		return request;
	}
}
