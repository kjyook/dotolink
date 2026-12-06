package com.pinpop.savedplacecard.api.query;

import com.pinpop.savedplacecard.application.port.in.query.*;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;

/** Explicit neutral projection at the two approved v2 paths. Old requests retain their old response. */
final class NeutralSavedPlaceDetailHttp {
    private NeutralSavedPlaceDetailHttp(){}
    static ResponseEntity<byte[]> tryRead(HttpServletRequest request,UUID owner,UUID card,ObjectProvider<ReadNeutralSavedPlaceUseCase> providers){
        var header=PlaceContractHeader.parse(Collections.list(request.getHeaders(PlaceContractHeader.NAME)));
        if(header==PlaceContractHeader.MALFORMED)return problem(400,"PLACE_CARD_QUERY_INVALID",false);
        int pathLimit = limit(request.getRequestURI());
        var contract = pathLimit > 0
                ? SavedPlaceSourceContract.parse(request.getHeaders(SavedPlaceSourceContract.HEADER))
                : SavedPlaceSourceContract.LEGACY;
        boolean tiktok = contract.includesTikTok();
        if (contract == SavedPlaceSourceContract.MALFORMED) return problem(400,"PLACE_CARD_QUERY_INVALID",false);
        if (tiktok && header != PlaceContractHeader.NEUTRAL_V2) return problem(409,"PLACE_CONTRACT_REQUIRED",false);
        var selectors=Collections.list(request.getHeaders("X-PinPop-Enrichment-Projection"));
        boolean summaries=selectors.equals(List.of("naver-direct-v2"));
        boolean direct=summaries||selectors.equals(List.of("naver-direct-v1"));
        if(direct&&header==PlaceContractHeader.UNSUPPORTED)return problem(400,"PLACE_CARD_QUERY_INVALID",false);
        if(SavedPlaceCardDetailProjection.selector(request)==SavedPlaceCardDetailProjection.Selector.INVALID&&!direct)return problem(400,"PLACE_CARD_QUERY_INVALID",false);
        int nestedLimit=direct?pathLimit:0;
        if(direct&&nestedLimit==0)return problem(400,"PLACE_CARD_QUERY_INVALID",false);
        if(providers==null)return direct||tiktok?problem(503,"PLACE_CARD_TEMPORARILY_UNAVAILABLE",true):null;
        try {
            var reader=providers.getIfAvailable();
            if(reader==null)return direct||header.negotiated()?problem(503,"PLACE_CARD_TEMPORARILY_UNAVAILABLE",true):null;
            long deadline=System.nanoTime()+2_000_000_000L;
            if(!reader.contains(owner,card,deadline)) {
                if((direct||header.negotiated())&&reader.containsLegacy(owner,card,deadline))
                    return direct?problem(400,"PLACE_CARD_QUERY_INVALID",false):problem(410,"PLACE_DATA_EPOCH_EXPIRED",false);
                return direct||tiktok?problem(404,"PLACE_CARD_NOT_FOUND",false):null;
            }
            if ((!tiktok && reader.containsTikTokOnly(owner, card, deadline)) || reader.containsHiddenSourcesOnly(owner, card, deadline, contract))
                return problem(404,"PLACE_CARD_NOT_FOUND",false);
            if(direct?header!=PlaceContractHeader.NEUTRAL_V2:!header.negotiated())return problem(409,"PLACE_CONTRACT_REQUIRED",false);
            if(summaries){
                var value=contract.includesYoutube() ? reader.enrichedDetailWithSummaries(owner,card,deadline,contract) : tiktok?reader.enrichedDetailWithSummaries(owner,card,deadline,true):reader.enrichedDetailWithSummaries(owner,card,deadline);if(value.isEmpty())return problem(404,"PLACE_CARD_NOT_FOUND",false);
                var json=SavedPlaceCardQueryJson.mapper();var v=value.get();
                if(json.writeValueAsBytes(v.detail()).length>nestedLimit)return problem(503,"PLACE_CARD_TEMPORARILY_UNAVAILABLE",true);
                var wrapper=new LinkedHashMap<String,Object>();wrapper.put("schemaVersion",v.schemaVersion());wrapper.put("detail",v.detail());
                wrapper.put("enrichment",v.enrichment());wrapper.put("freshness",v.freshness());wrapper.put("fieldSummaries",v.fieldSummaries());wrapper.put("practicalDetails",v.practicalDetails());
                byte[] body=json.writeValueAsBytes(wrapper);
                if(body.length>2097152){wrapper.remove("fieldSummaries");wrapper.remove("practicalDetails");body=json.writeValueAsBytes(wrapper);}
                return body.length<=2097152?echo(contract, SavedPlaceCardQueryHttpResponses.successBytes(body)):problem(503,"PLACE_CARD_TEMPORARILY_UNAVAILABLE",true);
            }
            if(direct){
                var value=contract.includesYoutube() ? reader.enrichedDetail(owner,card,deadline,contract) : tiktok?reader.enrichedDetail(owner,card,deadline,true):reader.enrichedDetail(owner,card,deadline);if(value.isEmpty())return problem(404,"PLACE_CARD_NOT_FOUND",false);
                var json=SavedPlaceCardQueryJson.mapper();byte[] nested=json.writeValueAsBytes(value.get().detail());
                if(nested.length>nestedLimit)return problem(503,"PLACE_CARD_TEMPORARILY_UNAVAILABLE",true);
                byte[] body=json.writeValueAsBytes(value.get());
                return body.length<=2097152?echo(contract, SavedPlaceCardQueryHttpResponses.successBytes(body)):problem(503,"PLACE_CARD_TEMPORARILY_UNAVAILABLE",true);
            }
            var detail = contract.includesYoutube() ? reader.detail(owner,card,deadline,contract) : tiktok ? reader.detail(owner,card,deadline,true) : reader.detail(owner,card,deadline);
            return detail.map(value->echo(contract, NeutralSavedPlaceContractHttp.response(header,value,4_194_304)))
                .orElseGet(()->problem(404,"PLACE_CARD_NOT_FOUND",false));
        } catch(NeutralSavedPlaceReadFailure rejected){
            return problem(rejected.code()==NeutralSavedPlaceReadFailure.Code.PLACE_DATA_EPOCH_CHANGED?410:503,
                rejected.code()==NeutralSavedPlaceReadFailure.Code.PLACE_DATA_EPOCH_CHANGED?"PLACE_DATA_EPOCH_EXPIRED":"PLACE_CAPABILITY_UNAVAILABLE",false);
        } catch(RuntimeException unavailable){return problem(503,"PLACE_CARD_TEMPORARILY_UNAVAILABLE",true);}
    }
    static ResponseEntity<byte[]> echo(boolean tiktok, ResponseEntity<byte[]> response) {
        return echo(SavedPlaceSourceContract.tiktok(tiktok), response);
    }
    static ResponseEntity<byte[]> echo(SavedPlaceSourceContract contract, ResponseEntity<byte[]> response) {
        if (contract.wire() == null || !response.getStatusCode().is2xxSuccessful()) return response;
        var headers = new org.springframework.http.HttpHeaders();
        headers.putAll(response.getHeaders());
        headers.set(SavedPlaceSourceContract.HEADER, contract.wire());
        return new ResponseEntity<>(response.getBody(), headers, response.getStatusCode());
    }
    static int limit(String path){
        if(path.matches("/api/v2/saved-place-cards/[0-9a-f-]{36}"))return 262144;
        if(path.matches("/api/v2/saved-place-card-details/[0-9a-f-]{36}"))return 1048576;
        return 0;
    }
    static ResponseEntity<byte[]> problem(int status,String code,boolean retryable){return SavedPlaceCardQueryHttpResponses.problem(status,code,retryable);}
}
