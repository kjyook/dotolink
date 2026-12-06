package com.pinpop.placeenrichment.infrastructure.naver;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation.*;
import static com.pinpop.placeenrichment.infrastructure.naver.NaverPracticalFields.*;

/** Selects only primary ROOT_QUERY list/detail records, then reads the one verified identity. */
public final class NaverPublicPlaceParser {
    private record Record(NaverApolloState graph, JsonNode base, JsonNode data, String id, boolean detail) { }
    private record Located(NaverApolloState graph, JsonNode node) { }

    public NaverPlaceObservation parse(String html, TargetProfile target, Instant observedAt, URI page) {
        return parse(html, target, observedAt, page, Set.of("name", "address", "category", "menus", "prices", "parking", "businessHours", "keywords", "photoCandidates"));
    }
    public NaverPlaceObservation parse(String html, TargetProfile target, Instant observedAt, URI page, NaverParserVersion version) {
        return parse(html, target, observedAt, page, Set.of("name", "address", "category", "menus", "prices", "parking", "businessHours", "keywords", "photoCandidates"), version);
    }
    public NaverPlaceObservation parse(String html, TargetProfile target, Instant observedAt, URI page, Set<String> allowedFields) {
        return parse(html, target, observedAt, page, allowedFields, NaverParserVersion.V1);
    }
    public NaverPlaceObservation parse(String html, TargetProfile target, Instant observedAt, URI page, Set<String> allowedFields, NaverParserVersion version) {
        Objects.requireNonNull(version);
        if (version == NaverParserVersion.V3) throw new IllegalArgumentException("joint parser requires joint evidence port");
        try {
            if (!allowedFields.containsAll(Set.of("name", "address"))) return NaverPlaceObservation.empty(Failure.INVALID_RESPONSE, observedAt);
            if (html != null && html.matches("(?is).*(?:id=[\"'](?:captcha|recaptcha)|src=[\"'][^\"']*captcha\\.naver\\.com|비정상적인 접근으로 인해).*"))
                return NaverPlaceObservation.empty(Failure.ACCESS_BLOCKED, observedAt);
            List<Record> records = new ArrayList<>();
            for (var graph : NaverApolloState.read(html)) {
                JsonNode root = graph.root();
                for (var entry : root.properties()) {
                    if (operation(entry.getKey(), "placeList")) {
                        JsonNode list = graph.object(entry.getValue());
                        JsonNode businesses = list.get("businesses");
                        if (absent(businesses)) businesses = list.get("items");
                        if (absent(businesses)) continue;
                        for (var candidate : items(graph, businesses)) {
                            JsonNode base = graph.object(candidate);
                            String type = text(base.get("__typename"), 96);
                            if (type != null && !type.equals("PlaceListBusinessesItem")) continue;
                            if (identitylessSummary(base, target)) continue;
                            records.add(new Record(graph, base, base, id(base), false));
                        }
                    } else if (operation(entry.getKey(), "placeDetail")) {
                        JsonNode arguments = graph.operationArguments(entry.getKey(), "placeDetail");
                        String requestedId = arguments.has("id") ? id(arguments) : null;
                        JsonNode detail = graph.object(entry.getValue());
                        if (absent(detail.get("base"))) {
                            if (requestedId != null) throw NaverApolloState.invalid();
                            continue;
                        }
                        JsonNode base = graph.object(detail.get("base"));
                        String type = text(base.get("__typename"), 96);
                        if (type != null && !type.equals("PlaceDetailBase")) {
                            if (requestedId != null) throw NaverApolloState.invalid();
                            continue;
                        }
                        // A bound operation is identified even when its base is damaged.
                        if (requestedId == null && identitylessSummary(base, target)) continue;
                        String baseId = id(base);
                        if (requestedId != null && !requestedId.equals(baseId)) throw NaverApolloState.invalid();
                        records.add(new Record(graph, base, detail, baseId, true));
                    }
                }
            }
            List<Record> matched = records.stream().filter(record -> matches(target, record.base, version)).toList();
            Set<String> ids = new HashSet<>(); matched.forEach(record -> ids.add(record.id));
            if (ids.isEmpty()) return NaverPlaceObservation.empty(records.isEmpty() ? Failure.NOT_FOUND : Failure.IDENTITY_UNVERIFIED, observedAt);
            if (ids.size() != 1) return NaverPlaceObservation.empty(Failure.IDENTITY_UNVERIFIED, observedAt);
            String selected = ids.iterator().next();
            if (records.stream().anyMatch(record -> record.id.equals(selected) && !matches(target, record.base, version)))
                return NaverPlaceObservation.empty(Failure.IDENTITY_UNVERIFIED, observedAt);
            Record list = unique(matched, false), detail = unique(matched, true);
            Layout layout = list != null && detail != null ? Layout.LIST_AND_DETAIL : detail != null ? Layout.DETAIL_ONLY : Layout.LIST_ONLY;
            var fields = new EnumMap<Field, Evidence>(Field.class); var unverified = EnumSet.noneOf(Field.class);
            Located menu = allowedFields.contains("menus") ? locate(detail, list, "placeMenus", "menus") : null;
            Menus menus = menu == null ? new Menus(unknown(false), unknown(false)) : menus(menu.graph, menu.node);
            put(fields, unverified, Field.MENU, menus.menus()); put(fields, unverified, Field.PRICE, allowedFields.contains("prices") ? menus.prices() : unknown(false));
            Located parking = allowedFields.contains("parking") ? locate(detail, list, "parkingInfo") : null;
            if (parking == null && allowedFields.contains("parking")) {
                Located information = locate(detail, list, "informationTab");
                if (information != null) {
                    try { parking = new Located(information.graph, information.graph.object(information.node).get("parkingInfo")); }
                    catch (IllegalArgumentException invalid) { put(fields, unverified, Field.PARKING, unknown(true)); }
                }
            }
            if (!fields.containsKey(Field.PARKING)) {
                Value value;
                try { value = parking == null ? unknown(false) : parking(parking.graph.resolve(parking.node)); }
                catch (IllegalArgumentException invalid) { value = unknown(true); }
                put(fields, unverified, Field.PARKING, value);
            }
            Located hours = allowedFields.contains("businessHours") ? locate(detail, list, "newBusinessHours") : null;
            put(fields, unverified, Field.BUSINESS_HOURS, hours == null ? unknown(false) : hours(hours.graph, hours.node));
            List<String> keywords = allowedFields.contains("keywords") ? keywords(locate(detail, list, "keywords")) : List.of();
            List<Photo> photos = List.of();
            List<ObservedVariantGroup> observedVariantGroups = List.of();
            if (allowedFields.contains("photoCandidates")) {
                Photos observedPhotos = photos(photoSources(detail, list));
                photos = observedPhotos.accepted();
                observedVariantGroups = observedPhotos.groups().observedVariantGroups();
                // A primary alias cannot revive an explicitly rejected media group.
                if (photos.isEmpty()) photos = primaryPhoto(detail != null ? detail : list).stream()
                    .filter(photo -> photo.variants().stream().noneMatch(variant -> observedPhotos.groups().rejected(variant.url()))).toList();
            }
            String category = allowedFields.contains("category") ? safeCategory(detail != null ? detail.base : list.base) : null;
            return new NaverPlaceObservation(layout, unverified.isEmpty() ? ParseStatus.VALID : ParseStatus.PARTIAL,
                Failure.NONE, unverified.stream().sorted(Comparator.comparing(Enum::name)).toList(), fields,
                applicability(category), keywords, photos, observedVariantGroups, observedAt, digest(page));
        } catch (RuntimeException invalid) {
            return NaverPlaceObservation.empty(Failure.INVALID_RESPONSE, observedAt);
        }
    }
    private static boolean operation(String field, String name) {
        return field.equals(name) || field.startsWith(name + "(") && field.endsWith(")");
    }
    private static String id(JsonNode node) {
        JsonNode value = node.get("id");
        if (value == null || !(value.isString() || value.isIntegralNumber())) throw NaverApolloState.invalid();
        String id = value.isString() ? value.asString() : value.asText();
        if (!id.matches("[0-9]{1,20}")) throw NaverApolloState.invalid(); return id;
    }
    private static boolean identitylessSummary(JsonNode base, TargetProfile target) {
        if (!List.of("id", "roadAddress", "address").stream().allMatch(key -> absent(base.get(key)))) return false;
        String name = text(base.get("name"), 512);
        return name == null || NaverDirectIdentity.knownOtherName(target, name);
    }
    private static boolean matches(TargetProfile target, JsonNode base, NaverParserVersion version) {
        if (version == NaverParserVersion.V1) return matches(target, base);
        try {
            return NaverDirectIdentityV2.matches(target, text(base.get("name"), 512), text(base.get("roadAddress"), 1024),
                text(base.get("address"), 1024), text(base.get("commonAddress"), 1024));
        } catch (IllegalArgumentException invalid) { return false; }
    }
    private static boolean matches(TargetProfile target, JsonNode base) {
        try {
            String region = text(base.get("commonAddress"), 1024);
            String road = text(base.get("roadAddress"), 1024), lot = text(base.get("address"), 1024);
            String scopedRoad = NaverDirectIdentity.withObservedRegion(road, region);
            String scopedLot = NaverDirectIdentity.withObservedRegion(lot, region);
            // Explicitly conflicting regions on this same record are not repaired
            // by taking an alternative address or a region from the query.
            if (road != null && scopedRoad == null || lot != null && scopedLot == null) return false;
            return NaverDirectIdentity.matches(target, text(base.get("name"), 512), scopedRoad, scopedLot);
        } catch (IllegalArgumentException invalid) { return false; }
    }
    private static Record unique(List<Record> matched, boolean detail) {
        List<Record> rows = matched.stream().filter(record -> record.detail == detail).toList();
        if (rows.isEmpty()) return null;
        Record first = rows.getFirst();
        // Two nonidentical copies do not establish which snapshot/conditions are authoritative.
        if (rows.stream().anyMatch(row -> !row.data.equals(first.data) || row.graph != first.graph)) throw NaverApolloState.invalid();
        return first;
    }
    private static Located locate(Record detail, Record list, String... keys) {
        for (Record record : Arrays.asList(detail, list)) if (record != null)
            for (String key : keys) if (!absent(record.data.get(key))) return new Located(record.graph, record.data.get(key));
        return null;
    }
    private static List<Located> photoSources(Record detail, Record list) {
        List<Located> result = new ArrayList<>();
        for (Record record : Arrays.asList(detail, list)) if (record != null)
            for (String key : List.of("topPhotos", "photos", "images"))
                if (!absent(record.data.get(key))) result.add(new Located(record.graph, record.data.get(key)));
        return result;
    }
    private static void put(Map<Field, Evidence> fields, Set<Field> unverified, Field field, Value value) {
        fields.put(field, value.evidence()); if (value.unverified()) unverified.add(field);
    }
    private static String safeCategory(JsonNode base) {
        try { return text(base.get("category"), 512); } catch (IllegalArgumentException invalid) { return null; }
    }
    public static MenuApplicability applicability(String category) {
        String value = NaverDirectIdentity.normalize(category);
        if (value.matches(".*(?:음식점|식당|한식|중식|일식|양식|분식|카페|커피|베이커리|제과|빵집|피자|치킨|restaurant|cafe|food).*")) return MenuApplicability.FOOD;
        if (value.matches(".*(?:전시|박물관|미술관|공원|서점|도서관|문화유산|exhibition|museum).*")) return MenuApplicability.NON_FOOD;
        return MenuApplicability.UNKNOWN;
    }
    private static List<String> keywords(Located located) {
        if (located == null) return List.of();
        try {
            JsonNode node = located.graph.resolve(located.node); if (!node.isArray()) return List.of();
            List<String> result = new ArrayList<>();
            for (var item : node) { String value = text(item, 64); if (value != null && result.size() < 16) result.add(value); }
            return result.stream().distinct().toList();
        } catch (RuntimeException invalid) { return List.of(); }
    }
    private static List<Photo> primaryPhoto(Record record) {
        try {
            JsonNode photo = record.base.get("imageUrl"); if (absent(photo) || !photo.isString()) return List.of();
            return List.of(new Photo(List.of(new Variant(URI.create(photo.asString()), false, null, null)), null, 0));
        } catch (RuntimeException invalid) { return List.of(); }
    }
    private record Photos(List<Photo> accepted, PhotoGroups groups) { }
    /** V3 supplies a core/ID-bound primary record; photo decoding and negative alias policy stay shared. */
    static NaverPlaceObservation boundPhotos(NaverApolloState graph, JsonNode base, JsonNode data, String id,
            boolean isDetail, Instant at, URI page, String photoOrigin, boolean allowed) {
        Record record = new Record(graph, base, data, id, isDetail);
        Record detail = isDetail ? record : null, list = isDetail ? null : record;
        Photos decoded = photos(allowed ? photoSources(detail, list) : List.of(), true);
        List<Photo> accepted = decoded.accepted();
        if (allowed && accepted.stream().noneMatch(NaverDirectImageCandidates::metadataEligible)) {
            var combined = new ArrayList<>(accepted);
            for (var photo : primaryPhoto(record)) if (photo.variants().stream().noneMatch(variant -> decoded.groups().rejected(variant.url())))
                combined.add(new Photo(photo.variants(), photo.description(), accepted.stream().mapToInt(Photo::order).max().orElse(-1) + 1));
            accepted = List.copyOf(combined);
        }
        var fields = new EnumMap<Field,Evidence>(Field.class); NaverPlaceObservation.FIELDS.forEach(field -> fields.put(field, Evidence.unknown()));
        return new NaverPlaceObservation(isDetail ? Layout.DETAIL_ONLY : Layout.LIST_ONLY, ParseStatus.VALID,
            Failure.NONE, List.of(), fields, MenuApplicability.UNKNOWN, List.of(), accepted,
            decoded.groups().observedVariantGroups(), at, digest(page), photoOrigin);
    }
    /** Delivery-local negative ownership survives missing descriptions and transitive aliases. */
    private static final class PhotoGroups {
        private final Map<URI, URI> parent = new HashMap<>();
        private final Map<URI, Variant> observed = new LinkedHashMap<>();
        private final Set<URI> negative = new HashSet<>();
        private final Map<URI, Set<ImageExclusionReason>> reasons = new LinkedHashMap<>();
        private URI root(URI value) {
            parent.putIfAbsent(value, value); URI root = value;
            while (!parent.get(root).equals(root)) root = parent.get(root);
            while (!parent.get(value).equals(value)) { URI next = parent.get(value); parent.put(value, root); value = next; }
            return root;
        }
        void observe(List<Variant> variants, boolean excluded, boolean moving, boolean clip) {
            if (variants.isEmpty()) return;
            URI first = variants.getFirst().url();
            if (moving) reasons.computeIfAbsent(first, unused -> EnumSet.noneOf(ImageExclusionReason.class)).add(ImageExclusionReason.MOVING_MEDIA);
            if (clip) reasons.computeIfAbsent(first, unused -> EnumSet.noneOf(ImageExclusionReason.class)).add(ImageExclusionReason.CLIP_URL);
            for (Variant variant : variants) {
                URI key = variant.url(); observed.putIfAbsent(key, variant);
                if (NaverDirectImageCandidates.clip(key)) reasons.computeIfAbsent(first, unused -> EnumSet.noneOf(ImageExclusionReason.class)).add(ImageExclusionReason.CLIP_URL);
                URI a = root(first), b = root(key); if (!a.equals(b)) parent.put(b, a);
                excluded |= NaverDirectImageCandidates.clip(variant.url());
            }
            if (excluded) negative.add(first);
        }
        void finish() {
            Set<URI> roots = new HashSet<>(); negative.forEach(uri -> roots.add(root(uri)));
            negative.clear(); negative.addAll(roots);
        }
        boolean rejected(URI uri) {
            URI key = uri;
            return NaverDirectImageCandidates.clip(uri) || parent.containsKey(key) && negative.contains(root(key));
        }
        List<ObservedVariantGroup> observedVariantGroups() {
            Map<URI, List<Variant>> groups = new LinkedHashMap<>();
            for (var entry : observed.entrySet()) {
                URI component = root(entry.getKey());
                groups.computeIfAbsent(component, unused -> new ArrayList<>()).add(entry.getValue());
            }
            Map<URI, Set<ImageExclusionReason>> merged = new HashMap<>();
            reasons.forEach((uri, value) -> merged.computeIfAbsent(root(uri), unused -> EnumSet.noneOf(ImageExclusionReason.class)).addAll(value));
            return groups.entrySet().stream().map(entry -> new ObservedVariantGroup(entry.getValue(), negative.contains(entry.getKey()),
                negative.contains(entry.getKey()) ? merged.getOrDefault(entry.getKey(), Set.of(ImageExclusionReason.MOVING_MEDIA)) : Set.of())).toList();
        }
    }
    private static Photos photos(List<Located> sources) { return photos(sources, false); }
    private static Photos photos(List<Located> sources, boolean allLists) {
        List<Photo> photos = new ArrayList<>(); PhotoGroups groups = new PhotoGroups(); int nextOrder = 0;
        for (int sourceIndex = 0; sourceIndex < sources.size(); sourceIndex++) {
            Located located = sources.get(sourceIndex);
            try {
                int order = 0;
                for (var raw : items(located.graph, located.node)) {
                    int index = allLists ? nextOrder++ : order++;
                    try {
                        JsonNode photo = located.graph.object(raw);
                        if (!photo.isObject()) continue;
                        List<Variant> variants = new ArrayList<>();
                        for (String key : List.of("originalUrl", "url", "imageUrl")) variant(variants, photo, key, key.equals("originalUrl"));
                        boolean clip = clipVariant(photo), excluded = clip, moving = false, valid = true;
                        for (String key : List.of("type", "mediaType", "contentType")) {
                            try {
                                String kind = text(photo.get(key), 64);
                                if (kind == null) continue;
                                kind = kind.strip().toLowerCase(Locale.ROOT);
                                if (kind.equals("clip") || kind.equals("video") || kind.startsWith("video/")) { excluded = true; moving = true; }
                                if (key.equals("type") && !Set.of("photo", "image").contains(kind)) valid = false;
                            } catch (IllegalArgumentException invalidType) { valid = false; }
                        }
                        // Preserve already observed negative ownership before optional metadata can fail.
                        groups.observe(variants, excluded, moving, clip);
                        JsonNode alternatives = photo.get("variants");
                        if (!absent(alternatives)) {
                            try {
                                if (!alternatives.isArray()) alternatives = located.graph.resolve(alternatives);
                                if (!alternatives.isArray()) valid = false;
                                else for (var rawVersion : alternatives) {
                                    try {
                                        JsonNode version = located.graph.object(rawVersion);
                                        if (!version.isObject()) continue;
                                        excluded |= clipVariant(version) || movingMedia(version);
                                        moving |= movingMedia(version);
                                        clip |= clipVariant(version);
                                        variant(variants, version, "originalUrl", true); variant(variants, version, "url", false); variant(variants, version, "imageUrl", false);
                                    } catch (IllegalArgumentException invalidVariant) { valid = false; }
                                }
                            } catch (IllegalArgumentException invalidVariants) { valid = false; }
                        }
                        groups.observe(variants, excluded, moving, clip);
                        // V1 keeps the first positive list; V3 appends all lists in provider order.
                        if (!valid || excluded || !allLists && sourceIndex != 0) continue;
                        String description = null;
                        for (String key : List.of("description", "caption", "alt", "category")) {
                            String part = text(photo.get(key), 1024);
                            if (part != null) description = description == null ? part : description + " " + part;
                        }
                        if (!variants.isEmpty()) photos.add(new Photo(variants, description, index));
                    } catch (RuntimeException invalidPhoto) { /* One rejected photo cannot discard practical facts. */ }
                }
            } catch (RuntimeException invalidPhotos) { /* Retain observed ownership and inspect other same-target lists. */ }
        }
        groups.finish();
        return new Photos(photos.stream().filter(photo -> photo.variants().stream().noneMatch(variant -> groups.rejected(variant.url()))).toList(), groups);
    }
    private static boolean movingMedia(JsonNode node) {
        for (String key : List.of("type", "mediaType", "contentType")) {
            JsonNode raw = node.get(key);
            if (absent(raw) || !raw.isString()) continue;
            String kind = raw.asString().strip().toLowerCase(Locale.ROOT);
            if (kind.equals("clip") || kind.equals("video") || kind.startsWith("video/")) return true;
        }
        return false;
    }
    private static boolean clipVariant(JsonNode node) {
        for (String key : List.of("originalUrl", "url", "imageUrl")) {
            JsonNode raw = node.get(key); if (absent(raw) || !raw.isString()) continue;
            try { if (NaverDirectImageCandidates.clip(URI.create(raw.asString()))) return true; }
            catch (IllegalArgumentException invalidUrl) { }
        }
        return false;
    }
    private static void variant(List<Variant> variants, JsonNode node, String key, boolean original) {
        JsonNode url = node.get(key); if (absent(url) || !url.isString()) return;
        try {
            Integer width = dimension(node.get("width")), height = dimension(node.get("height"));
            if (width == null || height == null) { width = null; height = null; }
            // Row dimensions cannot identify the size of each alias when the row lists different URLs.
            long distinctUrls = Stream.of("originalUrl", "url", "imageUrl")
                .map(node::get)
                .filter(value -> value != null && value.isString())
                .map(JsonNode::asString)
                .distinct()
                .count();
            variants.add(new Variant(URI.create(url.asString()), original, width, height,
                width != null && distinctUrls == 1));
        } catch (RuntimeException invalid) { /* Unsafe/malformed variants are not reconstructed. */ }
    }
    private static Integer dimension(JsonNode value) {
        return value != null && value.isIntegralNumber() && value.canConvertToInt() && value.asInt() > 0 ? value.asInt() : null;
    }
    private static String digest(URI page) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(page.toString().getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
