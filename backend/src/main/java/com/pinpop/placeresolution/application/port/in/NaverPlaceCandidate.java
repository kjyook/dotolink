package com.pinpop.placeresolution.application.port.in;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** Minimal client projection. Rights revision/digest/allowlist stay in the server-only proof. */
public record NaverPlaceCandidate(String candidateId,String sourceEntryId,String name,String providerCategoryRaw,
        LibraryCategory libraryCategory,String categoryPolicyVersion,String roadAddress,String lotAddress,
        Match regionMatch,FloorUnitMatch floorUnitMatch,Coordinate coordinate,Alias externalAlias,
        String websiteUrl,String observedPlaceUrl,UUID savedCardId,IdentitySelection identitySelection,
        List<IdentityOption> identityOptions,MapAction mapAction,EvidenceKind evidenceKind,String observationDigest,
        String rightsProfileId,UUID dataEpoch,UUID placeId,String identityScheme,EvidenceKind mapActionEvidenceKind) implements NaverMapPlaceSearchUseCase.Item {
    public static final String CATEGORY_POLICY_VERSION = "saved-place-library-category.v2";
    public enum LibraryCategory { CAFE, FOOD, EXHIBITION, POPUP, OTHER }
    public enum Match { MATCHED, CONFLICTED, UNVERIFIABLE, NOT_CONSTRAINED }
    public enum CoordinateKind { NAVER_POI, ADDRESS_GEOCODE }
    public enum IdentitySelection { EXACT, CHOOSE_EXISTING_OR_NEW, NEW }
    public enum EvidenceKind { NAVER_LOCAL, SERP_ADDRESS_BLOCK }
    public record Alias(String provider, String externalId) {
        public Alias {
            if (!"NAVER".equals(provider) || externalId == null || !externalId.matches("[1-9][0-9]{0,31}"))
                throw new IllegalArgumentException("invalid candidate alias");
        }
    }
    public record IdentityOption(UUID placeId, UUID cardId, long revision, String name, String address) {
        public IdentityOption {
            if (placeId == null || placeId.version() != 4 || placeId.variant() != 2 || cardId == null
                    || revision < 1 || revision > 9007199254740991L)
                throw new IllegalArgumentException("invalid candidate identity option");
            text(name, 1024); text(address, 2048);
        }
    }
    public record FloorUnitMatch(Match floor,Match unit){public FloorUnitMatch{java.util.Objects.requireNonNull(floor);java.util.Objects.requireNonNull(unit);}}
    public record Coordinate(BigDecimal lat, BigDecimal lng, CoordinateKind kind) {
        public Coordinate {
            java.util.Objects.requireNonNull(kind);
            lat = java.util.Objects.requireNonNull(lat).stripTrailingZeros();
            lng = java.util.Objects.requireNonNull(lng).stripTrailingZeros();
            if (lat.scale() > 15 || lng.scale() > 15 || lat.compareTo(BigDecimal.valueOf(33)) < 0
                    || lat.compareTo(BigDecimal.valueOf(39)) > 0 || lng.compareTo(BigDecimal.valueOf(124)) < 0
                    || lng.compareTo(BigDecimal.valueOf(132)) > 0)
                throw new IllegalArgumentException("invalid canonical candidate coordinate");
        }
    }
    public enum MapActionMode { EXACT_PLACE,SEARCH,COORDINATE }
    public enum MapActionProvenance { NAVER_LOCAL,SERP_ADDRESS_BLOCK,NAME_ADDRESS,NAVER_POI,ADDRESS_GEOCODE }
    public record MapAction(String provider,MapActionMode mode,String url,MapActionProvenance provenance){
        public MapAction{java.util.Objects.requireNonNull(mode);java.util.Objects.requireNonNull(provenance);urlText(url);
            boolean valid=switch(mode){
                case EXACT_PLACE->List.of(MapActionProvenance.NAVER_LOCAL,MapActionProvenance.SERP_ADDRESS_BLOCK).contains(provenance)&&url.matches("https://(?:m\\.place\\.naver\\.com/[a-z][a-z0-9-]{0,31}/[1-9][0-9]{0,31}(?:/[a-z][a-z0-9-]{0,31})?|map\\.naver\\.com/p/entry/place/[1-9][0-9]{0,31})(?:\\?[^#\\s]*)?");
                case SEARCH->provenance==MapActionProvenance.NAME_ADDRESS&&url.matches("https://map\\.naver\\.com/p/search/[^#\\s]+");
                case COORDINATE->List.of(MapActionProvenance.NAVER_POI,MapActionProvenance.ADDRESS_GEOCODE).contains(provenance)&&url.matches("https://map\\.naver\\.com/p(?:\\?|/)[^#\\s]+");
            };
            if(!"NAVER".equals(provider)||!valid)throw new IllegalArgumentException("invalid Naver map action");}
    }
    // Wire syntax only: canonical tuple derivation belongs to the application factory/authority.
    public NaverPlaceCandidate {
        if(coordinate!=null&&coordinate.kind()!=CoordinateKind.NAVER_POI)throw new IllegalArgumentException("invalid public place coordinate");
        if(!"NAVER_LOCAL_PUBLIC_V1".equals(identityScheme)||evidenceKind!=EvidenceKind.NAVER_LOCAL||identitySelection==IdentitySelection.CHOOSE_EXISTING_OR_NEW
                ||placeId==null||placeId.version()!=5||placeId.variant()!=2)throw new IllegalArgumentException("invalid public place identity");
        java.util.Objects.requireNonNull(mapActionEvidenceKind);
        if(mapActionEvidenceKind!=evidenceKind&&observedPlaceUrl==null)throw new IllegalArgumentException("invalid map link evidence");
        text(candidateId,1024);if(sourceEntryId!=null)text(sourceEntryId,1024);text(name,1024);
        if(providerCategoryRaw!=null){text(providerCategoryRaw,1024);if(!providerCategoryRaw.equals(java.text.Normalizer.normalize(providerCategoryRaw,java.text.Normalizer.Form.NFC)))throw new IllegalArgumentException("invalid provider category projection");}
        java.util.Objects.requireNonNull(libraryCategory);if(!CATEGORY_POLICY_VERSION.equals(categoryPolicyVersion))throw new IllegalArgumentException("invalid category policy");
        if(roadAddress==null&&lotAddress==null)throw new IllegalArgumentException("missing candidate address");if(roadAddress!=null)text(roadAddress,1024);if(lotAddress!=null)text(lotAddress,1024);
        java.util.Objects.requireNonNull(regionMatch);java.util.Objects.requireNonNull(floorUnitMatch);java.util.Objects.requireNonNull(identitySelection);
        identityOptions=List.copyOf(identityOptions);if(identityOptions.size()>10||(identitySelection==IdentitySelection.CHOOSE_EXISTING_OR_NEW?identityOptions.isEmpty():!identityOptions.isEmpty())||identityOptions.stream().map(IdentityOption::cardId).distinct().count()!=identityOptions.size()||identityOptions.stream().map(IdentityOption::placeId).distinct().count()!=identityOptions.size())throw new IllegalArgumentException("invalid identity options");
        if(websiteUrl!=null){urlText(websiteUrl);if(!websiteUrl.matches("https://[^\\s\\p{Zs}\\x{2028}\\x{2029}\\x{FEFF}]+"))throw new IllegalArgumentException("invalid candidate website");}
        if(observedPlaceUrl!=null)new MapAction("NAVER",MapActionMode.EXACT_PLACE,observedPlaceUrl,mapActionEvidenceKind==EvidenceKind.NAVER_LOCAL?MapActionProvenance.NAVER_LOCAL:MapActionProvenance.SERP_ADDRESS_BLOCK);
        java.util.Objects.requireNonNull(mapAction);java.util.Objects.requireNonNull(evidenceKind);validateMapAction(mapAction,coordinate,externalAlias,observedPlaceUrl,mapActionEvidenceKind);validateSearchAction(mapAction,name,roadAddress,lotAddress);digest(observationDigest);text(rightsProfileId,128);java.util.Objects.requireNonNull(dataEpoch);
    }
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
    private static void digest(String value) {
        if (value == null || !value.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("invalid candidate digest");
    }
    private static void urlText(String value) {
        text(value,4096);
        if(value.matches("(?s).*[\\s\\p{Zs}\\x{2028}\\x{2029}\\x{FEFF}].*"))throw new IllegalArgumentException("invalid candidate URL");
    }
    private static void text(String value, int cap) {
        if (value == null || value.isBlank() || value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > cap)
            throw new IllegalArgumentException("invalid candidate text");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i)))
                    throw new IllegalArgumentException("invalid candidate text");
            } else if (Character.isLowSurrogate(c) || c < 32 || (c >= 127 && c <= 159))
                throw new IllegalArgumentException("invalid candidate text");
        }
    }
    @Override public String toString() { return "NaverPlaceCandidate[redacted]"; }
}
