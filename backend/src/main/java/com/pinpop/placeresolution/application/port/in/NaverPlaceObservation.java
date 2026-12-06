package com.pinpop.placeresolution.application.port.in;

import java.time.Instant;
import java.util.Objects;

/** Immutable normalized provider projection; no source caption, client choice or place UUID. */
public record NaverPlaceObservation(Content content,String observationDigest,Instant observedAt) {
    public record Content(String name,String providerCategoryRaw,NaverPlaceCandidate.LibraryCategory libraryCategory,
            String categoryPolicyVersion,String roadAddress,String lotAddress,NaverPlaceCandidate.Coordinate coordinate,
            NaverPlaceCandidate.Alias externalAlias,String websiteUrl,String observedPlaceUrl,NaverPlaceCandidate.EvidenceKind evidenceKind,NaverPlaceCandidate.EvidenceKind mapActionEvidenceKind) {
        public Content(String name,String category,NaverPlaceCandidate.LibraryCategory library,String policy,String road,String lot,NaverPlaceCandidate.Coordinate coordinate,NaverPlaceCandidate.Alias alias,String website,String url,NaverPlaceCandidate.EvidenceKind evidence){this(name,category,library,policy,road,lot,coordinate,alias,website,url,evidence,evidence);}
        /** SERP supplementary links never become shared Local facts. */
        public Content localCore(){
            if(evidenceKind!=NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL)throw invalid();
            return mapActionEvidenceKind==NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL?this:new Content(name,providerCategoryRaw,libraryCategory,categoryPolicyVersion,roadAddress,lotAddress,coordinate,null,websiteUrl,null,evidenceKind,evidenceKind);
        }
        public String digest(){
            // Closed, length-framed normalized fields; no serializer reflection or provider raw body.
            var values=java.util.Arrays.asList("naver-place-observation.v2",name,providerCategoryRaw,libraryCategory.name(),categoryPolicyVersion,roadAddress,lotAddress,
                coordinate==null?null:coordinate.lat().toPlainString(),coordinate==null?null:coordinate.lng().toPlainString(),coordinate==null?null:coordinate.kind().name(),
                externalAlias==null?null:externalAlias.provider(),externalAlias==null?null:externalAlias.externalId(),websiteUrl,observedPlaceUrl,evidenceKind.name(),mapActionEvidenceKind.name());
            try{
                var bytes=new java.io.ByteArrayOutputStream();var output=new java.io.DataOutputStream(bytes);
                for(var value:values){if(value==null)output.writeInt(-1);else{var utf8=value.getBytes(java.nio.charset.StandardCharsets.UTF_8);output.writeInt(utf8.length);output.write(utf8);}}
                return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()));
            }catch(java.io.IOException|java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
        }
        public Content {
            text(name,1024);Objects.requireNonNull(libraryCategory);Objects.requireNonNull(evidenceKind);Objects.requireNonNull(mapActionEvidenceKind);
            if(mapActionEvidenceKind!=evidenceKind&&(evidenceKind!=NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL||mapActionEvidenceKind!=NaverPlaceCandidate.EvidenceKind.SERP_ADDRESS_BLOCK||observedPlaceUrl==null))throw invalid();
            if(!NaverPlaceCandidate.CATEGORY_POLICY_VERSION.equals(categoryPolicyVersion)||roadAddress==null&&lotAddress==null)throw invalid();
            if(roadAddress!=null)text(roadAddress,1024);if(lotAddress!=null)text(lotAddress,1024);if(providerCategoryRaw!=null)text(providerCategoryRaw,1024);
            if(websiteUrl!=null){text(websiteUrl,4096);if(!websiteUrl.matches("https://[^\\s\\p{Z}]+"))throw invalid();}
            if(observedPlaceUrl!=null)new NaverPlaceCandidate.MapAction("NAVER",NaverPlaceCandidate.MapActionMode.EXACT_PLACE,observedPlaceUrl,
                    mapActionEvidenceKind==NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL?NaverPlaceCandidate.MapActionProvenance.NAVER_LOCAL:NaverPlaceCandidate.MapActionProvenance.SERP_ADDRESS_BLOCK);
        }
        @Override public String toString(){return "NaverObservationContent[redacted]";}
    }
    public NaverPlaceObservation {
        Objects.requireNonNull(content);Objects.requireNonNull(observedAt);
        if(observationDigest==null||!observationDigest.matches("[0-9a-f]{64}"))throw invalid();
    }
    public static java.util.List<String> fields(Content p) {
        var fields=new java.util.ArrayList<>(java.util.List.of("name","libraryCategory","categoryPolicyVersion","observationDigest","identityKey","rewardKey","selectionBinding"));
        if(p.roadAddress()!=null)fields.add("roadAddress");if(p.lotAddress()!=null)fields.add("lotAddress");if(p.providerCategoryRaw()!=null)fields.add("providerCategoryRaw");
        if(p.coordinate()!=null)fields.add("coordinate");if(p.externalAlias()!=null)fields.add("externalAlias");if(p.websiteUrl()!=null)fields.add("websiteUrl");if(p.observedPlaceUrl()!=null)fields.add("observedPlaceUrl");
        return fields.stream().sorted().toList();
    }
    /** Compare each immutable projection before any cross-candidate/source union can hide a missing field. */
    public static void requireCoverage(Content content,java.util.List<NeutralPlaceAccessUseCase.Binding> bindings) {
        var source=content.evidenceKind()==NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL?NeutralPlaceAccessUseCase.Source.NAVER_LOCAL:NeutralPlaceAccessUseCase.Source.NAVER_SERP_DISCOVERY;
        var required=new java.util.ArrayList<>(fields(content));
        boolean geocode=content.coordinate()!=null&&content.coordinate().kind()==NaverPlaceCandidate.CoordinateKind.ADDRESS_GEOCODE;
        if(geocode)required.remove("coordinate");
        boolean supplementary=content.mapActionEvidenceKind()!=content.evidenceKind();
        if(supplementary){required.remove("observedPlaceUrl");required.remove("externalAlias");}
        if(bindings.stream().map(NeutralPlaceAccessUseCase.Binding::source).distinct().count()!=bindings.size()
                ||bindings.stream().noneMatch(b->b.source()==source&&b.effectiveFieldAllowlist().containsAll(required))
                ||supplementary&&bindings.stream().noneMatch(b->b.source()==NeutralPlaceAccessUseCase.Source.NAVER_SERP_DISCOVERY&&b.effectiveFieldAllowlist().containsAll(java.util.List.of("name","roadAddress","lotAddress","observedPlaceUrl","externalAlias")))
                ||geocode&&bindings.stream().noneMatch(b->b.source()==NeutralPlaceAccessUseCase.Source.NAVER_GEOCODE&&b.effectiveFieldAllowlist().contains("coordinate")))
            throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
    }
    private static void text(String value,int cap) {
        if(value==null||value.isBlank()||value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>cap)throw invalid();
        for(int i=0;i<value.length();i++) {
            char c=value.charAt(i);
            if(Character.isHighSurrogate(c)){if(++i>=value.length()||!Character.isLowSurrogate(value.charAt(i)))throw invalid();}
            else if(Character.isLowSurrogate(c)||Character.isISOControl(c))throw invalid();
        }
    }
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("invalid Naver observation");}
    @Override public String toString(){return "NaverPlaceObservation[redacted]";}
}
