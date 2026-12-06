package com.pinpop.savedplacecard.api.query.mappreviewv2;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class SavedPlaceMapPreviewRequestDecoderTest {

	@Test
	void acceptsOnlyBareFirstPageOrOneDecodedAsciiCursor() {
		assertThat(SavedPlaceMapPreviewRequestDecoder.decode(request(null)))
				.isEqualTo(new SavedPlaceMapPreviewRequestDecoder.Accepted(null));
		assertThat(SavedPlaceMapPreviewRequestDecoder.decode(request("cursor=ppmp1.a-b_C")))
				.isEqualTo(new SavedPlaceMapPreviewRequestDecoder.Accepted("ppmp1.a-b_C"));
		assertThat(SavedPlaceMapPreviewRequestDecoder.decode(request("cursor=a%2Eb%21")))
				.isEqualTo(new SavedPlaceMapPreviewRequestDecoder.Accepted("a.b!"));
	}

	@Test
	void rejectsMalformedQueryBodyAndContentHeadersBeforeBusinessWork() {
		for (String raw : List.of(
				"", "cursor=", "cursor", "cursor=a=b", "cursor=a&cursor=b",
				"cursor=a+b", "%63ursor=a", "unknown=a", "cursor=%C0%AF",
				"cursor=%ED%A0%80", "cursor=" + "a".repeat(513))) {
			assertThat(SavedPlaceMapPreviewRequestDecoder.decode(request(raw))).as(raw)
					.isInstanceOf(SavedPlaceMapPreviewRequestDecoder.Rejected.class);
		}
		MockHttpServletRequest body = request(null);
		body.setContent("x".getBytes(StandardCharsets.UTF_8));
		assertRejected(body);
		for (String header : List.of(
				"Content-Type", "Content-Encoding", "Transfer-Encoding")) {
			MockHttpServletRequest request = request(null);
			request.addHeader(header, "identity");
			assertRejected(request);
		}
	}

	@Test
	void enforcesCursorAndRawQueryAsciiBounds() {
		assertThat(SavedPlaceMapPreviewRequestDecoder.decode(
				request("cursor=" + "a".repeat(512))))
				.isInstanceOf(SavedPlaceMapPreviewRequestDecoder.Accepted.class);
		assertThat(SavedPlaceMapPreviewRequestDecoder.decode(
				request("cursor=" + "%41".repeat(512))))
				.isInstanceOf(SavedPlaceMapPreviewRequestDecoder.Accepted.class);
		assertThat(SavedPlaceMapPreviewRequestDecoder.decode(
				request("cursor=" + "a".repeat(2_042))))
				.isInstanceOf(SavedPlaceMapPreviewRequestDecoder.Rejected.class);
		assertThat(SavedPlaceMapPreviewRequestDecoder.decode(request("cursor=다음")))
				.isInstanceOf(SavedPlaceMapPreviewRequestDecoder.Rejected.class);
	}

	private static void assertRejected(MockHttpServletRequest request) {
		assertThat(SavedPlaceMapPreviewRequestDecoder.decode(request))
				.isInstanceOf(SavedPlaceMapPreviewRequestDecoder.Rejected.class);
	}

	private static MockHttpServletRequest request(String rawQuery) {
		MockHttpServletRequest request = new MockHttpServletRequest(
				"GET", SavedPlaceMapPreviewRequestDecoder.COLLECTION);
		request.setQueryString(rawQuery);
		return request;
	}
    @Test void addressSelectorIsStrictAndIndependentOnEveryPage() {
        for (String query : java.util.List.of("includeAddress=true", "cursor=next&includeAddress=true",
                "includeAddress=true&includeUserConfirmed=true", "includeUserConfirmed=true&cursor=next&includeAddress=true")) {
            var request = new org.springframework.mock.web.MockHttpServletRequest("GET", SavedPlaceMapPreviewRequestDecoder.COLLECTION);
            request.setQueryString(query);
            var result = (SavedPlaceMapPreviewRequestDecoder.Accepted) SavedPlaceMapPreviewRequestDecoder.decode(request);
            assertThat(result.includeAddress()).isTrue();
            assertThat(result.includeUserConfirmed()).isEqualTo(query.contains("includeUserConfirmed"));
            assertThat(result.cursor()).isEqualTo(query.contains("cursor") ? "next" : null);
        }
        for (String query : java.util.List.of("includeAddress=false", "includeAddress=", "includeAddress=True",
                "includeAddress=true&includeAddress=true", "includeAddress=true&ownerId=other", "includeAddress=true&cursor=")) {
            var request = new org.springframework.mock.web.MockHttpServletRequest("GET", SavedPlaceMapPreviewRequestDecoder.COLLECTION);
            request.setQueryString(query);
            assertThat(SavedPlaceMapPreviewRequestDecoder.decode(request)).isInstanceOf(SavedPlaceMapPreviewRequestDecoder.Rejected.class);
        }
    }

}
