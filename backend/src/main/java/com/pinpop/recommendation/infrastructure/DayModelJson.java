package com.pinpop.recommendation.infrastructure;

import com.pinpop.recommendation.application.port.out.DayRecommendationCalls.*;
import java.time.LocalTime;
import java.util.*;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;

/** Only intent and temporary candidate selection are accepted; no generated place facts. */
public final class DayModelJson {
    private static final JsonMapper JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    public Interpretation interpretation(String json){
        var root=parse(json);exact(root,"kind","region","startTime","endTime","requiredPlaces","roles");
        String kind=enumeration(root.get("kind"),Set.of("PLACE","DAY_ITINERARY"));
        var required=array(root.get("requiredPlaces"),30).stream().map(n->{exact(n,"name","arrivalTime");return new Required(text(n.get("name"),500,false),time(n.get("arrivalTime")));}).toList();
        var roles=array(root.get("roles"),4).stream().map(n->{exact(n,"name","searchQuery","category");return new Role(text(n.get("name"),80,false),text(n.get("searchQuery"),80,false),enumeration(n.get("category"),Set.of("ALL","CAFE","FOOD","EXHIBITION","POPUP","OTHER")));}).toList();
        if(roles.stream().map(Role::name).distinct().count()!=roles.size())throw invalid();
        return new Interpretation(kind,text(root.get("region"),80,true),time(root.get("startTime")),time(root.get("endTime")),required,roles);
    }
    public List<Selection> selections(String json){
        var root=parse(json);exact(root,"selections");
        return array(root.get("selections"),10).stream().map(n->{exact(n,"candidateId","reason","arrivalTime","stayMinutes");var minutes=n.get("stayMinutes");
            Integer stay=minutes.isNull()?null:integer(minutes,1,1440);return new Selection(text(n.get("candidateId"),16,false),text(n.get("reason"),200,false),time(n.get("arrivalTime")),stay);}).toList();
    }
    private static JsonNode parse(String json){if(json==null||json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>131072)throw invalid();return JSON.readTree(json);}
    private static List<JsonNode> array(JsonNode value,int max){if(value==null||!value.isArray()||value.size()>max)throw invalid();var values=new ArrayList<JsonNode>();value.forEach(values::add);return values;}
    private static void exact(JsonNode node,String...fields){if(node==null||!node.isObject()||node.size()!=fields.length)throw invalid();for(String field:fields)if(!node.has(field))throw invalid();}
    private static String enumeration(JsonNode n,Set<String> values){var value=text(n,80,false);if(!values.contains(value))throw invalid();return value;}
    private static String text(JsonNode node,int max,boolean empty){
        if(node==null||!node.isString())throw invalid();String value=node.stringValue();
        if(!empty&&value.isBlank()||value.codePointCount(0,value.length())>max||value.codePoints().anyMatch(c->Character.isISOControl(c)||c>=0xd800&&c<=0xdfff))throw invalid();return value.strip();
    }
    private static LocalTime time(JsonNode n){if(n==null)throw invalid();if(n.isNull())return null;String v=text(n,5,false);if(!v.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))throw invalid();return LocalTime.parse(v);}
    private static int integer(JsonNode n,int min,int max){if(!n.isIntegralNumber()||!n.canConvertToInt()||n.intValue()<min||n.intValue()>max)throw invalid();return n.intValue();}
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("Invalid day model output");}
}
