package com.pinpop.savedplacecard.api.query.mappreviewv2;

import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsQuery;
import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsResult;
import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsUseCase;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Owner-private exact map-preview collection endpoint. */
@RestController
@RequestMapping("/api/v2/saved-place-map-pins")
public final class SavedPlaceMapPreviewController {
    private ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralMapUseCase> neutralMaps;
    @org.springframework.beans.factory.annotation.Autowired void neutralMaps(ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralMapUseCase> providers){this.neutralMaps=providers;}


	private final ObjectProvider<ListSavedPlaceMapPreviewsUseCase> useCases;
	private final SavedPlaceMapPreviewOwnerResolver owners;
	private final SavedPlaceMapPreviewAvailability availability;

	public SavedPlaceMapPreviewController(
			ObjectProvider<ListSavedPlaceMapPreviewsUseCase> useCases,
			SavedPlaceMapPreviewOwnerResolver owners,
			SavedPlaceMapPreviewAvailability availability) {
		this.useCases = useCases;
		this.owners = owners;
		this.availability = availability;
	}

	@GetMapping
	public ResponseEntity<byte[]> list(
			HttpServletRequest request, Authentication authentication) {
		try {
			SavedPlaceMapPreviewRequestDecoder.Result decoded =
					SavedPlaceMapPreviewRequestDecoder.decode(request);
			if (!(decoded instanceof SavedPlaceMapPreviewRequestDecoder.Accepted accepted)) {
				return SavedPlaceMapPreviewHttpResponses.problem(
						SavedPlaceMapPreviewProblemCode.PLACE_CARD_MAP_PREVIEW_QUERY_INVALID);
			}
			UUID ownerId = this.owners.resolveOwnerId(authentication);
            var neutral=neutral(request,ownerId,accepted);if(neutral!=null)return neutral;
			if (ownerId == null || !this.availability.available()) {
				return unavailable();
			}
			ListSavedPlaceMapPreviewsUseCase useCase = this.useCases.getIfAvailable();
			if (useCase == null) {
				return unavailable();
			}
			ListSavedPlaceMapPreviewsResult result = useCase.list(
					new ListSavedPlaceMapPreviewsQuery(ownerId, accepted.cursor(), accepted.includeUserConfirmed(), accepted.includeAddress(), accepted.includeMapSaved()));
			if (result instanceof ListSavedPlaceMapPreviewsResult.Listed listed) {
				return SavedPlaceMapPreviewHttpResponses.success(listed.page());
			}
			if (result instanceof ListSavedPlaceMapPreviewsResult.InvalidCursor) {
				return SavedPlaceMapPreviewHttpResponses.problem(
						SavedPlaceMapPreviewProblemCode.PLACE_CARD_MAP_PREVIEW_CURSOR_INVALID);
			}
			if (result instanceof ListSavedPlaceMapPreviewsResult.Failed failed
					&& failed.reason()
							== ListSavedPlaceMapPreviewsResult.Reason.TEMPORARILY_UNAVAILABLE) {
				return unavailable();
			}
		}
		catch (RuntimeException failure) {
			// Owner, cursor, stored data and serializer details stay inside this boundary.
		}
		return SavedPlaceMapPreviewHttpResponses.problem(
				SavedPlaceMapPreviewProblemCode.PLACE_CARD_MAP_PREVIEW_INTERNAL_ERROR);
	}

    private ResponseEntity<byte[]> neutral(HttpServletRequest request,UUID owner,SavedPlaceMapPreviewRequestDecoder.Accepted input){
        var header=com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.parse(java.util.Collections.list(request.getHeaders(com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.NAME)));
        if(header==com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.MALFORMED)return SavedPlaceMapPreviewHttpResponses.problem(SavedPlaceMapPreviewProblemCode.PLACE_CARD_MAP_PREVIEW_QUERY_INVALID);if(owner==null||neutralMaps==null)return null;
        try{var reader=neutralMaps.getIfAvailable();if(reader==null)return header.negotiated()?unavailable():null;long deadline=System.nanoTime()+2_000_000_000L;
            if(!header.negotiated())return reader.hasNaver(owner,input.includeMapSaved(),deadline)?SavedPlaceMapPreviewHttpResponses.problem(SavedPlaceMapPreviewProblemCode.PLACE_CONTRACT_REQUIRED):null;
            var result=reader.read(new com.pinpop.savedplacecard.application.port.in.query.ReadNeutralMapUseCase.Query(owner,input.cursor(),input.includeUserConfirmed(),input.includeAddress(),input.includeMapSaved(),header.wire()),deadline);
            return com.pinpop.savedplacecard.api.query.NeutralSavedPlaceContractHttp.response(header,result,4_194_304);
        }catch(com.pinpop.savedplacecard.application.port.in.query.ReadNeutralMapUseCase.InvalidCursor invalid){return SavedPlaceMapPreviewHttpResponses.problem(SavedPlaceMapPreviewProblemCode.PLACE_CARD_MAP_PREVIEW_CURSOR_INVALID);}
        catch(com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure denied){return SavedPlaceMapPreviewHttpResponses.problem(denied.code()==com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure.Code.PLACE_DATA_EPOCH_CHANGED?SavedPlaceMapPreviewProblemCode.PLACE_DATA_EPOCH_EXPIRED:SavedPlaceMapPreviewProblemCode.PLACE_CAPABILITY_UNAVAILABLE);}
        catch(RuntimeException unavailable){return unavailable();}
    }

	private static ResponseEntity<byte[]> unavailable() {
		return SavedPlaceMapPreviewHttpResponses.problem(
				SavedPlaceMapPreviewProblemCode.PLACE_CARD_MAP_PREVIEW_TEMPORARILY_UNAVAILABLE);
	}
}
