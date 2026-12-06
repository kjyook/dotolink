package com.pinpop.placeenrichment.domain.mapfirst;

import java.time.Instant;
import java.util.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;

/** Delivery-local, bounded projection. No HTML, media data or provider URL enters the model. */
public final class NaverJointEvidence implements AutoCloseable {
    public record Value(String ref, String path, String field, String json, List<String> stringValues) {
        public Value(String ref,String path,String field,String json) { this(ref,path,field,json,List.of()); }
        public Value {
            token(ref, "evidence ref", 96); bounded(path, "evidence path", 1024, false);
            require(Set.of("name", "address", "category", "menus", "prices", "parking", "businessHours", "keywords", "introduction").contains(field), "unknown evidence field");
            bounded(json, "evidence JSON", INPUT_BYTE_CAP, false);
            stringValues=List.copyOf(stringValues);require(stringValues.size()<=20000&&stringValues.stream().mapToInt(MapFirstTypes::bytes).sum()<=INPUT_BYTE_CAP,"string evidence cap");
        }
        public boolean containsQuote(String quote) {
            if(EvidenceQuoteMatcher.contains(json,quote)||stringValues.stream().anyMatch(value->EvidenceQuoteMatcher.contains(value,quote)))return true;
            // Only JSON structure spacing varies. Whitespace inside quoted source strings is preserved.
            return quote!=null&&!quote.isBlank()&&(quote.indexOf('"')>=0||quote.indexOf(':')>=0)
                &&jsonWhitespace(json).contains(jsonWhitespace(quote));
        }
        private static String jsonWhitespace(String value) {
            StringBuilder result=new StringBuilder();boolean quoted=false,escaped=false;
            for(char c:value.toCharArray()) {
                if(quoted){result.append(c);if(escaped)escaped=false;else if(c=='\\')escaped=true;else if(c=='"')quoted=false;}
                else if(c=='"'){quoted=true;result.append(c);}else if(!Character.isWhitespace(c))result.append(c);
            }
            return result.toString();
        }
        @Override public String toString() { return "JointValue[" + ref + "," + field + ",<redacted>]"; }
    }
    public record Document(String sourceId, String origin, String pageDigest, Instant observedAt, List<Value> values, Set<String> omittedFields, NaverReviewMaterial reviewMaterial) {
        public Document(String sourceId,String origin,String pageDigest,Instant observedAt,List<Value> values,Set<String> omittedFields){
            this(sourceId,origin,pageDigest,observedAt,values,omittedFields,NaverReviewMaterial.empty());
        }
        public Document(String sourceId, String origin, String pageDigest, Instant observedAt, List<Value> values) {
            this(sourceId, origin, pageDigest, observedAt, values, Set.of());
        }
        public Document {
            token(sourceId, "source id", 96); Objects.requireNonNull(observedAt);
            require(Set.of("https://search.naver.com", "https://m.place.naver.com").contains(origin), "invalid Naver origin");
            require(pageDigest != null && pageDigest.matches("[0-9a-f]{64}") && observedAt.getNano() == 0, "invalid evidence stamp");
            reviewMaterial=Objects.requireNonNull(reviewMaterial); values = List.copyOf(values); omittedFields = Set.copyOf(omittedFields); require(values.size() <= 48 && omittedFields.size() <= 9, "projection count cap");
            require(values.stream().map(Value::ref).distinct().count() == values.size(), "duplicate evidence ref");
        }
        @Override public String toString() { return "JointDocument[" + sourceId + ",<redacted>]"; }
    }
    public enum ParserReason { PROJECTED, PRIMARY_NOT_FOUND, UNSUPPORTED_SCRIPT, INVALID_JSON, UNSUPPORTED_STRUCTURE, PARSER_EXCEPTION, IDENTITY_UNCONFIRMED, ID_CONFLICT, CORE_CONFLICT, ACCESS_BLOCKED, TRANSPORT_FAILURE, HTML_NOT_AUTHORIZED, HTML_INPUT_LIMIT }
    /** Owns the decoded response only until this delivery finishes. Never serialized to a durable record. */
    public static final class RawDocument implements AutoCloseable {
        private final String sourceId,origin,pageDigest;
        private final Instant observedAt;
        private String html;
        public RawDocument(String sourceId,String origin,String pageDigest,Instant observedAt,String html){
            token(sourceId,"raw source id",96);
            require(Set.of("https://search.naver.com","https://m.place.naver.com").contains(origin),"raw origin");
            require(pageDigest!=null&&pageDigest.matches("[0-9a-f]{64}")&&observedAt!=null&&observedAt.getNano()==0,"raw stamp");
            require(html!=null&&!html.isBlank()&&bytes(html)<=6*1024*1024,"raw body cap");
            this.sourceId=sourceId;this.origin=origin;this.pageDigest=pageDigest;this.observedAt=observedAt;this.html=html;
        }
        public String sourceId(){return sourceId;} public String origin(){return origin;} public String pageDigest(){return pageDigest;}
        public Instant observedAt(){return observedAt;} public String html(){return html;}
        @Override public void close(){html=null;}
        @Override public String toString(){return "RawNaverDocument[<redacted>]";}
    }
    private List<RawDocument> rawDocuments;
    private final Map<String,ParserReason> parserReasons;
    private String selectedId;
    private List<Document> documents;
    private final List<NaverPlaceObservation> photoSources;
    private final NaverPlaceObservation.Failure failure, mobileFailure;
    public NaverJointEvidence(String selectedId, List<Document> documents, NaverPlaceObservation photos,
            NaverPlaceObservation.Failure failure, NaverPlaceObservation.Failure mobileFailure) {
        this(selectedId, documents, List.of(Objects.requireNonNull(photos)), failure, mobileFailure);
    }
    public NaverJointEvidence(String selectedId, List<Document> documents, List<NaverPlaceObservation> photoSources,
            NaverPlaceObservation.Failure failure, NaverPlaceObservation.Failure mobileFailure) {
        this(selectedId,documents,photoSources,failure,mobileFailure,List.of(),Map.of());
    }
    public NaverJointEvidence(String selectedId,List<Document> documents,List<NaverPlaceObservation> photoSources,
            NaverPlaceObservation.Failure failure,NaverPlaceObservation.Failure mobileFailure,List<RawDocument> rawDocuments,
            Map<String,ParserReason> parserReasons) {
        this.rawDocuments=List.copyOf(rawDocuments);this.parserReasons=Map.copyOf(parserReasons);
        require(rawDocuments.size()<=2&&rawDocuments.stream().map(RawDocument::sourceId).distinct().count()==rawDocuments.size(),"raw document cap");
        this.selectedId = selectedId; this.documents = List.copyOf(documents); this.photoSources = List.copyOf(photoSources);
        require(!photoSources.isEmpty() && photoSources.size() <= 2, "photo source cap");
        this.failure = Objects.requireNonNull(failure); this.mobileFailure = Objects.requireNonNull(mobileFailure);
        require(documents.size() <= 2 && documents.stream().map(Document::sourceId).distinct().count() == documents.size(), "document cap");
        require(documents.stream().flatMap(d -> d.values().stream()).map(Value::ref).distinct().count()
            == documents.stream().mapToInt(d -> d.values().size()).sum(), "duplicate cross-document ref");
        require(documents.stream().flatMap(d -> d.values().stream()).mapToInt(v -> bytes(v.json())).sum() <= INPUT_BYTE_CAP, "joint input cap");
        require((failure == NaverPlaceObservation.Failure.NONE) == (!documents.isEmpty()||!rawDocuments.isEmpty()), "evidence status mismatch");
        require(documents.isEmpty() || selectedId != null && selectedId.matches("[0-9]{1,20}"), "unbound projection");
    }
    public List<RawDocument> rawDocuments(){return rawDocuments;}
    public Map<String,ParserReason> parserReasons(){return parserReasons;}
    public String selectedId() { return selectedId; }
    public List<Document> documents() { return documents; }
    public boolean usable() { return failure == NaverPlaceObservation.Failure.NONE; }
    public NaverPlaceObservation photos() { return photoSources.getFirst(); }
    public List<NaverPlaceObservation> photoSources() { return photoSources; }
    public boolean confirmsPhotoSource(NaverPlaceObservation photo, NaverMinimalModelOutput model, String targetAddress) {
        if (!photo.usable() || selectedId == null) return false;
        String sourceId = photo.photoOrigin().equals("https://m.place.naver.com") ? "naver-mobile" : "naver-search";
        if (model.disputedPhotoSources().contains(sourceId)) return false;
        var structured = documents.stream().anyMatch(document -> document.sourceId().equals(sourceId)
            && document.pageDigest().equals(photo.pageDigest()));
        var raw = rawDocuments.stream().anyMatch(document -> document.sourceId().equals(sourceId)
            && document.pageDigest().equals(photo.pageDigest()));
        if (!structured && !raw) return false;
        var decisions = model.sources().stream().filter(decision -> decision.sourceId().equals(sourceId)).distinct().toList();
        if (decisions.size() != 1) return false;
        var decision = decisions.getFirst();
        if (decision.relation() != NaverJointModelOutput.Relation.TARGET
                || decision.observedId() != null && !selectedId.equals(decision.observedId())) return false;
        var actual = NaverJointCoreAddress.read(decision.venueAddress());
        var expected = NaverJointCoreAddress.read(targetAddress);
        return actual.isEmpty() || expected.isEmpty() || actual.equals(expected);
    }

    public void discardPhotos() { photoSources.forEach(NaverPlaceObservation::close); }
    public NaverPlaceObservation.Failure failure() { return failure; }
    public NaverPlaceObservation.Failure mobileFailure() { return mobileFailure; }
    public Set<String> materialFields() {
        var fields = new TreeSet<String>(); documents.forEach(d -> d.values().forEach(v -> fields.add(v.field()))); if(!rawDocuments.isEmpty()||documents.stream().anyMatch(d->d.reviewMaterial().present()))fields.add("htmlDocument"); return Set.copyOf(fields);
    }
    @Override public void close() { documents = List.of(); rawDocuments.forEach(RawDocument::close);rawDocuments=List.of(); selectedId = null; discardPhotos(); }
    @Override public String toString() { return "JointEvidence[" + failure + ",<redacted>]"; }
}
