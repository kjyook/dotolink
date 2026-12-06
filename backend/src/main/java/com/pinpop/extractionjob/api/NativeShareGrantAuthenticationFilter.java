package com.pinpop.extractionjob.api;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.filter.OncePerRequestFilter;

/** Exact non-Bearer ingress; never creates a ROLE_USER security principal. */
public final class NativeShareGrantAuthenticationFilter extends OncePerRequestFilter {

	private final ObjectProvider<NativeExtractionAccessUseCase> access;

	public NativeShareGrantAuthenticationFilter(ObjectProvider<NativeExtractionAccessUseCase> access) {
		this.access = access;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !("POST".equals(request.getMethod())
				&& java.util.Set.of("/api/v1/native-share-ingestions", "/api/v2/native-share-ingestions", "/api/v3/native-share-ingestions").contains(request.getRequestURI()));
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
			FilterChain chain) throws ServletException, IOException {
		List<String> authorizations = Collections.list(request.getHeaders("Authorization"));
		if (authorizations.size() != 1 || request.getHeader("Cookie") != null) {
			write(request, response, ExtractionJobProblemCode.INGESTION_GRANT_INVALID);
			return;
		}
		String header = authorizations.getFirst();
		if (!header.startsWith("PinPopShare ") || header.length() <= 12
				|| header.substring(12).contains(" ")) {
			write(request, response, ExtractionJobProblemCode.INGESTION_GRANT_INVALID);
			return;
		}
		NativeExtractionAccessUseCase useCase;
		try { useCase = this.access.getIfAvailable(); } catch (RuntimeException exception) { useCase = null; }
		if (useCase == null) {
			write(request, response, ExtractionJobProblemCode.FEATURE_UNAVAILABLE);
			return;
		}
		var result = useCase.authenticateGrant(header.substring(12));
		if (!(result instanceof NativeExtractionAccessUseCase.GrantAuthenticated authenticated)) {
			write(request, response, ExtractionJobProblemCode.INGESTION_GRANT_INVALID);
			return;
		}
		request.setAttribute(NativeShareIngestionController.GRANT_CONTEXT, authenticated);
		chain.doFilter(request, response);
	}

	private static void write(HttpServletRequest request, HttpServletResponse response, ExtractionJobProblemCode code)
			throws IOException {
		ResponseEntity<byte[]> entity = ExtractionJobHttpResponses.problem(code,
				java.time.Clock.systemUTC());
		request.setAttribute(com.pinpop.extractionjob.application.port.in.HttpOutcome.class.getName(),
				((com.pinpop.extractionjob.application.port.in.HttpOutcome) entity).httpOutcome());
		response.setStatus(entity.getStatusCode().value());
		entity.getHeaders().forEach((name, values) -> values.forEach(value -> response.addHeader(name, value)));
		response.getOutputStream().write(entity.getBody());
	}
}
