package com.pinpop.placeenrichment.bootstrap.worker;

import java.nio.file.*;
import java.util.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Synthetic provider wire fixtures, not a claim of live Gemini accuracy or response repair. */
final class JointFlowModelFixture {
    static final JsonMapper JSON=JsonMapper.builder().build();
    static final List<String> INTRO=List.of(
        "창가에는 햇살이 들어오는 긴 테이블과 개별 좌석이 있고, 안쪽 공간에는 낮은 조명과 책장이 마련되어 있어 자리를 취향에 맞게 고를 수 있어요.",
        "건물 뒤편의 작은 야외 테라스에는 나무 그늘 아래 테이블이 있으며, 테라스에서는 목줄을 착용한 반려동물과 함께 머물 수 있도록 안내하고 있어요.",
        "실내에는 콘센트가 있는 좌석과 혼자 앉을 수 있는 바 테이블이 있고, 여러 명이 방문하면 벽 쪽의 큰 테이블을 이용할 수 있다고 안내하고 있어요.",
        "매장 한쪽에는 직접 만든 컵과 작은 소품을 전시한 선반이 있으며, 출입구에는 유모차가 드나들 수 있는 경사로와 넓은 통로가 마련되어 있어요.");
    static String search()throws Exception{return search(true,true);}
    static String search(boolean parking,boolean prices)throws Exception{
        String html=Files.readString(Path.of("src/test/resources/placeenrichment/naver-direct-v1/list-complete.html"))
            .replace("합성카페 성수점","샘플카페").replace("서울특별시 성동구 예시로 7","서울특별시 중구 세종대로 1").replace("서울 성동구 성수동 1-1","서울특별시 중구 태평로1가 1");
        if(parking&&prices)return html;
        var state=JSON.readTree(html.substring(html.indexOf(" = ")+3,html.indexOf(";</script>")));
        var base=(tools.jackson.databind.node.ObjectNode)state.required("PlaceListBusinessesItem:101");
        if(!parking)base.remove("parkingInfo");
        if(!prices)for(var menu:base.required("menus"))((tools.jackson.databind.node.ObjectNode)menu).remove("price");
        return "<html><script>window.__APOLLO_STATE__ = "+JSON.writeValueAsString(state)+";</script></html>";
    }
    static String mobile(boolean parking)throws Exception{return mobile(parking,true);}
    static String mobile(boolean parking,boolean prices)throws Exception{
        String html=search();var state=JSON.readTree(html.substring(html.indexOf(" = ")+3,html.indexOf(";</script>")));
        var base=(tools.jackson.databind.node.ObjectNode)state.required("PlaceListBusinessesItem:101").deepCopy();
        base.remove("menus");base.remove("parkingInfo");base.remove("photos");base.remove("newBusinessHours");
        var detail=new LinkedHashMap<String,Object>();detail.put("base",base);
        detail.put("menus",prices?List.of("합성 라떼6000","합성 케이크7000"):List.of("합성 라떼","합성 케이크"));
        detail.put("newBusinessHours",List.of(Map.of("day","매일","businessHours",Map.of("start","09:00","end","21:00"))));
        if(parking)detail.put("parkingInfo",Map.of("description","주차 가능. 옆 건물 주차장 이용, 구매 시 1시간 무료."));
        detail.put("introduction",INTRO);
        detail.put("topPhotos",List.of(Map.of("url","https://images.example.org/mobile-first.jpg"),Map.of("url","https://images.example.org/mobile-second.jpg","description","샘플카페 실내")));
        return "<html><script>window.__APOLLO_STATE__ = "+JSON.writeValueAsString(Map.of("ROOT_QUERY",Map.of("placeDetail({\"input\":{\"id\":\"101\"}})",detail)))+";</script></html>";
    }
    static Map<String,Object> fact(String id,String field,String value,String menu,String source,String ref,String quote){
        var result=new LinkedHashMap<String,Object>();result.put("factId",id);result.put("field",field);result.put("status","PRESENT");result.put("value",value);result.put("menuRef",menu);
        result.put("evidence",List.of(Map.of("sourceId",source,"ref",ref,"quote",quote)));return result;
    }
    static JsonNode value(JsonNode doc,String field){for(var row:doc.required("values"))if(row.path("field").asString().equals(field))return row;throw new AssertionError("missing projected "+field);}
    static String reply(JsonNode request){
        if(request.has("items")){
            var rows=new ArrayList<Map<String,Object>>();for(var item:request.required("items"))if(item.path("topic").asString().matches("SEATING|AMENITY|USAGE|VISIT_EXPERIENCE"))
                rows.add(Map.of("text",item.required("value").asString(),"itemRefs",List.of(item.required("ref").asString())));
            return JSON.writeValueAsString(Map.of("sentences",rows));
        }
        if(request.has("missingFields")){
            var decisions=new ArrayList<Map<String,Object>>();var facts=new ArrayList<Map<String,Object>>();
            for(var doc:request.required("documents")){
                String source=doc.required("sourceId").asString();var decision=new LinkedHashMap<String,Object>();decision.put("sourceId",source);decision.put("relation","TARGET");decision.put("venueAddress",null);decision.put("addressQuote",null);decisions.add(decision);
                if(request.required("missingFields").toString().contains("PARKING")&&doc.required("text").asString().contains("주차 불가"))facts.add(fact("parking","PARKING","주차 불가",null,source,"body","주차 불가"));
                if(request.required("missingFields").toString().contains("PRICE")){
                    var menu=request.required("selectedMenus").get(0);
                    if(menu!=null&&doc.required("text").asString().contains(menu.required("name").asString()+" 6500"))
                        facts.add(fact("price","PRICE",menu.required("name").asString()+" 6,500원",menu.has("ref")?menu.required("ref").asString():"menu",source,"body",menu.required("name").asString()+" 6500"));
                }
            }
            return JSON.writeValueAsString(Map.of("applicability","UNKNOWN","applicabilityEvidence",List.of(),"facts",facts,"sources",decisions,"introductionObservations",List.of()));
        }
        var first=request.required("documents").get(0);
        for(var candidate:request.required("documents"))if(candidate.path("variant").asString().equals("HTML_FALLBACK")){first=candidate;break;}
        if(first.path("variant").asString().equals("HTML_FALLBACK")){
            String source=first.required("sourceId").asString();
            if(!first.required("html").asString().contains("RAW_FIXTURE"))throw new AssertionError("expected synthetic raw fixture");
            var facts=List.of(Map.of("field","MENU","value","합성 라떼","sourceId",source),Map.of("field","PRICE","value","아이스 합성 라떼 (L) 6.0","sourceId",source),
                Map.of("field","PARKING","value","건물 뒤 주차장 이용","sourceId",source),Map.of("field","BUSINESS_HOURS","value","매일 09:00-21:00","sourceId",source));
            return JSON.writeValueAsString(Map.of("applicability","FOOD","facts",facts,"sources",List.of(Map.of("sourceId",source,"relation","TARGET")),
                "photos",List.of(Map.of("sourceId",source,"listKind","TOP_PHOTOS","order",0,"url","https://images.example.org/raw-first.jpg"))));
        }
        var doc=request.required("documents").get(0);String source=doc.required("sourceId").asString();var facts=new ArrayList<Map<String,Object>>();
        var menus=value(doc,"menus");facts.add(fact("menu-1","MENU","합성 라떼",null,source,menus.required("ref").asString(),"합성 라떼"));
        var prices=value(doc,"prices");if(prices.required("value").toString().matches("(?s).*[0-9].*"))facts.add(fact("price-1","PRICE","합성 라떼 6,000원","menu-1",source,prices.required("ref").asString(),prices.required("value").toString()));
        var hours=value(doc,"businessHours");facts.add(fact("hours","BUSINESS_HOURS","매일 09:00-21:00",null,source,hours.required("ref").asString(),hours.required("value").toString()));
        for(var row:doc.required("values"))if(row.path("field").asString().equals("parking"))facts.add(fact("parking","PARKING","주차 가능. 옆 건물 주차장 이용, 구매 시 1시간 무료.",null,source,row.required("ref").asString(),"주차 가능. 옆 건물 주차장 이용, 구매 시 1시간 무료."));
        if(request.path("keywordsAllowed").asBoolean()){
            var row=value(doc,"keywords");facts.add(fact("feature","FEATURE_REVIEW","조용한 분위기",null,source,row.required("ref").asString(),"조용한 분위기"));
        }
        var observations=new ArrayList<Map<String,Object>>();if(request.path("introductionAllowed").asBoolean())for(var row:doc.required("values"))if(row.path("field").asString().equals("introduction")){
            int index=0;for(String text:INTRO)observations.add(Map.of("id","intro-"+index,"kind","VENUE_FACT","topic",index++%2==0?"SEATING":"AMENITY","value",text,
                "evidence",List.of(Map.of("sourceId",source,"ref",row.required("ref").asString(),"quote",text))));
        }
        return JSON.writeValueAsString(Map.of("identityVerified",true,"applicability","FOOD","applicabilityEvidence",List.of(),"facts",facts,"introductionObservations",observations));
    }
}
