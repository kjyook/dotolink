package com.pinpop.savedplacecard.api.visit;

import java.util.UUID;
import com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** Authenticated exact successor routes, present even when new writes are disabled. */
@RestController
@RequestMapping("/api/v2/saved-place-cards/{cardId}")
public final class LocationVisitController {
    private final ObjectProvider<LocationVisitUseCase> useCases;
    private final SavedPlaceVisitAvailability reads;
    public LocationVisitController(ObjectProvider<LocationVisitUseCase> useCases,SavedPlaceVisitAvailability reads) {
        this.useCases=useCases;this.reads=reads;
    }
    @PostMapping("/visits")
    public ResponseEntity<byte[]> visit(@PathVariable String cardId,HttpServletRequest request,Authentication auth) {
        try {
            var common=SavedPlaceVisitRequestDecoder.common(request,cardId,"/visits",true,
                SavedPlaceVisitRequestDecoder.IfMatch.FORBIDDEN,true,"/api/v2/saved-place-cards/");
            if(common.rejected()!=null) return problem(common.rejected());
            var body=SavedPlaceVisitRequestDecoder.body(request,1024);
            if(body.rejected()!=null) return problem(body.rejected());
            var root=body.root();
            if(root==null || !root.isObject() || root.size()!=2 || !root.has("completionMethod") || !root.has("location")) return invalid();
            var method=root.get("completionMethod");var fix=root.get("location");
            if(!method.isString() || !"LOCATION".equals(method.stringValue()) || !fix.isObject() || fix.size()!=4
                || !fix.has("latitude") || !fix.has("longitude") || !fix.has("accuracyMeters") || !fix.has("capturedAt")
                || !fix.get("latitude").isNumber() || !fix.get("longitude").isNumber() || !fix.get("accuracyMeters").isNumber()
                || !fix.get("capturedAt").isString()) return invalid();
            var sample=new LocationVisitUseCase.Fix(fix.get("latitude").decimalValue(),fix.get("longitude").decimalValue(),
                fix.get("accuracyMeters").decimalValue(),fix.get("capturedAt").stringValue());
            UUID owner=owner(auth);
            // Reuse the bounded canonical fingerprint validator before any readiness or receipt access.
            com.pinpop.savedplacecard.application.port.in.visit.LocationVisitInput.validate(owner,common.cardId(),sample);
            var service=reads.available()?useCases.getIfAvailable():null;
            if(service==null) return unavailable();
            var result=service.visit(new LocationVisitUseCase.Command(owner,common.cardId(),common.idempotencyKey(),sample,SavedPlaceVisitRequestDecoder.placeContract(request)));
            if(result instanceof LocationVisitUseCase.Recorded done) return SavedPlaceVisitHttpResponses.locationVisit(done);
            var reason=((LocationVisitUseCase.Failed)result).reason();
            return problem(reason==com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult.Reason.INTERNAL
                ? SavedPlaceVisitProblemCode.VISIT_INTERNAL_ERROR : SavedPlaceVisitProblemCode.valueOf(reason.name().startsWith("PLACE_")?reason.name():"VISIT_"+reason.name()));
        } catch(SavedPlaceVisitRequestDecoder.NeutralHeaderInvalid malformed){return problem(malformed.code);}
        catch(IllegalArgumentException invalid) { return invalid(); }
        catch(RuntimeException failure) { return problem(SavedPlaceVisitProblemCode.VISIT_INTERNAL_ERROR); }
    }
    @GetMapping("/visit-state")
    public ResponseEntity<byte[]> state(@PathVariable String cardId,HttpServletRequest request,Authentication auth) {
        try {
            var common=SavedPlaceVisitRequestDecoder.common(request,cardId,"/visit-state",false,
                SavedPlaceVisitRequestDecoder.IfMatch.FORBIDDEN,false,"/api/v2/saved-place-cards/");
            if(common.rejected()!=null) return problem(common.rejected());
            var service=reads.available()?useCases.getIfAvailable():null;
            if(service==null) return unavailable();
            var result=service.state(new SavedPlaceVisitCommands.GetState(owner(auth),common.cardId(),SavedPlaceVisitRequestDecoder.placeContract(request)));
            if(result instanceof LocationVisitUseCase.Found found) return SavedPlaceVisitHttpResponses.locationState(found);
            if(result instanceof LocationVisitUseCase.NotFound) return problem(SavedPlaceVisitProblemCode.VISIT_NOT_FOUND);
            var reason=((LocationVisitUseCase.StateFailed)result).reason();if(reason.name().startsWith("PLACE_"))return problem(SavedPlaceVisitProblemCode.valueOf(reason.name()));
            return reason==com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitStateResult.Reason.INTERNAL
                ? problem(SavedPlaceVisitProblemCode.VISIT_INTERNAL_ERROR):unavailable();
        }catch(SavedPlaceVisitRequestDecoder.NeutralHeaderInvalid malformed){return problem(malformed.code);}catch(RuntimeException failure){return problem(SavedPlaceVisitProblemCode.VISIT_INTERNAL_ERROR);}
    }
    private static UUID owner(Authentication auth) {
        if(auth!=null && auth.getPrincipal() instanceof VisitRequestPrincipal principal) return principal.userId();
        throw new IllegalStateException("authenticated visit principal missing");
    }
    private static ResponseEntity<byte[]> invalid(){return problem(SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);}
    private static ResponseEntity<byte[]> unavailable(){return problem(SavedPlaceVisitProblemCode.VISIT_TEMPORARILY_UNAVAILABLE);}
    private static ResponseEntity<byte[]> problem(SavedPlaceVisitProblemCode code){return SavedPlaceVisitHttpResponses.problem(code);}
}
