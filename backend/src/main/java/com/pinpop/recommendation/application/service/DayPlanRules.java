package com.pinpop.recommendation.application.service;

import com.pinpop.recommendation.application.port.in.DayRecommendationUseCase.Coordinate;
import com.pinpop.recommendation.application.port.out.DayRecommendationCalls.Role;
import java.text.Normalizer;
import java.time.LocalTime;
import java.util.*;
import java.util.regex.Pattern;

final class DayPlanRules {
    private static final Set<String> SEOMYEON_REGIONS = Set.of(
            "서면", "부산 서면", "부산광역시 서면", "부산진구 서면", "부산 부산진구 서면", "부산광역시 부산진구 서면");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);

    private DayPlanRules(){}
    static String normalized(String value){return value==null?"":Normalizer.normalize(value,Normalizer.Form.NFC).toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Z}\\p{Punct}]+","");}
    static boolean named(String name,String wanted){var a=normalized(name);var b=normalized(wanted);return !a.isEmpty()&&!b.isEmpty()&&a.contains(b);}
    static boolean region(String address,String region){return region==null||region.isBlank()||Arrays.stream(region.strip().split("\\s+")).allMatch(part->area(address).contains(area(part)));}
    static boolean seomyeonBranch(String name, String address, String region) {
        if (!SEOMYEON_REGIONS.contains(words(region))) return false;
        String observedName = words(name);
        String branch = observedName.substring(observedName.lastIndexOf(' ') + 1);
        if (!branch.equals("서면점") && !branch.equals("부산서면점")) return false;
        String[] addressParts = words(address).split(" ", 3);
        return addressParts.length >= 2 && addressParts[1].equals("부산진구")
                && (addressParts[0].equals("부산") || addressParts[0].equals("부산광역시"));
    }

    private static String words(String value) {
        return WHITESPACE.matcher(Normalizer.normalize(Objects.requireNonNullElse(value, ""), Normalizer.Form.NFC))
                .replaceAll(" ").strip();
    }

    private static String area(String value){
        return normalized(value).replace("특별자치시","").replace("특별자치도","").replace("특별시","").replace("광역시","")
            .replace("경기도","경기").replace("충청북도","충북").replace("충청남도","충남").replace("전라북도","전북").replace("전라남도","전남").replace("경상북도","경북").replace("경상남도","경남");
    }
    static String regionOf(String address){if(address==null)return "";var parts=address.strip().split("\\s+");return parts.length<2?address:parts[0]+" "+parts[1];}
    static boolean role(Role role,String name,String description,String region){
        String words=(role.name()+" "+role.searchQuery()).toLowerCase(Locale.ROOT);
        String text=normalized(name+" "+Objects.requireNonNullElse(description,""));
        for(var constraint:List.of("비건","채식","반려동물","반려견"))if(words.contains(constraint)&&!text.contains(constraint))return false;
        for(var group:List.of(List.of("서점","책방","bookstore"),List.of("산책","공원","숲길","둘레길","수변","산책로"),List.of("식사","점심","저녁","식당","음식","밥집","레스토랑","한식","중식","일식","양식","분식","국수","맛집"),List.of("카페","커피","찻집","cafe","coffee")))
            if(group.stream().anyMatch(words::contains))return group.stream().anyMatch(term->text.contains(normalized(term)));
        var ignored=new HashSet<>(List.of("추천","장소","방문","활동","좋은","가까운"));
        if(region!=null)ignored.addAll(Arrays.asList(region.split("\\s+")));
        return Arrays.stream(words.split("[\\s,]+" )).filter(t->t.length()>1&&!ignored.contains(t)).anyMatch(t->text.contains(normalized(t)));
    }
    static double distance(Coordinate a,Coordinate b){
        if(a==null||b==null)return 0;
        double lat=Math.toRadians(b.lat()-a.lat()),lng=Math.toRadians(b.lng()-a.lng());
        double h=Math.pow(Math.sin(lat/2),2)+Math.cos(Math.toRadians(a.lat()))*Math.cos(Math.toRadians(b.lat()))*Math.pow(Math.sin(lng/2),2);
        return 6371000*2*Math.asin(Math.min(1,Math.sqrt(h)));
    }
    static int travel(Coordinate a,Coordinate b){return a==null||b==null?15:Math.max(5,(int)Math.ceil(distance(a,b)*1.3/67/5)*5);}
    static int minute(LocalTime time){return time.getHour()*60+time.getMinute();}
    static String time(LocalTime time){return time==null?null:time.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"));}
}
