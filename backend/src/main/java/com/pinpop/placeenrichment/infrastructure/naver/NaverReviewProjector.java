package com.pinpop.placeenrichment.infrastructure.naver;

import java.io.*;
import java.util.*;
import java.util.regex.Pattern;
import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.*;
import javax.swing.text.html.parser.ParserDelegator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import com.pinpop.placeenrichment.domain.mapfirst.NaverReviewMaterial;
import com.pinpop.placeenrichment.domain.mapfirst.NaverReviewMaterial.ReviewKind;

/** Request-local written text from the selected primary, never selected-review votes or merchant tags. */
final class NaverReviewProjector {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final int TEXT_LIMIT=32768;
    private static final Set<String> PRIVATE=Set.of("author","writer","reviewer","user","userid","nickname","profile","userprofile","profileimage","avatar","nicknameurl","authorid","writerid","reviewerid","authorname","writername","reviewername","memberid","accountid");
    private static final Set<String> MEDIA=Set.of("photos","photo","images","image","videos","video","clips","clip","thumbnail","thumbnails","media");
    private static final Set<String> BODY=Set.of("body","content","contents","text","reviewtext","reviewbody","comment","description");
    private static final Set<String> META=Set.of("id","reviewid","createdat","updatedat","visitedat","visitdate","date","rating","score","visitcount","count","totalcount","type","reviewtype","typename");
    private static final Set<String> SELECTED=Set.of("visitorreviewstats","visitorreviewstotal","votedkeyword","votedkeywords","selectedkeyword","selectedkeywords","keywordlist","keywords","keyword","tags","tag","reviewkeywords","keywordstats","keywordcounts","votes","vote","votecount","selectedcount");
    private static final Set<String> OTHER=Set.of("recommendedplaces","relatedplaces","nearbyplaces","ads","advertisement","sponsored","rbp");
    private static final Set<String> GUIDE=Set.of("introduction","description","freetext","information","usageinfo","facilities","convenience","amenities","notice");
    private static final Pattern URL=Pattern.compile("(?i)https?://[a-z0-9._~:/?#\\[\\]@!$&'()*+,;=%-]+");
    private final NaverApolloState graph;
    private int visits,dropped,duplicates;
    private final Set<String> reviewIds=new HashSet<>(),reviewBodies=new HashSet<>();
    private NaverReviewProjector(NaverApolloState graph){this.graph=graph;}
    static NaverReviewMaterial read(NaverApolloState graph,JsonNode base,JsonNode detail,String html,String selectedId,boolean mobile){
        return new NaverReviewProjector(graph).read(base,detail,html,selectedId,mobile);
    }
    private NaverReviewMaterial read(JsonNode base,JsonNode detail,String html,String selectedId,boolean mobile){
        var reviews=new ArrayList<NaverReviewMaterial.Review>();
        var primary=new ArrayList<JsonNode>();primary.add(base);if(detail!=base)primary.add(detail);
        for(var node:primary)for(var entry:node.properties())
            if(operation(entry.getKey(),"visitorReviews"))readReviews(entry.getValue(),reviews,new HashSet<>(),0);
        String visible=reviews.stream().noneMatch(v->v.kind()==ReviewKind.WRITTEN_REVIEW)?visibleSection(html,selectedId,false):null;
        String guide=mobile?placeBody(primary,html,selectedId):null;
        // Retain the constructor's old optional slots only for source compatibility; never collect those materials.
        return new NaverReviewMaterial(reviews,null,List.of(),visible,dropped,duplicates,guide);
    }
    private void readReviews(JsonNode raw,List<NaverReviewMaterial.Review> reviews,Set<String> path,int depth){
        if(reviews.size()>=20)return;
        var node=head(raw,path,depth);if(node==null)return;
        if(node.isArray()){
            for(var item:node){if(reviews.size()>=20)break;readReviews(item,reviews,new HashSet<>(path),depth+1);}return;
        }
        if(node.isString())node=JSON.createObjectNode().set("unstructuredText",node);
        if(!node.isObject()){dropped++;return;}
        boolean container=false;
        for(String list:List.of("items","reviews","nodes","edges"))if(node.has(list)){
            readReviews(node.get(list),reviews,new HashSet<>(path),depth+1);container=true;
        }
        if(node.has("node")){readReviews(node.get("node"),reviews,new HashSet<>(path),depth+1);container=true;}
        if(container)return;
        String id=null;
        for(String key:List.of("id","reviewId")){
            var value=node.get(key);if(value!=null&&(value.isString()||value.isIntegralNumber())&&!value.asText().isBlank()){id=value.asText();break;}
        }
        var useful=clean(node,new HashSet<>(path),depth+1);if(useful==null)return;
        var bodies=new LinkedHashSet<String>();strongBodies(useful,bodies);
        boolean written=!bodies.isEmpty();
        // Unknown text shapes remain model candidates. Do not flatten every remaining string into a written body.
        if(!written&&!hasCandidateText(useful))return;
        var review=new NaverReviewMaterial.Review(id,String.join(" ",bodies).strip(),JSON.writeValueAsString(useful),written?ReviewKind.WRITTEN_REVIEW:ReviewKind.TEXT_CANDIDATE);
        String key=review.bodyKey();
        if(id!=null&&reviewIds.contains(id)||key!=null&&reviewBodies.contains(key)){duplicates++;return;}
        if(id!=null)reviewIds.add(id);if(key!=null)reviewBodies.add(key);reviews.add(review);
    }
    private String placeBody(List<JsonNode> primary,String html,String selectedId){
        var parts=new LinkedHashSet<String>();
        for(var node:primary)for(var entry:node.properties()){
            if(GUIDE.contains(name(entry.getKey()))){var value=clean(entry.getValue(),new HashSet<>(),0,true);if(value!=null)strings(value,parts,true);}
            else if(operation(entry.getKey(),"informationTab")){
                var info=head(entry.getValue(),new HashSet<>(),0);
                if(info!=null&&info.isObject())for(var field:info.properties())if(GUIDE.contains(name(field.getKey()))){
                    var value=clean(field.getValue(),new HashSet<>(),0,true);if(value!=null)strings(value,parts,true);
                }
            }
        }
        String visible=visibleSection(html,selectedId,true);if(visible!=null)parts.add(visible);
        var text=new StringBuilder();appendVisible(visibleMarkup(String.join("\n",parts)),selectedId,true,text);
        return boundedText(URL.matcher(text).replaceAll(""));
    }
    private JsonNode head(JsonNode node,Set<String> path,int depth){
        if(++visits>20000||depth>32){dropped++;return null;}
        if(node==null||node.isNull())return null;
        if(node.isObject()&&node.has("__ref")){
            var key=node.get("__ref");
            if(node.size()!=1||!key.isString()||!path.add(key.stringValue())){dropped++;return null;}
            var found=graph.referenced(key.stringValue());
            if(found==null){dropped++;return null;}
            return head(found,path,depth+1);
        }
        return node;
    }
    private JsonNode clean(JsonNode raw,Set<String> path,int depth){return clean(raw,path,depth,false);}
    private JsonNode clean(JsonNode raw,Set<String> path,int depth,boolean guide){
        var node=head(raw,path,depth);if(node==null)return null;
        if(node.isString()){
            String text=URL.matcher(node.stringValue()).replaceAll("").strip();
            return text.isEmpty()?null:JSON.getNodeFactory().stringNode(text);
        }
        if(node.isObject()){
            var result=JSON.createObjectNode();
            for(var entry:node.properties()){
                String key=entry.getKey(),normalized=name(key);
                if(key.equals("__typename")||PRIVATE.contains(normalized)||MEDIA.contains(normalized)||SELECTED.contains(normalized)||OTHER.contains(normalized)||guide&&Set.of("recommendation","recommendations").contains(normalized)||normalized.endsWith("url"))continue;
                var value=clean(entry.getValue(),new HashSet<>(path),depth+1,guide);if(value!=null)result.set(key,value);
            }
            return result.isEmpty()?null:result;
        }
        if(node.isArray()){
            var result=JSON.createArrayNode();
            for(var item:node){var value=clean(item,new HashSet<>(path),depth+1,guide);if(value!=null)result.add(value);}
            return result.isEmpty()?null:result;
        }
        return node.isNumber()||node.isBoolean()?node:null;
    }
    private static boolean hasCandidateText(JsonNode node){
        if(node.isString())return !node.stringValue().isBlank();
        if(node.isObject())for(var entry:node.properties()){
            if(!META.contains(name(entry.getKey()))&&hasCandidateText(entry.getValue()))return true;
        }
        else if(node.isArray())for(var child:node)if(hasCandidateText(child))return true;
        return false;
    }
    private static void strongBodies(JsonNode node,Set<String> values){
        if(node.isObject())for(var entry:node.properties()){
            if(BODY.contains(name(entry.getKey())))strings(entry.getValue(),values,true);
            else if(entry.getValue().isObject()||entry.getValue().isArray())strongBodies(entry.getValue(),values);
        }
        else if(node.isArray())for(var child:node)strongBodies(child,values);
    }
    private static void strings(JsonNode node,Set<String> values,boolean excludeMetadata){
        if(node.isString()){if(!node.stringValue().isBlank())values.add(node.stringValue());}
        else if(node.isObject())for(var entry:node.properties()){
            if(excludeMetadata&&META.contains(name(entry.getKey())))continue;
            strings(entry.getValue(),values,excludeMetadata);
        }
        else if(node.isArray())for(var child:node)strings(child,values,excludeMetadata);
    }
    private static String name(String key){int at=key.indexOf('(');return (at<0?key:key.substring(0,at)).toLowerCase(Locale.ROOT);}
    private static boolean operation(String key,String operation){return name(key).equals(operation.toLowerCase(Locale.ROOT));}
    /** Only explicit selected-place sections, never script/cache, navigation or another venue's content. */
    private static String visibleSection(String html,String selectedId,boolean guide){
        if(html==null||selectedId==null)return null;
        String markup=visibleMarkup(html);
        var tags=Pattern.compile("(?is)<(/?)([a-z][a-z0-9:_-]*)\\b((?:\"[^\"]*\"|'[^']*'|[^'\">])*?)>").matcher(markup);
        String selectedTag=null;int begin=-1,depth=0;var text=new StringBuilder();
        while(tags.find()&&text.length()<TEXT_LIMIT){
            String tag=tags.group(2).toLowerCase(Locale.ROOT);boolean close=!tags.group(1).isEmpty();
            if(begin<0){
                if(close||!Set.of("div","section","main").contains(tag))continue;
                var attrs=attributes(tags.group(3));String label=attrs.getOrDefault("aria-label","").replace(" ","");
                boolean eligible=guide?label.matches(".*(?:소개|시설|이용안내|편의|매장정보|장소정보).*")||Set.of("introduction","informationTab","placeInformation","freeText").contains(attrs.getOrDefault("id",""))
                    :label.contains("방문자리뷰")||label.contains("방문자후기")||"visitorReviews".equals(attrs.get("id"));
                if(selectedId.equals(attrs.get("data-place-id"))&&eligible){selectedTag=tag;begin=tags.end();depth=1;}
            }else if(tag.equals(selectedTag)){
                if(close&&--depth==0){
                    appendVisible(markup.substring(begin,tags.start()),selectedId,guide,text);begin=-1;
                }else if(!close&&!tags.group(3).stripTrailing().endsWith("/"))depth++;
            }
        }
        return boundedText(URL.matcher(text).replaceAll(""));
    }
    private static String visibleMarkup(String html){
        return html.replaceAll("(?is)<!--(?:.*?-->|.*\\z)|<(script|style)\\b[^>]*>(?:.*?</\\1\\s*>|.*\\z)","");
    }
    private static void appendVisible(String section,String selectedId,boolean guide,StringBuilder text){
        try{
            new ParserDelegator().parse(new StringReader("<html><body>"+section+"</body></html>"),new HTMLEditorKit.ParserCallback(){
                int depth,hidden=-1;
                public void handleStartTag(HTML.Tag tag,MutableAttributeSet attrs,int at){
                    depth++;String marker=(attribute(attrs,"class")+attribute(attrs,"id")+attribute(attrs,"data-kind")+attribute(attrs,"aria-label")).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9가-힣]","");
                    String place=attribute(attrs,"data-place-id");
                    boolean excluded=marker.matches(".*(?:profile|reviewer|author|avatar|nickname|votedkeyword|selectedkeyword|visitorreviewstats|keywordlist|reviewstats|recommend|advert|sponsor|추천장소|리뷰통계|선택형|광고).*")
                        ||guide&&marker.matches(".*(?:visitorreviews|reviewlist|reviewcard|방문자리뷰|방문자후기).*")||!place.isEmpty()&&!selectedId.equals(place)||"true".equalsIgnoreCase(attribute(attrs,"aria-hidden"));
                    if(hidden<0&&(tag==HTML.Tag.SCRIPT||tag==HTML.Tag.STYLE||excluded))hidden=depth;
                }
                public void handleSimpleTag(HTML.Tag tag,MutableAttributeSet attrs,int at){
                    if(tag instanceof HTML.UnknownTag){
                        if("true".equalsIgnoreCase(String.valueOf(attrs.getAttribute(HTML.Attribute.ENDTAG))))handleEndTag(tag,at);
                        else handleStartTag(tag,attrs,at);
                    }
                }
                public void handleEndTag(HTML.Tag tag,int at){if(depth==hidden)hidden=-1;depth=Math.max(0,depth-1);}
                public void handleText(char[] data,int at){
                    if(hidden>=0||text.length()>=TEXT_LIMIT)return;
                    int count=Math.min(data.length,TEXT_LIMIT-text.length());
                    if(count<data.length&&count>0&&Character.isHighSurrogate(data[count-1]))count--;
                    text.append(data,0,count);if(text.length()<TEXT_LIMIT)text.append(' ');
                }
            },true);
        }catch(IOException|RuntimeException unsupported){/* A failed optional section cannot invalidate other evidence. */}
    }
    private static String boundedText(String text){
        String value=text.strip();if(value.isEmpty())return null;
        int end=Math.min(value.length(),TEXT_LIMIT);if(end<value.length()&&Character.isHighSurrogate(value.charAt(end-1)))end--;
        return value.substring(0,end);
    }
    private static Map<String,String> attributes(String raw){
        var result=new HashMap<String,String>();
        var attrs=Pattern.compile("([a-zA-Z0-9:_-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))").matcher(raw);
        while(attrs.find())result.put(attrs.group(1).toLowerCase(Locale.ROOT),attrs.group(2)!=null?attrs.group(2):attrs.group(3)!=null?attrs.group(3):attrs.group(4));
        return result;
    }
    private static String attribute(MutableAttributeSet attrs,String name){
        for(var keys=attrs.getAttributeNames();keys.hasMoreElements();){var key=keys.nextElement();if(name.equalsIgnoreCase(key.toString()))return String.valueOf(attrs.getAttribute(key));}return "";
    }
}
