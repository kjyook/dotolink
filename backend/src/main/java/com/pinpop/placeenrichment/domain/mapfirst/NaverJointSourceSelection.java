package com.pinpop.placeenrichment.domain.mapfirst;

import java.time.Duration;
import java.util.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;

/** V3 information eligibility only. It never grants photo ownership or assumes missing identity is wrong. */
public final class NaverJointSourceSelection {
    private NaverJointSourceSelection() { }
    public static boolean candidate(String title,String text) {
        String all = Objects.toString(title,"")+"\n"+Objects.toString(text,"");
        return !all.isBlank() && !isBoilerplateOnly(all);
    }
    public static Optional<SourceAcquisition> usable(SourceAcquisition source) {
        if(!source.outcome().usable()||source.evidence()==null||source.coverage()==SourceCoverage.BLOCKED
            ||!source.source().document().sourceId().equals(source.evidence().sourceId())
            ||!source.source().document().url().equals(source.evidence().sourceUrl()))return Optional.empty();
        var layer=source.evidence().layers().getFirst();
        return layer.coverage()!=SourceCoverage.BLOCKED && candidate(layer.title(),layer.text()) ? Optional.of(source) : Optional.empty();
    }
    public static SourceAcquisition completeExtract(SearchSource source,ProviderResult result,ExtractDepth depth,String publication) {
        var original=source.document().url();var effective=result.finalUrl()==null?result.returnedUrl():result.finalUrl();
        boolean requested=canonicalUrl(original).equals(canonicalUrl(result.requestedUrl())) && canonicalUrl(original).equals(canonicalUrl(result.returnedUrl()));
        String a=original.getHost().toLowerCase(Locale.ROOT),b=effective.getHost().toLowerCase(Locale.ROOT);
        boolean bound=canonicalUrl(original).equals(canonicalUrl(effective))||a.equals(b)
            ||Set.of(a,b).stream().allMatch(host->Set.of("blog.naver.com","m.blog.naver.com").contains(host));
        if(!requested||!bound||result.coverage()==SourceCoverage.BLOCKED||!candidate(result.title(),result.text()))
            return new SourceAcquisition(source,SourceAcquisitionOutcome.CONTENT_INVALID,SourceCoverage.UNKNOWN,"joint_content_invalid",
                List.of(new Attempt(depth,AttemptOutcome.CONTENT_INVALID,null,Duration.ZERO)),null);
        var layer=new EvidenceLayer(EvidenceLayerKind.EXTRACT,result.title(),result.text(),publication,result.coverage());
        return new SourceAcquisition(source,SourceAcquisitionOutcome.EXTRACT_USABLE,result.coverage(),"joint_extract_usable",
            List.of(new Attempt(depth,AttemptOutcome.SUCCESS,null,Duration.ZERO)),new LayeredEvidence(source.document().sourceId(),original,List.of(layer),false));
    }
}
