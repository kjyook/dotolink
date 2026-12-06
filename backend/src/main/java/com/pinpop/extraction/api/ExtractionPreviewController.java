package com.pinpop.extraction.api;

import java.util.UUID;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.extraction.application.port.in.ExtractionRequestContext;
import com.pinpop.extraction.application.port.in.ExtractionRequestContextFactory;
import com.pinpop.extraction.application.port.in.ExtractionPreviewResponse;
import com.pinpop.extraction.application.port.in.ExtractionPreviewUseCase;
import com.pinpop.paidadmission.application.port.in.PaidExtractionOperation;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmission;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmissionException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.WebAsyncTask;
import org.springframework.security.core.context.SecurityContextHolder;

/** HTTP adapter for the synchronous preview contract backed by Servlet async request processing. */
@RestController
@RequestMapping("/api/v1/extraction-previews")
public class ExtractionPreviewController {

	private final ExtractionPreviewUseCase previewService;
	private final ExtractionPreviewRequestDecoder requestDecoder;
	private final ExtractionRequestContextFactory requestContextFactory;
	private final SyncExtractionAdmission admission;

	public ExtractionPreviewController(
			ExtractionPreviewUseCase previewService,
			ExtractionPreviewRequestDecoder requestDecoder,
			ExtractionRequestContextFactory requestContextFactory) {
		this.previewService = previewService;
		this.requestDecoder = requestDecoder;
		this.requestContextFactory = requestContextFactory;
		this.admission = null;
	}

	@Autowired
	public ExtractionPreviewController(ExtractionPreviewUseCase previewService,
			ExtractionPreviewRequestDecoder requestDecoder,
			ExtractionRequestContextFactory requestContextFactory,
			SyncExtractionAdmission admission) {
		this.previewService = previewService;
		this.requestDecoder = requestDecoder;
		this.requestContextFactory = requestContextFactory;
		this.admission = admission;
	}

	@PostMapping
	public WebAsyncTask<ResponseEntity<?>> preview(HttpServletRequest servletRequest) {
		String requestId = UUID.randomUUID().toString();
		UUID ownerId = null;
		if (this.admission != null) {
			try {
				this.admission.earlyCheck();
				ownerId = principal().userId();
			}
			catch (SyncExtractionAdmissionException failure) {
				ResponseEntity<?> response = ExtractionPreviewHttpResponses.admissionProblem(failure);
				return new WebAsyncTask<>(() -> response);
			}
		}
		UUID capturedOwnerId = ownerId;
		ExtractionRequestContext requestContext = this.requestContextFactory.start();
		WebAsyncTask<ResponseEntity<?>> task = new WebAsyncTask<>(
				requestContext.timeoutMillis(),
				() -> processRequest(servletRequest, requestId, requestContext, capturedOwnerId));
		task.onTimeout(() -> {
			requestContext.cancel();
			return ExtractionPreviewHttpResponses.problem(
					ProblemCode.INTERNAL_ERROR, requestId);
		});
		task.onError(() -> {
			requestContext.cancel();
			return ExtractionPreviewHttpResponses.problem(
					ProblemCode.INTERNAL_ERROR, requestId);
		});
		task.onCompletion(requestContext::cancel);
		return task;
	}

	private ResponseEntity<?> processRequest(
			HttpServletRequest servletRequest,
			String requestId,
			ExtractionRequestContext requestContext,
			UUID ownerId) {
		ExtractionPreviewRequestDecoder.Result decoded =
				this.requestDecoder.decode(servletRequest, requestContext.remainingBudget());
		if (decoded instanceof ExtractionPreviewRequestDecoder.Rejected rejected) {
			if (rejected.cancelRequest()) {
				requestContext.cancel();
			}
			return ExtractionPreviewHttpResponses.problem(
					rejected.problemCode(), requestId);
		}

		try (SyncExtractionAdmission.Lease lease = this.admission == null ? null
				: this.admission.admit(ownerId, PaidExtractionOperation.PREVIEW,
						requestContext::isCancelled);
				SyncExtractionAdmission.ProviderBoundary ignored = lease == null ? null
						: lease.enterProviderBoundary()) {
			ExtractionPreviewResponse response = this.previewService.preview(
					requestId,
					((ExtractionPreviewRequestDecoder.Accepted) decoded).target(),
					requestContext);
			return ExtractionPreviewHttpResponses.success(response);
		}
		catch (SyncExtractionAdmissionException failure) {
			return ExtractionPreviewHttpResponses.admissionProblem(failure);
		}
		catch (RuntimeException exception) {
			requestContext.cancel();
			return ExtractionPreviewHttpResponses.problem(
					ProblemCode.INTERNAL_ERROR, requestId);
		}
	}

	private static RequestPrincipal principal() {
		Object value = SecurityContextHolder.getContext().getAuthentication().getPrincipal();
		if (value instanceof RequestPrincipal principal) return principal;
		throw new IllegalStateException("authenticated extraction principal missing");
	}
}
