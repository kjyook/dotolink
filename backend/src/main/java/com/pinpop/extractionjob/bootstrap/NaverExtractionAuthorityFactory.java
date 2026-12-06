package com.pinpop.extractionjob.bootstrap;
import com.pinpop.extractionjob.application.port.out.*;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
/** Pure factory shared by the two explicitly classified runtime bootstraps. */
final class NaverExtractionAuthorityFactory {
    private NaverExtractionAuthorityFactory() { }
    static NaverResultAuthority create(ObjectProvider<NeutralPlaceAccessUseCase> providers){
        return new NaverResultAuthority(){
            private NeutralPlaceAccessUseCase access(){var value=providers.getIfAvailable();if(value==null)throw new IllegalStateException("Naver capability unavailable");return value;}
            public UUID currentEpoch(UUID owner,boolean producer){var access=access();var state=access.state(owner);if(producer)access.bind(owner,state.dataEpoch(),NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,List.of("name"));return state.dataEpoch();}
            public void requireMetadata(UUID owner,UUID epoch){if(!epoch.equals(access().readableState(owner).dataEpoch()))throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED);}
            public void require(UUID owner,UUID epoch,List<ExtractionJobWorkerStore.Right> rights,boolean producer){access().require(owner,epoch,rights.stream().map(r->new NeutralPlaceAccessUseCase.Binding(NeutralPlaceAccessUseCase.Source.valueOf(r.source()),r.rightsProfileId(),r.rightsProfileDigest(),r.effectiveFieldAllowlist(),r.validUntil(),r.retentionDeadline())).toList(),producer);}
        };
    }
}
