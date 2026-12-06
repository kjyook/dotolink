package com.pinpop.placeenrichment.application.port.out;

import java.util.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;

/** V4-only model contract; each delivery has one Naver preparation and no repair call. */
public interface NaverMinimalModelPort {
    String RESOURCE_ROOT="place-enrichment/naver-direct-joint-v2/";
    record NaverInput(NaverJointModelPort.TargetInput target,NaverJointEvidence evidence,Set<Field> requested,
            boolean keywordsAllowed,boolean introductionAllowed){
        public NaverInput{Objects.requireNonNull(target);Objects.requireNonNull(evidence);requested=Set.copyOf(requested);}
        @Override public String toString(){return "MinimalNaverInput[<redacted>]";}
    }
    NeutralEnrichmentModelPort.Prepared<NaverMinimalModelOutput> prepareNaver(NaverInput input);
    NeutralEnrichmentModelPort.Prepared<NaverMinimalModelOutput> prepareWeb(NaverJointModelPort.WebInput input);
    NeutralEnrichmentModelPort.Prepared<List<NaverJointDescription.Sentence>> prepareDescription(NaverJointDescription.Allowed input);
}
