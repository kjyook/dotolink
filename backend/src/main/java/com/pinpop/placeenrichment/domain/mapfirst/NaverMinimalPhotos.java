package com.pinpop.placeenrichment.domain.mapfirst;

import java.net.URI;
import java.util.*;
import java.util.function.BiConsumer;
import com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Event;
import com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Stage;
import com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Reason;
import com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.PhotoList;
import static com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation.*;

/** Delivery-local raw photo recovery; observed URL literals, never text quote/span semantics. */
public final class NaverMinimalPhotos {
    private NaverMinimalPhotos(){}
    public static List<NaverPlaceObservation> recover(NaverJointEvidence evidence,NaverMinimalModelOutput output,
            String targetAddress,BiConsumer<Event,Integer> diagnostic){
        var blocked=new HashSet<String>();
        for(var source:output.sources()){
            if(source.relation()==NaverJointModelOutput.Relation.UNRELATED||source.relation()==NaverJointModelOutput.Relation.SAME_BRAND_OTHER_BRANCH
                ||evidence.selectedId()!=null&&source.observedId()!=null&&!evidence.selectedId().equals(source.observedId()))blocked.add(source.sourceId());
            var actual=NaverJointCoreAddress.read(source.venueAddress());var expected=NaverJointCoreAddress.read(targetAddress);
            if(actual.isPresent()&&expected.isPresent()&&!actual.equals(expected))blocked.add(source.sourceId());
        }
        var byOrigin=new LinkedHashMap<String,NaverPlaceObservation>();
        for(var original:evidence.photoSources())if(original.usable()&&!blocked.contains(sourceId(original.photoOrigin())))byOrigin.put(original.photoOrigin(),original);
        for(var raw:evidence.rawDocuments()){
            if(blocked.contains(raw.sourceId()))continue;
            String decoded=decode(raw.html());var positions=new SourcePositions(raw.html());var arrays=new ArrayList<RankedPhoto>();var fallback=new ArrayList<RankedPhoto>();
            var original=byOrigin.get(raw.origin());var groups=new ArrayList<ObservedVariantGroup>();
            if(original!=null)groups.addAll(original.observedVariantGroups());
            var incoming=output.photos().stream().filter(p->p.sourceId().equals(raw.sourceId())).toList();
            for(var item:incoming){
                try{
                    var position=positions.get(item.url());
                    if(position==null||!literal(decoded,item.url()))throw new IllegalArgumentException("photo was not observed");
                    var variants=new ArrayList<Variant>();variants.add(new Variant(URI.create(item.url()),false,null,null));
                    for(var alias:item.variants())try{
                        if(!literal(decoded,alias.url()))throw new IllegalArgumentException("variant was not observed");
                        variants.add(new Variant(URI.create(alias.url()),alias.original(),alias.width(),alias.height()));
                    }catch(IllegalArgumentException invalid){diagnostic.accept(new Event(Stage.PHOTO,Reason.PHOTO_NOT_OBSERVED,null),1);}
                    var reasons=EnumSet.noneOf(ImageExclusionReason.class);
                    if(item.moving())reasons.add(ImageExclusionReason.MOVING_MEDIA);
                    if(item.structuralExclusion())reasons.add(ImageExclusionReason.STRUCTURAL_OR_TARGET_SCOPE);
                    if(variants.stream().anyMatch(v->NaverDirectImageCandidates.clip(v.url())))reasons.add(ImageExclusionReason.CLIP_URL);
                    groups.add(new ObservedVariantGroup(variants,!reasons.isEmpty(),reasons));
                    var photo=new Photo(variants,item.description(),arrays.size()+fallback.size());
                    var ranked=new RankedPhoto(photo,position);
                    if(position.list()==PhotoList.IMAGE_URL)fallback.add(ranked);else arrays.add(ranked);
                }catch(IllegalArgumentException invalid){diagnostic.accept(new Event(Stage.PHOTO,Reason.PHOTO_NOT_OBSERVED,null),1);}
            }
            // A projected array is still a real array when raw recovery only supplies imageUrl.
            if(original!=null)for(var photo:original.photos()){
                var position=photo.variants().stream().map(v->positions.get(v.url().toString())).filter(Objects::nonNull).min(POSITION_ORDER).orElse(null);
                if(position==null)position=new Position(PhotoList.TOP_PHOTOS,-1,photo.order(),0);
                var ranked=new RankedPhoto(photo,position);
                if(position.list()==PhotoList.IMAGE_URL)fallback.add(ranked);else arrays.add(ranked);
            }
            var arrayPhotos=ordered(arrays);var photos=NaverDirectImageCandidates.hasUsableArrayCandidates(arrayPhotos,groups)?arrayPhotos:ordered(fallback);
            if(photos.isEmpty()&&groups.isEmpty())continue;
            var ordered=new ArrayList<Photo>();for(var photo:photos)ordered.add(new Photo(photo.variants(),photo.description(),ordered.size()));
            var fields=new EnumMap<MapFirstTypes.Field,Evidence>(MapFirstTypes.Field.class);FIELDS.forEach(f->fields.put(f,Evidence.unknown()));
            byOrigin.put(raw.origin(),new NaverPlaceObservation(Layout.DETAIL_ONLY,ParseStatus.VALID,Failure.NONE,List.of(),fields,
                MenuApplicability.UNKNOWN,List.of(),ordered,groups,raw.observedAt(),raw.pageDigest(),raw.origin()));
        }
        return List.copyOf(byOrigin.values());
    }
    private record Position(PhotoList list,int group,int order,int offset){}
    private record RankedPhoto(Photo photo,Position position){}
    private static final Comparator<Position> POSITION_ORDER=Comparator.comparing(Position::list)
        .thenComparingInt(Position::group).thenComparingInt(Position::order).thenComparingInt(Position::offset);
    private static List<Photo> ordered(List<RankedPhoto> photos){
        return photos.stream().sorted(Comparator.comparing(RankedPhoto::position,POSITION_ORDER)).map(RankedPhoto::photo).toList();
    }
    /** Request-local photo structure only. Model list/order fields never establish source order. */
    private static final class SourcePositions {
        private static final java.util.regex.Pattern SCRIPTS=java.util.regex.Pattern.compile("(?is)<script\\b[^>]*>(.*?)</script\\s*>");
        private static final java.util.regex.Pattern ATTR=java.util.regex.Pattern.compile("(?is)\\b(?:src|data-src|data-original)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))");
        private final Map<String,Position> values=new HashMap<>();
        SourcePositions(String html){
            String text=html;var scripts=SCRIPTS.matcher(text);var ranges=new ArrayList<int[]>();
            while(scripts.find()){scan(scripts.group(1),scripts.start(1));ranges.add(new int[]{scripts.start(),scripts.end()});}
            String lower=text.toLowerCase(Locale.ROOT);
            for(int at=lower.indexOf("<img");at>=0;at=lower.indexOf("<img",at+1)){
                if(at+4<text.length()&&!Character.isWhitespace(text.charAt(at+4))&&"/>".indexOf(text.charAt(at+4))<0)continue;
                int end=text.indexOf('>',at+4);if(end<0)break;
                final int start=at;
                if(ranges.stream().anyMatch(range->start>=range[0]&&start<range[1]))continue;
                var attrs=ATTR.matcher(text.substring(at,end));
                while(attrs.find()){
                    String url=attrs.group(1)!=null?attrs.group(1):attrs.group(2)!=null?attrs.group(2):attrs.group(3);
                    put(decode(url),new Position(PhotoList.IMAGE_URL,at,0,at+attrs.start()));
                }
                at=end;
            }
        }
        Position get(String url){return values.get(url);}
        private void put(String url,Position position){
            if(!url.startsWith("https://")&&!url.startsWith("http://"))return;
            values.merge(url,position,(a,b)->POSITION_ORDER.compare(a,b)<=0?a:b);
        }
        private void scan(String text,int base){
            boolean expressionStart=true;
            for(int i=0;i<text.length();){
                int start=i;char c=text.charAt(i);String key=null;
                if(Character.isWhitespace(c)){i++;continue;}
                if(text.startsWith("//",i)||text.startsWith("/*",i)){int end=commentEnd(text,i);if(end<0)break;i=end;continue;}
                if(c=='`'){int end=templateEnd(text,i,0);if(end<0)break;i=end;expressionStart=false;continue;}
                if(c=='/'){
                    int end=regexEnd(text,i);
                    if(end>=0&&(expressionStart||regexTail(text,end))){i=end;expressionStart=false;continue;}
                    if(expressionStart)break;
                }
                if(c=='\''||c=='"'){
                    int end=stringEnd(text,i);if(end<0)break;key=decode(text.substring(i+1,end-1));i=end;expressionStart=false;
                }else if(Character.isJavaIdentifierStart(c)){
                    i++;while(i<text.length()&&Character.isJavaIdentifierPart(text.charAt(i)))i++;
                    key=text.substring(start,i);expressionStart=expressionKeyword(key);
                }else{i++;expressionStart=")]}.".indexOf(c)<0&&!Character.isDigit(c);continue;}
                PhotoList list=switch(key){case "topPhotos"->PhotoList.TOP_PHOTOS;case "photos"->PhotoList.PHOTOS;case "images"->PhotoList.IMAGES;case "imageUrl"->PhotoList.IMAGE_URL;default->null;};
                if(list==null)continue;int colon=space(text,i);if(colon>=text.length()||text.charAt(colon)!=':')continue;
                int value=space(text,colon+1);if(value>=text.length())continue;
                if(list==PhotoList.IMAGE_URL&&(text.charAt(value)=='\''||text.charAt(value)=='"')){
                    int end=stringEnd(text,value);int after=end<0?-1:space(text,end);
                    if(after>=0&&(after==text.length()||",;}])".indexOf(text.charAt(after))>=0))
                        put(decode(text.substring(value+1,end-1)),new Position(list,base+start,0,base+value));
                }else if(list!=PhotoList.IMAGE_URL&&text.charAt(value)=='['){
                    int end=arrayEnd(text,value);if(end<0)continue;int after=space(text,end);
                    if(after<text.length()&&",;}])".indexOf(text.charAt(after))<0)continue;
                    collect(text,value,end,list,base+start,base);
                }
            }
        }
        private void collect(String text,int start,int end,PhotoList list,int group,int base){
            int depth=1,order=0;
            for(int i=start+1;i<end;){
                char c=text.charAt(i);
                if(text.startsWith("//",i)||text.startsWith("/*",i)){i=commentEnd(text,i);if(i<0)return;continue;}
                if(c=='\''||c=='"'){
                    int next=stringEnd(text,i);if(next<0)return;
                    put(decode(text.substring(i+1,next-1)),new Position(list,group,order,base+i));i=next;
                }else{if(c=='['||c=='{')depth++;else if(c==']'||c=='}')depth--;else if(c==','&&depth==1)order++;i++;}
            }
        }
        private static int arrayEnd(String text,int start){
            var stack=new ArrayDeque<Character>();
            for(int i=start;i<text.length();i++){
                char c=text.charAt(i);
                if(text.startsWith("//",i)||text.startsWith("/*",i)){int end=commentEnd(text,i);if(end<0)return -1;i=end-1;continue;}
                if(c=='\''||c=='"'){int end=stringEnd(text,i);if(end<0)return -1;i=end-1;continue;}
                if(c=='('||c==')'||c=='`')return -1;
                if(c=='['||c=='{'){if(stack.size()>=32)return -1;stack.push(c);}
                else if(c==']'||c=='}'){
                    if(stack.isEmpty())return -1;char open=stack.pop();if(c==']'&&open!='['||c=='}'&&open!='{')return -1;
                    if(stack.isEmpty())return i+1;
                }
            }return -1;
        }
        private static int commentEnd(String text,int at){
            if(text.startsWith("//",at)){int end=text.indexOf('\n',at+2);return end<0?text.length():end+1;}
            int end=text.indexOf("*/",at+2);return end<0?-1:end+2;
        }
        private static boolean expressionKeyword(String word){
            return Set.of("return","throw","case","delete","typeof","void","new","in","of","yield","await","instanceof").contains(word);
        }
        private static int regexEnd(String text,int start){
            boolean characterClass=false;
            for(int i=start+1;i<text.length();i++){
                char c=text.charAt(i);if(c=='\\'){i++;continue;}if(c=='\n'||c=='\r')return -1;
                if(c=='[')characterClass=true;else if(c==']')characterClass=false;
                else if(c=='/'&&!characterClass){i++;while(i<text.length()&&Character.isJavaIdentifierPart(text.charAt(i)))i++;return i;}
            }return -1;
        }
        private static boolean regexTail(String text,int end){
            int next=space(text,end);
            return next==text.length()||".;,)]}:?=+*-!&|%([<>".indexOf(text.charAt(next))>=0;
        }
        private static int templateEnd(String text,int start,int depth){
            if(depth>=32)return -1;
            for(int i=start+1;i<text.length();i++){
                char c=text.charAt(i);if(c=='\\'){i++;continue;}if(c=='`')return i+1;
                if(c!='$'||i+1>=text.length()||text.charAt(i+1)!='{')continue;
                int braces=1;i+=2;boolean expressionStart=true;
                for(;i<text.length()&&braces>0;){
                    c=text.charAt(i);if(Character.isWhitespace(c)){i++;continue;}
                    if(text.startsWith("//",i)||text.startsWith("/*",i)){i=commentEnd(text,i);if(i<0)return -1;continue;}
                    if(c=='\''||c=='"'||c=='`'||c=='/'&&expressionStart){
                        int end=c=='`'?templateEnd(text,i,depth+1):c=='/'?regexEnd(text,i):stringEnd(text,i);
                        if(end<0)return -1;i=end;expressionStart=false;continue;
                    }
                    if(Character.isJavaIdentifierStart(c)){
                        int begin=i++;while(i<text.length()&&Character.isJavaIdentifierPart(text.charAt(i)))i++;
                        expressionStart=expressionKeyword(text.substring(begin,i));continue;
                    }
                    if(c=='{')braces++;else if(c=='}')braces--;
                    i++;expressionStart=")]}.".indexOf(c)<0&&!Character.isDigit(c);
                }
                if(braces!=0)return -1;i--;
            }return -1;
        }
        private static int stringEnd(String text,int start){
            char quote=text.charAt(start);
            for(int i=start+1;i<text.length();i++){
                char c=text.charAt(i);if(c=='\\')i++;else if(c==quote)return i+1;else if(c=='\n'||c=='\r')return -1;
            }return -1;
        }
        private static int space(String text,int at){while(at<text.length()&&Character.isWhitespace(text.charAt(at)))at++;return at;}
    }
    private static String sourceId(String origin){return origin.equals("https://m.place.naver.com")?"naver-mobile":"naver-search";}
    private static boolean literal(String text,String url){
        for(int at=text.indexOf(url);at>=0;at=text.indexOf(url,at+url.length())){
            int end=at+url.length();
            boolean start=at==0||Character.isWhitespace(text.charAt(at-1))||"\"'<([{".indexOf(text.charAt(at-1))>=0;
            if(!start&&at>0&&text.charAt(at-1)=='='){
                int from=at-2;while(from>=0&&!Character.isWhitespace(text.charAt(from))&&"<>".indexOf(text.charAt(from))<0)from--;
                start=text.substring(from+1,at).matches("[A-Za-z_:][A-Za-z_0-9:.-]*=");
            }
            boolean finish=end==text.length()||Character.isWhitespace(text.charAt(end))||"\"'<>)]}".indexOf(text.charAt(end))>=0;
            if(start&&finish)return true;
        }return false;
    }
    static String decode(String html){
        String text=MapFirstImageCandidates.decodedMarkup(html);var result=new StringBuilder(text.length());
        for(int i=0;i<text.length();i++){
            char c=text.charAt(i);
            if(c=='\\'&&i+1<text.length()){
                char next=text.charAt(i+1);
                if(next=='/'||next=='\\'||next=='"'){result.append(next);i++;continue;}
                if(next=='u'&&i+5<text.length())try{result.append((char)Integer.parseInt(text.substring(i+2,i+6),16));i+=5;continue;}catch(NumberFormatException invalid){}
            }result.append(c);
        }
        return MapFirstImageCandidates.decodedMarkup(result.toString());
    }
}
