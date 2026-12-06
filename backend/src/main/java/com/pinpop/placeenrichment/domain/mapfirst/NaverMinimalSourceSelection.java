package com.pinpop.placeenrichment.domain.mapfirst;

import java.time.Duration;
import java.util.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;

/** V4 information eligibility only. It never grants photo ownership or assumes missing identity is wrong. */
public final class NaverMinimalSourceSelection {
    private NaverMinimalSourceSelection() { }
    public static boolean candidate(String title,String text) {
        String all = Objects.toString(text,"");
        if(all.isBlank())return false;
        String body=visibleBody(all);
        String header=heading(body);
        if(gateHeader(header))return false;
        if(gateHeader(Objects.toString(title,"").strip()))body=body.replaceAll("(?im)^\\s*(?:reference|request(?:\\s+id)?|error(?:\\s+code)?|ray(?:\\s+id)?)\\s*[:#]?[^\\r\\n]*$","");
        // Footer words do not invalidate the venue text around them. Only entire gate pages are rejected.
        String useful=body.replaceAll("(?iu)(?:아이디\\s*(?:/\\s*비밀번호\\s*)?찾기|비밀번호\\s*(?:찾기|재설정)|계정\\s*(?:찾기|복구)|홈으로|뒤로가기|고객센터|forgot\\s+(?:your\\s+)?(?:password|username)|account\\s+recovery|back\\s+to\\s+(?:home|login)|로그인|회원가입|이용약관|개인정보(?:처리방침)?|쿠키|동의|login|sign[ -]?in|cookies?|terms(?: of (?:use|service))?|privacy(?: policy)?|please|이 필요합니다|이 필요해요|이 필요|을 해주세요|to continue|you must|필요합니다|해주세요|하세요|이 페이지를 보려면|접근하려면|[\\p{P}\\s])", "");
        return !useful.isBlank();
    }
    private static String visibleBody(String text){
        return Objects.toString(text,"").replaceAll("(?is)<head\\b[^>]*>.*?</head\\s*>"," ").replaceAll("(?s)<[^>]*>","\n");
    }
    private static String heading(String body){
        return body.strip().lines().filter(line->!line.isBlank()).findFirst().orElse("")
            .replaceFirst("^[#>*_`\\s]+","").strip();
    }
    private static boolean accessGate(String title,String text,boolean usable){
        if(usable)return false;
        String label=Objects.toString(title,"").strip(),header=heading(visibleBody(text));
        return gateHeader(label)||gateHeader(header)||(label+" "+header).matches("(?isu).*(?:로그인|login|sign[ -]?in).*");
    }
    private static boolean gateHeader(String text){
        return text.matches("(?i)(?:access denied|forbidden|captcha|robot verification|접근이 차단되었습니다)[.!:]*(?:\\s*(?:reference|request|error|ray|#).*)?");
    }
    public static boolean eligible(SearchSource source){
        return source.searchCoverage()!=SourceCoverage.BLOCKED&&candidate(source.document().title(),source.document().text());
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
        boolean usable=candidate(result.title(),result.text());
        boolean blocked=result.coverage()==SourceCoverage.BLOCKED||accessGate(result.title(),result.text(),usable);
        if(!requested||!bound||blocked||!usable)
            return new SourceAcquisition(source,SourceAcquisitionOutcome.CONTENT_INVALID,blocked?SourceCoverage.BLOCKED:SourceCoverage.UNKNOWN,"joint_content_invalid",
                List.of(new Attempt(depth,AttemptOutcome.CONTENT_INVALID,null,Duration.ZERO)),null);
        var layer=new EvidenceLayer(EvidenceLayerKind.EXTRACT,result.title(),result.text(),publication,result.coverage());
        return new SourceAcquisition(source,SourceAcquisitionOutcome.EXTRACT_USABLE,result.coverage(),"joint_extract_usable",
            List.of(new Attempt(depth,AttemptOutcome.SUCCESS,null,Duration.ZERO)),new LayeredEvidence(source.document().sourceId(),original,List.of(layer),false));
    }
}
