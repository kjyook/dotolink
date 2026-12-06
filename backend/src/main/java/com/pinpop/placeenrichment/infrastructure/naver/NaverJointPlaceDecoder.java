package com.pinpop.placeenrichment.infrastructure.naver;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;

/** Primary ROOT_QUERY records only; no recommendation, ad or arbitrary cache scan. */
final class NaverJointPlaceDecoder {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private record Record(NaverApolloState graph, JsonNode base, JsonNode data, String id, boolean detail, int order) { }
    record Capture(String selectedId, NaverJointEvidence.Document document, NaverPlaceObservation photos,boolean incomplete) implements AutoCloseable {
        Capture(String selectedId,NaverJointEvidence.Document document,NaverPlaceObservation photos){this(selectedId,document,photos,false);}
        @Override public void close() { photos.close(); }
        @Override public String toString() { return "JointCapture[<redacted>]"; }
    }
    static Capture read(String html, TargetProfile target, boolean mobile, String expectedId, Set<String> allowed,
            Instant at, URI page) {
        if (mobile && expectedId == null) throw NaverApolloState.invalid();
        if (html == null || html.getBytes(StandardCharsets.UTF_8).length > NaverPublicHttpTransport.LIMIT
                || !allowed.containsAll(Set.of("name", "address"))) throw NaverApolloState.invalid();
        if (html.matches("(?is).*(?:id=[\"'](?:captcha|recaptcha)|src=[\"'][^\"']*captcha\\.naver\\.com|비정상적인 접근으로 인해).*"))
            throw new Blocked();
        List<NaverApolloState> graphs = mobile ? NaverMobileState.read(html) : NaverApolloState.read(html);
        if (mobile && graphs.isEmpty()) graphs = NaverApolloState.read(html); // Complete standalone data script remains a supported envelope.
        return decode(graphs,target,mobile,expectedId,allowed,at,page,false,false,null);
    }
    static Capture readMinimal(String html,TargetProfile target,boolean mobile,String expectedId,Set<String> allowed,
            Instant at,URI page,NaverMinimalState.Scan scan){
        if(mobile&&expectedId==null||html==null||html.getBytes(StandardCharsets.UTF_8).length>NaverPublicHttpTransport.LIMIT
            ||!allowed.containsAll(Set.of("name","address")))throw NaverApolloState.invalid();
        if(blocked(html))throw new Blocked();
        return decode(scan.states(),target,mobile,expectedId,allowed,at,page,true,false,null);
    }
    static Capture readReviews(String html,TargetProfile target,boolean mobile,String expectedId,Set<String> allowed,
            Instant at,URI page,NaverMinimalState.Scan scan){
        if(mobile&&expectedId==null||html==null||html.getBytes(StandardCharsets.UTF_8).length>NaverPublicHttpTransport.LIMIT
            ||!allowed.containsAll(Set.of("name","address")))throw NaverApolloState.invalid();
        if(blocked(html))throw new Blocked();
        return decode(scan.states(),target,mobile,expectedId,allowed,at,page,true,true,html);
    }
    static boolean blocked(String html){return html.matches("(?is).*(?:id=[\"'](?:captcha|recaptcha)|src=[\"'][^\"']*captcha\\.naver\\.com|비정상적인 접근으로 인해).*");}
    private static Capture decode(List<NaverApolloState> graphs,TargetProfile target,boolean mobile,String expectedId,Set<String> allowed,
            Instant at,URI page,boolean minimal,boolean reviews,String html){
        var records = new ArrayList<Record>(); int order = 0;boolean incomplete=false;
        for(var graph:graphs){
            JsonNode root;
            try{root=graph.root();}catch(IllegalArgumentException malformed){if(!minimal)throw malformed;incomplete=true;continue;}
            for(var entry:root.properties())try{
            String key = entry.getKey(); boolean detail = operation(key, "placeDetail");
            if (!detail && !operation(key, "placeList")) continue;
            JsonNode data = graph.object(entry.getValue());
            if (detail) {
                if (!data.has("base")) continue;
                JsonNode arguments = graph.operationArguments(key, "placeDetail");
                if (arguments.has("input")) arguments = graph.object(arguments.get("input"));
                String bound = arguments.has("id") ? id(arguments) : null;
                if (mobile && bound == null) throw NaverApolloState.invalid();
                JsonNode base = graph.object(data.get("base"));
                if (bound != null && !bound.equals(id(base)) || expectedId != null && !expectedId.equals(id(base))) { if(minimal)throw new IdentityConflict(false);throw NaverApolloState.invalid(); }
                records.add(new Record(graph, base, data, id(base), true, order++));
            } else if (!mobile) {
                JsonNode rows = data.get("businesses"); if (rows == null) rows = data.get("items");
                if (rows == null) continue; rows = graph.resolve(rows); if (rows.isObject() && rows.has("items")) rows = rows.get("items");
                if (!rows.isArray()) throw NaverApolloState.invalid();
                for(var row:rows)try{JsonNode base=graph.object(row);if(base.has("id"))records.add(new Record(graph,base,base,id(base),false,order++));}
                catch(IllegalArgumentException malformed){if(!minimal)throw malformed;incomplete=true;}
            }
            }catch(IllegalArgumentException malformed){if(!minimal)throw malformed;incomplete=true;}
        }
        if(minimal&&records.isEmpty())throw new UnsupportedStructure();
        var matches = records.stream().filter(record -> eligible(target, record.base, mobile)).toList();
        if (matches.isEmpty()) {if(minimal&&mobile&&!records.isEmpty())throw new IdentityConflict(true);throw new Unverified();}
        Record selected = matches.stream().min(Comparator.<Record>comparingDouble(record ->
            -NaverJointCoreAddress.nameSimilarity(target.target().name(), text(record.base, "name"))).thenComparingInt(Record::order)).orElseThrow();
        String selectedId = selected.id;
        if (expectedId != null && !expectedId.equals(selectedId)) {if(minimal)throw new IdentityConflict(false);throw NaverApolloState.invalid();}
        var same = records.stream().filter(record -> record.id.equals(selectedId)).toList();
        if (same.stream().anyMatch(record -> !consistentCore(target, record.base))) {if(minimal)throw new IdentityConflict(true);throw new Unverified();}
        // Copies of one operation cannot merge incompatible facts. Name/floor spelling is not a conflict.
        for (boolean kind : List.of(false, true)) {
            var copies = same.stream().filter(record -> record.detail == kind).toList();
            if (copies.size() > 1) {
                String first = fingerprint(copies.getFirst(), allowed);
                if (copies.stream().anyMatch(record -> !first.equals(fingerprint(record, allowed)))) throw NaverApolloState.invalid();
            }
        }
        // An addressless search copy cannot replace the core-matched primary record's usable values.
        Record primary = same.stream().filter(record -> record.detail && eligible(target, record.base, mobile)).findFirst().orElse(selected);
        String sourceId = mobile ? "naver-mobile" : "naver-search";
        String origin = mobile ? "https://m.place.naver.com" : "https://search.naver.com";
        var values = new ArrayList<NaverJointEvidence.Value>(); var omitted = new TreeSet<String>(); int[] size = {0};
        project(primary, primary.base, "base", sourceId, allowed, values, omitted, size);
        if (primary.detail) project(primary, primary.data, "detail", sourceId, allowed, values, omitted, size);
        var document = new NaverJointEvidence.Document(sourceId, origin,
            digest(page), at, values, omitted);
        NaverPlaceObservation photos;
        try { photos=NaverPublicPlaceParser.boundPhotos(primary.graph,primary.base,primary.data,selectedId,primary.detail,at,page,origin,allowed.contains("photoCandidates")); }
        catch(RuntimeException malformedPhoto){photos=NaverPlaceObservation.empty(NaverPlaceObservation.Failure.INVALID_RESPONSE,at);}
        if(reviews&&allowed.contains("htmlDocument")){
            NaverReviewMaterial material;
            try{material=NaverReviewProjector.read(primary.graph,primary.base,primary.detail?primary.data:primary.base,html,selectedId,mobile);}
            catch(RuntimeException unsupported){material=new NaverReviewMaterial(List.of(),null,List.of(),null,1);}
            document=new NaverJointEvidence.Document(document.sourceId(),document.origin(),document.pageDigest(),document.observedAt(),document.values(),document.omittedFields(),material);
        }
        return new Capture(selectedId,document,photos,incomplete);
    }
    private static final Map<String,String> FIELDS = fields();
    private static Map<String,String> fields() {
        var result = new LinkedHashMap<String,String>();
        result.put("name", "name"); for (String name : List.of("roadAddress", "address", "commonAddress")) result.put(name, "address");
        result.put("category", "category"); result.put("menus", "menus"); result.put("placeMenus", "menus");
        result.put("parkingInfo", "parking"); for (String name : List.of("newBusinessHours", "businessHours", "daysOff")) result.put(name, "businessHours");
        result.put("keywords", "keywords"); for (String name : List.of("introduction", "description", "freeText")) result.put(name, "introduction");
        return Collections.unmodifiableMap(result);
    }
    private static void project(Record record, JsonNode node, String path, String source, Set<String> allowed,
            List<NaverJointEvidence.Value> values, Set<String> omitted, int[] size) {
        for (var entry : FIELDS.entrySet()) {
            String key = entry.getKey(), field = entry.getValue();
            if (!allowed.contains(field) || !node.has(key) || node.get(key).isNull()) continue;
            // A mixed menu/price raw variant needs both grants; never launder embedded prices through menus.
            if (field.equals("menus") && !allowed.contains("prices")) { omitted.add("menus"); continue; }
            JsonNode raw = clean(record.graph.resolve(node.get(key)), 0);
            if (raw == null || raw.isNull()) continue;
            String json = JSON.writeValueAsString(raw);
            int bytes = MapFirstTypes.bytes(json) * (field.equals("menus") ? 2 : 1);
            if (size[0] + bytes > 900_000 || values.size() >= 46) { omitted.add(field); continue; }
            size[0] += bytes;
            var strings=new ArrayList<String>();strings(raw,strings);
            values.add(new NaverJointEvidence.Value(source + "-" + values.size(), "/" + path + "/" + key, field, json,strings));
            if (field.equals("menus")) values.add(new NaverJointEvidence.Value(source + "-" + values.size(), "/" + path + "/" + key, "prices", json,strings));
        }
        if (path.equals("detail") && allowed.contains("parking") && node.has("informationTab")) {
            JsonNode info = record.graph.object(node.get("informationTab"));
            if (info.has("parkingInfo")) {
                var wrapper = JSON.createObjectNode(); wrapper.set("parkingInfo", info.get("parkingInfo"));
                project(record, wrapper, "detail/informationTab", source, Set.of("parking"), values, omitted, size);
            }
        }
    }
    private static JsonNode clean(JsonNode node, int depth) {
        if (node == null || node.isNull()) return null;
        if (depth > 32) throw NaverApolloState.invalid();
        if (node.isString()) return node.asString().matches("(?is).*(?:https?://|data:|<script|<html).*" ) ? null : node;
        if (node.isObject()) {
            var result = JSON.createObjectNode();
            for (var entry : node.properties()) {
                String key = entry.getKey();
                if (key.equals("id") || key.equals("__typename") || key.toLowerCase(Locale.ROOT).matches(".*(?:url|photo|image|thumbnail|thum|video|clip).*")) continue;
                JsonNode value = clean(entry.getValue(), depth + 1); if (value != null) result.set(key, value);
            }
            return result;
        }
        if (node.isArray()) { var result = JSON.createArrayNode(); for (var child : node) { var value = clean(child, depth + 1); if (value != null) result.add(value); } return result; }
        return node;
    }
    private static void strings(JsonNode node,List<String> values) {
        if(node.isString())values.add(node.asString());else if(node.isObject()||node.isArray())for(var child:node)strings(child,values);
    }
    private static String fingerprint(Record record, Set<String> allowed) {
        var value = JSON.createObjectNode();
        for (var entry : FIELDS.entrySet()) if (allowed.contains(entry.getValue()) && !Set.of("name", "address").contains(entry.getValue())) {
            if (record.data.has(entry.getKey())) value.set(entry.getKey(), clean(record.graph.resolve(record.data.get(entry.getKey())), 0));
        }
        return JSON.writeValueAsString(value);
    }
    private static boolean eligible(TargetProfile target, JsonNode base, boolean mobile) {
        if (!mobile) return NaverJointCoreAddress.same(target.target().roadAddress(), text(base, "roadAddress"));
        return consistentCore(target, base);
    }
    // Used only after the selected ID has a search core match, or for that same ID's mobile response.
    private static boolean consistentCore(TargetProfile target, JsonNode base) {
        var expected = NaverJointCoreAddress.read(target.target().roadAddress());
        if (expected.isEmpty()) return false;
        for (String field : List.of("roadAddress", "address", "commonAddress")) {
            var observed = NaverJointCoreAddress.read(text(base, field));
            if (observed.isPresent() && !observed.equals(expected)) return false;
        }
        return true;
    }
    private static boolean operation(String key, String operation) { return key.equals(operation) || key.startsWith(operation + "(") && key.endsWith(")"); }
    private static String text(JsonNode node, String name) { var value = node.get(name); return value != null && value.isString() ? value.asString() : null; }
    private static String id(JsonNode node) {
        var value = node.get("id"); if (value == null || !(value.isString() || value.isIntegralNumber()) || !value.asText().matches("[0-9]{1,20}")) throw NaverApolloState.invalid();
        return value.asText();
    }
    static String digest(URI page) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(page.toString().getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
    }
    static final class UnsupportedStructure extends RuntimeException { }
    static final class IdentityConflict extends RuntimeException {final boolean core;IdentityConflict(boolean core){this.core=core;}}
    static final class Blocked extends RuntimeException { }
    static final class Unverified extends RuntimeException { }
}
