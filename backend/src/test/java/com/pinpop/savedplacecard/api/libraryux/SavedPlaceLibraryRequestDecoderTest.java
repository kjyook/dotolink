package com.pinpop.savedplacecard.api.libraryux;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class SavedPlaceLibraryRequestDecoderTest {

	private static final String CARD = "19500000-0000-4000-8000-000000000001";
	private static final String KEY = "19500000-0000-4000-8000-000000000002";

    @Test void admitsOnlyExactOptInAndCarriesItToKeywordReads() {
        var list = request("GET",SavedPlaceLibraryRequestDecoder.COLLECTION);
        list.setQueryString("includeUserConfirmed=true");
        assertThat(SavedPlaceLibraryRequestDecoder.list(list)).isInstanceOfSatisfying(SavedPlaceLibraryRequestDecoder.Accepted.class,
            accepted -> assertThat(((SavedPlaceLibraryRequestDecoder.ListRequest)accepted.request()).includeUserConfirmed()).isTrue());
        var keywords = request("GET",SavedPlaceLibraryRequestDecoder.CARD_PREFIX + CARD + "/keywords");
        keywords.setQueryString("includeUserConfirmed=true");
        assertThat(SavedPlaceLibraryRequestDecoder.keywords(keywords,CARD)).isInstanceOfSatisfying(SavedPlaceLibraryRequestDecoder.Accepted.class,
            accepted -> assertThat(((SavedPlaceLibraryRequestDecoder.CardRequest)accepted.request()).includeUserConfirmed()).isTrue());
        for (String invalid : List.of("includeUserConfirmed=false","includeUserConfirmed=TRUE","includeUserConfirmed=1","includeUserConfirmed=true&includeUserConfirmed=true")) {
            list.setQueryString(invalid); keywords.setQueryString(invalid);
            assertThat(SavedPlaceLibraryRequestDecoder.list(list)).isInstanceOf(SavedPlaceLibraryRequestDecoder.Rejected.class);
            assertThat(SavedPlaceLibraryRequestDecoder.keywords(keywords,CARD)).isInstanceOf(SavedPlaceLibraryRequestDecoder.Rejected.class);
        }
    }

	@Test
	void acceptsTheCanonicalListAndMutationEnvelopes() {
		MockHttpServletRequest list = request("GET", SavedPlaceLibraryRequestDecoder.COLLECTION);
		list.setQueryString("q=%EF%BC%A1%EF%BC%A2%E3%80%80%EC%B9%B4%ED%8E%98"
				+ "&category=CAFE&favoriteOnly=true&execution=THIS_WEEK&sort=NAME&limit=50");
		var decodedList = SavedPlaceLibraryRequestDecoder.list(list);
		assertThat(decodedList).isInstanceOfSatisfying(
				SavedPlaceLibraryRequestDecoder.Accepted.class, accepted -> {
					var value = (SavedPlaceLibraryRequestDecoder.ListRequest) accepted.request();
					assertThat(value.search().normalized()).isEqualTo("ab 카페");
					assertThat(value.category().name()).isEqualTo("CAFE");
					assertThat(value.favoriteOnly()).isTrue();
					assertThat(value.execution().name()).isEqualTo("THIS_WEEK");
					assertThat(value.sort().name()).isEqualTo("NAME");
					assertThat(value.limit()).isEqualTo(50);
				});

		MockHttpServletRequest favorite = request("PUT",
				SavedPlaceLibraryRequestDecoder.CARD_PREFIX + CARD + "/favorite");
		favorite.addHeader("Idempotency-Key", KEY);
		favorite.addHeader("If-Match", "\"pplc1." + CARD + ".7\"");
		favorite.addHeader("Content-Type", "application/json; charset=UTF-8");
		favorite.setContent("{\"favorite\":true}".getBytes(StandardCharsets.UTF_8));
		assertThat(SavedPlaceLibraryRequestDecoder.favorite(favorite, CARD))
				.isEqualTo(new SavedPlaceLibraryRequestDecoder.Accepted<>(
						new SavedPlaceLibraryRequestDecoder.FavoriteRequest(
								java.util.UUID.fromString(CARD), java.util.UUID.fromString(KEY), 7, true)));

		MockHttpServletRequest favoriteState = request("GET",
				SavedPlaceLibraryRequestDecoder.CARD_PREFIX + CARD + "/favorite");
		assertThat(SavedPlaceLibraryRequestDecoder.favoriteState(favoriteState, CARD))
				.isEqualTo(new SavedPlaceLibraryRequestDecoder.Accepted<>(
						new SavedPlaceLibraryRequestDecoder.CardRequest(java.util.UUID.fromString(CARD))));

		MockHttpServletRequest remove = request("DELETE",
				SavedPlaceLibraryRequestDecoder.CARD_PREFIX + CARD);
		remove.addHeader("Idempotency-Key", KEY);
		remove.addHeader("If-Match", "\"pplc1." + CARD + ".8\"");
		assertThat(SavedPlaceLibraryRequestDecoder.remove(remove, CARD))
				.isInstanceOf(SavedPlaceLibraryRequestDecoder.Accepted.class);
	}

	@Test
	void rejectsTheStrictListEnvelopeBeforeGraphOrCursorWork() {
		for (String raw : List.of(
				"", "q=a", "q=%00a", "q=%C0%AF", "q=a+b", "q=ab&",
				"%71=ab", "q=ab&q=cd", "unknown=ab", "q", "q=", "q=a=b",
				"category=OTHER", "favoriteOnly=TRUE", "execution=READY", "sort=name",
				"limit=0", "limit=01", "limit=51", "cursor=")) {
			MockHttpServletRequest request = request(
					"GET", SavedPlaceLibraryRequestDecoder.COLLECTION);
			request.setQueryString(raw);
			assertThat(SavedPlaceLibraryRequestDecoder.list(request)).as(raw)
					.isInstanceOf(SavedPlaceLibraryRequestDecoder.Rejected.class);
		}
		MockHttpServletRequest over = request("GET", SavedPlaceLibraryRequestDecoder.COLLECTION);
		over.setQueryString("cursor=" + "a".repeat(2_042));
		assertThat(SavedPlaceLibraryRequestDecoder.list(over))
				.isInstanceOf(SavedPlaceLibraryRequestDecoder.Rejected.class);
	}

	@Test
	void distinguishesMutationPreconditionMediaSizeAndStaticFailures() {
		MockHttpServletRequest favoriteStateWithQuery = request("GET",
				SavedPlaceLibraryRequestDecoder.CARD_PREFIX + CARD + "/favorite");
		favoriteStateWithQuery.setQueryString("");
		assertRejected(SavedPlaceLibraryRequestDecoder.favoriteState(favoriteStateWithQuery, CARD),
				SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_REQUEST_INVALID);

		MockHttpServletRequest missingMatch = favorite("{\"favorite\":true}");
		assertRejected(SavedPlaceLibraryRequestDecoder.favorite(missingMatch, CARD),
				SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_PRECONDITION_REQUIRED);

		MockHttpServletRequest media = favorite("{\"favorite\":true}");
		media.addHeader("If-Match", "\"pplc1." + CARD + ".1\"");
		media.removeHeader("Content-Type");
		media.addHeader("Content-Type", "text/plain");
		assertRejected(SavedPlaceLibraryRequestDecoder.favorite(media, CARD),
				SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_UNSUPPORTED_MEDIA_TYPE);

		MockHttpServletRequest duplicate = favorite("{\"favorite\":true,\"favorite\":false}");
		duplicate.addHeader("If-Match", "\"pplc1." + CARD + ".1\"");
		assertRejected(SavedPlaceLibraryRequestDecoder.favorite(duplicate, CARD),
				SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_REQUEST_INVALID);

		for (String noncanonical : List.of(
				"{ \"favorite\":true}", "{\"favorite\" :true}",
				"{\"favor\\u0069te\":true}", "{\"favorite\":true}\n")) {
			MockHttpServletRequest request = favorite(noncanonical);
			request.addHeader("If-Match", "\"pplc1." + CARD + ".1\"");
			assertRejected(SavedPlaceLibraryRequestDecoder.favorite(request, CARD),
					SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_REQUEST_INVALID);
		}

		MockHttpServletRequest tooLarge = favorite("x".repeat(257));
		tooLarge.addHeader("If-Match", "\"pplc1." + CARD + ".1\"");
		assertRejected(SavedPlaceLibraryRequestDecoder.favorite(tooLarge, CARD),
				SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_REQUEST_TOO_LARGE);

		MockHttpServletRequest deleteBody = request(
				"DELETE", SavedPlaceLibraryRequestDecoder.CARD_PREFIX + CARD);
		deleteBody.addHeader("Idempotency-Key", KEY);
		deleteBody.addHeader("If-Match", "\"pplc1." + CARD + ".1\"");
		deleteBody.setContent("{}".getBytes(StandardCharsets.UTF_8));
		assertRejected(SavedPlaceLibraryRequestDecoder.remove(deleteBody, CARD),
				SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_REQUEST_INVALID);
	}

	private static MockHttpServletRequest favorite(String body) {
		MockHttpServletRequest request = request("PUT",
				SavedPlaceLibraryRequestDecoder.CARD_PREFIX + CARD + "/favorite");
		request.addHeader("Idempotency-Key", KEY);
		request.addHeader("Content-Type", "application/json");
		request.setContent(body.getBytes(StandardCharsets.UTF_8));
		return request;
	}

	private static void assertRejected(
			SavedPlaceLibraryRequestDecoder.Result<?> result,
			SavedPlaceLibraryProblemCode code) {
		assertThat(result).isEqualTo(new SavedPlaceLibraryRequestDecoder.Rejected<>(code));
	}

	private static MockHttpServletRequest request(String method, String uri) {
		MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
		request.setRequestURI(uri);
		return request;
	}
}
