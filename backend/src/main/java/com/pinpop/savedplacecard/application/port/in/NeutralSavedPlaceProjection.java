package com.pinpop.savedplacecard.application.port.in;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Saved reader contracts own their DTOs. W2 maps the persisted observation, without transient search authority. */
public record NeutralSavedPlaceProjection(UUID placeId,UUID cardId,IdentityStatus identityStatus,UUID rewardGroupId,
        RewardEligibility visitAvailability,Observation observation,long revision,IdentityScheme identityScheme) {
    public enum IdentityScheme { OWNER_PRIVATE_V1,NAVER_LOCAL_PUBLIC_V1 }
    public NeutralSavedPlaceProjection(UUID placeId,UUID cardId,IdentityStatus status,UUID reward,RewardEligibility eligibility,Observation observation,long revision){this(placeId,cardId,status,reward,eligibility,observation,revision,IdentityScheme.OWNER_PRIVATE_V1);}
    public enum IdentityStatus { CONFIRMED, PROVISIONAL }
    public enum RewardEligibility { ELIGIBLE, IDENTITY_NOT_CONFIRMED, LOCATION_UNVERIFIED }
    public enum LibraryCategory { CAFE, FOOD, EXHIBITION, POPUP, OTHER }
    public enum CoordinateKind { NAVER_POI, ADDRESS_GEOCODE }
    public enum MapActionMode { EXACT_PLACE, SEARCH, COORDINATE }
    public enum MapActionProvenance { NAVER_LOCAL, SERP_ADDRESS_BLOCK, NAME_ADDRESS, NAVER_POI, ADDRESS_GEOCODE }
    public enum EvidenceKind { NAVER_LOCAL, SERP_ADDRESS_BLOCK, NAVER_BOOKMARK }
    public record Coordinate(BigDecimal lat,BigDecimal lng,CoordinateKind kind) {
        public Coordinate {
            Objects.requireNonNull(kind);lat=Objects.requireNonNull(lat).stripTrailingZeros();lng=Objects.requireNonNull(lng).stripTrailingZeros();
            if(lat.scale()>15||lng.scale()>15||lat.compareTo(BigDecimal.valueOf(33))<0||lat.compareTo(BigDecimal.valueOf(39))>0||lng.compareTo(BigDecimal.valueOf(124))<0||lng.compareTo(BigDecimal.valueOf(132))>0)throw invalid();
        }
    }
    public record Alias(String provider,String externalId) {
        public Alias { if(!"NAVER".equals(provider)||externalId==null||!externalId.matches("[1-9][0-9]{0,31}"))throw invalid(); }
    }
    public record MapAction(String provider,MapActionMode mode,String url,MapActionProvenance provenance) {
        public MapAction {
            Objects.requireNonNull(mode);Objects.requireNonNull(provenance);urlText(url);
            boolean valid=switch(mode) {
                case EXACT_PLACE -> List.of(MapActionProvenance.NAVER_LOCAL,MapActionProvenance.SERP_ADDRESS_BLOCK).contains(provenance)&&exactPlaceUrl(url);
                case SEARCH -> provenance==MapActionProvenance.NAME_ADDRESS&&url.matches("https://map\\.naver\\.com/p/search/[^#\\s]+");
                case COORDINATE -> List.of(MapActionProvenance.NAVER_POI,MapActionProvenance.ADDRESS_GEOCODE).contains(provenance)&&url.matches("https://map\\.naver\\.com/p(?:\\?|/)[^#\\s]+");
            };
            if(!"NAVER".equals(provider)||!valid)throw invalid();
        }
    }
    public record Observation(String name,String providerCategoryRaw,LibraryCategory libraryCategory,String categoryPolicyVersion,
            String roadAddress,String lotAddress,Coordinate coordinate,Alias externalAlias,String websiteUrl,String observedPlaceUrl,
            MapAction mapAction,EvidenceKind evidenceKind,String observationDigest,String rightsProfileId,UUID dataEpoch,EvidenceKind mapActionEvidenceKind) {
        public Observation(String name,String category,LibraryCategory library,String policy,String road,String lot,Coordinate coordinate,Alias alias,String website,String url,MapAction action,EvidenceKind evidence,String digest,String rights,UUID epoch){this(name,category,library,policy,road,lot,coordinate,alias,website,url,action,evidence,digest,rights,epoch,evidence);}
        public Observation {
            text(name,1024);if(providerCategoryRaw!=null){text(providerCategoryRaw,1024);if(!providerCategoryRaw.equals(java.text.Normalizer.normalize(providerCategoryRaw,java.text.Normalizer.Form.NFC)))throw invalid();}
            Objects.requireNonNull(libraryCategory);if(!"saved-place-library-category.v2".equals(categoryPolicyVersion))throw invalid();
            if(roadAddress==null&&lotAddress==null)throw invalid();if(roadAddress!=null)text(roadAddress,1024);if(lotAddress!=null)text(lotAddress,1024);
            if(websiteUrl!=null){urlText(websiteUrl);if(!websiteUrl.matches("https://[^\\s\\p{Zs}\\x{2028}\\x{2029}\\x{FEFF}]+"))throw invalid();}
            if(observedPlaceUrl!=null){urlText(observedPlaceUrl);if(!exactPlaceUrl(observedPlaceUrl))throw invalid();}
            Objects.requireNonNull(mapAction);Objects.requireNonNull(evidenceKind);Objects.requireNonNull(mapActionEvidenceKind);if(mapActionEvidenceKind!=evidenceKind&&(evidenceKind!=EvidenceKind.NAVER_LOCAL||observedPlaceUrl==null))throw invalid();validateMapAction(mapAction,coordinate,externalAlias,observedPlaceUrl,mapActionEvidenceKind);validateSearchAction(mapAction,name,roadAddress,lotAddress);if(observationDigest==null||!observationDigest.matches("[0-9a-f]{64}"))throw invalid();
            text(rightsProfileId,128);Objects.requireNonNull(dataEpoch);
        }
        @Override public String toString(){return "NeutralSavedObservation[redacted]";}
    }
    public record Category(String name,String groupCode,String groupName){public Category{if(groupCode!=null||groupName!=null)throw invalid();}}
    public NeutralSavedPlaceProjection{Objects.requireNonNull(identityScheme);if(identityScheme==IdentityScheme.OWNER_PRIVATE_V1)uuidV4(placeId);else new com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.PublicPlaceId(placeId);Objects.requireNonNull(cardId);Objects.requireNonNull(identityStatus);Objects.requireNonNull(visitAvailability);Objects.requireNonNull(observation);if(revision<1||revision>9007199254740991L||identityStatus==IdentityStatus.PROVISIONAL&&visitAvailability!=RewardEligibility.IDENTITY_NOT_CONFIRMED||visitAvailability==RewardEligibility.ELIGIBLE&&(rewardGroupId==null||observation.coordinate()==null||observation.coordinate().kind()!=CoordinateKind.NAVER_POI)||visitAvailability==RewardEligibility.LOCATION_UNVERIFIED&&(rewardGroupId==null||observation.coordinate()!=null&&observation.coordinate().kind()!=CoordinateKind.ADDRESS_GEOCODE))throw invalid();}
    public String origin(){return "NAVER";}
    public Category category(){return new Category(observation.providerCategoryRaw(),null,null);}
    public String longitude(){return observation.coordinate()==null?null:scale15(observation.coordinate().lng());}
    public String latitude(){return observation.coordinate()==null?null:scale15(observation.coordinate().lat());}
    public String displayCategoryLabel(){
        var raw=observation.providerCategoryRaw();if(raw!=null){var parts=raw.split(">",-1);for(int i=parts.length-1;i>=0;i--)if(!categoryLabelPart(parts[i]).isEmpty())return categoryLabelPart(parts[i]);}
        return switch(observation.libraryCategory()){case CAFE->"카페";case FOOD->"맛집";case EXHIBITION->"전시";case POPUP->"팝업";case OTHER->"기타";};
    }
    private static String categoryLabelPart(String value) {
        return value.replaceAll("^[\\s\\p{Zs}\\x{2028}\\x{2029}\\x{FEFF}]+|[\\s\\p{Zs}\\x{2028}\\x{2029}\\x{FEFF}]+$", "");
    }
    public boolean enrichmentEligible(){return false;}
    private static void validateMapAction(MapAction action,Coordinate coordinate,Alias alias,String observedUrl,EvidenceKind evidence) {
        String observedId=observedUrl==null?null:listingId(observedUrl);
        if(evidence==EvidenceKind.SERP_ADDRESS_BLOCK&&coordinate!=null&&coordinate.kind()==CoordinateKind.NAVER_POI&&observedId==null)throw new IllegalArgumentException("inconsistent Naver map observation");
        if(alias!=null&&(observedId==null||!alias.externalId().equals(observedId)))throw new IllegalArgumentException("inconsistent Naver map observation");
        if(action.mode()==MapActionMode.EXACT_PLACE&&(observedId==null||!listingId(action.url()).equals(observedId)||!action.provenance().name().equals(evidence.name())))throw new IllegalArgumentException("inconsistent Naver map observation");
        if(action.mode()!=MapActionMode.COORDINATE)return;
        if(coordinate==null||!action.provenance().name().equals(coordinate.kind().name()))throw new IllegalArgumentException("inconsistent Naver map coordinate");
        try {
            var uri=java.net.URI.create(action.url());
            if(!"/p".equals(uri.getPath())||uri.getRawQuery()==null)throw new IllegalArgumentException();
            String center=null;
            for(String entry:uri.getRawQuery().split("&",-1)) {
                String[] parts=entry.split("=",2);
                if("c".equals(java.net.URLDecoder.decode(parts[0],java.nio.charset.StandardCharsets.UTF_8))) {
                    if(center!=null||parts.length!=2)throw new IllegalArgumentException();
                    center=java.net.URLDecoder.decode(parts[1],java.nio.charset.StandardCharsets.UTF_8);
                }
            }
            if(center==null)throw new IllegalArgumentException();
            var pair=center.split(",",-1);
            if(pair.length!=2||!pair[0].matches("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?")||!pair[1].matches("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?")||new BigDecimal(pair[0]).compareTo(coordinate.lng())!=0||new BigDecimal(pair[1]).compareTo(coordinate.lat())!=0)throw new IllegalArgumentException();
        } catch(IllegalArgumentException error) {throw new IllegalArgumentException("inconsistent Naver map coordinate");}
    }
    private static void validateSearchAction(MapAction action,String name,String roadAddress,String lotAddress) {
        if(action.mode()!=MapActionMode.SEARCH)return;
        try {
            var path=java.net.URI.create(action.url()).getRawPath();
            String prefix="/p/search/";
            if(!path.startsWith(prefix))throw new IllegalArgumentException();
            String segment=path.substring(prefix.length());
            if(segment.isEmpty()||segment.contains("/"))throw new IllegalArgumentException();
            String query=searchPath(segment);
            text(query,4096);
            String normalized=searchText(query);
            if((roadAddress==null||!normalized.equals(searchText(name+" "+roadAddress)))&&(lotAddress==null||!normalized.equals(searchText(name+" "+lotAddress))))throw new IllegalArgumentException();
        } catch(IllegalArgumentException error) {throw new IllegalArgumentException("inconsistent Naver map search");}
    }
    private static String searchPath(String segment) {
        // Decode a path once, preserving literal '+' and rejecting malformed UTF-8.
        var bytes=new java.io.ByteArrayOutputStream();
        for(int i=0;i<segment.length();) {
            if(segment.charAt(i)=='%') {
                if(i+2>=segment.length())throw new IllegalArgumentException();
                int high=Character.digit(segment.charAt(i+1),16),low=Character.digit(segment.charAt(i+2),16);
                if(high<0||low<0)throw new IllegalArgumentException();bytes.write(high*16+low);i+=3;
            } else {
                int end=i+Character.charCount(segment.codePointAt(i));
                bytes.writeBytes(segment.substring(i,end).getBytes(java.nio.charset.StandardCharsets.UTF_8));i=end;
            }
        }
        try {
            return java.nio.charset.StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes.toByteArray())).toString();
        } catch(java.nio.charset.CharacterCodingException error) {throw new IllegalArgumentException();}
    }
    private static String searchText(String value) {
        return java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFC).replaceAll("[\\s\\p{Zs}\\x{2028}\\x{2029}\\x{FEFF}]+"," ").strip();
    }
    private static String listingId(String url) {
        try {var path=java.net.URI.create(url).getPath();return path.startsWith("/p/entry/place/")?path.split("/")[4]:path.split("/")[2];}
        catch(IllegalArgumentException error){throw new IllegalArgumentException("invalid Naver listing URL");}
    }
    private static String scale15(BigDecimal value){return value.setScale(15,java.math.RoundingMode.UNNECESSARY).toPlainString();}
    private static boolean exactPlaceUrl(String url){return url.matches("https://(?:m\\.place\\.naver\\.com/[a-z][a-z0-9-]{0,31}/[1-9][0-9]{0,31}(?:/[a-z][a-z0-9-]{0,31})?|map\\.naver\\.com/p/entry/place/[1-9][0-9]{0,31})(?:\\?[^#\\s]*)?");}
    private static void uuidV4(UUID id){if(id==null||id.version()!=4||id.variant()!=2)throw invalid();}
    private static void urlText(String value) {
        text(value,4096);
        if(value.matches("(?s).*[\\s\\p{Zs}\\x{2028}\\x{2029}\\x{FEFF}].*"))throw invalid();
    }
    private static void text(String value,int cap){
        if(value==null||value.isBlank()||value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>cap)throw invalid();
        for(int i=0;i<value.length();i++){char c=value.charAt(i);if(Character.isHighSurrogate(c)){if(++i>=value.length()||!Character.isLowSurrogate(value.charAt(i)))throw invalid();}else if(Character.isLowSurrogate(c)||c<32||(c>=127&&c<=159))throw invalid();}
    }
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("invalid neutral saved projection");}
    @Override public String toString(){return "NeutralSavedPlaceProjection[redacted]";}
}
