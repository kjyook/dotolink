package com.pinpop.savedplacecard.api.query;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase;
import com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceSourceContract;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
/** Negotiates all existing list URI shells before the legacy provider graph is acquired. */
public final class NeutralSavedPlaceLibraryHttp {
    private static final String VENUE_SUPPORT_HEADER = "X-PinPop-Library-Filters";
    private static final Set<String> STORED_FILTERS = Set.of("ALL", "CAFE", "FOOD", "EXHIBITION", "POPUP", "OTHER");
    private NeutralSavedPlaceLibraryHttp() { }
    public static ResponseEntity<byte[]> tryRead(HttpServletRequest request,UUID owner,String family,ObjectProvider<ReadNeutralLibraryUseCase> providers){
        var header=PlaceContractHeader.parse(Collections.list(request.getHeaders(PlaceContractHeader.NAME)));
        if(header==PlaceContractHeader.MALFORMED)return problem(400,"PLACE_CARD_QUERY_INVALID");
        var contract = SavedPlaceSourceContract.parse(request.getHeaders(SavedPlaceSourceContract.HEADER));
        boolean tiktok = contract.includesTikTok();
        if (contract == SavedPlaceSourceContract.MALFORMED) return problem(400,"PLACE_CARD_QUERY_INVALID");
        if (tiktok && header != PlaceContractHeader.NEUTRAL_V2) return problem(409,"PLACE_CONTRACT_REQUIRED");
        if(owner==null||providers==null)return tiktok?problem(503,"PLACE_CARD_TEMPORARILY_UNAVAILABLE"):null;
        try {var reader=providers.getIfAvailable();if(reader==null)return header.negotiated()?problem(503,"PLACE_CARD_TEMPORARILY_UNAVAILABLE"):null;
            long deadline=System.nanoTime()+2_000_000_000L;
            if(!header.negotiated()){boolean maps="true".equals(request.getParameter("includeMapSaved"));return reader.hasNaver(owner,maps,deadline)?problem(409,"PLACE_CONTRACT_REQUIRED"):null;}
            var values=query(request);boolean ux=family.equals("LIBRARY_UX"),v1=family.equals("CARD_LIST_V1");
            if(!ux&&values.containsKey("categoryGroupCode"))return problem(400,"UNSUPPORTED_CATEGORY_FILTER");
            var allowed=ux?Set.of("q","category","favoriteOnly","execution","sort","limit","cursor","includeUserConfirmed","includeMapSaved"):v1?Set.of("libraryCategory","regionCode","limit","cursor","includeUserConfirmed","includeMapSaved"):Set.of("q","libraryCategory","execution","limit","cursor","includeUserConfirmed","includeMapSaved");
            if(!allowed.containsAll(values.keySet()))throw new IllegalArgumentException();
            boolean supportsVenueFilters = ux && header == PlaceContractHeader.NEUTRAL_V2;
            String category = values.getOrDefault(ux ? "category" : "libraryCategory", "ALL");
            boolean validCategory = STORED_FILTERS.contains(category) && !(ux && category.equals("OTHER"));
            if (!validCategory && !(supportsVenueFilters && ReadNeutralLibraryUseCase.isVenueFilter(category))) {
                throw new IllegalArgumentException();
            }
            String execution=values.getOrDefault("execution","ALL"),sort=values.getOrDefault("sort","RECENT");if(!Set.of("ALL","PENDING","THIS_WEEK","VISITED").contains(execution)||!Set.of("RECENT","NAME").contains(sort))throw new IllegalArgumentException();
            for(String flag:List.of("includeUserConfirmed","includeMapSaved"))if(values.containsKey(flag)&&!values.get(flag).equals("true"))throw new IllegalArgumentException();
            if(values.containsKey("favoriteOnly")&&!Set.of("true","false").contains(values.get("favoriteOnly")))throw new IllegalArgumentException();
            String limit=values.getOrDefault("limit","20");if(!limit.matches("(?:[1-9]|[1-4][0-9]|50)"))throw new IllegalArgumentException();
            String cursor=values.get("cursor");if(cursor!=null&&(cursor.length()>512||!cursor.matches("[A-Za-z0-9_.-]+")))throw new ReadNeutralLibraryUseCase.InvalidCursor();
            String region=values.get("regionCode");if(region!=null)com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.RegionCode.valueOf(region);
            String q=values.get("q");
            var page=reader.read(new ReadNeutralLibraryUseCase.Query(owner,family,q,category,execution,sort,"true".equals(values.get("favoriteOnly")),Integer.parseInt(limit),cursor,values.containsKey("includeUserConfirmed"),values.containsKey("includeMapSaved"),region,header.wire(),sharedSelector(request),contract),deadline);
            var response = NeutralSavedPlaceDetailHttp.echo(contract, NeutralSavedPlaceContractHttp.response(header, page, 4_194_304));
            if (!supportsVenueFilters || !response.getStatusCode().is2xxSuccessful()) return response;
            return ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders())
                    .header(VENUE_SUPPORT_HEADER, ReadNeutralLibraryUseCase.VENUE_FILTER_VERSION).body(response.getBody());
        }catch(ReadNeutralLibraryUseCase.InvalidCursor invalid){return problem(400,"PLACE_CARD_CURSOR_INVALID");}
        catch(IllegalArgumentException invalid){return problem(400,"PLACE_CARD_QUERY_INVALID");}
        catch(NeutralSavedPlaceReadFailure denied){return problem(denied.code()==NeutralSavedPlaceReadFailure.Code.PLACE_DATA_EPOCH_CHANGED?410:503,denied.code()==NeutralSavedPlaceReadFailure.Code.PLACE_DATA_EPOCH_CHANGED?"PLACE_DATA_EPOCH_EXPIRED":"PLACE_CAPABILITY_UNAVAILABLE");}
        catch(RuntimeException unavailable){return problem(503,"PLACE_CARD_TEMPORARILY_UNAVAILABLE");}
    }
    public static boolean sharedSelector(HttpServletRequest request){
        var values=Collections.list(request.getHeaders("X-PinPop-Enrichment-Contract"));
        if(values.isEmpty())return false;
        if(values.size()!=1||!"shared-place-v1".equals(values.getFirst())||!Collections.list(request.getHeaders("X-PinPop-Place-Contract")).equals(List.of("neutral-v2")))throw new IllegalArgumentException("invalid enrichment selector");
        return true;
    }
    private static Map<String,String> query(HttpServletRequest request){
        if(!"GET".equals(request.getMethod())||request.getContentLengthLong()>0||request.getHeader("Transfer-Encoding")!=null||request.getHeader("Content-Type")!=null||request.getHeader("Content-Encoding")!=null)throw new IllegalArgumentException();
        try{if(request.getInputStream().read()!=-1)throw new IllegalArgumentException();}catch(java.io.IOException invalid){throw new IllegalArgumentException();}
        var values=new LinkedHashMap<String,String>();String raw=request.getQueryString();if(raw==null)return values;if(raw.isEmpty()||raw.length()>2048||!raw.chars().allMatch(c->c>=33&&c<=126)||raw.contains("+"))throw new IllegalArgumentException();
        for(String entry:raw.split("&",-1)){int split=entry.indexOf('=');if(split<1||split==entry.length()-1||entry.indexOf('=',split+1)>=0)throw new IllegalArgumentException();String key=entry.substring(0,split),encoded=entry.substring(split+1);var bytes=new java.io.ByteArrayOutputStream();for(int i=0;i<encoded.length();i++){char c=encoded.charAt(i);if(c=='%'){if(i+2>=encoded.length())throw new IllegalArgumentException();int high=Character.digit(encoded.charAt(++i),16),low=Character.digit(encoded.charAt(++i),16);if(high<0||low<0)throw new IllegalArgumentException();bytes.write(high*16+low);}else bytes.write(c);}
            String value;try{value=StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes.toByteArray())).toString();}catch(java.nio.charset.CharacterCodingException invalid){throw new IllegalArgumentException();}if(value.isEmpty()||value.chars().anyMatch(c->c<32||c>=127&&c<=159)||values.putIfAbsent(key,value)!=null)throw new IllegalArgumentException();}
        return values;
    }
    private static ResponseEntity<byte[]> problem(int status,String code){return NeutralSavedPlaceDetailHttp.problem(status,code,status==503&&!code.equals("PLACE_CAPABILITY_UNAVAILABLE"));}
}
