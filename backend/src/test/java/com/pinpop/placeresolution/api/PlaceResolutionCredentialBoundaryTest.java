package com.pinpop.placeresolution.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmission;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesResult;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesUseCase;
import jakarta.servlet.ServletInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class PlaceResolutionCredentialBoundaryTest {

	@Test
	void controllerLeavesCredentialSelectionToTheAuthenticationFilterAndRejectsBeforeUseCase()
			throws Exception {
		ResolvePlaceCandidatesUseCase useCase = mock(ResolvePlaceCandidatesUseCase.class);
		when(useCase.resolve(any())).thenReturn(new ResolvePlaceCandidatesResult.Rejected(
				ResolvePlaceCandidatesResult.InputFailure.URL_REQUIRED));
		PlaceCandidateResolutionController controller = controller(useCase);
		MockHttpServletRequest request = new MockHttpServletRequest(
				"POST", "/api/v1/place-candidate-resolutions");
		request.addHeader("Cookie", "selected-upstream=true");
		request.addHeader("Authorization", "Bearer selected-upstream");
		request.setContentType("application/json");
		request.setContent("{}".getBytes(StandardCharsets.UTF_8));

		ResponseEntity<byte[]> response = invoke(controller, request);

		assertThat(response.getStatusCode().value()).isEqualTo(400);
		assertThat(PlaceResolutionJson.mapper().readValue(response.getBody(),
				PlaceResolutionProblemResponse.class).code()).isEqualTo("URL_REQUIRED");
		verifyNoInteractions(useCase);
	}

	@Test
	void credentialFreeRequestStillRejectsInvalidInputBeforeTheUseCase() throws Exception {
		ResolvePlaceCandidatesUseCase useCase = mock(ResolvePlaceCandidatesUseCase.class);
		when(useCase.resolve(any())).thenReturn(new ResolvePlaceCandidatesResult.Rejected(
				ResolvePlaceCandidatesResult.InputFailure.URL_REQUIRED));
		MockHttpServletRequest request = new MockHttpServletRequest(
				"POST", "/api/v1/place-candidate-resolutions");
		request.setContentType("application/json");
		request.setContent("{}".getBytes(StandardCharsets.UTF_8));

		ResponseEntity<byte[]> response = invoke(controller(useCase), request);

		assertThat(response.getStatusCode().value()).isEqualTo(400);
		assertThat(PlaceResolutionJson.mapper().readValue(response.getBody(),
				PlaceResolutionProblemResponse.class).code()).isEqualTo("URL_REQUIRED");
		verifyNoInteractions(useCase);
	}

	@Test
	void v1InvalidUrlDoesNotReserveAdmission() throws Exception {
		ResolvePlaceCandidatesUseCase useCase = mock(ResolvePlaceCandidatesUseCase.class);
		SyncExtractionAdmission admission = mock(SyncExtractionAdmission.class);
		PlaceCandidateResolutionController controller = new PlaceCandidateResolutionController(
				useCase, PlaceResolutionRequestDecoderFixture.decoder(),
				new PlaceResolutionHttpRequestContextFactory(), admission);
		RequestPrincipal principal = RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID());
		SecurityContextHolder.getContext().setAuthentication(
				new UsernamePasswordAuthenticationToken(principal, null, List.of()));
		try {
			MockHttpServletRequest request = new MockHttpServletRequest(
					"POST", "/api/v1/place-candidate-resolutions");
			request.setContentType("application/json");
			request.setContent("{}".getBytes(StandardCharsets.UTF_8));

			ResponseEntity<byte[]> response = invoke(controller, request);

			assertThat(PlaceResolutionJson.mapper().readValue(response.getBody(),
					PlaceResolutionProblemResponse.class).code()).isEqualTo("URL_REQUIRED");
			verify(admission).earlyCheck();
			verify(admission, never()).admit(
					org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
					org.mockito.ArgumentMatchers.any());
			verifyNoInteractions(useCase);
		}
		finally {
			SecurityContextHolder.clearContext();
		}
	}

	private static PlaceCandidateResolutionController controller(
			ResolvePlaceCandidatesUseCase useCase) {
		return new PlaceCandidateResolutionController(useCase,
				PlaceResolutionRequestDecoderFixture.decoder(),
				new PlaceResolutionHttpRequestContextFactory());
	}

	@SuppressWarnings("unchecked")
	private static ResponseEntity<byte[]> invoke(
			PlaceCandidateResolutionController controller,
			MockHttpServletRequest request) throws Exception {
		return (ResponseEntity<byte[]>) controller.resolve(request).getCallable().call();
	}

}
