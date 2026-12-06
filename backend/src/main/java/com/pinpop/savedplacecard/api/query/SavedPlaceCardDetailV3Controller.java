package com.pinpop.savedplacecard.api.query;

import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailV3UseCase;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public final class SavedPlaceCardDetailV3Controller {
    private ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase> neutralReaders;
    @org.springframework.beans.factory.annotation.Autowired void neutralReaders(ObjectProvider<com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase> providers){this.neutralReaders=providers;}

    private final ObjectProvider<GetSavedPlaceCardDetailV3UseCase> details;
    private final SavedPlaceCardQueryOwnerResolver owners;
    private final QueryDiagnosticObserver diagnostics;
    public SavedPlaceCardDetailV3Controller(ObjectProvider<GetSavedPlaceCardDetailV3UseCase> details, SavedPlaceCardQueryOwnerResolver owners) {
        this(details, owners, QueryDiagnosticObserver.NONE);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public SavedPlaceCardDetailV3Controller(ObjectProvider<GetSavedPlaceCardDetailV3UseCase> details,
            SavedPlaceCardQueryOwnerResolver owners, ObjectProvider<QueryDiagnosticObserver> diagnostics) {
        this(details, owners, availableDiagnostic(diagnostics));
    }
    private SavedPlaceCardDetailV3Controller(ObjectProvider<GetSavedPlaceCardDetailV3UseCase> details,
            SavedPlaceCardQueryOwnerResolver owners, QueryDiagnosticObserver diagnostics) {
        this.details=details; this.owners=owners; this.diagnostics=QueryDiagnosticObserver.safe(diagnostics);
    }
    @GetMapping("/api/v2/saved-place-card-details/**")
    public ResponseEntity<byte[]> detail(HttpServletRequest request, Authentication authentication) {
        try (var scope = this.diagnostics.open()) {
            var response = detailWithinScope(request, authentication);
            this.diagnostics.event(QueryDiagnosticObserver.Boundary.QUERY_RETURN, QueryDiagnosticObserver.Result.RETURNED,
                    response.getBody() == null ? 0 : response.getBody().length);
            return response;
        }
    }
    private ResponseEntity<byte[]> detailWithinScope(HttpServletRequest request, Authentication authentication) {
        QueryDiagnosticObserver.Boundary boundary = QueryDiagnosticObserver.Boundary.OWNER;
        try {
            var owner = owners.resolveOwnerId(authentication);
            if (owner == null) { this.diagnostics.event(QueryDiagnosticObserver.Boundary.OWNER, QueryDiagnosticObserver.Result.NO_JOB, 0); return unavailable(); }
            this.diagnostics.event(QueryDiagnosticObserver.Boundary.OWNER, QueryDiagnosticObserver.Result.PASSED, 0);
            boundary = QueryDiagnosticObserver.Boundary.REQUEST_DECODE;
            var decoded = SavedPlaceCardQueryRequestDecoder.detailV3(request);
            if (!(decoded instanceof SavedPlaceCardQueryRequestDecoder.DetailAccepted accepted)) { {
                this.diagnostics.event(QueryDiagnosticObserver.Boundary.REQUEST_DECODE, QueryDiagnosticObserver.Result.INVALID, 0);
                return SavedPlaceCardQueryHttpResponses.problem(SavedPlaceCardQueryProblemCode.PLACE_CARD_QUERY_INVALID);
            } } else { }
            var neutral=NeutralSavedPlaceDetailHttp.tryRead(request,owner,accepted.cardId(),neutralReaders);if(neutral!=null)return neutral;
            boundary = QueryDiagnosticObserver.Boundary.USE_CASE;
            var useCase=details.getIfAvailable();if(useCase==null)return unavailable();
            boundary = QueryDiagnosticObserver.Boundary.SELECTOR;
            var projection = SavedPlaceCardDetailProjection.selector(request);
            this.diagnostics.event(QueryDiagnosticObserver.Boundary.SELECTOR, switch (projection ){
                case LEGACY -> QueryDiagnosticObserver.Result.LEGACY;
                case MAP_FIRST, MAP_FIRST_DESCRIPTION -> QueryDiagnosticObserver.Result.MAP_FIRST;
                case INVALID -> QueryDiagnosticObserver.Result.INVALID;
            }, 0);
            if (projection == SavedPlaceCardDetailProjection.Selector.INVALID)
                return SavedPlaceCardQueryHttpResponses.problem(SavedPlaceCardQueryProblemCode.PLACE_CARD_QUERY_INVALID);
            boundary = QueryDiagnosticObserver.Boundary.QUERY_RETURN;
            var result = useCase.get(owner, accepted.cardId(), accepted.includeMapSaved());
            this.diagnostics.event(QueryDiagnosticObserver.Boundary.QUERY_RETURN, QueryDiagnosticObserver.Result.PASSED, 0);
            return result.map(value -> {
                var response = SavedPlaceCardDetailV3HttpResponses.detail(value, accepted.includeMapSaved());
                if (projection == SavedPlaceCardDetailProjection.Selector.MAP_FIRST_DESCRIPTION)
                    return SavedPlaceCardDetailProjection.wrap(response,
                            value instanceof com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV3.Kakao kakao
                                ? kakao.detail().mapFirstEnrichment() : null, this.diagnostics, true);
                return accepted.includeMapSaved()
                    ? SavedPlaceCardDetailProjection.wrap(response, projection == SavedPlaceCardDetailProjection.Selector.MAP_FIRST && value instanceof com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV3.Kakao kakao ? kakao.detail().mapFirstEnrichment() : null, this.diagnostics)
                    : projection == SavedPlaceCardDetailProjection.Selector.MAP_FIRST
                    ? SavedPlaceCardDetailProjection.wrap(response, value instanceof com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetailV3.Kakao kakao ? kakao.detail().mapFirstEnrichment() : null, this.diagnostics) : response;
            }).orElseGet(() -> {
                this.diagnostics.event(QueryDiagnosticObserver.Boundary.QUERY_RETURN, QueryDiagnosticObserver.Result.NO_JOB, 0);
                return SavedPlaceCardQueryHttpResponses.problem(SavedPlaceCardQueryProblemCode.PLACE_CARD_NOT_FOUND);
            });
        } catch (RuntimeException unavailable) { this.diagnostics.event(boundary, QueryDiagnosticObserver.Result.UNEXPECTED, 0); return unavailable(); }
    }
    private static ResponseEntity<byte[]> unavailable() { return SavedPlaceCardQueryHttpResponses.problem(SavedPlaceCardQueryProblemCode.PLACE_CARD_TEMPORARILY_UNAVAILABLE); }
    private static QueryDiagnosticObserver availableDiagnostic(ObjectProvider<QueryDiagnosticObserver> provider) {
        try {
            return provider.getIfAvailable();
        } catch (RuntimeException unavailable) {
            return QueryDiagnosticObserver.NONE;
        }
    }
}
