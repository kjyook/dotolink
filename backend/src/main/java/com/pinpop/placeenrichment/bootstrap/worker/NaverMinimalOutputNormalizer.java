package com.pinpop.placeenrichment.bootstrap.worker;

import java.text.Normalizer;
import java.util.*;
import java.util.function.Function;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.mapfirst.NaverJointModelOutput.Relation;
import com.pinpop.placeenrichment.domain.mapfirst.NaverJointModelOutput.ObservationKind;
import com.pinpop.placeenrichment.domain.mapfirst.NaverJointModelOutput.ObservationTopic;
import com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.FieldStatus;
import tools.jackson.databind.JsonNode;
import static com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Reason.*;

/** Converts rows independently. The permissive wire schema cannot discard useful siblings first. */
final class NaverMinimalOutputNormalizer {
    private static final int ROW_CAP=2048;
    private final Set<String> sourceIds;private final Set<Field> requested;
    private final boolean keywords,introduction,recoverOutput;
    private final Map<Event,Integer> events=new LinkedHashMap<>();private int visited;
    NaverMinimalOutputNormalizer(Set<String> sourceIds,Set<Field> requested,boolean keywords,boolean introduction){
        this(sourceIds,requested,keywords,introduction,false);
    }
    NaverMinimalOutputNormalizer(Set<String> sourceIds,Set<Field> requested,boolean keywords,boolean introduction,boolean recoverOutput){
        this.sourceIds=Set.copyOf(sourceIds);this.requested=Set.copyOf(requested);this.keywords=keywords;this.introduction=introduction;this.recoverOutput=recoverOutput;
    }
    NaverMinimalModelOutput read(JsonNode root){
        if(root==null||!root.isObject())throw new IllegalArgumentException("invalid minimal model envelope");
        var decisions=new LinkedHashMap<String,SourceDecision>();
        var disputedPhotoSources=new HashSet<String>();
        for(JsonNode row:rows(root.get("sources"))){
            if(visited>=ROW_CAP){event(ITEM_LIMIT,null);break;}
            if(!visit(row))continue;String id=sourceId(row.get("sourceId"));
            if(id==null||!sourceIds.contains(id)){event(UNKNOWN_SOURCE,null);continue;}
            Relation relation=enumeration(row.get("relation"),Relation::valueOf);if(relation==null){relation=Relation.UNKNOWN;event(INVALID_METADATA,null);}
            String address=text(row.get("venueAddress"),1024),observed=string(row.get("observedId"));
            JsonNode rawId=row.get("observedId");
            if(rawId!=null&&!rawId.isNull()&&(observed==null||!observed.matches("[0-9]{1,20}"))){
                disputedPhotoSources.add(id);observed=null;event(INVALID_METADATA,null);
            }
            var decision=new SourceDecision(id,relation,address,observed);var old=decisions.get(id);
            if(old!=null&&!decision.equals(old))disputedPhotoSources.add(id);
            if(old==null||excluded(relation)&&!excluded(old.relation()))decisions.put(id,decision);
        }
        var facts=new ArrayList<NaverMinimalModelOutput.Fact>();
        if(recoverOutput){
            var raw=root.get("facts");
            if(raw==null)event(FACTS_MISSING,null);
            else if(raw.isNull())event(FACTS_NULL,null);
            else if(!raw.isArray())event(FACTS_INVALID_SHAPE,null);
            int candidates=0,examined=0;
            for(JsonNode row:rows(raw)){
                if(examined++==ROW_CAP)break;
                if(row.isObject()&&"FEATURE_REVIEW".equals(string(row.get("field")))&&string(row.get("value"))!=null)candidates++;
                if(candidates==ROW_CAP)break;
            }
            count(KEYWORD_RAW_COUNT,candidates);
        }
        for(JsonNode row:rows(root.get("facts"))){
            if(visited>=ROW_CAP){event(ITEM_LIMIT,null);break;}
            if(!visit(row))continue;Field field=enumeration(row.get("field"),Field::valueOf);
            if(field==null){event(INVALID_FIELD,null);continue;}
            if(field==Field.FEATURE_REVIEW?!keywords:!requested.contains(field)){event(UNREQUESTED_FIELD,field);continue;}
            var status=status(row);
            if(status!=FieldStatus.PRESENT&&status!=FieldStatus.PARTIAL){event(INVALID_STATUS,field);continue;}
            String value=text(row.get("value"),field==Field.FEATURE_REVIEW?64:4096);
            if(value==null){event(INVALID_VALUE,field);continue;}
            var refs=refs(row,field);if(refs.isEmpty())continue;
            facts.add(new NaverMinimalModelOutput.Fact(field,status,value,refs));
        }
        if(recoverOutput)count(KEYWORD_NORMALIZED_COUNT,(int)facts.stream().filter(f->f.field()==Field.FEATURE_REVIEW).count());
        var observations=new ArrayList<Observation>();
        if(introduction)for(JsonNode row:rows(root.get("introductionObservations"))){
            if(visited>=ROW_CAP){event(ITEM_LIMIT,null);break;}
            if(!visit(row))continue;var kind=enumeration(row.get("kind"),ObservationKind::valueOf);var topic=enumeration(row.get("topic"),ObservationTopic::valueOf);
            String value=text(row.get("value"),512);var refs=refs(row,null);
            if(kind==null||topic==null||value==null||refs.isEmpty()){event(INVALID_METADATA,null);continue;}
            observations.add(new Observation(kind,topic,value,refs));
        }
        var photos=new ArrayList<Photo>();
        for(JsonNode row:rows(root.get("photos"))){
            if(visited>=ROW_CAP){event(ITEM_LIMIT,null);break;}
            if(!visit(row))continue;String id=string(row.get("sourceId")),url=string(row.get("url"));var list=enumeration(row.get("listKind"),PhotoList::valueOf);
            var order=row.get("order");
            if(id==null||!sourceIds.contains(id)||url==null||url.length()>16384||list==null||order==null||!order.isIntegralNumber()||!order.canConvertToInt()||order.intValue()<0){event(INVALID_METADATA,null);continue;}
            if(photos.size()==2048){event(ITEM_LIMIT,null);continue;}
            var variants=new ArrayList<PhotoVariant>();photoVariants(row,variants);
            boolean moving=moving(row);
            for(JsonNode variant:rows(row.get("variants"))){
                if(visited>=ROW_CAP)break;visited++;if(!variant.isObject())continue;
                moving|=moving(variant);photoVariants(variant,variants);
            }
            photos.add(new Photo(id,list,order.intValue(),url,text(row.get("description"),4096),variants,moving,invalidPhotoStructure(row)));
        }
        var type=enumeration(root.get("applicability"),NaverPlaceObservation.MenuApplicability::valueOf);
        return new NaverMinimalModelOutput(type==null?NaverPlaceObservation.MenuApplicability.UNKNOWN:type,facts,List.copyOf(decisions.values()),observations,photos,events,Map.of(),Map.of(),disputedPhotoSources);
    }
    NaverMinimalModelOutput readWithSummaries(JsonNode root){
        var result=read(root);var summaries=new EnumMap<Field,String>(Field.class);
        var bindings=new EnumMap<Field,List<String>>(Field.class);
        var facts=new ArrayList<NaverMinimalModelOutput.Fact>();facts.addAll(structured(root.get("practicalDetails")));facts.addAll(result.facts());
        var raw=root.get("fieldSummaries");
        for(Field field:com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.PRACTICAL){
            if(!requested.contains(field))continue;
            int retained=(int)facts.stream().filter(f->f.field()==field).count();
            events.put(new Event(Stage.ROW,DETAIL_NORMALIZED_COUNT,field),Math.min(ROW_CAP,retained));
            var node=raw!=null&&raw.isObject()?raw.get(field.name()):null;
            if(node==null){event(raw==null||raw.isObject()?SUMMARY_ABSENT:SUMMARY_INVALID_SHAPE,field);continue;}
            String value=summaryText(node);
            if(value==null){event(SUMMARY_INVALID_SHAPE,field);event(SUMMARY_DROPPED,field);continue;}
            if(node.isObject()&&hasRefs(node)){
                var refs=summaryRefs(node);
                if(refs.isEmpty()){event(SUMMARY_SOURCE_REJECTED,field);event(SUMMARY_DROPPED,field);continue;}
                bindings.put(field,refs);
            }
            // Independently sourced summaries reach completion even if optional details failed.
            // A legacy string still needs a same-field fact; never borrow another field's source.
            if(retained==0&&!bindings.containsKey(field)){event(SUMMARY_NO_ADOPTED_FACT,field);event(SUMMARY_DROPPED,field);continue;}
            summaries.put(field,value);
        }
        return new NaverMinimalModelOutput(result.applicability(),facts,result.sources(),result.observations(),result.photos(),events,summaries,bindings,result.disputedPhotoSources());
    }
    private static String summaryText(JsonNode node){
        if(node.isString())return singleLine(node);
        if(!node.isObject())return null;
        String text=node.has("text")?singleLine(node.get("text")):null;
        String value=node.has("value")?singleLine(node.get("value")):null;
        if(node.has("text")&&text==null||node.has("value")&&value==null)return null;
        if(text!=null&&value!=null&&!text.equals(value))return null;
        return text!=null?text:value;
    }
    private static String singleLine(JsonNode node){String value=text(node,4096);return value==null?null:value.replace('\r',' ').replace('\n',' ');}
    private List<String> summaryRefs(JsonNode row){
        // Explicit summary references must all be actual document IDs. No inferred or sibling references.
        var values=new ArrayList<JsonNode>();
        if(row.has("sourceIds")){
            var ids=row.get("sourceIds");
            if(ids.isString())values.add(ids);
            else if(ids.isArray()&&ids.size()<=ROW_CAP)ids.forEach(values::add);
            else return List.of();
        }
        if(row.has("sourceId"))values.add(row.get("sourceId"));
        if(row.has("evidence")){
            var evidence=row.get("evidence");if(!evidence.isArray()||evidence.size()>ROW_CAP)return List.of();
            for(var ref:evidence){if(!ref.isObject()||!ref.has("sourceId"))return List.of();values.add(ref.get("sourceId"));}
        }
        var ids=new LinkedHashSet<String>();
        for(var value:values){
            if(visited++>=ROW_CAP)return List.of();String id=sourceId(value);
            if(id==null||!sourceIds.contains(id))return List.of();ids.add(id);
        }
        return List.copyOf(ids);
    }
    private static boolean hasRefs(JsonNode row){return row.has("sourceIds")||row.has("sourceId")||row.has("evidence");}
    private List<NaverMinimalModelOutput.Fact> structured(JsonNode root){
        var facts=new ArrayList<NaverMinimalModelOutput.Fact>();
        if(root==null)return facts;
        if(!root.isObject()){for(Field field:requested)event(DETAIL_INVALID_SHAPE,field);return facts;}
        for(Field field:List.of(Field.MENU,Field.PRICE,Field.BUSINESS_HOURS,Field.PARKING)){
            if(!requested.contains(field))continue;
            var container=root.get(field.name());if(container==null)continue;
            JsonNode parent=null;Iterable<JsonNode> entries;
            if(container.isArray())entries=container;
            else if(container.isObject()&&container.has("items")){
                if(!container.get("items").isArray()){event(DETAIL_INVALID_SHAPE,field);continue;}
                parent=container;entries=container.get("items");
            }else if(container.isObject())entries=List.of(container);
            else{event(DETAIL_INVALID_SHAPE,field);continue;}
            for(JsonNode row:entries){
                if(visited>=ROW_CAP){event(ITEM_LIMIT,field);break;}visited++;
                if(!row.isObject()){event(ROW_NOT_OBJECT,field);event(DETAIL_INVALID_SHAPE,field);continue;}
                var status=status(row);
                if(status!=FieldStatus.PRESENT&&status!=FieldStatus.PARTIAL){event(INVALID_STATUS,field);continue;}
                String name=text(row.get("menuName"),4096),price=text(row.get("priceText"),4096),label=text(row.get("label"),4096),plain=text(row.get("value"),4096);
                String value;Structure structure=null;
                if(field==Field.MENU){value=name!=null?name:plain;if(name!=null)structure=new Structure(name,null,null,null);}
                else if(field==Field.PRICE){value=price==null?plain:name==null?price:name+" - "+price;if(name!=null&&price!=null)structure=new Structure(name,price,null,null);}
                else {value=plain==null?null:label==null?plain:label+": "+plain;if(label!=null&&plain!=null)structure=new Structure(null,null,label,plain);}
                // A useful standalone value survives a missing label/menu or an oversized combined display.
                if(value!=null&&MapFirstTypes.bytes(value)>4096){value=field==Field.PRICE?price:plain;structure=null;}
                if(value==null){event(INVALID_VALUE,field);event(DETAIL_INVALID_SHAPE,field);continue;}
                var refs=refs(!hasRefs(row)&&parent!=null?parent:row,field);if(refs.isEmpty())continue;
                facts.add(new NaverMinimalModelOutput.Fact(field,status,value,refs,structure));
            }
        }return facts;
    }
    private static boolean invalidPhotoStructure(JsonNode row){
        var variants=row.get("variants");if(variants!=null&&!variants.isNull()&&!variants.isArray())return true;
        for(String key:List.of("type","mediaType","contentType")){
            var raw=row.get(key);if(raw==null||raw.isNull())continue;
            if(!raw.isString())return true;
            if(key.equals("type")&&!Set.of("photo","image").contains(raw.stringValue().strip().toLowerCase(Locale.ROOT)))return true;
        }
        return false;
    }
    private static boolean moving(JsonNode row){
        for(String key:List.of("type","mediaType","contentType")){
            String kind=string(row.get(key));if(kind==null)continue;kind=kind.strip().toLowerCase(Locale.ROOT);
            if(kind.equals("clip")||kind.equals("video")||kind.startsWith("video/"))return true;
        }
        return false;
    }
    private static void photoVariants(JsonNode row,List<PhotoVariant> variants){
        Integer width=dimension(row.get("width")),height=dimension(row.get("height"));if(width==null||height==null){width=null;height=null;}
        for(String key:List.of("originalUrl","url","imageUrl")){
            String url=string(row.get(key));if(url!=null&&url.length()<=16384)variants.add(new PhotoVariant(url,key.equals("originalUrl"),width,height));
        }
    }
    private static Integer dimension(JsonNode value){return value!=null&&value.isIntegralNumber()&&value.canConvertToInt()&&value.intValue()>0?value.intValue():null;}
    private static boolean excluded(Relation relation){return relation==Relation.UNRELATED||relation==Relation.SAME_BRAND_OTHER_BRANCH;}
    private List<String> refs(JsonNode row,Field field){
        var ids=new LinkedHashSet<String>();
        var raw=row.get("sourceIds");
        var references=recoverOutput&&raw!=null&&raw.isString()?List.of(raw):rows(raw);
        for(JsonNode id:references){
            if(visited>=ROW_CAP)break;visited++;
            String normalized=sourceId(id);
            if(normalized!=null&&sourceIds.contains(normalized))ids.add(normalized);else event(UNKNOWN_SOURCE,field);
        }
        String single=sourceId(row.get("sourceId"));
        if(single!=null){if(sourceIds.contains(single))ids.add(single);else if(recoverOutput)event(UNKNOWN_SOURCE,field);}
        // Accept already structured older examples, without checking their quote/path/menu semantics.
        for(JsonNode ref:rows(row.get("evidence"))){
            if(visited>=ROW_CAP)break;visited++;if(!ref.isObject())continue;
            String id=sourceId(ref.get("sourceId"));if(id!=null){if(sourceIds.contains(id))ids.add(id);else if(recoverOutput)event(UNKNOWN_SOURCE,field);}
        }
        if(ids.isEmpty())event(MISSING_SOURCE,field);
        return List.copyOf(ids);
    }
    private FieldStatus status(JsonNode row){
        var node=row.get("status");
        if(node==null)return FieldStatus.PRESENT;
        if(!recoverOutput)return enumeration(node,FieldStatus::valueOf);
        String value=string(node);
        if(node.isNull()||value!=null&&value.isBlank())return FieldStatus.PRESENT;
        try{return value==null?null:FieldStatus.valueOf(value.strip().toUpperCase(Locale.ROOT));}
        catch(IllegalArgumentException invalid){return null;}
    }
    private String sourceId(JsonNode node){String value=string(node);return value!=null&&recoverOutput?value.strip():value;}
    private void count(Reason reason,int count){events.put(new Event(Stage.ROW,reason,Field.FEATURE_REVIEW),Math.min(ROW_CAP,count));}
    private boolean visit(JsonNode row){
        if(++visited>ROW_CAP){event(ITEM_LIMIT,null);return false;}
        if(!row.isObject()){event(ROW_NOT_OBJECT,null);return false;}return true;
    }
    private void event(Reason reason,Field field){events.merge(new Event(Stage.ROW,reason,field),1,(a,b)->Math.min(2048,a+b));}
    private static Iterable<JsonNode> rows(JsonNode value){return value!=null&&value.isArray()?value:List.of();}
    static String text(JsonNode node,int cap){
        String value=string(node);if(value==null)return null;value=Normalizer.normalize(value,Normalizer.Form.NFC).strip();
        if(value.isEmpty()||value.indexOf(0)>=0||MapFirstTypes.bytes(value)>cap||value.matches("(?is).*(?:https?://|data:image/|<script|<html).*"))return null;
        for(int i=0;i<value.length();i++){char c=value.charAt(i);if(Character.isHighSurrogate(c)){if(++i>=value.length()||!Character.isLowSurrogate(value.charAt(i)))return null;}else if(Character.isLowSurrogate(c))return null;}
        return value;
    }
    static String string(JsonNode node){return node!=null&&node.isString()?node.stringValue():null;}
    private static <T>T enumeration(JsonNode node,Function<String,T> parse){try{String value=string(node);return value==null?null:parse.apply(value);}catch(IllegalArgumentException invalid){return null;}}
    static List<NaverJointDescription.Sentence> sentences(JsonNode root){
        if(root==null||!root.isObject())throw new IllegalArgumentException("invalid minimal description envelope");
        var result=new ArrayList<NaverJointDescription.Sentence>();int visited=0;
        for(JsonNode row:rows(root.get("sentences"))){
            if(++visited>ROW_CAP)break;if(!row.isObject())continue;String text=text(row.get("text"),2000);if(text==null)continue;
            var refs=new LinkedHashSet<UUID>();for(JsonNode ref:rows(row.get("itemRefs")))try{if(++visited>ROW_CAP)break;String id=string(ref);if(id!=null)refs.add(UUID.fromString(id));}catch(IllegalArgumentException invalid){}
            if(!refs.isEmpty())result.add(new NaverJointDescription.Sentence(text,List.copyOf(refs)));
        }
        return List.copyOf(result);
    }
}
