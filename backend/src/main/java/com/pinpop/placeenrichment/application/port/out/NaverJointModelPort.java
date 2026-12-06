package com.pinpop.placeenrichment.application.port.out;

import java.util.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.mapfirst.NaverJointModelOutput.MenuContext;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;

/** A new typed execution contract; legacy Generation keeps MODEL_MAP=FEATURE_REVIEW. */
public interface NaverJointModelPort {
    String RESOURCE_ROOT = "place-enrichment/naver-direct-joint-v1/";
    NeutralEnrichmentModelPort.Prepared<NaverJointModelOutput> prepareNaver(NaverInput input);
    NeutralEnrichmentModelPort.Prepared<NaverJointModelOutput> prepareWeb(WebInput input);
    NeutralEnrichmentModelPort.Prepared<List<NaverJointDescription.Sentence>> prepareDescription(NaverJointDescription.Allowed input);
    record TargetInput(String name, String address, String category, String branchName) {
        public TargetInput {
            bounded(name, "target name", 512, false); bounded(address, "target address", 1024, false);
            if (category != null) bounded(category, "target category", 512, false);
            if (branchName != null) bounded(branchName, "target branch", 512, false);
        }
        @Override public String toString() { return "JointTarget[<redacted>]"; }
    }
    record NaverInput(TargetInput target, List<NaverJointEvidence.Document> documents, Set<Field> requested, boolean keywordsAllowed, boolean introductionAllowed) {
        public NaverInput {
            Objects.requireNonNull(target); documents = List.copyOf(documents); requested = Set.copyOf(requested);
            require(!documents.isEmpty() && documents.size() <= 2 && NaverPlaceObservation.FIELDS.containsAll(requested), "joint Naver input cap");
        }
        @Override public String toString() { return "JointNaverInput[<redacted>]"; }
    }
    record WebInput(TargetInput target, List<NeutralEnrichmentModelPort.Document> documents, Set<Field> missing,
            List<MenuContext> menus, boolean keywordsAllowed, boolean introductionAllowed, String group,
            List<String> existingNaverKeywords,int remainingKeywordSlots) {
        public WebInput(TargetInput target,List<NeutralEnrichmentModelPort.Document> documents,Set<Field> missing,
                List<MenuContext> menus,boolean keywordsAllowed,boolean introductionAllowed,String group){
            this(target,documents,missing,menus,keywordsAllowed,introductionAllowed,group,List.of(),16);
        }
        public WebInput {
            Objects.requireNonNull(target); documents = List.copyOf(documents); missing = Set.copyOf(missing); menus = List.copyOf(menus);
            existingNaverKeywords=List.copyOf(existingNaverKeywords);
            require(existingNaverKeywords.size()<=16 && remainingKeywordSlots>=0 && remainingKeywordSlots<=16-existingNaverKeywords.size(),"keyword context cap");
            require(!documents.isEmpty() && documents.size() <= 3 && !missing.isEmpty() && NaverPlaceObservation.FIELDS.containsAll(missing), "joint Web input cap");
            require(menus.size() <= 3 && menus.stream().map(MenuContext::ref).distinct().count() == menus.size(), "menu context cap");
            require(Set.of("PRIMARY", "FEATURES_REVIEWS", "MENU_PRICES", "PARKING_HOURS").contains(group), "unknown group");
        }
        @Override public String toString() { return "JointWebInput[<redacted>]"; }
    }
}
