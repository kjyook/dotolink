package com.pinpop.recommendation.api;

import com.pinpop.recommendation.application.port.in.DayRecommendationUseCase.*;
import com.pinpop.recommendation.application.port.in.RecommendationUseCase;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.*;
import java.nio.charset.*;
import java.time.*;
import java.util.*;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;

final class DayRecommendationDecoder {
    private static final JsonMapper JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    static Request decode(HttpServletRequest request,UUID owner,long deadline){
        try{
            if(request.getQueryString()!=null||request.getContentType()==null||!request.getContentType().toLowerCase(Locale.ROOT).matches("application/json(?:\\s*;\\s*charset=utf-8)?")||request.getHeader("Content-Encoding")!=null)throw invalid();
            byte[] bytes=request.getInputStream().readNBytes(131073);if(bytes.length>131072)throw new RecommendationDecoder.Invalid(413);
            String decoded=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            var root=JSON.readTree(decoded);fields(root,Set.of("query","scope"),Set.of("region","plannedForDate","startTime","endTime","allowExternal","intent","confirmedPlaces","confirmedSearchContexts"));
            var scope=RecommendationUseCase.Scope.valueOf(text(root.get("scope"),20,false));String query=text(root.get("query"),500,true);
            String region=root.has("region")?text(root.get("region"),80,true):"";
            boolean external=root.has("allowExternal")?bool(root.get("allowExternal")):false;
            String intent=root.has("intent")?text(root.get("intent"),20,false):"AUTO";if(!Set.of("AUTO","DAY_ITINERARY").contains(intent))throw invalid();
            var contexts=new ArrayList<SearchContext>();if(root.has("confirmedSearchContexts"))for(var n:array(root.get("confirmedSearchContexts"),3)){
                fields(n,Set.of("searchId","selectionProof","expiresAt","dataEpoch"),Set.of());String proof=text(n.get("selectionProof"),32768,false);
                if(proof.getBytes(StandardCharsets.UTF_8).length>32768||!proof.matches("ppsp1\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"))throw invalid();
                contexts.add(new SearchContext(uuid(n.get("searchId")),proof,Instant.parse(text(n.get("expiresAt"),64,false)),uuid(n.get("dataEpoch"))));
            }
            if(contexts.stream().map(SearchContext::searchId).distinct().count()!=contexts.size()||contexts.stream().map(SearchContext::dataEpoch).distinct().count()>1)throw invalid();
            var confirmed=new ArrayList<Confirmed>();if(root.has("confirmedPlaces"))for(var n:array(root.get("confirmedPlaces"),10)){
                String source=text(n.get("source"),20,false);
                switch(source){
                    case "OWNED"->{fields(n,Set.of("source","cardId"),Set.of());confirmed.add(new Confirmed(source,uuid(n.get("cardId")),null,null,null,null));}
                    case "PUBLIC_DB"->{fields(n,Set.of("source","publicPlaceId"),Set.of());confirmed.add(new Confirmed(source,null,uuid(n.get("publicPlaceId")),null,null,null));}
                    case "NAVER"->{fields(n,Set.of("source","searchContextId","candidateId"),Set.of("identityChoice"));UUID context=uuid(n.get("searchContextId"));if(contexts.stream().noneMatch(c->c.searchId().equals(context)))throw invalid();
                        confirmed.add(new Confirmed(source,null,null,context,text(n.get("candidateId"),1024,false),n.has("identityChoice")?choice(n.get("identityChoice")):null));}
                    default->throw invalid();
                }
            }
            if(confirmed.stream().map(p->p.source()+":"+("OWNED".equals(p.source())?p.cardId():"PUBLIC_DB".equals(p.source())?p.publicPlaceId():p.searchContextId()+":"+p.candidateId())).distinct().count()!=confirmed.size())throw invalid();
            if(scope==RecommendationUseCase.Scope.MY_PLACES&&!external&&(!contexts.isEmpty()||confirmed.stream().anyMatch(c->!"OWNED".equals(c.source()))))throw invalid();
            String start=time(root,"startTime"),end=time(root,"endTime");if(start!=null&&end!=null&&start.compareTo(end)>=0)throw invalid();
            String date=null;if(root.has("plannedForDate")){date=text(root.get("plannedForDate"),10,false);if(!date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")||LocalDate.parse(date).getYear()<1)throw invalid();}
            return new Request(owner,scope,query,region,date,start,end,external,intent,confirmed,contexts,deadline);
        }catch(RecommendationDecoder.Invalid invalid){throw invalid;}catch(Exception invalid){throw invalid();}
    }
    private static Choice choice(JsonNode n){
        String kind=text(n.get("kind"),16,false);if("NEW".equals(kind)){fields(n,Set.of("kind"),Set.of());return new Choice(kind,null,null,0);}
        fields(n,Set.of("kind","placeId","cardId","expectedRevision"),Set.of());if(!"EXISTING".equals(kind))throw invalid();UUID place=uuid(n.get("placeId"));if(place.version()!=4||place.variant()!=2)throw invalid();
        var revision=n.get("expectedRevision");if(!revision.isIntegralNumber()||!revision.canConvertToLong()||revision.longValue()<1||revision.longValue()>9007199254740991L)throw invalid();
        return new Choice(kind,place,uuid(n.get("cardId")),revision.longValue());
    }
    private static List<JsonNode> array(JsonNode value,int maximum){if(value==null||!value.isArray()||value.size()>maximum)throw invalid();var list=new ArrayList<JsonNode>();value.forEach(list::add);return list;}
    private static void fields(JsonNode value,Set<String> required,Set<String> optional){if(value==null||!value.isObject())throw invalid();for(var field:required)if(!value.has(field))throw invalid();for(var field:value.properties())if(!required.contains(field.getKey())&&!optional.contains(field.getKey()))throw invalid();}
    private static String text(JsonNode value,int limit,boolean empty){if(value==null||!value.isString())throw invalid();String text=value.stringValue();if(text.codePointCount(0,text.length())>limit||text.codePoints().anyMatch(c->Character.isISOControl(c)||c>=0xd800&&c<=0xdfff)||!empty&&text.isBlank())throw invalid();return text.strip();}
    private static boolean bool(JsonNode n){if(!n.isBoolean())throw invalid();return n.booleanValue();}
    private static UUID uuid(JsonNode n){String text=text(n,36,false);var uuid=UUID.fromString(text);if(!uuid.toString().equals(text))throw invalid();return uuid;}
    private static String time(JsonNode node,String key){if(!node.has(key))return null;String value=text(node.get(key),5,false);if(!value.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))throw invalid();return value;}
    private static RecommendationDecoder.Invalid invalid(){return new RecommendationDecoder.Invalid(400);}
}
