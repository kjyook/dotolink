package com.pinpop.placeenrichment.bootstrap.worker;

import java.util.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.json.JsonMapper;

/** Synthetic upstream wire fed unchanged through the actual model schema and adapter. */
final class ReviewFlowModelFixture {
    static final JsonMapper JSON=JsonMapper.builder().build();
    static String mobile(String html){
        if(html.contains("합성 라떼6000"))html=html.replace("[\"합성 라떼6000\",\"합성 케이크7000\"]", "[\"합성 라떼6000\",\"합성 케이크7000\",\"합성 티 시가\",\"합성 주스 L 7.5\",\"추가 샷 500원\"]");
        html=html.replace("\"topPhotos\":[", "\"topPhotos\":[{\"url\":\"https://images.example.org/mobile-third.jpg\"},");
        return html.replace("\"topPhotos\":", "\"visitorReviews({\\\"input\\\":{}})\":{\"items\":[{\"id\":\"visit-1\",\"body\":\"평일에는 조용하고 야외 좌석도 있어요\",\"selectedKeywords\":[{\"displayName\":\"SELECTED_LABEL_SENTINEL\"}],\"author\":{\"nickname\":\"PRIVATE_REVIEW_AUTHOR\"}},{\"id\":\"visit-2\",\"body\":\"주말에는 대기가 길어요\"}]},\"visitorReviewStats\":{\"visitorReviewsTotal\":12,\"votedKeyword\":{\"displayName\":\"STAT_LABEL_SENTINEL\"}},\"keywords\":[\"MERCHANT_TAG_SENTINEL\"],\"topPhotos\":");
    }
    static Map<String,Object> row(String source,Map<String,Object> values){
        var row=new LinkedHashMap<String,Object>(values);row.put("status","PRESENT");row.put("sourceIds",List.of(source));return row;
    }
    /** Synthetic practical-only model response. It never requires the removed merchant keyword array. */
    static String practicalReply(JsonNode input){
        if(input.has("items")||input.has("missingFields"))return JointFlowModelFixture.reply(input);
        for(var page:input.required("documents"))if(page.path("variant").asString().equals("HTML_FALLBACK"))return JointFlowModelFixture.reply(input);
        var doc=input.required("documents").get(0);String source=doc.required("sourceId").asString();var facts=new ArrayList<Map<String,Object>>();
        var menus=JointFlowModelFixture.value(doc,"menus");facts.add(JointFlowModelFixture.fact("menu-1","MENU","합성 라떼",null,source,menus.required("ref").asString(),"합성 라떼"));
        var prices=JointFlowModelFixture.value(doc,"prices");if(prices.required("value").toString().matches("(?s).*[0-9].*"))facts.add(JointFlowModelFixture.fact("price-1","PRICE","합성 라떼 6,000원","menu-1",source,prices.required("ref").asString(),prices.required("value").toString()));
        var hours=JointFlowModelFixture.value(doc,"businessHours");facts.add(JointFlowModelFixture.fact("hours","BUSINESS_HOURS","매일 09:00-21:00",null,source,hours.required("ref").asString(),hours.required("value").toString()));
        for(var row:doc.required("values"))if(row.path("field").asString().equals("parking"))facts.add(JointFlowModelFixture.fact("parking","PARKING","주차 가능. 옆 건물 주차장 이용, 구매 시 1시간 무료.",null,source,row.required("ref").asString(),"주차 가능. 옆 건물 주차장 이용, 구매 시 1시간 무료."));
        var observations=new ArrayList<Map<String,Object>>();
        if(input.path("introductionAllowed").asBoolean())for(var row:doc.required("values"))if(row.path("field").asString().equals("introduction")){
            int index=0;for(String text:JointFlowModelFixture.INTRO)observations.add(Map.of("id","intro-"+index,"kind","VENUE_FACT","topic",index++%2==0?"SEATING":"AMENITY","value",text,
                "evidence",List.of(Map.of("sourceId",source,"ref",row.required("ref").asString(),"quote",text))));
        }
        return JSON.writeValueAsString(Map.of("identityVerified",true,"applicability","FOOD","applicabilityEvidence",List.of(),"facts",facts,"introductionObservations",observations));
    }
    static String reply(JsonNode input){return reply(input,16);}
    static String reply(JsonNode input,int keywordCount){
        if(input.has("items"))return JointFlowModelFixture.reply(input);
        var reply=(ObjectNode)JSON.readTree(practicalReply(input));var facts=new ArrayList<Object>();var summaries=new LinkedHashMap<String,String>();
        var details=new LinkedHashMap<String,List<Map<String,Object>>>();boolean naver=input.has("requestedFields");
        for(var fact:reply.required("facts")){
            String field=fact.path("field").asString();if(field.equals("FEATURE_REVIEW"))continue;
            String value=fact.required("value").asString();String source=fact.required("evidence").get(0).required("sourceId").asString();
            var rows=new ArrayList<Map<String,Object>>();
            switch(field){
                case "MENU" -> {
                    rows.add(row(source,Map.of("menuName","합성 라떼")));
                    if(input.toString().contains("합성 주스")){rows.add(row(source,Map.of("menuName","합성 케이크")));rows.add(row(source,Map.of("menuName","합성 티")));}
                    summaries.put(field,"합성 라떼·케이크·티가 대표 메뉴예요");
                }
                case "PRICE" -> {
                    rows.add(row(source,Map.of("menuName","합성 라떼","priceText",naver?"6,000원":"6,500원")));
                    if(naver&&input.toString().contains("합성 주스")){
                        rows.add(row(source,Map.of("menuName","합성 케이크","priceText","7,000원")));
                        rows.add(row(source,Map.of("menuName","합성 티","priceText","시가")));
                        rows.add(row(source,Map.of("menuName","합성 주스","priceText","L 7.5")));
                        facts.add(Map.of("field","PRICE","value","추가 샷 500원","sourceId",source));
                    }
                    summaries.put(field,naver?"라떼 6,000원 · 케이크 7,000원 · 티 시가":"합성 라떼 6,500원");
                }
                case "BUSINESS_HOURS" -> {rows.add(row(source,Map.of("label","매일","value","09:00-21:00")));summaries.put(field,"매일 오전 9시부터 오후 9시까지 운영해요");}
                case "PARKING" -> {rows.add(row(source,Map.of("label","이용 안내","value",value)));summaries.put(field,naver?"옆 건물 주차장 이용, 구매 시 1시간 무료":"주차를 제공하지 않아요");}
                default -> facts.add(fact);
            }
            if(!rows.isEmpty())details.put(field,rows);
        }
        if(naver&&input.path("keywordsAllowed").asBoolean()){
            var doc=input.required("documents").get(0);if(!doc.required("sourceId").asString().equals("naver-mobile"))throw new AssertionError("mobile must precede search");
            if(!doc.has("reviewMaterial")||!doc.required("reviewMaterial").has("visitorReviews"))throw new AssertionError("selected reviews must reach the existing request");
            if(!input.path("keywordPolicyVersion").asString().equals("naver-written-review-keywords.v4"))throw new AssertionError("new writing policy must identify this existing request");
            for(String excluded:List.of("PRIVATE_REVIEW_AUTHOR","SELECTED_LABEL_SENTINEL","STAT_LABEL_SENTINEL","MERCHANT_TAG_SENTINEL","visitorReviewStats"))
                if(input.toString().contains(excluded))throw new AssertionError("excluded review material entered model input");
            for(var review:doc.required("reviewMaterial").required("visitorReviews"))
                if(!review.path("kind").asString().equals("WRITTEN_REVIEW")||!review.path("content").has("body"))throw new AssertionError("actual written review kind and body must reach this fixture");
            if(!doc.path("mobilePlaceBody").path("kind").asString().equals("VENUE_GUIDE"))throw new AssertionError("same-page venue guide must remain distinct from reviews");
            for(int i=0;i<keywordCount;i++){
                var keyword=new LinkedHashMap<String,Object>();keyword.put("field","FEATURE_REVIEW");keyword.put("value","방문 특징"+i);
                keyword.put("status",i%3==0?null:i%3==1?"present":" ");
                keyword.put("sourceIds",i%2==0?" naver-mobile ":List.of(" naver-mobile "));
                facts.add(keyword);
            }
        }
        if(keywordCount<0){
            var explicit=new LinkedHashMap<String,Object>();var malformed=new LinkedHashMap<String,Object>();
            details.forEach((field,rows)->{explicit.put(field,Map.of("text",summaries.get(field),"sourceIds",rows.getFirst().get("sourceIds")));malformed.put(field,List.of("unsupported detail row"));});
            reply.remove("facts");reply.set("fieldSummaries",JSON.valueToTree(explicit));reply.set("practicalDetails",JSON.valueToTree(malformed));
            return JSON.writeValueAsString(reply);
        }
        var shaped=new LinkedHashMap<String,Object>();var display=new LinkedHashMap<String,Object>();
        details.forEach((field,rows)->{
            String source=JSON.valueToTree(rows.getFirst()).required("sourceIds").get(0).asString();
            if(field.equals("PRICE")){
                var items=new ArrayList<Map<String,Object>>();for(var row:rows){var inherited=new LinkedHashMap<>(row);inherited.remove("sourceIds");items.add(inherited);}
                items.add(items.getFirst());shaped.put(field,Map.of("items",items,"sourceIds",List.of(source)));
                display.put(field,Map.of("value",summaries.get(field),"sourceIds",List.of(source)));
            }else if(field.equals("BUSINESS_HOURS")){shaped.put(field,rows.getFirst());display.put(field,summaries.get(field));}
            else if(field.equals("PARKING")){var items=new ArrayList<Object>(rows);items.add(false);shaped.put(field,items);display.put(field,Map.of("text",summaries.get(field)));}
            else {shaped.put(field,rows);display.put(field,Map.of("text",summaries.get(field)));facts.add(Map.of("field",field,"value",rows.getFirst().get("menuName"),"sourceIds",List.of(source)));}
        });
        reply.set("facts",JSON.valueToTree(facts));reply.set("practicalDetails",JSON.valueToTree(shaped));reply.set("fieldSummaries",JSON.valueToTree(display));return JSON.writeValueAsString(reply);
    }
}
