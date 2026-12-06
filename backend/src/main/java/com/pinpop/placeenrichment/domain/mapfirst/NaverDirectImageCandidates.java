package com.pinpop.placeenrichment.domain.mapfirst;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstImageCandidates.Basis;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstImageCandidates.Layer;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation.Variant;

/** Versioned successor selection. All URL/description-bearing objects are delivery-local. */
public final class NaverDirectImageCandidates {
    public static final String POLICY = "naver-direct-images.v1", JOINT_POLICY = "naver-direct-images.v2";
    private static final Pattern EXCLUDED = Pattern.compile("메뉴판|가격표|인증서|인증패|상장|로고|아이콘|배너|"
        + "(?<![\\p{L}\\p{N}])(?:menu[\\s_-]*board|price[\\s_-]*list|certificate|award[\\s_-]*plaque|logo|icon|banner)(?![\\p{L}\\p{N}])");
    private static final int NORMAL_SHORT_SIDE = 320;
    private static final int OUTPUT_LONG_SIDE = 1280;
    private static final Pattern UNKNOWN = Pattern.compile("(?:image|photo|picture|img|사진|이미지)?\\s*[:#]?\\s*[0-9]*");
    private static final Pattern HEADING = Pattern.compile("(?m)^ {0,3}#{1,6}\\s+([^\\r\\n]+)");
    private static final Pattern NONCONTENT = Pattern.compile("(?is)<(?:a|aside|nav|div|figure)\\b[^>]*(?:class|role|data-type)=[\"'][^\"']*(?:link-card|linkcard|oglink|profile|avatar|static-map|staticmap|recommend)[^\"']*[\"'][^>]*>.*?</(?:a|aside|nav|div|figure)\\s*>");
    private static final Pattern CAPTION = Pattern.compile("(?is)<figcaption\\b[^>]*>.*?</figcaption\\s*>");
    private NaverDirectImageCandidates() { }
    public enum Source { NAVER, TAVILY }
    public record ImageInput(List<Variant> variants, String description, boolean structuralExclusion) {
        public ImageInput { variants = List.copyOf(variants); if (variants.isEmpty()) throw new IllegalArgumentException("empty image variants"); }
        @Override public String toString() { return "DirectImageInput[<redacted>]"; }
    }
    private record Reference(List<Variant> variants, String description, Basis basis, int order, boolean eligible, boolean excluded) {
        @Override public String toString() { return "DirectImageReference[<redacted>]"; }
    }
    public static final class Page implements AutoCloseable {
        private URI source; private List<Reference> references; private String text;
        private final Layer layer;
        private Page(URI source, Layer layer, List<Reference> references, String text) {
            this.source = source; this.layer = layer; this.references = List.copyOf(references); this.text = text;
        }
        public URI source() { return source; } public Layer layer() { return layer; } public String text() { return text; }
        public void discardImages() { references = List.of(); }
        @Override public void close() { source = null; references = List.of(); text = null; }
        @Override public String toString() { return "DirectImagePage[<redacted>]"; }
    }
    public record AcceptedPage(URI url, int sourceOrder) {
        public AcceptedPage { Objects.requireNonNull(url); if (sourceOrder < 0 || sourceOrder >= 10) throw new IllegalArgumentException("source order"); }
        @Override public String toString() { return "AcceptedImagePage[<redacted>]"; }
    }
    public record PhotoProvenance(String origin, String pageDigest) {
        @Override public String toString() { return "DirectImageProvenance[<redacted>]"; }
    }
    public static final class Candidate implements AutoCloseable {
        private URI url; private List<URI> variants; private final Source source; private final String origin, pageDigest, cohortOrigin;
        private Map<URI, PhotoProvenance> provenance;
        private final Basis basis; private final int ordinal;
        private final boolean knownFallbackOnly;
        private Candidate(URI url, List<URI> variants, Source source, String origin, String pageDigest, String cohortOrigin, Basis basis, int ordinal,
                          Map<URI, PhotoProvenance> provenance, boolean knownFallbackOnly) {
            this.url = url; this.variants = List.copyOf(variants); this.source = source; this.origin = origin; this.pageDigest = pageDigest; this.cohortOrigin = cohortOrigin; this.basis = basis; this.ordinal = ordinal;
            this.provenance = Map.copyOf(provenance);
            this.knownFallbackOnly = knownFallbackOnly;
        }
        public URI url() { return url; } public List<URI> variants() { return variants; } public Source source() { return source; } public String origin() { return origin; }
        public String cohortOrigin() { return cohortOrigin; }
        public String pageDigest() { return pageDigest; } public Basis basis() { return basis; } public int ordinal() { return ordinal; }
        public boolean knownFallbackOnly() { return knownFallbackOnly; }
        public PhotoProvenance provenance(URI attempted) {
            return provenance.isEmpty() ? new PhotoProvenance(origin, pageDigest) : Objects.requireNonNull(provenance.get(attempted));
        }
        @Override public void close() { url = null; variants = List.of(); provenance = Map.of(); }
        @Override public String toString() { return "DirectImageCandidate[" + source + "," + basis + "," + ordinal + "]"; }
    }
    public static final class Selection implements AutoCloseable {
        private List<Candidate> candidates; private final int excluded; private final List<Exclusion> exclusions;
        private final String policyVersion;
        private Selection(List<Candidate> candidates, int excluded) { this(candidates, excluded, List.of()); }
        private Selection(List<Candidate> candidates, int excluded, List<Exclusion> exclusions) {
            this(candidates, excluded, exclusions, POLICY);
        }
        private Selection(List<Candidate> candidates, int excluded, List<Exclusion> exclusions, String policyVersion) {
            this.candidates = List.copyOf(candidates); this.excluded = excluded; this.exclusions = List.copyOf(exclusions);
            this.policyVersion = policyVersion;
        }
        public String policyVersion() { return policyVersion; }
        public List<Candidate> candidates() { return candidates; } public int metadataExcludedCount() { return excluded; }
        public List<Exclusion> exclusions() { return exclusions; }
        public Map<ImageExclusionReason, Integer> exclusionCounts() {
            var result = new EnumMap<ImageExclusionReason, Integer>(ImageExclusionReason.class);
            for (var exclusion : exclusions) for (var reason : exclusion.reasons()) result.merge(reason, 1, Integer::sum);
            return Map.copyOf(result);
        }
        @Override public void close() { candidates.forEach(Candidate::close); candidates = List.of(); }
        @Override public String toString() { return "DirectImageSelection[count=" + candidates.size() + "]"; }
    }
    public record Exclusion(int groupOrdinal, Set<ImageExclusionReason> reasons) {
        public Exclusion { if (groupOrdinal < 1 || reasons.isEmpty()) throw new IllegalArgumentException("invalid exclusion"); reasons = Set.copyOf(reasons); }
    }
    private record Ranked(Source source, String origin, String digest, String cohortOrigin, int sourceOrder, Reference ref) {
        VariantAuthority authority() { return new VariantAuthority(source, cohortOrigin); }
    }
    private record VariantAuthority(Source source, String cohortOrigin) { }
    private record VariantScope(URI group, VariantAuthority authority) { }
    private record ObservedVariant(Variant variant, PhotoProvenance provenance) { }
    public static Selection empty() { return new Selection(List.of(), 0); }

    /** Capture only after source identity/target scope has been checked; no top-level Search images enter here. */
    public static Page capture(URI source, Layer layer, String markdown, List<ImageInput> images, TargetProfile target, boolean singleTargetPage) {
        Objects.requireNonNull(source); Objects.requireNonNull(layer); Objects.requireNonNull(target);
        String input = Objects.requireNonNullElse(markdown, "");
        if (MapFirstTypes.bytes(input) > MapFirstTypes.INPUT_BYTE_CAP || images.size() > 20000) throw new IllegalArgumentException("image page cap");
        List<int[]> structural = ranges(NONCONTENT, input);
        List<int[]> targetRanges = targetRanges(input, target, singleTargetPage);
        List<Reference> refs = new ArrayList<>(); Map<URI, Boolean> bodyOwnership = new HashMap<>();
        // Markup with a shared span (src/srcset) is one explicit variant group.
        Map<Integer, List<MapFirstImageCandidates.Markup>> groups = new LinkedHashMap<>();
        for (var item : MapFirstImageCandidates.bodyMarkup(input)) if (item.url() != null)
            groups.computeIfAbsent(item.start(), unused -> new ArrayList<>()).add(item);
        for (var group : groups.values()) {
            var first = group.getFirst(); List<Variant> variants = new ArrayList<>();
            for (var item : group) {
                Variant variant = variant(source, MapFirstImageCandidates.decodedMarkup(item.url()));
                if (variant != null) variants.add(variant);
            }
            if (variants.isEmpty()) continue;
            boolean bound = inside(targetRanges, first.start());
            boolean structuralExclusion = inside(structural, first.start()) || linkedImage(input, first.start(), first.end());
            String description = MapFirstImageCandidates.decodedMarkup(first.description());
            boolean excluded = structuralExclusion || excluded(variants, description);
            refs.add(new Reference(List.copyOf(variants), description, Basis.BODY, first.start(), bound && !structuralExclusion, excluded));
            for (var variant : variants) bodyOwnership.merge(variant.url(), bound && !structuralExclusion, (a, b) -> a && b);
        }
        for (int i = 0; i < images.size(); i++) {
            ImageInput image = images.get(i);
            boolean bound = singleTargetPage;
            for (Variant variant : image.variants) {
                Boolean owned = bodyOwnership.get(variant.url());
                if (Boolean.FALSE.equals(owned)) { bound = false; break; }
                if (Boolean.TRUE.equals(owned)) bound = true;
            }
            refs.add(new Reference(image.variants, image.description, Basis.PAGE_IMAGES, i, bound && !image.structuralExclusion,
                image.structuralExclusion || excluded(image.variants, image.description)));
        }
        List<MapFirstImageCandidates.ImageInput> flat = images.stream().flatMap(image -> image.variants.stream()
            .map(variant -> new MapFirstImageCandidates.ImageInput(variant.url().toString(), image.description))).toList();
        String scoped = retainRanges(input, targetRanges);
        String clean = MapFirstImageCandidates.capture(source, layer, removeRanges(scoped, union(structural, ranges(CAPTION, input))), flat).text();
        // Explicit direct image descriptions are removed only at their owned markup span, never as a global word replacement.
        return new Page(source, layer, refs, clean);
    }
    public static Selection select(NaverPlaceObservation naver, List<AcceptedPage> accepted, List<Page> pages) {
        return select(naver == null ? List.of() : List.of(naver), accepted, pages, false, false, false);
    }
    /** V2 freezes one globally filtered list; descriptions exclude but never promote candidates. */
    public static Selection selectJoint(List<NaverPlaceObservation> observations, List<AcceptedPage> accepted, List<Page> pages) {
        return selectJoint(observations, accepted, pages, false);
    }

    public static Selection selectJoint(List<NaverPlaceObservation> observations, List<AcceptedPage> accepted,
            List<Page> pages, boolean scopedPhotoRecovery) {
        if (observations.size() > 2) throw new IllegalArgumentException("joint image source cap");
        return select(observations, accepted, pages, true, scopedPhotoRecovery, false);
    }

    public static Selection selectProgressive(List<NaverPlaceObservation> observations, List<AcceptedPage> accepted, List<Page> pages) {
        if (observations.size() > 2) throw new IllegalArgumentException("joint image source cap");
        return select(observations, accepted, pages, true, true, true);
    }

    private static Selection select(List<NaverPlaceObservation> observations, List<AcceptedPage> accepted,
            List<Page> pages, boolean joint, boolean scopedPhotoRecovery, boolean preferOutputSizedVariant) {
        List<Ranked> ranked = new ArrayList<>();
        for (var naver : observations) if (naver.usable()) for (var photo : naver.photos()) ranked.add(new Ranked(Source.NAVER,
            naver.photoOrigin(), naver.pageDigest(), null, 0, new Reference(photo.variants(), photo.description(), Basis.PAGE_IMAGES,
                photo.order(), true, excluded(photo.variants(), photo.description()))));
        for (AcceptedPage acceptedPage : accepted) for (Page page : pages) if (page.source != null && samePage(acceptedPage.url, page.source)) {
            String origin = origin(page.source), digest = digest(page.source);
            String cohort = cohortOrigin(page.source);
            if (scopedPhotoRecovery && cohort == null) continue;
            if (origin == null && cohort != null) origin = origin(URI.create(cohort));
            if (origin == null) continue;
            for (Reference ref : page.references) ranked.add(new Ranked(Source.TAVILY, origin, digest, cohort, acceptedPage.sourceOrder, ref));
        }
        Groups groups = new Groups();
        Map<VariantAuthority, Groups> authorizedGroups = new HashMap<>();
        var observedGroups = observations.stream().filter(NaverPlaceObservation::usable)
            .flatMap(naver -> naver.observedVariantGroups().stream()).toList();
        Groups naverGroups = scopedPhotoRecovery
            ? authorizedGroups.computeIfAbsent(new VariantAuthority(Source.NAVER, null), unused -> new Groups()) : null;
        for (var observed : observedGroups) {
            URI first = observed.variants().getFirst().url();
            for (Variant variant : observed.variants()) {
                groups.join(first, variant.url());
                if (naverGroups != null) naverGroups.join(first, variant.url());
            }
        }
        for (Ranked item : ranked) {
            URI first = item.ref.variants.getFirst().url();
            Groups authorized = scopedPhotoRecovery
                ? authorizedGroups.computeIfAbsent(item.authority(), unused -> new Groups()) : null;
            for (Variant variant : item.ref.variants) {
                groups.join(first, variant.url());
                if (authorized != null) authorized.join(first, variant.url());
            }
        }
        Set<URI> rejected = new HashSet<>();
        // Resolve only after all sources' actual alias edges have been joined.
        for (var observed : observedGroups) if (observed.rejected())
            rejected.add(groups.root(observed.variants().getFirst().url()));
        Map<VariantScope, List<ObservedVariant>> allVariants = new LinkedHashMap<>();
        for (Ranked item : ranked) {
            URI group = groups.root(item.ref.variants.getFirst().url());
            if (item.ref.excluded || !item.ref.eligible) rejected.add(group);
            var observed = allVariants.computeIfAbsent(variantScope(group, item, authorizedGroups), unused -> new ArrayList<>());
            var provenance = new PhotoProvenance(item.origin, item.digest);
            for (Variant variant : item.ref.variants) observed.add(new ObservedVariant(variant, provenance));
        }
        Comparator<Ranked> order = joint
            ? Comparator.comparingInt((Ranked value) -> value.source == Source.TAVILY ? 2
                : value.origin.equals("https://m.place.naver.com") ? 0 : 1)
                .thenComparingInt(value -> value.ref.basis == Basis.BODY ? 0 : 1)
                .thenComparingInt(Ranked::sourceOrder).thenComparingInt(value -> value.ref.order)
            : Comparator.comparingInt((Ranked value) -> value.source.ordinal())
                .thenComparingInt(value -> known(value.ref.description) ? 0 : 1)
                .thenComparingInt(value -> value.ref.basis == Basis.BODY ? 0 : 1)
                .thenComparingInt(Ranked::sourceOrder).thenComparingInt(value -> value.ref.order);
        ranked.sort(order);
        Set<URI> seen = new HashSet<>(); List<Candidate> result = new ArrayList<>();
        for (Ranked item : ranked) {
            URI group = groups.root(item.ref.variants.getFirst().url());
            if (!item.ref.eligible || item.ref.excluded || rejected.contains(group) || seen.contains(group)) continue;
            var observed = allVariants.get(variantScope(group, item, authorizedGroups));
            var available = observed.stream().map(ObservedVariant::variant).toList();
            List<URI> urls;
            boolean knownFallbackOnly = false;
            if (preferOutputSizedVariant) {
                var choices = outputSizedVariants(available);
                urls = choices.urls();
                if (urls.isEmpty()) continue;
                knownFallbackOnly = choices.knownFallbackOnly();
            } else {
                Variant best = best(available);
                if (best == null) continue;
                urls = variants(best, available);
            }
            URI primary = urls.getFirst();
            var provenance = new HashMap<URI, PhotoProvenance>();
            if (scopedPhotoRecovery) {
                for (var variant : observed) if (urls.contains(variant.variant().url()))
                    provenance.putIfAbsent(variant.variant().url(), variant.provenance());
            }
            var representative = provenance.getOrDefault(primary, new PhotoProvenance(item.origin, item.digest));
            seen.add(group);
            result.add(new Candidate(primary, urls, item.source, representative.origin(), representative.pageDigest(),
                item.cohortOrigin, item.ref.basis, result.size() + 1, provenance, knownFallbackOnly));
            if (result.size() == 8) break;
        }
        return new Selection(result, rejected.size(), explainExclusions(observedGroups, ranked, groups, rejected), joint ? JOINT_POLICY : POLICY);
    }
    private static VariantScope variantScope(URI group, Ranked item, Map<VariantAuthority, Groups> authorizedGroups) {
        // Cross-source alias edges still deduplicate and veto groups. Only local edges supply variants.
        var authority = item.authority();
        var local = authorizedGroups.get(authority);
        return local == null ? new VariantScope(group, null)
            : new VariantScope(local.root(item.ref.variants.getFirst().url()), authority);
    }
    /** Diagnostic-only projection after the unchanged boolean selection has completed. */
    private static List<Exclusion> explainExclusions(List<NaverPlaceObservation.ObservedVariantGroup> observed, List<Ranked> ranked, Groups groups, Set<URI> rejected) {
        Map<URI, Set<ImageExclusionReason>> reasons = new LinkedHashMap<>();
        for (var item : observed) reasons.computeIfAbsent(groups.root(item.variants().getFirst().url()), unused -> EnumSet.noneOf(ImageExclusionReason.class)).addAll(item.rejectionReasons());
        for (var item : ranked) {
            var own = reasons.computeIfAbsent(groups.root(item.ref.variants.getFirst().url()), unused -> EnumSet.noneOf(ImageExclusionReason.class));
            own.addAll(exclusionReasons(item.ref.variants, item.ref.description));
            if (!item.ref.eligible || item.ref.excluded && own.isEmpty()) own.add(ImageExclusionReason.STRUCTURAL_OR_TARGET_SCOPE);
        }
        List<Exclusion> result = new ArrayList<>(); int ordinal = 0;
        for (var entry : reasons.entrySet()) {
            ordinal++;
            if (rejected.contains(entry.getKey())) result.add(new Exclusion(ordinal,
                entry.getValue().isEmpty() ? Set.of(ImageExclusionReason.MOVING_MEDIA) : entry.getValue()));
        }
        return List.copyOf(result);
    }
    /** URI equality compares scheme/host case; fetch URLs and path/query values are not rewritten. */
    private static final class Groups {
        private final Map<URI, URI> parent = new HashMap<>();
        URI root(URI value) {
            parent.putIfAbsent(value, value); URI root = value;
            while (!parent.get(root).equals(root)) root = parent.get(root);
            while (!parent.get(value).equals(value)) { URI next = parent.get(value); parent.put(value, root); value = next; }
            return root;
        }
        void join(URI first, URI second) { URI a = root(first), b = root(second); if (!a.equals(b)) parent.put(b, a); }
    }
    private static Variant best(List<Variant> variants) {
        for (Variant variant : variants) if (safe(variant.url()) && variant.original()) return variant;
        Variant best = null; long area = -1;
        for (Variant variant : variants) if (safe(variant.url())) {
            long candidate = variant.width() == null ? 0 : (long) variant.width() * variant.height();
            if (candidate > area) { area = candidate; best = variant; }
        }
        return best;
    }
    private static List<URI> variants(Variant best,List<Variant> observed) {
        // Only an actually observed alias can be tried; never synthesize sizing query parameters.
        var result=new ArrayList<URI>();result.add(best.url());
        observed.stream().filter(v->safe(v.url())).sorted(Comparator.comparingLong((Variant v)->v.width()==null?0L:(long)v.width()*v.height()).reversed())
            .map(Variant::url).filter(url->!url.equals(best.url())).distinct().limit(1).forEach(result::add);
        return List.copyOf(result);
    }
    private record Dimensions(int width, int height) {
        int shortSide() { return Math.min(width, height); }
        int longSide() { return Math.max(width, height); }
    }

    private record SizedVariants(List<URI> urls, boolean knownFallbackOnly) { }

    private static SizedVariants outputSizedVariants(List<Variant> observed) {
        var urls = new LinkedHashMap<URI, Boolean>();
        var sizes = new HashMap<URI, Dimensions>();
        var conflicting = new HashSet<URI>();
        for (Variant variant : observed) {
            if (!safe(variant.url())) continue;
            urls.merge(variant.url(), variant.original(), Boolean::logicalOr);
            if (variant.dimensionsBoundToUrl()) {
                var size = new Dimensions(variant.width(), variant.height());
                var previous = sizes.putIfAbsent(variant.url(), size);
                if (previous != null && !previous.equals(size)) conflicting.add(variant.url());
            }
        }
        conflicting.forEach(sizes::remove);
        // Stable sort keeps source observation order when quality and originality tie.
        var chosen = urls.keySet().stream()
            .sorted(Comparator.comparingInt((URI url) -> sizePriority(sizes.get(url), urls.get(url)))
                .thenComparingInt(url -> sizeOrder(sizes.get(url)))
                .thenComparing(url -> !urls.get(url)))
            .limit(2)
            .toList();
        boolean knownFallbackOnly = !chosen.isEmpty() && chosen.stream().allMatch(url ->
            sizes.containsKey(url) && sizes.get(url).shortSide() < NORMAL_SHORT_SIDE);
        return new SizedVariants(chosen, knownFallbackOnly);
    }

    private static int sizePriority(Dimensions size, boolean original) {
        if (size != null && size.shortSide() >= NORMAL_SHORT_SIDE) {
            return size.longSide() >= OUTPUT_LONG_SIDE ? 0 : 1;
        }
        return size == null && original ? 2 : 3;
    }

    private static int sizeOrder(Dimensions size) {
        if (size == null || size.shortSide() < NORMAL_SHORT_SIDE) return 0;
        return size.longSide() >= OUTPUT_LONG_SIDE ? size.longSide() : -size.longSide();
    }

    public static boolean sticker(URI uri) {
        return uri != null && "storep-phinf.pstatic.net".equalsIgnoreCase(uri.getHost())
            && Objects.toString(uri.getRawPath(), "").matches("/(?:ogq_[A-Za-z0-9_-]+/original_[0-9]+\\.png|bcosall_01/original_[0-9]+\\.gif)");
    }
    public static boolean clip(URI uri) {
        if (uri == null || uri.getHost() == null) return false;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        return host.equals("clip-service-phinf.pstatic.net");
    }
    /** Used only to decide whether V3 array candidates leave room for the imageUrl fallback. */
    public static boolean metadataEligible(NaverPlaceObservation.Photo photo) {
        return !excluded(photo.variants(), photo.description()) && best(photo.variants()) != null;
    }
    /** Same negative alias policy before deciding whether the raw imageUrl fallback is needed. */
    public static boolean hasUsableArrayCandidates(List<NaverPlaceObservation.Photo> photos,List<NaverPlaceObservation.ObservedVariantGroup> observed){
        var groups=new Groups();
        for(var item:observed)for(var variant:item.variants())groups.join(item.variants().getFirst().url(),variant.url());
        for(var photo:photos)for(var variant:photo.variants())groups.join(photo.variants().getFirst().url(),variant.url());
        var rejected=new HashSet<URI>();
        for(var item:observed)if(item.rejected())rejected.add(groups.root(item.variants().getFirst().url()));
        for(var photo:photos)if(excluded(photo.variants(),photo.description()))rejected.add(groups.root(photo.variants().getFirst().url()));
        return photos.stream().anyMatch(photo->!rejected.contains(groups.root(photo.variants().getFirst().url()))&&metadataEligible(photo));
    }
    private static boolean excluded(List<Variant> variants, String description) {
        if (EXCLUDED.matcher(metadata(Objects.toString(description, ""))).find()) return true;
        for (Variant variant : variants) {
            if (sticker(variant.url()) || clip(variant.url())) return true;
            String path = Objects.toString(variant.url().getRawPath(), "");
            try {
                String filename = URLDecoder.decode(path.substring(path.lastIndexOf('/') + 1).replace("+", "%2B"), StandardCharsets.UTF_8);
                if (EXCLUDED.matcher(metadata(filename)).find()) return true;
            } catch (IllegalArgumentException malformed) { return true; }
        }
        return false;
    }
    private static Set<ImageExclusionReason> exclusionReasons(List<Variant> variants, String description) {
        var result = EnumSet.noneOf(ImageExclusionReason.class);
        if (EXCLUDED.matcher(metadata(Objects.toString(description, ""))).find()) result.add(ImageExclusionReason.DESCRIPTION);
        for (Variant variant : variants) {
            if (sticker(variant.url())) result.add(ImageExclusionReason.STICKER_URL);
            if (clip(variant.url())) result.add(ImageExclusionReason.CLIP_URL);
            String path = Objects.toString(variant.url().getRawPath(), "");
            try {
                String filename = URLDecoder.decode(path.substring(path.lastIndexOf('/') + 1).replace("+", "%2B"), StandardCharsets.UTF_8);
                if (EXCLUDED.matcher(metadata(filename)).find()) result.add(ImageExclusionReason.FILENAME);
            } catch (IllegalArgumentException malformed) { result.add(ImageExclusionReason.INVALID_FILENAME_ENCODING); }
        }
        return result;
    }
    private static String metadata(String value) {
        return NaverDirectIdentity.normalize(value).replaceAll("(?<=[가-힣])\\s+(?=[가-힣])", "");
    }
    private static boolean known(String description) {
        String normalized = NaverDirectIdentity.normalize(Objects.toString(description, ""));
        return !normalized.isBlank() && !UNKNOWN.matcher(normalized).matches();
    }
    private static Variant variant(URI source, String raw) {
        try { URI uri = source.resolve(raw); return safe(uri) ? new Variant(uri, false, null, null) : null; }
        catch (RuntimeException malformed) { return null; }
    }
    private static boolean safe(URI uri) {
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo() != null || uri.getHost() == null || uri.toString().length() > 16384) return false;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        // Hostname DNS is revalidated by the bounded downloader. Literal/special local names never consume a frozen slot.
        return !host.equals("localhost") && !host.endsWith(".localhost") && !host.endsWith(".local")
            && !host.matches("[0-9.]+") && !host.contains(":");
    }
    private static List<int[]> targetRanges(String text, TargetProfile target, boolean singleTarget) {
        List<int[]> result = new ArrayList<>(); var headings = HEADING.matcher(text);
        List<int[]> spans = new ArrayList<>(); List<String> names = new ArrayList<>(); List<Integer> levels = new ArrayList<>();
        while (headings.find()) {
            spans.add(new int[]{headings.start(), headings.end()}); names.add(headings.group(1));
            levels.add(headings.group().stripLeading().indexOf(' '));
        }
        for (int i = 0; i < spans.size(); i++) if (targetHeading(names.get(i), target)) {
            int end = text.length();
            for (int j = i + 1; j < spans.size(); j++) if (levels.get(j) <= levels.get(i) || otherStoreHeading(names.get(j), target)) { end = spans.get(j)[0]; break; }
            String section = text.substring(spans.get(i)[0], end);
            if (singleTarget || containsAddress(target, section)) result.add(new int[]{spans.get(i)[0], end});
        }
        if (result.isEmpty() && singleTarget) {
            int end = text.length();
            for (int i = 0; i < spans.size(); i++) if (otherStoreHeading(names.get(i), target)) { end = spans.get(i)[0]; break; }
            if (end > 0) result.add(new int[]{0, end});
        }
        return result;
    }
    private static boolean targetHeading(String heading, TargetProfile target) {
        return MapFirstSourceSelection.containsBaseName(NaverDirectIdentity.normalize(heading), NaverDirectIdentity.normalize(target.target().name()));
    }
    private static boolean otherStoreHeading(String heading, TargetProfile target) {
        String name = NaverDirectIdentity.normalize(heading);
        return !targetHeading(heading, target) && (MapFirstSourceSelection.titleNamesAnotherStore(name, NaverDirectIdentity.normalize(target.baseName()))
            || name.matches(".*(?:다른|주변|근처|추천)\\s*(?:장소|식당|가게|맛집).*"));
    }
    private static boolean containsAddress(TargetProfile target, String section) {
        String text = NaverDirectIdentity.address(section);
        for (String address : Arrays.asList(target.target().roadAddress(), target.target().lotAddress()))
            if (address != null && NaverDirectIdentity.containsAddress(address, text)) return true;
        return false;
    }
    private static boolean linkedImage(String text, int start, int end) {
        return start > 0 && text.charAt(start - 1) == '[' && end < text.length() && text.startsWith("](", end);
    }
    private static List<int[]> ranges(Pattern pattern, String text) {
        List<int[]> ranges = new ArrayList<>(); var matcher = pattern.matcher(text);
        while (matcher.find()) ranges.add(new int[]{matcher.start(), matcher.end()}); return ranges;
    }
    private static List<int[]> union(List<int[]> first, List<int[]> second) {
        List<int[]> result = new ArrayList<>(first); result.addAll(second); result.sort(Comparator.comparingInt(r -> r[0])); return result;
    }
    private static String retainRanges(String input, List<int[]> ranges) {
        char[] chars = new char[input.length()]; Arrays.fill(chars, ' ');
        for (int[] range : ranges) input.getChars(range[0], range[1], chars, range[0]);
        return new String(chars);
    }
    private static String removeRanges(String value, List<int[]> ranges) {
        StringBuilder clean = new StringBuilder(); int cursor = 0;
        for (int[] range : ranges) { if (range[0] > cursor) clean.append(value, cursor, range[0]); cursor = Math.max(cursor, range[1]); }
        return clean.append(value, cursor, value.length()).toString();
    }
    private static boolean inside(List<int[]> ranges, int offset) { return ranges.stream().anyMatch(r -> r[0] <= offset && offset < r[1]); }
    private static boolean samePage(URI a, URI b) { return a.equals(b); }
    private static String origin(URI page) {
        return page.getHost() == null ? null : "https://" + page.getHost().toLowerCase(Locale.ROOT);
    }
    // Keep the persisted provenance projection separate from the delivery-local origin.
    static String cohortOrigin(URI page) {
        String scheme = Objects.toString(page.getScheme(), "").toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) return null;
        try {
            var parsed = page.toURL();
            if (parsed.getUserInfo() != null || parsed.getHost().isEmpty() || parsed.getPort() == 0 || parsed.getPort() > 65535)
                return null;
            String authority = page.getRawAuthority();
            int portSeparator = authority.lastIndexOf(':');
            if (portSeparator > authority.lastIndexOf(']')
                && !authority.substring(portSeparator + 1).matches("[0-9]+")) return null;
            String host = parsed.getHost();
            if (host.startsWith("[")) {
                if (host.contains("%")) return null;
                host = "[" + java.net.InetAddress.getByName(host).getHostAddress() + "]";
            } else {
                host = java.net.IDN.toASCII(host, java.net.IDN.USE_STD3_ASCII_RULES);
            }
            int port = parsed.getPort() < 0 ? parsed.getDefaultPort() : parsed.getPort();
            return scheme + "://" + host.toLowerCase(Locale.ROOT) + ":" + port;
        } catch (java.net.MalformedURLException | java.net.UnknownHostException | IllegalArgumentException invalid) {
            return null;
        }
    }
    private static String digest(URI uri) {
        try { return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(uri.toString().getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
