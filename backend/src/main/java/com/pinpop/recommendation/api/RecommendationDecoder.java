package com.pinpop.recommendation.api;

import com.pinpop.recommendation.application.port.in.RecommendationUseCase.*;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;

final class RecommendationDecoder {
    private static final JsonMapper JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    static final class Invalid extends RuntimeException {final int status;Invalid(int status){this.status=status;}}
    static String preference(HttpServletRequest request){return text(object(request,Set.of("preferenceText")),"preferenceText",500,true);}
    static Request recommendation(HttpServletRequest request,UUID owner,Scope scope,long deadline){
        var body=object(request,Set.of("query","mode","region","category"));
        String query=text(body,"query",500,false),region=text(body,"region",80,false);
        String mode=text(body,"mode",10,false),category=text(body,"category",20,false);
        try {
            return new Request(owner,scope,mode.isEmpty()?Mode.PLACE:Mode.valueOf(mode),query,region,
                category.isEmpty()?"ALL":category(category),deadline);
        }catch(IllegalArgumentException invalid){throw new Invalid(400);}
    }
    static void empty(HttpServletRequest request){try{if(request.getQueryString()!=null||request.getInputStream().read()!=-1)throw new Invalid(400);}catch(java.io.IOException failure){throw new Invalid(400);}}
    private static String category(String value){if(!Set.of("ALL","CAFE","FOOD","EXHIBITION","POPUP","OTHER").contains(value))throw new Invalid(400);return value;}
    private static JsonNode object(HttpServletRequest request,Set<String> fields){
        try {
            if(request.getQueryString()!=null||request.getContentType()==null||!request.getContentType().toLowerCase(Locale.ROOT).matches("application/json(?:\s*;\s*charset=utf-8)?"))throw new Invalid(400);
            byte[] bytes=request.getInputStream().readNBytes(8193);if(bytes.length>8192)throw new Invalid(413);
            String decoded=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            var body=JSON.readTree(decoded);if(body==null||!body.isObject())throw new Invalid(400);
            for(var entry:body.properties())if(!fields.contains(entry.getKey()))throw new Invalid(400);
            return body;
        }catch(Invalid invalid){throw invalid;}catch(Exception invalid){throw new Invalid(400);}
    }
    private static String text(JsonNode body,String field,int limit,boolean required){
        var value=body.get(field);if(value==null){if(required)throw new Invalid(400);return "";}
        if(!value.isString())throw new Invalid(400);
        String text=value.stringValue();
        for(int i=0;i<text.length();i++){char c=text.charAt(i);if(c==0||Character.isLowSurrogate(c))throw new Invalid(400);
            if(Character.isHighSurrogate(c)&&(++i==text.length()||!Character.isLowSurrogate(text.charAt(i))))throw new Invalid(400);}
        text=text.strip();if(text.codePointCount(0,text.length())>limit)throw new Invalid(400);return text;
    }
}
