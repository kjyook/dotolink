package com.pinpop.savedplacecard.api.libraryux;

import java.time.Duration;

import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryObservationSink.Operation;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryObservationSink.Outcome;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryObservationSink.Reason;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryRequestDecoder.Accepted;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryRequestDecoder.CardRequest;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryRequestDecoder.FavoriteRequest;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryRequestDecoder.ListRequest;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryRequestDecoder.MutationRequest;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryRequestDecoder.Rejected;
import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase;
import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase.MutationCommand;
import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase.MutationResult;
import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase.Result;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Always-present route shell for the default-off PP-195 graph. */
@RestController
@RequestMapping("/api/v2/saved-place-library")
public final class SavedPlaceLibraryController {
    private ObjectProvider<com.pinpop.savedplacecard.application.port.in.NeutralLibraryCardUseCase> neutralMutations;
    @org.springframework.beans.factory.annotation.Autowired void neutralMutations(ObjectProvider<com.pinpop.savedplacecard.application.port.in.NeutralLibraryCardUseCase> providers){this.neutralMutations=providers;}
    private ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase> neutralCards;
    @org.springframework.beans.factory.annotation.Autowired void neutralCards(ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase> providers){this.neutralCards=providers;}
    private ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase> neutralLibraries;
    @org.springframework.beans.factory.annotation.Autowired void neutralLibraries(ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase> providers){this.neutralLibraries=providers;}


	private final ObjectProvider<SavedPlaceLibraryUseCase> useCases;
	private final SavedPlaceLibraryAvailability availability;
	private final SavedPlaceLibraryObservationSink observations;

	public SavedPlaceLibraryController(
			ObjectProvider<SavedPlaceLibraryUseCase> useCases,
			SavedPlaceLibraryAvailability availability,
			SavedPlaceLibraryObservationSink observations) {
		this.useCases = useCases;
		this.availability = availability;
		this.observations = observations;
	}

	@GetMapping
	public ResponseEntity<byte[]> list(HttpServletRequest request, Authentication authentication) {
		long started = System.nanoTime();
		try {
            var neutral=com.pinpop.savedplacecard.api.query.NeutralSavedPlaceLibraryHttp.tryRead(request,authentication!=null&&authentication.getPrincipal() instanceof SavedPlaceLibraryRequestPrincipal principal?principal.userId():null,"LIBRARY_UX",neutralLibraries);if(neutral!=null)return neutral;
			var decoded = SavedPlaceLibraryRequestDecoder.list(request);
			if (decoded instanceof Rejected<ListRequest> rejected) {
				return terminal(rejected.code(), Operation.LIST, started);
			}
			SavedPlaceLibraryUseCase useCase = useCase(authentication);
			if (useCase == null) return terminal(unavailableCode(), Operation.LIST, started);
			ListRequest input = ((Accepted<ListRequest>) decoded).request();
			Result<com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Page> result =
					useCase.list(new Query(owner(authentication),
							input.search() == null ? null : input.search().normalized(),
							input.search() == null ? null : input.search().escapedLikeLiteral(),
							input.category(), input.favoriteOnly(), input.execution(), input.sort(),
							input.limit(), input.cursor(), input.includeUserConfirmed(), input.includeMapSaved()));
			if (result instanceof Result.Success<?> success) {
				var page = (com.pinpop.savedplacecard.domain.libraryux
						.SavedPlaceLibraryModels.Page) success.value();
				return success(SavedPlaceLibraryHttpResponses.list(page, input.includeUserConfirmed(), input.includeMapSaved()),
						Operation.LIST, started, page.items().size());
			}
			return terminal(code(((Result.Failure<?>) result).reason()), Operation.LIST, started);
		}
		catch (RuntimeException failure) {
			return terminal(internalCode(), Operation.LIST, started);
		}
	}

	@GetMapping("/cards/{cardId}/keywords")
	public ResponseEntity<byte[]> keywords(HttpServletRequest request, Authentication authentication,
			@PathVariable("cardId") String cardId) {
		long started = System.nanoTime();
		try {
			var decoded = SavedPlaceLibraryRequestDecoder.keywords(request, cardId);
			if (decoded instanceof Rejected<CardRequest> rejected) {
				return terminal(rejected.code(), Operation.KEYWORDS, started);
			}
            var neutral=com.pinpop.savedplacecard.api.query.NeutralSavedPlaceContractHttp.keywords(request,authentication!=null&&authentication.getPrincipal() instanceof SavedPlaceLibraryRequestPrincipal principal?principal.userId():null,((Accepted<CardRequest>)decoded).request().cardId(),neutralCards);if(neutral!=null)return neutral;
			SavedPlaceLibraryUseCase useCase = useCase(authentication);
			if (useCase == null) return terminal(unavailableCode(), Operation.KEYWORDS, started);
			CardRequest input = ((Accepted<CardRequest>) decoded).request();
			var result = useCase.keywords(owner(authentication), input.cardId(), input.includeUserConfirmed(), input.includeMapSaved());
			if (result instanceof Result.Success<?> success) {
				var keywords = (com.pinpop.savedplacecard.domain.libraryux
						.SavedPlaceLibraryModels.KeywordSet) success.value();
				return success(SavedPlaceLibraryHttpResponses.keywords(keywords),
						Operation.KEYWORDS, started, keywords.keywords().size());
			}
			return terminal(code(((Result.Failure<?>) result).reason()),
					Operation.KEYWORDS, started);
		}
		catch (RuntimeException failure) {
			return terminal(internalCode(), Operation.KEYWORDS, started);
		}
	}

	@GetMapping("/cards/{cardId}/favorite")
	public ResponseEntity<byte[]> favoriteState(HttpServletRequest request,
			Authentication authentication, @PathVariable("cardId") String cardId) {
		long started = System.nanoTime();
		try {
			var decoded = SavedPlaceLibraryRequestDecoder.favoriteState(request, cardId);
			if (decoded instanceof Rejected<CardRequest> rejected) {
				return terminal(rejected.code(), Operation.FAVORITE_STATE, started);
			}
            var neutral=com.pinpop.savedplacecard.api.query.NeutralSavedPlaceContractHttp.authorize(request,authentication!=null&&authentication.getPrincipal() instanceof SavedPlaceLibraryRequestPrincipal principal?principal.userId():null,((Accepted<CardRequest>)decoded).request().cardId(),neutralCards);if(neutral!=null)return neutral;
            var neutralAction=neutralCardAction(authentication,((Accepted<CardRequest>)decoded).request(),"favoriteState",started);if(neutralAction!=null)return neutralAction;
			SavedPlaceLibraryUseCase useCase = useCase(authentication);
			if (useCase == null) return terminal(unavailableCode(), Operation.FAVORITE_STATE, started);
			CardRequest input = ((Accepted<CardRequest>) decoded).request();
			var result = useCase.favoriteState(owner(authentication), input.cardId());
			if (result instanceof Result.Success<?> success) {
				var favorite = (SavedPlaceLibraryUseCase.FavoriteState) success.value();
				return success(SavedPlaceLibraryHttpResponses.favoriteState(favorite),
						Operation.FAVORITE_STATE, started, null);
			}
			return terminal(code(((Result.Failure<?>) result).reason()),
					Operation.FAVORITE_STATE, started);
		}
		catch (RuntimeException failure) {
			return terminal(internalCode(), Operation.FAVORITE_STATE, started);
		}
	}

	@PutMapping("/cards/{cardId}/favorite")
	public ResponseEntity<byte[]> favorite(HttpServletRequest request, Authentication authentication,
			@PathVariable("cardId") String cardId) {
		long started = System.nanoTime();
		try {
			var decoded = SavedPlaceLibraryRequestDecoder.favorite(request, cardId);
			if (decoded instanceof Rejected<FavoriteRequest> rejected) {
				return terminal(rejected.code(), Operation.FAVORITE, started);
			}
            var neutral=com.pinpop.savedplacecard.api.query.NeutralSavedPlaceContractHttp.authorize(request,authentication!=null&&authentication.getPrincipal() instanceof SavedPlaceLibraryRequestPrincipal principal?principal.userId():null,((Accepted<FavoriteRequest>)decoded).request().cardId(),neutralCards);if(neutral!=null)return neutral;
            var neutralAction=neutralCardAction(authentication,((Accepted<FavoriteRequest>)decoded).request(),"favorite",started);if(neutralAction!=null)return neutralAction;
			SavedPlaceLibraryUseCase useCase = useCase(authentication);
			if (useCase == null) return terminal(unavailableCode(), Operation.FAVORITE, started);
			FavoriteRequest input = ((Accepted<FavoriteRequest>) decoded).request();
			MutationResult result = useCase.favorite(new MutationCommand(owner(authentication),
					input.cardId(), input.revision(), input.idempotencyKey(), input.favorite()));
			return mutation(result, Operation.FAVORITE, started);
		}
		catch (RuntimeException failure) {
			return terminal(internalCode(), Operation.FAVORITE, started);
		}
	}

	@DeleteMapping("/cards/{cardId}")
	public ResponseEntity<byte[]> remove(HttpServletRequest request, Authentication authentication,
			@PathVariable("cardId") String cardId) {
		long started = System.nanoTime();
		try {
			var decoded = SavedPlaceLibraryRequestDecoder.remove(request, cardId);
			if (decoded instanceof Rejected<MutationRequest> rejected) {
				return terminal(rejected.code(), Operation.REMOVE, started);
			}
            var neutral=com.pinpop.savedplacecard.api.query.NeutralSavedPlaceContractHttp.authorize(request,authentication!=null&&authentication.getPrincipal() instanceof SavedPlaceLibraryRequestPrincipal principal?principal.userId():null,((Accepted<MutationRequest>)decoded).request().cardId(),neutralCards);if(neutral!=null)return neutral;
            var neutralAction=neutralCardAction(authentication,((Accepted<MutationRequest>)decoded).request(),"remove",started);if(neutralAction!=null)return neutralAction;
			SavedPlaceLibraryUseCase useCase = useCase(authentication);
			if (useCase == null) return terminal(unavailableCode(), Operation.REMOVE, started);
			MutationRequest input = ((Accepted<MutationRequest>) decoded).request();
			MutationResult result = useCase.remove(new MutationCommand(owner(authentication),
					input.cardId(), input.revision(), input.idempotencyKey(), null));
			return mutation(result, Operation.REMOVE, started);
		}
		catch (RuntimeException failure) {
			return terminal(internalCode(), Operation.REMOVE, started);
		}
	}

    private ResponseEntity<byte[]> neutralCardAction(Authentication authentication,Object input,String action,long started){
        if(authentication==null||!(authentication.getPrincipal() instanceof SavedPlaceLibraryRequestPrincipal principal)||neutralCards==null)return null;
        java.util.UUID card=input instanceof CardRequest c?c.cardId():input instanceof FavoriteRequest f?f.cardId():((MutationRequest)input).cardId();
        try{var reader=neutralCards.getIfAvailable();if(reader==null||!reader.contains(principal.userId(),card,System.nanoTime()+2_000_000_000L))return null;
            var service=neutralMutations==null?null:neutralMutations.getIfAvailable();if(service==null)throw new IllegalStateException("neutral library unavailable");
            if(action.equals("favoriteState")){var result=service.favoriteState(principal.userId(),card,System.nanoTime()+2_000_000_000L);if(result instanceof Result.Success<?> success)return SavedPlaceLibraryHttpResponses.favoriteState((SavedPlaceLibraryUseCase.FavoriteState)success.value());return terminal(code(((Result.Failure<?>)result).reason()),Operation.FAVORITE_STATE,started);}
            FavoriteRequest favorite=input instanceof FavoriteRequest f?f:null;MutationRequest remove=input instanceof MutationRequest m?m:null;
            return mutation(service.mutate(new MutationCommand(principal.userId(),card,favorite==null?remove.revision():favorite.revision(),favorite==null?remove.idempotencyKey():favorite.idempotencyKey(),favorite==null?null:favorite.favorite()),System.nanoTime()+3_000_000_000L),favorite==null?Operation.REMOVE:Operation.FAVORITE,started);
        }catch(RuntimeException failure){return com.pinpop.savedplacecard.api.query.NeutralSavedPlaceContractHttp.failure(failure);}
    }

	private SavedPlaceLibraryUseCase useCase(Authentication authentication) {
		return authentication != null && authentication.getPrincipal()
				instanceof SavedPlaceLibraryRequestPrincipal && this.availability.available()
				? this.useCases.getIfAvailable() : null;
	}

	private static java.util.UUID owner(Authentication authentication) {
		return ((SavedPlaceLibraryRequestPrincipal) authentication.getPrincipal()).userId();
	}

	private ResponseEntity<byte[]> mutation(
			MutationResult result, Operation operation, long started) {
		if (result instanceof MutationResult.Favorite favorite) {
			return success(SavedPlaceLibraryHttpResponses.favorite(favorite),
					operation, started, null);
		}
		if (result instanceof MutationResult.Removed removed) {
			return success(SavedPlaceLibraryHttpResponses.removed(removed),
					operation, started, null);
		}
		return terminal(code(((MutationResult.Failure) result).reason()), operation, started);
	}

	private ResponseEntity<byte[]> success(ResponseEntity<byte[]> response,
			Operation operation, long started, Integer count) {
		observe(operation, Outcome.SUCCESS, Reason.NONE, started, count);
		return response;
	}

	private ResponseEntity<byte[]> terminal(
			SavedPlaceLibraryProblemCode code, Operation operation, long started) {
		ResponseEntity<byte[]> response = SavedPlaceLibraryHttpResponses.problem(code);
		observe(operation, Outcome.FAILURE, Reason.valueOf(
				code.name().substring("SAVED_PLACE_LIBRARY_".length())), started, null);
		return response;
	}

	private void observe(Operation operation, Outcome outcome, Reason reason,
			long started, Integer count) {
		try {
			this.observations.record(operation, outcome, reason,
					Duration.ofNanos(Math.max(0L, System.nanoTime() - started)), count);
		}
		catch (RuntimeException ignored) {
			// Closed observations never alter an owner-private terminal response.
		}
	}

	private static SavedPlaceLibraryProblemCode code(
			SavedPlaceLibraryUseCase.Reason reason) {
		return switch (reason) {
			case REQUEST_INVALID -> SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_REQUEST_INVALID;
			case CURSOR_INVALID -> SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_CURSOR_INVALID;
			case NOT_FOUND -> SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_NOT_FOUND;
			case REVISION_CONFLICT -> SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_REVISION_CONFLICT;
			case IDEMPOTENCY_CONFLICT -> SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_IDEMPOTENCY_CONFLICT;
			case LIMIT_EXHAUSTED -> SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_LIMIT_EXHAUSTED;
			case TEMPORARILY_UNAVAILABLE -> SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE;
			case INTERNAL_ERROR -> SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_INTERNAL_ERROR;
		};
	}

	private static SavedPlaceLibraryProblemCode unavailableCode() {
		return SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE;
	}

	private static SavedPlaceLibraryProblemCode internalCode() {
		return SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_INTERNAL_ERROR;
	}
}
