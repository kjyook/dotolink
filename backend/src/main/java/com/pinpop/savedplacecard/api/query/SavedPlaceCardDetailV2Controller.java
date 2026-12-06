package com.pinpop.savedplacecard.api.query;

import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailV2Query;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailV2Result;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailV2UseCase;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v2/saved-place-cards")
public final class SavedPlaceCardDetailV2Controller {
    private ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase> neutralReaders;
    @org.springframework.beans.factory.annotation.Autowired void neutralReaders(ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase> providers){this.neutralReaders=providers;}


	private final ObjectProvider<GetSavedPlaceCardDetailV2UseCase> details;
	private final SavedPlaceCardQueryOwnerResolver owners;
	private final QueryDiagnosticObserver diagnostics;

	public SavedPlaceCardDetailV2Controller(
			ObjectProvider<GetSavedPlaceCardDetailV2UseCase> details,
			SavedPlaceCardQueryOwnerResolver owners) {
		this(details, owners, QueryDiagnosticObserver.NONE);
	}

	@org.springframework.beans.factory.annotation.Autowired
	public SavedPlaceCardDetailV2Controller(ObjectProvider<GetSavedPlaceCardDetailV2UseCase> details,
			SavedPlaceCardQueryOwnerResolver owners, ObjectProvider<QueryDiagnosticObserver> diagnostics) {
		this(details, owners, available(diagnostics));
	}

	private SavedPlaceCardDetailV2Controller(ObjectProvider<GetSavedPlaceCardDetailV2UseCase> details,
			SavedPlaceCardQueryOwnerResolver owners, QueryDiagnosticObserver diagnostics) {
		this.details = details;
		this.owners = owners;
		this.diagnostics = QueryDiagnosticObserver.safe(diagnostics);
	}

	@GetMapping("/**")
	public ResponseEntity<byte[]> detail(
			HttpServletRequest request, Authentication authentication) {
		try (var scope = this.diagnostics.open()) {
			var response = detailWithinScope(request, authentication);
			this.diagnostics.event(QueryDiagnosticObserver.Boundary.QUERY_RETURN, QueryDiagnosticObserver.Result.RETURNED,
					response.getBody() == null ? 0 : response.getBody().length);
			return response;
		}
	}

	private ResponseEntity<byte[]> detailWithinScope(HttpServletRequest request, Authentication authentication) {
		UUID ownerId = ownerId(authentication);
		if (ownerId == null) {
			this.diagnostics.event(QueryDiagnosticObserver.Boundary.OWNER, QueryDiagnosticObserver.Result.NO_JOB, 0);
			return unavailable();
		}
		this.diagnostics.event(QueryDiagnosticObserver.Boundary.OWNER, QueryDiagnosticObserver.Result.PASSED, 0);
		SavedPlaceCardQueryRequestDecoder.DetailResult decoded =
				SavedPlaceCardQueryRequestDecoder.detailV2(request);
		if (!(decoded instanceof SavedPlaceCardQueryRequestDecoder.DetailAccepted accepted)) { {
			this.diagnostics.event(QueryDiagnosticObserver.Boundary.REQUEST_DECODE, QueryDiagnosticObserver.Result.INVALID, 0);
			return SavedPlaceCardQueryHttpResponses.problem(
					SavedPlaceCardQueryProblemCode.PLACE_CARD_QUERY_INVALID);
		} } else { }
        var neutral=NeutralSavedPlaceDetailHttp.tryRead(request,ownerId,accepted.cardId(),neutralReaders);if(neutral!=null)return neutral;
		GetSavedPlaceCardDetailV2UseCase useCase = availableUseCase();
		if (useCase == null) {
			this.diagnostics.event(QueryDiagnosticObserver.Boundary.USE_CASE, QueryDiagnosticObserver.Result.UNAVAILABLE, 0);
			return unavailable();
		}
		var projection = SavedPlaceCardDetailProjection.selector(request);
		this.diagnostics.event(QueryDiagnosticObserver.Boundary.SELECTOR, switch (projection ){
			case LEGACY -> QueryDiagnosticObserver.Result.LEGACY; case MAP_FIRST, MAP_FIRST_DESCRIPTION -> QueryDiagnosticObserver.Result.MAP_FIRST;
			case INVALID -> QueryDiagnosticObserver.Result.INVALID;
		}, 0);
		if (projection == SavedPlaceCardDetailProjection.Selector.INVALID)
			return SavedPlaceCardQueryHttpResponses.problem(SavedPlaceCardQueryProblemCode.PLACE_CARD_QUERY_INVALID);
		try {
			GetSavedPlaceCardDetailV2Result result = useCase.get(
					new GetSavedPlaceCardDetailV2Query(ownerId, accepted.cardId()));
			this.diagnostics.event(QueryDiagnosticObserver.Boundary.QUERY_RETURN, QueryDiagnosticObserver.Result.PASSED, 0);
			if (result instanceof GetSavedPlaceCardDetailV2Result.Found found) { {
				var response = SavedPlaceCardDetailV2HttpResponses.detail(found.detail());
				return projection != SavedPlaceCardDetailProjection.Selector.LEGACY
						? SavedPlaceCardDetailProjection.wrap(response, found.detail().mapFirstEnrichment(), this.diagnostics,
                                projection == SavedPlaceCardDetailProjection.Selector.MAP_FIRST_DESCRIPTION) : response;
			} } else { }
			if (result instanceof GetSavedPlaceCardDetailV2Result.NotFound) { {
				this.diagnostics.event(QueryDiagnosticObserver.Boundary.QUERY_RETURN, QueryDiagnosticObserver.Result.NO_JOB, 0);
				return SavedPlaceCardQueryHttpResponses.problem(
						SavedPlaceCardQueryProblemCode.PLACE_CARD_NOT_FOUND);
			} } else { }
			if (result instanceof GetSavedPlaceCardDetailV2Result.Failed failed) { {
				this.diagnostics.event(QueryDiagnosticObserver.Boundary.QUERY_RETURN,
						failed.reason() == GetSavedPlaceCardDetailV2Result.Reason.TEMPORARILY_UNAVAILABLE
								? QueryDiagnosticObserver.Result.UNAVAILABLE : QueryDiagnosticObserver.Result.UNEXPECTED, 0);
				return SavedPlaceCardQueryHttpResponses.problem(failed.reason()
						== GetSavedPlaceCardDetailV2Result.Reason.TEMPORARILY_UNAVAILABLE
								? SavedPlaceCardQueryProblemCode.PLACE_CARD_TEMPORARILY_UNAVAILABLE
								: SavedPlaceCardQueryProblemCode.PLACE_CARD_INTERNAL_ERROR);
			} } else { }
		}
		catch (RuntimeException failure) {
			this.diagnostics.event(QueryDiagnosticObserver.Boundary.QUERY_RETURN, QueryDiagnosticObserver.Result.UNEXPECTED, 0);
			// Private query and invariant details never cross the HTTP boundary.
		}
		return SavedPlaceCardQueryHttpResponses.problem(
				SavedPlaceCardQueryProblemCode.PLACE_CARD_INTERNAL_ERROR);
	}

	private UUID ownerId(Authentication authentication) {
		try {
			return this.owners.resolveOwnerId(authentication);
		}
		catch (RuntimeException failure) {
			this.diagnostics.event(QueryDiagnosticObserver.Boundary.OWNER, QueryDiagnosticObserver.Result.UNEXPECTED, 0);
			return null;
		}
	}

	private GetSavedPlaceCardDetailV2UseCase availableUseCase() {
		try {
			return this.details.getIfAvailable();
		}
		catch (RuntimeException failure) {
			this.diagnostics.event(QueryDiagnosticObserver.Boundary.USE_CASE, QueryDiagnosticObserver.Result.UNEXPECTED, 0);
			return null;
		}
	}

	private static <T> T available(ObjectProvider<T> provider) {
		try {
			return provider.getIfAvailable();
		}
		catch (RuntimeException failure) {
			return null;
		}
	}

	private static ResponseEntity<byte[]> unavailable() {
		return SavedPlaceCardQueryHttpResponses.problem(
				SavedPlaceCardQueryProblemCode.PLACE_CARD_TEMPORARILY_UNAVAILABLE);
	}
}
