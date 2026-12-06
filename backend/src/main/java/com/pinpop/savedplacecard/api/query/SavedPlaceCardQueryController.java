package com.pinpop.savedplacecard.api.query;

import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailQuery;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailResult;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailUseCase;
import com.pinpop.savedplacecard.application.port.in.query.ListSavedPlaceCardsQuery;
import com.pinpop.savedplacecard.application.port.in.query.ListSavedPlaceCardsResult;
import com.pinpop.savedplacecard.application.port.in.query.ListSavedPlaceCardsUseCase;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/saved-place-cards")
public final class SavedPlaceCardQueryController {
    private ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase> neutralLibraries;
    @org.springframework.beans.factory.annotation.Autowired void neutralLibraries(ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase> providers){this.neutralLibraries=providers;}

    private ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase> neutralReaders;
    @org.springframework.beans.factory.annotation.Autowired void neutralReaders(ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase> providers){this.neutralReaders=providers;}


	private final ObjectProvider<GetSavedPlaceCardDetailUseCase> details;
	private final ObjectProvider<ListSavedPlaceCardsUseCase> lists;
	private final SavedPlaceCardQueryOwnerResolver owners;

	public SavedPlaceCardQueryController(
			ObjectProvider<GetSavedPlaceCardDetailUseCase> details,
			ObjectProvider<ListSavedPlaceCardsUseCase> lists,
			SavedPlaceCardQueryOwnerResolver owners) {
		this.details = details;
		this.lists = lists;
		this.owners = owners;
	}

	@GetMapping
	public ResponseEntity<byte[]> list(
			HttpServletRequest request, Authentication authentication) {
		UUID ownerId = ownerId(authentication);
		if (ownerId == null) {
			return unavailable();
		}
        var neutral=com.pinpop.savedplacecard.api.query.NeutralSavedPlaceLibraryHttp.tryRead(request,ownerId,"CARD_LIST_V1",neutralLibraries);if(neutral!=null)return neutral;
		ListSavedPlaceCardsUseCase useCase = available(this.lists);
		if (useCase == null) {
			return unavailable();
		}
		SavedPlaceCardQueryRequestDecoder.ListResult decoded =
				SavedPlaceCardQueryRequestDecoder.list(request);
		if (!(decoded instanceof SavedPlaceCardQueryRequestDecoder.ListAccepted accepted)) {
			return SavedPlaceCardQueryHttpResponses.problem(
					SavedPlaceCardQueryProblemCode.PLACE_CARD_QUERY_INVALID);
		}
		try {
			ListSavedPlaceCardsResult result = useCase.list(new ListSavedPlaceCardsQuery(
					ownerId, accepted.categoryGroupCode(), accepted.regionCode(),
					accepted.limit(), accepted.cursor()));
			if (result instanceof ListSavedPlaceCardsResult.Listed listed) {
				return SavedPlaceCardQueryHttpResponses.list(listed.page());
			}
			if (result instanceof ListSavedPlaceCardsResult.InvalidCursor) {
				return SavedPlaceCardQueryHttpResponses.problem(
						SavedPlaceCardQueryProblemCode.PLACE_CARD_CURSOR_INVALID);
			}
			if (result instanceof ListSavedPlaceCardsResult.Failed failed) {
				return SavedPlaceCardQueryHttpResponses.problem(failed.reason()
						== ListSavedPlaceCardsResult.Reason.TEMPORARILY_UNAVAILABLE
								? SavedPlaceCardQueryProblemCode.PLACE_CARD_TEMPORARILY_UNAVAILABLE
								: SavedPlaceCardQueryProblemCode.PLACE_CARD_INTERNAL_ERROR);
			}
		}
		catch (RuntimeException exception) {
			// Query input and exception details never cross the HTTP boundary.
		}
		return SavedPlaceCardQueryHttpResponses.problem(
				SavedPlaceCardQueryProblemCode.PLACE_CARD_INTERNAL_ERROR);
	}

	@GetMapping("/*")
	public ResponseEntity<byte[]> detail(
			HttpServletRequest request, Authentication authentication) {
		UUID ownerId = ownerId(authentication);
		if (ownerId == null) {
			return unavailable();
		}
		SavedPlaceCardQueryRequestDecoder.DetailResult decoded =
				SavedPlaceCardQueryRequestDecoder.detail(request);
		if (!(decoded instanceof SavedPlaceCardQueryRequestDecoder.DetailAccepted accepted)) {
			return SavedPlaceCardQueryHttpResponses.problem(
					SavedPlaceCardQueryProblemCode.PLACE_CARD_QUERY_INVALID);
		}
        var neutral=NeutralSavedPlaceDetailHttp.tryRead(request,ownerId,accepted.cardId(),neutralReaders);if(neutral!=null)return neutral;
		GetSavedPlaceCardDetailUseCase useCase = available(this.details);
		if (useCase == null) {
			return unavailable();
		}
		try {
			GetSavedPlaceCardDetailResult result = useCase.get(new GetSavedPlaceCardDetailQuery(
					ownerId, accepted.cardId()));
			if (result instanceof GetSavedPlaceCardDetailResult.Found found) {
				return SavedPlaceCardQueryHttpResponses.detail(found.detail());
			}
			if (result instanceof GetSavedPlaceCardDetailResult.NotFound) {
				return SavedPlaceCardQueryHttpResponses.problem(
						SavedPlaceCardQueryProblemCode.PLACE_CARD_NOT_FOUND);
			}
			if (result instanceof GetSavedPlaceCardDetailResult.Failed failed) {
				return SavedPlaceCardQueryHttpResponses.problem(failed.reason()
						== GetSavedPlaceCardDetailResult.Reason.TEMPORARILY_UNAVAILABLE
								? SavedPlaceCardQueryProblemCode.PLACE_CARD_TEMPORARILY_UNAVAILABLE
								: SavedPlaceCardQueryProblemCode.PLACE_CARD_INTERNAL_ERROR);
			}
		}
		catch (RuntimeException exception) {
			// Query input and exception details never cross the HTTP boundary.
		}
		return SavedPlaceCardQueryHttpResponses.problem(
				SavedPlaceCardQueryProblemCode.PLACE_CARD_INTERNAL_ERROR);
	}

	private UUID ownerId(Authentication authentication) {
		try {
			return this.owners.resolveOwnerId(authentication);
		}
		catch (RuntimeException exception) {
			return null;
		}
	}

	private static <T> T available(ObjectProvider<T> provider) {
		try {
			return provider.getIfAvailable();
		}
		catch (RuntimeException exception) {
			return null;
		}
	}

	private static ResponseEntity<byte[]> unavailable() {
		return SavedPlaceCardQueryHttpResponses.problem(
				SavedPlaceCardQueryProblemCode.PLACE_CARD_TEMPORARILY_UNAVAILABLE);
	}
}
