package com.pinpop.savedplacecard.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchCommand;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchUseCase;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

class SavedPlaceCardBatchControllerTest {

	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000148");

	private static final String PROOF =
			"ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA";

	private static final String KEY =
			"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b";

	@Test
	void returnsExactPostCommitSuccessAndDerivesOwnerFromPrincipal() {
		SavePlaceCardBatchUseCase useCase = mock(SavePlaceCardBatchUseCase.class);
		when(useCase.save(any())).thenReturn(new SavePlaceCardBatchResult.Saved(List.of(
				new SavePlaceCardBatchResult.Item(0,
						UUID.fromString("10000000-0000-4000-8000-000000000148"),
						SavePlaceCardBatchResult.Outcome.CREATED, 1),
				new SavePlaceCardBatchResult.Item(1,
						UUID.fromString("20000000-0000-4000-8000-000000000148"),
						SavePlaceCardBatchResult.Outcome.SOURCE_ATTACHED,
						9_007_199_254_740_991L))));
		SavedPlaceCardBatchController controller = controller(useCase);

		ResponseEntity<byte[]> response = controller.save(
				json(List.of("candidate-a", "candidate-b")), authentication());

		assertThat(response.getStatusCode().value()).isEqualTo(200);
		assertThat(response.getHeaders().getContentType().toString())
				.isEqualTo("application/json");
		assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
		assertThat(response.getHeaders().getFirst("X-Content-Type-Options"))
				.isEqualTo("nosniff");
		assertThat(new String(response.getBody(), StandardCharsets.UTF_8)).isEqualTo(
				fixture("response-valid.json"));
		ArgumentCaptor<SavePlaceCardBatchCommand> command =
				ArgumentCaptor.forClass(SavePlaceCardBatchCommand.class);
		verify(useCase).save(command.capture());
		assertThat(command.getValue().ownerId()).isEqualTo(OWNER);
		assertThat(command.getValue().selectedCandidateIds())
				.containsExactly("candidate-a", "candidate-b");
		assertThat(command.getValue().saveProof()).isEqualTo(PROOF);
		assertThat(command.getValue().idempotencyKey()).isEqualTo(KEY);
		assertThat(new String(response.getBody(), StandardCharsets.UTF_8))
				.doesNotContain("userId", OWNER.toString(), "candidate", "saveProof");
	}

	@Test
	void mapsEveryApplicationFailureToTheClosedProblemMatrix() {
		for (FailureCase failure : List.of(
				new FailureCase(SavePlaceCardBatchResult.Reason.REQUEST_INVALID, 400,
						"SAVED_PLACE_CARD_REQUEST_INVALID", false),
				new FailureCase(SavePlaceCardBatchResult.Reason.PROOF_INVALID, 422,
						"SAVED_PLACE_CARD_PROOF_INVALID", false),
				new FailureCase(SavePlaceCardBatchResult.Reason.DUPLICATE_PROVIDER_SELECTION, 422,
						"SAVED_PLACE_CARD_DUPLICATE_PROVIDER_SELECTION", false),
				new FailureCase(SavePlaceCardBatchResult.Reason.IDEMPOTENCY_CONFLICT, 409,
						"SAVED_PLACE_CARD_IDEMPOTENCY_CONFLICT", false),
				new FailureCase(SavePlaceCardBatchResult.Reason.UNAVAILABLE, 503,
						"SAVED_PLACE_CARD_UNAVAILABLE", true),
				new FailureCase(SavePlaceCardBatchResult.Reason.INTERNAL_RETRYABLE, 503,
						"SAVED_PLACE_CARD_INTERNAL_RETRYABLE", true))) {
			SavePlaceCardBatchUseCase useCase = command ->
					new SavePlaceCardBatchResult.Failed(failure.reason());
			ResponseEntity<byte[]> response = controller(useCase).save(
					json(List.of("candidate-a")), authentication());
			String body = new String(response.getBody(), StandardCharsets.UTF_8);

			assertThat(response.getStatusCode().value()).isEqualTo(failure.status());
			assertThat(response.getHeaders().getContentType().toString())
					.isEqualTo("application/problem+json");
			assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
			assertThat(body).isEqualTo("{\"type\":\"https://pinpop.example/problems/saved-place-card\","
					+ "\"title\":\"Saved place card request failed\",\"status\":"
					+ failure.status() + ",\"code\":\"" + failure.code()
					+ "\",\"retryable\":" + failure.retryable() + "}");
		}
	}

	@Test
	void missingCapabilityReturnsUnavailableWithoutReadingOrInvokingAUseCase() {
		@SuppressWarnings("unchecked")
		ObjectProvider<SavePlaceCardBatchUseCase> provider = mock(ObjectProvider.class);
		when(provider.getIfAvailable()).thenReturn(null);
		MockHttpServletRequest hostile = new MockHttpServletRequest(
				"POST", "/api/v1/saved-place-cards/batch");
		ResponseEntity<byte[]> response = new SavedPlaceCardBatchController(provider)
				.save(hostile, authentication());

		assertThat(response.getStatusCode().value()).isEqualTo(503);
		assertThat(new String(response.getBody(), StandardCharsets.UTF_8))
				.isEqualTo(fixture("problem-unavailable.json"));
	}

	@Test
	void malformedRequestNeverInvokesTheUseCase() {
		SavePlaceCardBatchUseCase useCase = mock(SavePlaceCardBatchUseCase.class);
		MockHttpServletRequest invalid = json(List.of("candidate-a"));
		invalid.setQueryString("owner=forbidden");

		ResponseEntity<byte[]> response = controller(useCase).save(invalid, authentication());

		assertThat(response.getStatusCode().value()).isEqualTo(400);
		verify(useCase, never()).save(any());
	}

	@Test
	void missingOrUntrustedPrincipalFailsBeforeBodyDecodeAndUseCase() {
		SavePlaceCardBatchUseCase useCase = mock(SavePlaceCardBatchUseCase.class);
		SavedPlaceCardBatchController controller = controller(useCase);
		for (var authentication : List.of(
				UsernamePasswordAuthenticationToken.authenticated(
						"untrusted-principal", null, List.of()),
				UsernamePasswordAuthenticationToken.unauthenticated(
						"untrusted-principal", null))) {
			ResponseEntity<byte[]> response = controller.save(
					new BodyTripwireRequest(), authentication);
			assertThat(response.getStatusCode().value()).isEqualTo(503);
			assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
		}
		ResponseEntity<byte[]> missing = controller.save(new BodyTripwireRequest(), null);
		assertThat(missing.getStatusCode().value()).isEqualTo(503);
		verify(useCase, never()).save(any());
	}

	@Test
	void repeatedFrozenRequestPreservesBoundaryCommandAndTerminalBytes() {
		SavePlaceCardBatchUseCase useCase = mock(SavePlaceCardBatchUseCase.class);
		when(useCase.save(any())).thenReturn(new SavePlaceCardBatchResult.Saved(List.of(
				new SavePlaceCardBatchResult.Item(0,
						UUID.fromString("10000000-0000-4000-8000-000000000148"),
						SavePlaceCardBatchResult.Outcome.CREATED, 1))));
		SavedPlaceCardBatchController controller = controller(useCase);

		ResponseEntity<byte[]> first = controller.save(
				json(List.of("candidate-a")), authentication());
		ResponseEntity<byte[]> second = controller.save(
				json(List.of("candidate-a")), authentication());

		assertThat(second.getBody()).containsExactly(first.getBody());
		assertThat(second.getHeaders()).isEqualTo(first.getHeaders());
		ArgumentCaptor<SavePlaceCardBatchCommand> commands =
				ArgumentCaptor.forClass(SavePlaceCardBatchCommand.class);
		verify(useCase, times(2)).save(commands.capture());
		assertThat(commands.getAllValues().size()).isEqualTo(2);
		for (SavePlaceCardBatchCommand command : commands.getAllValues()) {
			assertThat(command.ownerId()).isEqualTo(OWNER);
			assertThat(command.saveProof()).isEqualTo(PROOF);
			assertThat(command.selectedCandidateIds()).containsExactly("candidate-a");
			assertThat(command.idempotencyKey()).isEqualTo(KEY);
		}
	}

	@Test
	void defectsAndInvalidSuccessOrderBecomeSanitizedRetryableProblems() {
		SavePlaceCardBatchUseCase defect = command -> {
			throw new IllegalStateException("private proof SQL user card candidate");
		};
		ResponseEntity<byte[]> defectResponse = controller(defect).save(
				json(List.of("candidate-a")), authentication());
		assertInternal(defectResponse);

		SavePlaceCardBatchUseCase wrongOrder = command ->
				new SavePlaceCardBatchResult.Saved(List.of(
						new SavePlaceCardBatchResult.Item(1, UUID.randomUUID(),
								SavePlaceCardBatchResult.Outcome.CREATED, 1)));
		assertInternal(controller(wrongOrder).save(
				json(List.of("candidate-a")), authentication()));

		SavePlaceCardBatchUseCase partial = command ->
				new SavePlaceCardBatchResult.Saved(List.of(
						new SavePlaceCardBatchResult.Item(0, UUID.randomUUID(),
								SavePlaceCardBatchResult.Outcome.CREATED, 1)));
		assertInternal(controller(partial).save(
				json(List.of("candidate-a", "candidate-b")), authentication()));
	}

	private static void assertInternal(ResponseEntity<byte[]> response) {
		assertThat(response.getStatusCode().value()).isEqualTo(503);
		assertThat(new String(response.getBody(), StandardCharsets.UTF_8))
				.contains("SAVED_PLACE_CARD_INTERNAL_RETRYABLE")
				.doesNotContain("private proof SQL user card candidate");
	}

	@SuppressWarnings("unchecked")
	private static SavedPlaceCardBatchController controller(
			SavePlaceCardBatchUseCase useCase) {
		ObjectProvider<SavePlaceCardBatchUseCase> provider = mock(ObjectProvider.class);
		when(provider.getIfAvailable()).thenReturn(useCase);
		return new SavedPlaceCardBatchController(provider);
	}

	private static UsernamePasswordAuthenticationToken authentication() {
		return UsernamePasswordAuthenticationToken.authenticated(
				RequestPrincipal.user(OWNER,
						UUID.fromString("00000000-0000-4000-8000-000000000149")),
				null, List.of());
	}

	private static MockHttpServletRequest json(List<String> candidates) {
		String quoted = candidates.stream()
				.map(candidate -> "\"" + candidate + "\"")
				.reduce((left, right) -> left + "," + right)
				.orElseThrow();
		String body = "{\"saveProof\":\"" + PROOF + "\",\"selectedCandidateIds\":["
				+ quoted + "],\"idempotencyKey\":\"" + KEY + "\"}";
		MockHttpServletRequest request = new MockHttpServletRequest(
				"POST", "/api/v1/saved-place-cards/batch");
		request.setContentType("application/json");
		request.setContent(body.getBytes(StandardCharsets.UTF_8));
		return request;
	}

	private static final class BodyTripwireRequest extends MockHttpServletRequest {
		private BodyTripwireRequest() {
			super("POST", "/api/v1/saved-place-cards/batch");
		}

		@Override
		public String getContentType() {
			throw new AssertionError("unauthenticated saved-place body must not be decoded");
		}
	}

	private static String fixture(String name) {
		try {
			return new String(SavedPlaceCardBatchControllerTest.class.getClassLoader()
					.getResourceAsStream("saved-place-card/contract/" + name).readAllBytes(),
					StandardCharsets.UTF_8).stripTrailing();
		}
		catch (Exception exception) {
			throw new IllegalStateException(exception);
		}
	}

	private record FailureCase(SavePlaceCardBatchResult.Reason reason, int status,
			String code, boolean retryable) {
	}
}
