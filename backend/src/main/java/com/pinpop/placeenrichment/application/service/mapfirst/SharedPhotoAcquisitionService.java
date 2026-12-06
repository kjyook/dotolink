package com.pinpop.placeenrichment.application.service.mapfirst;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import java.util.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
/** Image repair has one public-page reservation and no model, Tavily or recommendation dependency. */
public final class SharedPhotoAcquisitionService {
    private final DirectPlaceEvidencePort direct;
    public SharedPhotoAcquisitionService(DirectPlaceEvidencePort direct){this.direct=Objects.requireNonNull(direct);}
    public NeutralEnrichmentExecutionPort.Run acquire(MapFirstSourceSelection.TargetProfile target,NeutralEnrichmentCallAccess access){
        return acquire(target, access, false);
    }

    public NeutralEnrichmentExecutionPort.Run acquire(MapFirstSourceSelection.TargetProfile target,
            NeutralEnrichmentCallAccess access, boolean progressive) {
        access.check();var profile=access.profile(Source.NAVER_PUBLIC_HTML).orElseThrow(()->new NeutralEnrichmentCallAccess.Stopped(NeutralEnrichmentResult.Reason.CAPABILITY_EXPIRED,true));
        var request=new NeutralEnrichmentDispatch(NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP,Map.of(Source.NAVER_PUBLIC_HTML,Set.of("name","address")),Set.of("name","address"),Set.of(),Set.of());
        if(!request.permits(Map.of(Source.NAVER_PUBLIC_HTML,profile),access.now())
            ||!access.inputPermitsQuery(Set.of("name",NaverDirectIdentity.queryAddressField(target.target())))
            ||!profile.permits(Capability.FETCH_IMAGE,Set.of("photoCandidates"),access.now())
            ||!profile.permits(Capability.PERSIST_IMAGE,Set.of("photoCandidates"),access.now()))
            throw new NeutralEnrichmentCallAccess.Stopped(NeutralEnrichmentResult.Reason.CAPABILITY_EXPIRED,true);
        if(!access.available(NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP))throw new NeutralEnrichmentCallAccess.Stopped(access.unavailableReason(NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP),false);
        var allowed=new HashSet<>(Set.of("name","address","photoCandidates"));if(profile.fieldAllowlist().contains("htmlDocument"))allowed.add("htmlDocument");
        try(var reservation=access.reserve(request)){
            reservation.preparePermit();
            try(var observed=direct.collect(target,Set.copyOf(allowed),access.remaining(SharedPhotoExecution.ACQUISITION),reservation,NaverParserVersion.V5)){
                access.check();
                if(!observed.usable())throw new NeutralEnrichmentCallAccess.Stopped(observed.failure()==NaverPlaceObservation.Failure.ACCESS_BLOCKED?NeutralEnrichmentResult.Reason.ACCESS_BLOCKED:NeutralEnrichmentResult.Reason.PROVIDER_UNAVAILABLE,observed.failure()==NaverPlaceObservation.Failure.ACCESS_BLOCKED);
                var sources=direct.photos(observed,target);
                try {
                    var selection = progressive
                        ? NaverDirectImageCandidates.selectProgressive(sources, List.of(), List.of())
                        : NaverDirectImageCandidates.selectJoint(sources, List.of(), List.of(), access.scopedPhotoRecovery());
                    var text = NeutralEnrichmentResult.empty(NeutralEnrichmentResult.Status.FAILED,
                        NeutralEnrichmentResult.Reason.SOURCE_INCOMPLETE, access.now());
                    return new NeutralEnrichmentExecutionPort.Run(text, selection);
                }
                finally{sources.forEach(NaverPlaceObservation::close);}
            }
        }
    }
}
