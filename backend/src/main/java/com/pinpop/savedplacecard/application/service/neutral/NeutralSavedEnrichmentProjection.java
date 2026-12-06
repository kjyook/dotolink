package com.pinpop.savedplacecard.application.service.neutral;

import java.time.Instant;
import java.util.LinkedHashMap;
import com.pinpop.placeenrichment.application.port.in.query.ReadNeutralEnrichmentUseCase;
import com.pinpop.savedplacecard.application.port.in.query.*;
import static com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceEnrichedDetail.*;

/** Maps the neighboring public port into saved-card-owned DTOs without framework serialization. */
final class NeutralSavedEnrichmentProjection {
    private NeutralSavedEnrichmentProjection(){}
    static NeutralSavedPlaceEnrichedDetail from(NeutralSavedPlaceDetail detail,ReadNeutralEnrichmentUseCase.View view){
        Enrichment enrichment=null;Freshness freshness=null;
        if(view!=null&&view.enrichment()!=null){
            var v=view.enrichment();var fields=new LinkedHashMap<String,FieldState>();v.fields().forEach((key,value)->fields.put(key,new FieldState(value.applicability(),value.status(),value.factIds())));
            enrichment=new Enrichment(v.status(),v.policyVersion(),time(v.researchedAt()),v.reason(),fields,
                v.facts().stream().map(f->new Fact(f.id(),f.field(),f.value(),f.citationIds())).toList(),
                v.citations().stream().map(c->new Citation(c.id(),c.sourceKind(),c.retrievalMethod(),c.sourceOrigin(),c.pageDigest(),time(c.observedAt()),time(c.publishedAt()))).toList(),
                v.keywords().stream().map(k->new Keyword(k.id(),k.text(),k.citationIds())).toList(),
                v.conflicts().stream().map(c->new Conflict(c.field(),c.alternatives().stream().map(a->new Alternative(a.value(),a.citationIds())).toList(),c.selectedValue(),c.selectionReason())).toList(),
                v.warnings().stream().map(w->new Warning(w.code(),w.field())).toList(),v.description()==null?null:new Description(v.description().text(),v.description().citationIds()));
            if(view.freshness()!=null)freshness=new Freshness(time(view.freshness().evaluatedAt()),view.freshness().staleCitationIds());
        }
        return new NeutralSavedPlaceEnrichedDetail(NeutralSavedPlaceEnrichedDetail.isSocial(detail) ? "saved-place-detail-enriched.social.v2" : isTikTok(detail) ? "saved-place-detail-enriched.tiktok.v1" : "saved-place-detail.neutral.v3",detail,enrichment,freshness);
    }
    static NeutralSavedPlaceEnrichedDetail.WithSummaries withSummaries(NeutralSavedPlaceDetail detail,ReadNeutralEnrichmentUseCase.View view){
        var legacy=from(detail,view);var summaries=new LinkedHashMap<String,FieldSummary>();
        if(view!=null)view.fieldSummaries().forEach((field,summary)->summaries.put(field,new FieldSummary(summary.text(),summary.factIds())));
        var details=new LinkedHashMap<String,java.util.List<PracticalDetail>>();
        if(view!=null)view.practicalDetails().forEach((field,rows)->details.put(field,rows.stream().map(row->{
            if(row instanceof ReadNeutralEnrichmentUseCase.MenuDetail menu)return (PracticalDetail)new MenuDetail(menu.factId(),menu.menuName());
            if(row instanceof ReadNeutralEnrichmentUseCase.PriceDetail price)return (PracticalDetail)new PriceDetail(price.factId(),price.menuName(),price.priceText());
            var line=(ReadNeutralEnrichmentUseCase.LineDetail)row;return (PracticalDetail)new LineDetail(line.factId(),line.label(),line.value());
        }).toList()));
        return new NeutralSavedPlaceEnrichedDetail.WithSummaries(NeutralSavedPlaceEnrichedDetail.isSocial(detail) ? "saved-place-detail-enriched.social.v3" : isTikTok(detail) ? "saved-place-detail-enriched.tiktok.v2" : "saved-place-detail.neutral.v4",detail,legacy.enrichment(),legacy.freshness(),summaries,details);
    }
    private static String time(Instant value){return value==null?null:value.toString();}
}
