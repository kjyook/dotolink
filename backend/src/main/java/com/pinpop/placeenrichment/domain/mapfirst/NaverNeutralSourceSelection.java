package com.pinpop.placeenrichment.domain.mapfirst;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.*;

/** Neutral-only acquisition policy. A URL worth extracting is not yet usable evidence. */
public final class NaverNeutralSourceSelection {
    private static final Pattern HEADING = Pattern.compile("(?m)^ {0,3}(#{1,6})[ \\t]+([^\\r\\n]+)");
    private static final Pattern ROAD = Pattern.compile("(?<![가-힣0-9])([가-힣0-9]+(?:대로|로|길))\\s+(\\d+(?:-\\d+)?)(?![0-9-])");
    private static final Pattern LOT = Pattern.compile("(?<![가-힣0-9])([가-힣0-9]+(?:동|읍|면|리))\\s+(\\d+(?:-\\d+)?)(?![0-9-])");
    private static final Pattern REGION = Pattern.compile("서울특별시|부산광역시|대구광역시|인천광역시|광주광역시|대전광역시|울산광역시|세종특별자치시|세종시|경기도|강원특별자치도|강원도|충청북도|충청남도|전북특별자치도|전라북도|전라남도|경상북도|경상남도|제주특별자치도|제주도");
    private static final Set<String> REGIONS = Set.of("서울", "부산", "대구", "인천", "광주", "대전", "울산", "세종", "경기", "강원", "충북", "충남", "전북", "전남", "경북", "경남", "제주");
    private static final Pattern LIST = Pattern.compile("[0-9]+\\s*곳|맛집\\s*(?:추천|목록|리스트)|(?<![\\p{L}\\p{N}])(?:카페|식당|음식점|가게|장소)\\s*(?:추천|목록|리스트)(?![\\p{L}\\p{N}])|추천\\s*(?:장소|식당|가게)|검색\\s*결과|블로그\\s*홈");
    private static final Pattern BLOCKED = Pattern.compile("access denied|captcha|자동입력방지|비정상적인 접근|접근이 제한|로그인이 필요합니다|로그인 후 이용|sign in to continue|enable javascript|페이지를 찾을 수 없습니다");
    // The suffix must itself end at a token boundary; never accept 7 as a prefix of 70/7-1/7에이스.
    private static final String ADDRESS_SUFFIX = "(?:에서|에는|에도|에|으로|로|은|는|이|가|을|를|의|도|만|입니다|이에요|이고|이며)(?![\\p{L}\\p{N}-])";
    private static final List<String> OWNER_PARTICLES = List.of("은", "는", "이", "가", "을", "를", "의", "도", "만", "에", "에서");
    private static final String ADDRESS_END = "(?=$|[^\\p{L}\\p{N}-]|" + ADDRESS_SUFFIX + ")";
    private static final Pattern FACT_HEADING = Pattern.compile("(?:메뉴|가격|주차|영업\\s*시간|운영\\s*시간|매장\\s*안내|오시는\\s*길|주소|위치|기본\\s*정보|후기|리뷰|총평|menu|price|parking|hours)(?:\\s*[:：].*)?", Pattern.CASE_INSENSITIVE);
    private NaverNeutralSourceSelection() { }

    public enum Qualification { VERIFIED, EXTRACT_CANDIDATE, REJECTED }
    public record Inspection(Qualification qualification, String text, boolean wholePage) {
        public boolean verified() { return qualification == Qualification.VERIFIED; }
        public boolean candidate() { return qualification != Qualification.REJECTED; }
        @Override public String toString() { return "NeutralSourceInspection[" + qualification + ",<redacted>]"; }
    }
    private record Heading(int start, int end, int level, String name) { }
    private record Section(String text, boolean wholePage, int start, int end) { }
    private record BodyRange(int start, int end) { }
    private record Line(int start, String text) { }
    private enum Address { SAME, UNVERIFIED, CONFLICT }

    public static Inspection inspect(TargetProfile target, SearchSource source) {
        if (source.searchCoverage() == SourceCoverage.BLOCKED) return rejected();
        var identity = source.explicitIdentity();
        if (identity.fullName() != null && !named(target, identity.fullName())) return rejected();
        if (identity.branchName() != null && target.branchName() != null
                && !MapFirstSourceSelection.normalizeBranch(identity.branchName()).equals(MapFirstSourceSelection.normalizeBranch(target.branchName()))) return rejected();
        if (identity.address() != null && address(target, identity.address(), true) == Address.CONFLICT) return rejected();
        return inspect(target, source.document().url(), source.document().title(), source.document().text(), source.pageKind());
    }

    public static Inspection inspect(TargetProfile target, URI url, String title, String text, PageKind kind) {
        Objects.requireNonNull(target); Objects.requireNonNull(url); Objects.requireNonNull(title); Objects.requireNonNull(text);
        if (MapFirstTypes.bytes(title) + MapFirstTypes.bytes(text) > MapFirstTypes.INPUT_BYTE_CAP
                || kind == PageKind.LIST || LIST.matcher(compare(title)).find() || BLOCKED.matcher(compare(title)).find()
                || MapFirstSourceSelection.titleNamesAnotherStore(compare(title), compare(target.baseName()))
                || branchConflict(target, title, true)) return rejected();
        String clean = MapFirstImageCandidates.capture(url, MapFirstImageCandidates.Layer.SEARCH, text, List.of()).text();
        Inspection candidate = rejected();
        for (Section section : sections(target, title, clean)) {
            String body = section.text();
            if (!named(target, title + "\n" + body) || branchConflict(target, body, false) || unheadedOtherVenue(target, body)
                    || BLOCKED.matcher(compare(body)).find()) continue;
            // Adoption requires an actual name in this body, not an old Search title.
            Address identity = address(target, body, named(target, title));
            if (identity == Address.CONFLICT) continue;
            boolean namedBody = named(target, body);
            boolean branch = branchPresent(target, title + "\n" + body);
            if (namedBody && branch && identity == Address.SAME)
                return new Inspection(Qualification.VERIFIED, body, section.wholePage());
            if (branch && individual(url) && !body.isBlank())
                candidate = new Inspection(Qualification.EXTRACT_CANDIDATE, body, section.wholePage());
        }
        return candidate;
    }

    public static NaverDirectImageCandidates.Page imagePage(URI url, MapFirstImageCandidates.Layer layer, String body,
            List<NaverDirectImageCandidates.ImageInput> images, List<MapFirstImageCandidates.ImageInput> redactions,
            TargetProfile target, String title, NaverNeutralSourceSelection.Inspection inspected) {
        if (!inspected.verified())
            return NaverDirectImageCandidates.capture(url, layer, "", List.of(), target, false);
        if (inspected.wholePage()) return captureOwnedImages(url, layer, body, images, target);
        for (var range : bodyRanges(target, title, body)) {
            String owned = body.substring(range.start(), range.end());
            // Facts and photos use exactly the same adopted original section, including comment boundaries.
            if (!MapFirstImageCandidates.capture(url, layer, owned, redactions).text().equals(inspected.text())) continue;
            Set<URI> inside = new HashSet<>(), outside = new HashSet<>();
            for (var item : MapFirstImageCandidates.bodyMarkup(body)) if (item.url() != null) {
                try {
                    URI image = url.resolve(MapFirstImageCandidates.decodedMarkup(item.url()));
                    if (item.start() >= range.start() && item.end() <= range.end()) inside.add(image); else outside.add(image);
                } catch (IllegalArgumentException invalidMarkup) { }
            }
            var scoped = new ArrayList<NaverDirectImageCandidates.ImageInput>();
            for (var image : images) scoped.add(new NaverDirectImageCandidates.ImageInput(image.variants(), image.description(),
                image.structuralExclusion() || image.variants().stream().noneMatch(v -> inside.contains(v.url()))
                    || image.variants().stream().anyMatch(v -> outside.contains(v.url()))));
            // Shared markup URLs are ambiguous even when Tavily omits its images array.
            for (URI image : inside) if (outside.contains(image)) {
                try { scoped.add(new NaverDirectImageCandidates.ImageInput(List.of(new NaverPlaceObservation.Variant(image, false, null, null)), null, true)); }
                catch (IllegalArgumentException unsafe) { }
            }
            if (scoped.size() > 20000) break;
            return captureOwnedImages(url, layer, owned, scoped, target);
        }
        return NaverDirectImageCandidates.capture(url, layer, "", List.of(), target, false);
    }

    private static NaverDirectImageCandidates.Page captureOwnedImages(URI url, MapFirstImageCandidates.Layer layer, String owned,
            List<NaverDirectImageCandidates.ImageInput> images, TargetProfile target) {
        // The verified neutral section already owns every span here. Interpret its headings as labels,
        // rather than asking the legacy image helper to establish a second, different venue boundary.
        // Only delimiter characters are masked; markup offsets, text, image URLs and ordering are preserved.
        char[] scoped = owned.toCharArray(); var headings = HEADING.matcher(owned);
        while (headings.find()) Arrays.fill(scoped, headings.start(1), headings.end(1), ' ');
        return NaverDirectImageCandidates.capture(url, layer, new String(scoped), images, target, true);
    }

    /** Preserve the existing URL binding while requiring this returned body's own identity. */
    public static SourceAcquisition completeExtract(TargetProfile target, SearchSource source, ProviderResult result,
            ExtractDepth depth, String publication) {
        Inspection inspected = inspect(target, source.document().url(), result.title(), result.text(), PageKind.DETAIL);
        URI effective = result.finalUrl() == null ? result.returnedUrl() : result.finalUrl();
        boolean requested = MapFirstSourceSelection.canonicalUrl(source.document().url()).equals(MapFirstSourceSelection.canonicalUrl(result.requestedUrl()));
        boolean bound = MapFirstSourceSelection.canonicalUrl(source.document().url()).equals(MapFirstSourceSelection.canonicalUrl(effective))
            || host(source.document().url()).equals(host(effective));
        if (!requested || !bound || !inspected.verified() || result.coverage() == SourceCoverage.BLOCKED)
            return new SourceAcquisition(source, SourceAcquisitionOutcome.CONTENT_INVALID, SourceCoverage.UNKNOWN,
                "neutral_extract_unverified", List.of(new Attempt(depth, !requested || !bound ? AttemptOutcome.SOURCE_MISMATCH : AttemptOutcome.CONTENT_INVALID, null, Duration.ZERO)), null);
        // Identity-only Extract is not stronger practical evidence than an already verified Search.
        if (Collections.disjoint(MapFirstSourceSelection.mechanicalFieldSignals(result.title() + "\n" + inspected.text()), NaverPlaceObservation.FIELDS)) {
            var fallback = usable(target, MapFirstEvidenceSet.snippet(source));
            if (fallback.isPresent() && !Collections.disjoint(signals(fallback.get().source(), inspect(target, fallback.get().source())), NaverPlaceObservation.FIELDS)) {
                var search = fallback.get();
                return new SourceAcquisition(search.source(), SourceAcquisitionOutcome.SEARCH_ONLY_USABLE, search.coverage(),
                    "neutral_extract_no_fields_search_fallback", List.of(new Attempt(depth, AttemptOutcome.CONTENT_INVALID, null, Duration.ZERO)), search.evidence());
            }
        }
        var layer = new EvidenceLayer(EvidenceLayerKind.EXTRACT, result.title(), inspected.text(), publication, result.coverage());
        var acquired = new SourceAcquisition(source, SourceAcquisitionOutcome.EXTRACT_USABLE, result.coverage(),
            depth == ExtractDepth.BASIC ? "basic_extract_usable" : "advanced_extract_usable",
            List.of(new Attempt(depth, AttemptOutcome.SUCCESS, null, Duration.ZERO)),
            new LayeredEvidence(source.document().sourceId(), source.document().url(), List.of(layer), false));
        return usable(target, acquired).orElseThrow(() -> new IllegalArgumentException("neutral scoped evidence lost identity"));
    }

    /** Actual evidence layers only; an invalid Extract can never be rescued by its older Search. */
    public static Optional<SourceAcquisition> usable(TargetProfile target, SourceAcquisition acquired) {
        if (!acquired.outcome().usable() || acquired.evidence() == null || acquired.coverage() == SourceCoverage.BLOCKED
                || !inspect(target, acquired.source()).candidate()) return Optional.empty();
        if (!acquired.evidence().sourceId().equals(acquired.source().document().sourceId())
                || !acquired.evidence().sourceUrl().equals(acquired.source().document().url())) return Optional.empty();
        EvidenceLayer layer = acquired.evidence().layers().getFirst();
        if ((acquired.outcome() == SourceAcquisitionOutcome.EXTRACT_USABLE) != (layer.kind() == EvidenceLayerKind.EXTRACT)) return Optional.empty();
        Inspection inspected = inspect(target, acquired.source().document().url(), layer.title(), layer.text(), PageKind.DETAIL);
        if (!inspected.verified() || layer.coverage() == SourceCoverage.BLOCKED) return Optional.empty();
        var original = acquired.source(); var document = original.document();
        var source = new SearchSource(new SourceDocument(document.sourceId(), document.url(), layer.title(), inspected.text(),
            layer.publishedDate(), document.providerOrder(), document.relevanceScore()), PageKind.DETAIL, tier(original), layer.coverage(), ExplicitIdentity.none(), original.providerMetadata());
        var scoped = new EvidenceLayer(layer.kind(), layer.title(), inspected.text(), layer.publishedDate(), layer.coverage());
        return Optional.of(new SourceAcquisition(source, acquired.outcome(), acquired.coverage(), acquired.reason(), acquired.attempts(),
            new LayeredEvidence(document.sourceId(), document.url(), List.of(scoped), acquired.evidence().potentialConflict())));
    }

    public static List<SearchSource> select(TargetProfile target, List<SearchSource> sources, Set<Field> missing, Instant now) {
        MapFirstTypes.require(sources.size() <= MapFirstSourceSelection.SEARCH_RESULT_CAP, "neutral Search10 cap exceeded");
        MapFirstTypes.require(!missing.isEmpty() && NaverPlaceObservation.FIELDS.containsAll(missing), "neutral selection requires missing practical fields");
        MapFirstTypes.require(sources.stream().map(s -> s.document().sourceId()).distinct().count() == sources.size(), "duplicate neutral source ID");
        Map<String, Inspection> inspections = new LinkedHashMap<>();
        List<SearchSource> candidates = new ArrayList<>(); List<ExcludedSource> excluded = new ArrayList<>();
        for (SearchSource source : sources) {
            var inspected = inspect(target, source); inspections.put(source.document().sourceId(), inspected);
            if (!inspected.candidate() || inspected.verified() && Collections.disjoint(signals(source, inspected), missing)) {
                excluded.add(new ExcludedSource(source.document().sourceId(), ExclusionReason.NOT_SELECTABLE)); continue;
            }
            candidates.add(source);
        }
        Set<String> urls = new HashSet<>(), bodies = new HashSet<>(), hosts = new HashSet<>(); List<SearchSource> selected = new ArrayList<>();
        Set<Field> covered = EnumSet.noneOf(Field.class);
        while (!candidates.isEmpty() && selected.size() < MapFirstSourceSelection.SELECTED_SOURCE_CAP) {
            Comparator<SearchSource> order = Comparator.comparingInt((SearchSource s) -> inspections.get(s.document().sourceId()).verified() ? 0 : 1)
                .thenComparingInt(s -> selected.isEmpty() || signals(s, inspections.get(s.document().sourceId())).stream()
                    .anyMatch(field -> missing.contains(field) && !covered.contains(field)) ? 0 : 1)
                .thenComparingInt(s -> tier(s).ordinal())
                .thenComparing(Comparator.comparingInt((SearchSource s) -> intersection(signals(s, inspections.get(s.document().sourceId())), missing)).reversed())
                .thenComparing(s -> publication(s, now), Comparator.reverseOrder())
                .thenComparingInt(s -> hosts.contains(host(s.document().url())) ? 1 : 0)
                .thenComparingInt(s -> s.document().providerOrder()).thenComparing(s -> MapFirstSourceSelection.canonicalUrl(s.document().url()));
            candidates.sort(order); SearchSource next = candidates.removeFirst();
            String url = groupUrl(next.document().url()), body = next.document().text().strip();
            if (!urls.add(url)) { excluded.add(new ExcludedSource(next.document().sourceId(), ExclusionReason.DUPLICATE_URL)); continue; }
            if (!bodies.add(body)) { urls.remove(url); excluded.add(new ExcludedSource(next.document().sourceId(), ExclusionReason.DUPLICATE_BODY)); continue; }
            selected.add(next); hosts.add(host(next.document().url())); covered.addAll(signals(next, inspections.get(next.document().sourceId())));
        }
        candidates.forEach(s -> excluded.add(new ExcludedSource(s.document().sourceId(), ExclusionReason.CAP_REACHED)));
        return new SourceSelection(selected.isEmpty() ? SourceSelectionOutcome.NO_SELECTED_SOURCE : SourceSelectionOutcome.SELECTED, selected, excluded).selected();
    }

    public static SourceTier tier(SearchSource source) {
        String host = source.document().url().getHost().toLowerCase(Locale.ROOT);
        return host.equals("blog.naver.com") || host.equals("m.blog.naver.com") || host.endsWith(".tistory.com")
            ? SourceTier.EDITORIAL : source.tier();
    }
    private static Set<Field> signals(SearchSource source, Inspection inspected) { return MapFirstSourceSelection.mechanicalFieldSignals(source.document().title() + "\n" + inspected.text()); }
    private static int intersection(Set<Field> fields, Set<Field> missing) { return (int) fields.stream().filter(missing::contains).count(); }
    private static LocalDate publication(SearchSource source, Instant now) {
        try { LocalDate date = LocalDate.parse(source.document().publishedDate()); return date.isAfter(now.atZone(ZoneOffset.UTC).toLocalDate()) ? LocalDate.MIN : date; }
        catch (RuntimeException absent) { return LocalDate.MIN; }
    }
    private static String groupUrl(URI url) {
        String canonical = MapFirstSourceSelection.canonicalUrl(url);
        String actualHost = url.getHost().toLowerCase(Locale.ROOT);
        if (!(actualHost.equals("blog.naver.com") || actualHost.equals("m.blog.naver.com"))
                || !"https".equalsIgnoreCase(url.getScheme()) || url.getRawUserInfo() != null || url.getPort() != -1 && url.getPort() != 443)
            return canonical;
        Map<String, String> identity = new HashMap<>();
        try {
            for (String pair : Objects.toString(url.getRawQuery(), "").split("&")) {
                String[] parts = pair.split("=", 2);
                String key = URLDecoder.decode(parts[0], StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
                if (!(key.equals("blogid") || key.equals("logno"))) continue;
                String value = parts.length == 2 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "";
                if (identity.putIfAbsent(key, value) != null) return canonical;
            }
        } catch (IllegalArgumentException malformed) { return canonical; }
        String author = null, post = null, path = Objects.toString(url.getRawPath(), "");
        var permalink = Pattern.compile("^/([A-Za-z0-9_-]+)/([0-9]+)/?$").matcher(path);
        if (permalink.matches()) {
            author = permalink.group(1); post = permalink.group(2);
            if (identity.containsKey("blogid") && !identity.get("blogid").equals(author)
                    || identity.containsKey("logno") && !identity.get("logno").equals(post)) return canonical;
        } else if (path.equalsIgnoreCase("/PostView.naver")) {
            author = identity.get("blogid"); post = identity.get("logno");
        }
        if (author == null || !author.matches("[A-Za-z0-9_-]+") || post == null || !post.matches("[0-9]+")) return canonical;
        // Comparison key only: retain the actually returned URL for requests, evidence and citations.
        return "naver-post:" + author + ":" + post;
    }
    private static String host(URI url) { return url.getHost().toLowerCase(Locale.ROOT).replaceFirst("^www\\.", ""); }
    private static boolean individual(URI url) {
        String path = Objects.toString(url.getPath(), "").toLowerCase(Locale.ROOT), query = Objects.toString(url.getQuery(), "").toLowerCase(Locale.ROOT);
        if (path.isBlank() || path.equals("/") || path.matches(".*(?:^|/)(?:search|tag|tags|category|categories|archive|list|index)(?:/.*|\\.[a-z]+)?$")) return false;
        String host = host(url);
        if (host.equals("blog.naver.com") || host.equals("m.blog.naver.com"))
            return path.matches("/[^/]+/[0-9]+/?") || path.equals("/postview.naver") && query.matches(".*(?:^|&)logno=[0-9]+(?:&.*)?");
        return true;
    }
    private static boolean named(TargetProfile target, String value) { return MapFirstSourceSelection.containsBaseName(compare(value), compare(target.baseName())); }
    private static boolean branchPresent(TargetProfile target, String value) {
        if (target.branchName() == null) return true;
        String expected = MapFirstSourceSelection.normalizeBranch(target.branchName());
        return branches(target, value, false).stream().anyMatch(expected::equals);
    }
    private static boolean branchConflict(TargetProfile target, String value, boolean title) {
        Set<String> branches = branches(target, value, title);
        return branches.size() > 1 || target.branchName() != null && branches.stream().anyMatch(b -> !b.equals(MapFirstSourceSelection.normalizeBranch(target.branchName())));
    }
    private static Set<String> branches(TargetProfile target, String text, boolean title) {
        Set<String> branches = new LinkedHashSet<>(); String normalized = branchGrammar(compare(text));
        var values = title ? MapFirstSourceSelection.inferredBranchSuffixes(normalized, compare(target.baseName()))
            : MapFirstSourceSelection.explicitBodyBranchSuffixes(normalized, compare(target.baseName()));
        values.forEach(v -> branches.add(MapFirstSourceSelection.normalizeBranch(v))); return branches;
    }
    /** Comparison only, applied symmetrically to observed target and foreign branch tokens. */
    private static String branchGrammar(String value) {
        return value.replaceAll("(?<=점)(?:" + String.join("|", OWNER_PARTICLES) + ")(?![\\p{L}\\p{N}])", "");
    }
    /** Structural spans only. The adapter must match each span's sanitized text to adopted evidence before using images. */
    private static List<BodyRange> bodyRanges(TargetProfile target, String title, String rawBody) {
        MapFirstTypes.require(MapFirstTypes.bytes(rawBody) <= MapFirstTypes.INPUT_BYTE_CAP, "neutral body cap");
        return sections(target, title, rawBody).stream().map(section -> new BodyRange(section.start(), section.end())).toList();
    }
    private static List<Section> sections(TargetProfile target, String title, String body) {
        int fullLength = body.length();
        for (Line line : lines(body)) {
            String label = compare(line.text()).replaceFirst("^#{1,6}\\s*", "");
            if (label.matches("(?:댓글(?:\\s*(?:쓰기|목록|작성))?|comments?)(?:\\s*[:：]?\\s*[(（]?\\s*[0-9]+\\s*(?:개|건)?\\s*[)）]?)?")
                    || label.startsWith("댓글을 작성하려면") || label.startsWith("댓글은 로그인")) {
                body = body.substring(0, line.start()); break;
            }
        }
        List<Heading> headings = new ArrayList<>(); var matcher = HEADING.matcher(body);
        while (matcher.find()) headings.add(new Heading(matcher.start(), matcher.end(), matcher.group(1).length(), matcher.group(2)));
        List<Section> result = new ArrayList<>();
        for (int i = 0; i < headings.size(); i++) {
            Heading heading = headings.get(i);
            if (!named(target, heading.name()) || branchConflict(target, heading.name(), true)) continue;
            int end = body.length();
            for (int j = i + 1; j < headings.size(); j++) {
                Heading next = headings.get(j);
                if (otherHeading(target, next.name()) || next.level() <= heading.level() && !factHeading(next.name())) { end = next.start(); break; }
            }
            result.add(new Section(body.substring(heading.start(), end), heading.start() == 0 && end == fullLength, heading.start(), end));
        }
        if (!result.isEmpty()) return result;
        int firstName = body.length();
        for (Line line : lines(body)) {
            if (named(target, line.text())) { firstName = line.start(); break; }
        }
        int end = body.length();
        for (Heading heading : headings) if (otherHeading(target, heading.name())
                || heading.start() > firstName && !factHeading(heading.name()) && !named(target, heading.name())) { end = heading.start(); break; }
        return end == 0 ? List.of() : List.of(new Section(body.substring(0, end), end == fullLength, 0, end));
    }
    private static List<Line> lines(String text) {
        List<Line> lines = new ArrayList<>(); int start = 0; var boundaries = Pattern.compile("\\R").matcher(text);
        while (boundaries.find()) { lines.add(new Line(start, text.substring(start, boundaries.start()))); start = boundaries.end(); }
        lines.add(new Line(start, text.substring(start))); return lines;
    }
    private static boolean factHeading(String value) { return FACT_HEADING.matcher(compare(value)).matches(); }
    private static boolean otherHeading(TargetProfile target, String value) {
        return branchConflict(target, value, true) || MapFirstSourceSelection.titleNamesAnotherStore(compare(value), compare(target.baseName()))
            || compare(value).matches(".*(?:다른|주변|근처|추천)\\s*(?:장소|식당|가게|맛집).*");
    }
    private static boolean unheadedOtherVenue(TargetProfile target, String body) {
        for (String raw : body.split("\\R")) {
            String line = compare(raw).replaceFirst("^#{1,6}\\s*", "");
            String label = venueLabel(line);
            if (!named(target, label) && MapFirstSourceSelection.titleNamesAnotherStore(branchGrammar(label), compare(target.baseName()))) return true;
            // A name and address can share a line; the address is owned by that name.
            for (Pattern pattern : List.of(ROAD, LOT)) {
                var address = pattern.matcher(line);
                while (address.find()) {
                    String owner = addressOwner(line.substring(0, address.start(1)));
                    if (!owner.isBlank() && !named(target, owner)
                            && MapFirstSourceSelection.titleNamesAnotherStore(owner, compare(target.baseName()))) return true;
                }
            }
        }
        return false;
    }
    private static String venueLabel(String line) {
        String value = line.replaceFirst("^(?:[-*+]\\s+|[0-9]+[.)]\\s+)", "").strip();
        value = value.split("\\s*[:：|]\\s*", 2)[0].strip();
        value = value.replaceFirst("\\s+(?:주차(?:장)?|메뉴|가격|운영\\s*시간|영업\\s*시간)(?:\\s.*)?$", "").strip();
        if (value.endsWith("의")) value = value.substring(0, value.length() - 1).strip();
        return value.replaceFirst("^(?:\\*\\*|__|`)", "").replaceFirst("(?:\\*\\*|__|`)$", "").strip();
    }
    private static String addressOwner(String prefix) {
        String value = prefix.replaceAll("[*#>:：,|/()\\[\\]·]+", " ").strip();
        var parts = new ArrayList<>(Arrays.asList(value.split(" +")));
        // Province names are already normalized into REGIONS; do not consume an owner's 도 particle.
        while (!parts.isEmpty()) {
            String part = parts.getLast();
            if (REGIONS.contains(part) || part.matches("[가-힣]+(?:시|군|구)")) parts.removeLast();
            else break;
        }
        value = String.join(" ", parts).strip();
        String label = "(?:도로명\\s*주소|지번\\s*주소|매장\\s*주소|매장\\s*위치|가게\\s*주소|주소|위치|address|location)";
        value = value.replaceFirst("(?i)^" + label + "(?:는|은)?\\s*", "");
        return value.replaceFirst("(?i)\\s*" + label + "(?:는|은)?$", "").strip();
    }
    private static boolean nameOnly(TargetProfile target, String value) {
        String plain = value.strip();
        if (exactOwner(target, plain)) return true;
        for (String particle : OWNER_PARTICLES)
            if (plain.endsWith(particle) && exactOwner(target, plain.substring(0, plain.length() - particle.length()).strip())) return true;
        return false;
    }
    private static boolean exactOwner(TargetProfile target, String plain) {
        return MapFirstSourceSelection.normalizeIdentity(plain).equals(MapFirstSourceSelection.normalizeIdentity(target.target().name()))
            || target.branchName() == null && NaverDirectIdentity.nameMatches(target, plain);
    }
    private static Address address(TargetProfile target, String body, boolean titleOwns) {
        boolean same = false, plainParking = false; int ignored = 0; String previous = "";
        for (String raw : body.split("\\R")) {
            String line = compare(raw), stripped = raw.stripLeading(); int heading = 0;
            while (heading < stripped.length() && stripped.charAt(heading) == '#') heading++;
            if (heading > 6 || heading == stripped.length() || !Character.isWhitespace(stripped.charAt(heading))) heading = 0;
            boolean parking = line.contains("주차") || line.contains("대중교통");
            if (heading > 0) {
                if (ignored > 0 && heading <= ignored) ignored = 0;
                if (parking && ignored == 0) ignored = heading;
                if (named(target, line)) titleOwns = true;
                if (!parking) plainParking = false;
            } else if (line.matches("(?:주차(?:장)?(?:\\s*(?:안내|정보|위치))?|대중교통(?:\\s*안내)?)[:：]?")) plainParking = true;
            else if (nameOnly(target, line) || line.matches("(?:매장|가게|사업장)\\s*주소[:：]?")) plainParking = false;
            if (plainParking) { previous = ""; continue; }
            if (ignored > 0) { previous = ""; continue; }
            if (parking) {
                int at = line.indexOf("주차");
                if (at < 0) { previous = ""; continue; }
                String beforeParking = line.substring(0, at);
                boolean owned = titleOwns || named(target, line) || named(target, previous);
                boolean addressField = beforeParking.matches(".*(?:주소|위치)\\s*[:：].*")
                    || beforeParking.matches(".*[/|;]\\s*$") && line.substring(at).matches("주차\\s*[:：]?\\s*(?:가능|불가).*");
                if (!named(target, beforeParking) && !(owned && addressField)) { previous = ""; continue; }
                line = beforeParking;
            }
            boolean owner = titleOwns || named(target, line) || named(target, previous);
            if (owner && (line.contains("주소") || line.contains("위치") || line.length() <= 256)) {
                for (Pattern pattern : List.of(ROAD, LOT)) {
                    String expected = pattern == ROAD ? target.target().roadAddress() : target.target().lotAddress();
                    if (expected == null) {
                        // A different address kind cannot prove identity, but an explicit foreign region is still a conflict.
                        String known = target.target().roadAddress() != null ? target.target().roadAddress() : target.target().lotAddress();
                        var observed = pattern.matcher(line);
                        while (known != null && observed.find())
                            if (regionConflict(line.substring(0, observed.start()), compare(known))
                                    || compactRegionConflict(line.substring(0, observed.start(1)), observed.group(1), compare(known))) return Address.CONFLICT;
                        continue;
                    }
                    List<int[]> full = fullAddressRanges(expected, line);
                    var actual = pattern.matcher(line);
                    while (actual.find()) {
                        String observedOwner = addressOwner(line.substring(0, actual.start(1)));
                        if (!observedOwner.isBlank() && !nameOnly(target, observedOwner)) return Address.CONFLICT;
                        boolean bound = false;
                        for (int[] range : full) if (actual.start(1) >= range[0] && actual.end(2) <= range[1]) { bound = true; break; }
                        if (bound) { same = true; continue; }
                        var wanted = pattern.matcher(compare(expected));
                        if (!wanted.find()) continue;
                        if (!actual.group(1).equals(wanted.group(1)) || !actual.group(2).equals(wanted.group(2))) return Address.CONFLICT;
                        if (regionConflict(line.substring(0, actual.start()), compare(expected).substring(0, wanted.start()))) return Address.CONFLICT;
                    }
                }
            }
            previous = line;
        }
        return same ? Address.SAME : Address.UNVERIFIED;
    }
    private static boolean compactRegionConflict(String observedPrefix, String observedAddressName, String knownAddress) {
        Set<String> known = administrativePrefix(knownAddress);
        String observed = observedAddressName; int position = 0;
        for (String part : observedPrefix.split(" ", -1)) {
            if (REGIONS.contains(part)) observed = observedPrefix.substring(position) + observedAddressName;
            position += part.length() + 1;
        }
        return administrativePrefix(observed).stream().anyMatch(part -> !known.contains(part));
    }
    /** Comparison-only prefix parsing; a different address kind never supplies a positive match. */
    private static Set<String> administrativePrefix(String value) {
        String compact = value.replace(" ", ""); Set<String> parts = new LinkedHashSet<>();
        for (String region : REGIONS) if (compact.startsWith(region)) {
            String rest = compact.substring(region.length());
            // A compact province must be followed by an administrative component, not a street like 세종대로/부산로.
            boolean explicit = value.startsWith(region + " ");
            if (!explicit && !rest.matches("^[가-힣]{1,12}?(?:시|군|구)(?!(?:대로|로|길|동|읍|면|리)$).+")) return Set.of();
            parts.add(region); compact = rest; break;
        }
        // Bare road names such as 연구로/동구청로 cannot declare an administrative region.
        if (parts.isEmpty()) return Set.of();
        var component = Pattern.compile("^([가-힣]{1,12}?(?:시|군|구))(?=[가-힣0-9])");
        for (int count = 0; count < 3; count++) {
            var next = component.matcher(compact); if (!next.find()) break;
            String part = next.group(1), rest = compact.substring(next.end());
            if (rest.matches("(?:대로|로|길|동|읍|면|리)(?:[0-9-]+)?")) break;
            parts.add(part); compact = rest;
            if (part.endsWith("군") || part.endsWith("구")) break;
        }
        return parts;
    }
    private static boolean regionConflict(String observed, String expected) {
        Set<String> expectedParts = new HashSet<>(Arrays.asList(expected.split(" ")));
        for (String part : observed.split(" ")) if ((REGIONS.contains(part) || part.matches("[가-힣]+(?:시|군|구|도)")) && !expectedParts.contains(part)) return true;
        return false;
    }
    private static List<int[]> fullAddressRanges(String expected, String observed) {
        int[] points = compare(expected).replace(" ", "").codePoints().toArray();
        StringBuilder expression = new StringBuilder();
        for (int i = 0; i < points.length; i++) {
            if (i > 0 && !(numeric(points[i - 1]) && numeric(points[i]))) expression.append("\\s*");
            expression.append(Pattern.quote(new String(Character.toChars(points[i]))));
        }
        List<int[]> ranges = new ArrayList<>();
        if (expression.isEmpty()) return ranges;
        var matches = Pattern.compile("(?<![\\p{L}\\p{N}])" + expression + ADDRESS_END).matcher(observed);
        while (matches.find()) ranges.add(new int[]{matches.start(), matches.end()});
        return ranges;
    }
    private static boolean numeric(int point) { return Character.isDigit(point) || point == '-'; }
    private static String compare(String value) {
        String normalized = NaverDirectIdentity.normalize(EvidenceQuoteMatcher.displayText(value));
        var regions = REGION.matcher(normalized); StringBuilder result = new StringBuilder();
        while (regions.find()) regions.appendReplacement(result, java.util.regex.Matcher.quoteReplacement(NaverDirectIdentity.address(regions.group()) + " "));
        regions.appendTail(result);
        return NaverDirectIdentity.address(result.toString().replaceAll("(대로|로|길|동|읍|면|리)(?=[0-9]+(?:-[0-9]+)?" + ADDRESS_END + ")", "$1 "));
    }
    private static Inspection rejected() { return new Inspection(Qualification.REJECTED, "", false); }
}
