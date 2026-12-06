package com.pinpop.savedplacecard.api.query;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase;
import com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
/** Common negotiation for existing owner-card reads/mutations, including replay after removal. */
public final class NeutralSavedPlaceContractHttp {
    private NeutralSavedPlaceContractHttp(){ }
    public static ResponseEntity<byte[]> response(PlaceContractHeader header,Object value,int cap){
        var json=SavedPlaceCardQueryJson.mapper();var tree=json.readTree(json.writeValueAsBytes(value));
        if (value instanceof com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase.Page page
                && "saved-place-library.neutral.v2".equals(page.schemaVersion())) {
            for (var item : tree.required("items")) ((tools.jackson.databind.node.ObjectNode) item).remove("primarySource");
        }
        if(!header.negotiated()||header==PlaceContractHeader.NEUTRAL&&!legacy(tree))return NeutralSavedPlaceDetailHttp.problem(409,"PLACE_CONTRACT_REQUIRED",false);
        var bytes=json.writeValueAsBytes(tree);if(bytes.length>cap)throw new IllegalStateException("neutral response bound");return SavedPlaceCardQueryHttpResponses.successBytes(bytes);
    }
    private static boolean legacy(tools.jackson.databind.JsonNode node){
        if(node.isObject()){
            var object=(tools.jackson.databind.node.ObjectNode)node;
            if(object.has("identityScheme")&&!object.path("identityScheme").isNull()&&!"OWNER_PRIVATE_V1".equals(object.path("identityScheme").asString()))return false;
            object.remove("identityScheme");object.remove("mapActionEvidenceKind");
            if(object.has("schemaVersion")){
                String schema=object.path("schemaVersion").asString();
                if(java.util.Set.of("saved-place-detail.neutral.v2","saved-place-library.neutral.v2","saved-place-map.neutral.v2","saved-place-visit.neutral.v2").contains(schema))object.put("schemaVersion",schema.substring(0,schema.length()-1)+"1");
            }
        }
        for(var child:node)if(!legacy(child))return false;return true;
    }
    public static ResponseEntity<byte[]> failure(RuntimeException error){if(error instanceof NeutralSavedPlaceReadFailure denied)return NeutralSavedPlaceDetailHttp.problem(denied.code()==NeutralSavedPlaceReadFailure.Code.PLACE_DATA_EPOCH_CHANGED?410:503,denied.code()==NeutralSavedPlaceReadFailure.Code.PLACE_DATA_EPOCH_CHANGED?"PLACE_DATA_EPOCH_EXPIRED":"PLACE_CAPABILITY_UNAVAILABLE",false);return NeutralSavedPlaceDetailHttp.problem(503,"PLACE_CARD_TEMPORARILY_UNAVAILABLE",true);}
    public static ResponseEntity<byte[]> authorize(HttpServletRequest request,UUID owner,UUID card,ObjectProvider<ReadNeutralSavedPlaceUseCase> providers){
        var header=PlaceContractHeader.parse(Collections.list(request.getHeaders(PlaceContractHeader.NAME)));if(header==PlaceContractHeader.MALFORMED)return NeutralSavedPlaceDetailHttp.problem(400,"PLACE_CARD_QUERY_INVALID",false);
        if(owner==null||providers==null)return null;
        try{var reader=providers.getIfAvailable();if(reader==null)return header.negotiated()?NeutralSavedPlaceDetailHttp.problem(503,"PLACE_CARD_TEMPORARILY_UNAVAILABLE",true):null;
            long deadline=System.nanoTime()+2_000_000_000L;if(!reader.contains(owner,card,deadline)){if(header.negotiated()&&reader.containsLegacy(owner,card,deadline))return NeutralSavedPlaceDetailHttp.problem(410,"PLACE_DATA_EPOCH_EXPIRED",false);return null;}
            if(!header.negotiated())return NeutralSavedPlaceDetailHttp.problem(409,"PLACE_CONTRACT_REQUIRED",false);
            reader.requireAccess(owner,card,deadline);
            if(header==PlaceContractHeader.NEUTRAL&&(!"GET".equals(request.getMethod())||!reader.supportsLegacyContract(owner,card,deadline)))return NeutralSavedPlaceDetailHttp.problem(409,"PLACE_CONTRACT_REQUIRED",false);
            return null;
        }catch(ReadNeutralSavedPlaceUseCase.NotFound missing){return NeutralSavedPlaceDetailHttp.problem(404,"PLACE_CARD_NOT_FOUND",false);}
        catch(NeutralSavedPlaceReadFailure denied){return NeutralSavedPlaceDetailHttp.problem(denied.code()==NeutralSavedPlaceReadFailure.Code.PLACE_DATA_EPOCH_CHANGED?410:503,denied.code()==NeutralSavedPlaceReadFailure.Code.PLACE_DATA_EPOCH_CHANGED?"PLACE_DATA_EPOCH_EXPIRED":"PLACE_CAPABILITY_UNAVAILABLE",false);}
        catch(RuntimeException unavailable){return NeutralSavedPlaceDetailHttp.problem(503,"PLACE_CARD_TEMPORARILY_UNAVAILABLE",true);}
    }
    public static ResponseEntity<byte[]> keywords(HttpServletRequest request,UUID owner,UUID card,ObjectProvider<ReadNeutralSavedPlaceUseCase> providers){
        var rejected=authorize(request,owner,card,providers);if(rejected!=null)return rejected;if(owner==null||providers==null)return null;
        try{var reader=providers.getIfAvailable();long deadline=System.nanoTime()+2_000_000_000L;if(reader==null||!reader.contains(owner,card,deadline))return null;
            var keywords=NeutralSavedPlaceLibraryHttp.sharedSelector(request)?reader.sharedKeywords(owner,card,deadline):reader.keywords(owner,card,deadline);return SavedPlaceCardQueryHttpResponses.successBytes(SavedPlaceCardQueryJson.mapper().writeValueAsBytes(Map.of("schemaVersion","pinpop-saved-place-library-keywords.v1","cardId",card,"totalCount",keywords.size(),"keywords",keywords)));
        }catch(ReadNeutralSavedPlaceUseCase.NotFound missing){return NeutralSavedPlaceDetailHttp.problem(404,"PLACE_CARD_NOT_FOUND",false);}
        catch(NeutralSavedPlaceReadFailure denied){return NeutralSavedPlaceDetailHttp.problem(denied.code()==NeutralSavedPlaceReadFailure.Code.PLACE_DATA_EPOCH_CHANGED?410:503,denied.code()==NeutralSavedPlaceReadFailure.Code.PLACE_DATA_EPOCH_CHANGED?"PLACE_DATA_EPOCH_EXPIRED":"PLACE_CAPABILITY_UNAVAILABLE",false);}
        catch(RuntimeException unavailable){return NeutralSavedPlaceDetailHttp.problem(503,"PLACE_CARD_TEMPORARILY_UNAVAILABLE",true);}
    }
}
