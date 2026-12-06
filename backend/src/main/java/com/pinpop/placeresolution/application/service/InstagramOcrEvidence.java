package com.pinpop.placeresolution.application.service;

import com.pinpop.placeresolution.application.port.out.context.InstagramOcrContextExtraction.CollectionLookupArea;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrContextExtraction.Image;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrContextExtraction.Proposal;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrContextExtraction.Quote;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrRecognition.Line;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrRecognition.Point;
import com.pinpop.placeresolution.domain.region.NaverAddressEvidence;
import com.pinpop.placeresolution.domain.region.NaverBuildingAddress;
import com.pinpop.placeresolution.domain.region.NaverNamedQueryPlan;
import com.pinpop.placeresolution.domain.region.NaverRegionComparison;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Validates photo-local quotes against complete OCR lines and their original coordinates. */
final class InstagramOcrEvidence {
    private static final Pattern FUSED_FLOOR = Pattern.compile("(?:로|길)\\s*\\d+\\s*(?:층|호)(?:\\s|$)");
    private static final Pattern LIST_MARKER = Pattern.compile("^(?:[0-9]{1,2}[.)]\\s+|[•·]\\s+)");
    private static final Pattern BRANCH = Pattern.compile(
            "[\\p{L}\\p{N}]+(?:\\h+[\\p{L}\\p{N}]+)*\\h*점");
    private static final Pattern NUMERIC_RATING = Pattern.compile("(?:^|\\h)\\p{N}+\\h*점$");

    private static final Pattern LOOKUP_AREA = Pattern.compile("[가-힣0-9]+(?: [가-힣0-9]+)*");
    private static final Pattern LOCAL_AREA = Pattern.compile("[가-힣0-9]{1,23}(?:동|읍|면|역)");
    private static final Pattern AREA_TAG_SUFFIX = Pattern.compile(
            "(?:디저트카페|카페|맛집|식당|밥집|술집|데이트|여행|나들이)(?:추천|투어|코스)?");
    private static final Pattern AREA_TAG = Pattern.compile(
            "(?<![\\p{L}\\p{N}_])#([가-힣0-9]{2,24}?)" + AREA_TAG_SUFFIX + "(?![\\p{L}\\p{N}_])");
    private static final Pattern BARE_URL = Pattern.compile(
            "(?<![a-z0-9-])[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.[a-z]{2,}[/#?]",
            Pattern.CASE_INSENSITIVE);
    private static final Set<String> GENERIC_AREA_WORDS = Set.of(
            "감성", "분위기", "예쁜", "아늑한", "신상", "디저트", "카페", "맛집", "식당", "일대", "근처");

    record Photo(int ordinal, List<Line> lines) {
        Photo {
            lines = lines.stream().filter(line -> !line.text().isBlank()
                    && line.text().indexOf('\r') < 0 && line.text().indexOf('\n') < 0 && line.polygon().size() == 4).toList();
        }

        Image input() {
            return new Image(ordinal, String.join("\n", lines.stream().map(Line::text).toList()));
        }

        @Override public String toString() { return "OcrPhotoEvidence[redacted]"; }
    }

    record Card(String address, String region, String branch) { }

    record Place(int ordinal, int line, String name, String branch, String region,
                 String rankingAddress, String lookupArea, boolean requireRegionMatch, Card card, boolean ordinaryEligible) {
        @Override public String toString() { return "OcrPlaceEvidence[redacted]"; }
    }

    static List<Place> verify(List<Proposal> proposals, List<Photo> photos, String captionRegion) {
        return verify(proposals, photos, captionRegion, false, null);
    }

    static List<Place> verify(List<Proposal> proposals, List<Photo> photos, String captionRegion,
                              boolean instagramNamedSearch, String collectionLookupArea) {
        return proposals.stream().map(proposal -> photos.stream().filter(p -> p.ordinal() == proposal.ordinal())
                .findFirst().map(p -> verify(proposal, p, captionRegion, instagramNamedSearch, collectionLookupArea))
                .orElse(null))
                .filter(Objects::nonNull).sorted(Comparator.comparingInt(Place::ordinal).thenComparingInt(Place::line)).toList();
    }

    private static Place verify(Proposal p, Photo photo, String captionRegion,
                                boolean instagramNamedSearch, String collectionLookupArea) {
        var ordinary = verifyOrdinary(p, photo, captionRegion, instagramNamedSearch, collectionLookupArea);
        if (!instagramNamedSearch) return ordinary;
        var name = locate(photo, p.placeName());
        if (name == null) return ordinary;
        var card = cardFields(photo, name, p, captionRegion);
        if (card == null) {
            if (ordinary == null || !ordinary.requireRegionMatch()
                    || NaverBuildingAddress.parse(ordinary.rankingAddress()).filter(NaverBuildingAddress::road).isEmpty()) return ordinary;
            card = new Card(ordinary.rankingAddress(), ordinary.region(), ordinary.branch());
        }
        var base = ordinary;
        if (base == null) {
            // A quoted branch on the address line can sit outside the old proximity window.
            if (p.branchHint() == null || card.branch() == null) return null;
            base = verifyOrdinary(new Proposal(p.ordinal(), p.placeName(), null, null, null), photo,
                    captionRegion, true, collectionLookupArea);
            if (base == null) return null;
        }
        return new Place(base.ordinal(), base.line(), base.name(), base.branch(), base.region(),
                base.rankingAddress(), base.lookupArea(), base.requireRegionMatch(), card, ordinary != null);
    }

    private static Place verifyOrdinary(Proposal p, Photo photo, String captionRegion,
            boolean instagramNamedSearch, String collectionLookupArea) {
        var name = locate(photo, p.placeName());
        var branch = locate(photo, p.branchHint());
        if (name == null) return null;
        String searchName = fullName(name, branch, instagramNamedSearch);
        if (searchName == null || !searchable(name) || NaverBuildingAddress.addressOnly(searchName)
                || FUSED_FLOOR.matcher(searchName).find()) return null;
        if (p.branchHint() != null && (branch == null || !searchable(branch)
                || !belongs(branch, name, null, photo))) return null;
        if (branch != null && branch.line() != name.line() && branchLabel(branch.line())
                && !branch.line().text().strip().equals(value(branch))) return null;
        if (branch == null && photo.lines().stream().anyMatch(line -> line != name.line()
                && branchLabel(line) && adjacent(Box.of(line), name.box()))) return null;

        var explicitRegion = locate(photo, p.regionHint());
        if (!supportsLocation(explicitRegion, name, branch, photo)) explicitRegion = null;
        var address = locate(photo, p.addressHint());
        if (!supportsLocation(address, name, branch, photo)) address = null;

        String addressText = value(address);
        String addressArea = locationArea(address);
        String regionArea = locationArea(explicitRegion);
        String blockRegion = NaverAddressEvidence.collectionAndEntry(addressArea, regionArea);
        String region = NaverAddressEvidence.collectionAndEntry(blockRegion, administrative(captionRegion));
        var administrative = NaverAddressEvidence.source(null, region);
        boolean requireRegionMatch = administrative != null && administrative.firstLevel() != null;
        boolean captionConflict = conflict(addressArea, captionRegion) || conflict(regionArea, captionRegion);
        if (conflict(addressArea, regionArea) || captionConflict && (!instagramNamedSearch || requireRegionMatch
                || conflict(addressArea, captionRegion, false) || conflict(regionArea, captionRegion, false))) return null;
        if (!instagramNamedSearch && !requireRegionMatch) return null;

        String lookupArea = null;
        if (!requireRegionMatch) {
            // A town is a query hint. Only an explicit city or district can conflict with a Local result.
            if (captionConflict) administrative = NaverAddressEvidence.source(null, blockRegion);
            region = administrative == null || administrative.cityDistrict().isEmpty()
                    ? null : String.join(" ", administrative.cityDistrict());
            var observedAddress = NaverAddressEvidence.parse(addressArea, true);
            String localArea = value(explicitRegion);
            if (region != null) {
                lookupArea = region;
            } else if (observedAddress != null && observedAddress.town() != null) {
                lookupArea = observedAddress.town();
            } else if (localArea != null && LOCAL_AREA.matcher(localArea).matches()) {
                lookupArea = localArea;
            } else if (administrative != null && administrative.town() != null) {
                lookupArea = administrative.town();
            } else {
                String verifiedCaptionArea = captionRegion == null ? null : captionRegion.strip();
                lookupArea = validLookupArea(verifiedCaptionArea) ? verifiedCaptionArea : collectionLookupArea;
            }
        }
        String rankingAddress = addressText == null || FUSED_FLOOR.matcher(addressText).find() ? null : addressText;
        return new Place(photo.ordinal(), p.placeName().line(), searchName, value(branch), region, rankingAddress,
                lookupArea, requireRegionMatch, null, true);
    }

    private static final Pattern MENU_LINE = Pattern.compile("^메뉴(?:\\h*[:：|｜]\\h*|\\h+)\\S.*$");
    private static final Pattern ADDRESS_LINE = Pattern.compile("^주소(?:\\h*[:：|｜]\\h*|\\h+)(.+)$");
    private static final Pattern ADDRESS_WORD_BOUNDARY = Pattern.compile("\\h+|(?=[(（])");
    private static final Pattern ADDRESS_PARENTHETICAL = Pattern.compile("\\([^()（）]+\\)|（[^()（）]+）");
    private static final Pattern BRANCH_WORD_END = Pattern.compile("점(?=\\h|$)");

    record AddressBranch(String address, String branch) { }

    static AddressBranch trailingAddressBranch(String address) {
        if (address == null || address.length() > 1024) return null;
        String text = address.strip();
        if (!text.endsWith("점") && !text.endsWith("점)") && !text.endsWith("점）")) return null;
        var boundary = ADDRESS_WORD_BOUNDARY.matcher(text);
        while (boundary.find()) {
            String branch = text.substring(boundary.end());
            if (ADDRESS_PARENTHETICAL.matcher(branch).matches())
                branch = branch.substring(1, branch.length() - 1).strip();
            if (!branchLabel(branch) || NaverBuildingAddress.hasExplicitUnit(branch)) continue;
            String prefix = text.substring(0, boundary.start());
            String addressWithoutParentheticals = ADDRESS_PARENTHETICAL.matcher(prefix).replaceAll(" ");
            if (NaverBuildingAddress.addressAndUnitsOnly(addressWithoutParentheticals))
                return new AddressBranch(prefix, branch);
        }
        return null;
    }

    static boolean compatibleAddressBranches(String expected, String address) {
        try {
            String key = expected == null ? null : NaverEntryDiscoveryService.ocrNameKey(expected);
            for (String annotation : NaverBuildingAddress.addressAnnotations(address)) {
                if (!BRANCH_WORD_END.matcher(annotation).find()) continue;
                String remaining = NaverEntryDiscoveryService.ocrNameKey(annotation);
                if (remaining.equals(key)) continue;
                if (key != null && remaining.startsWith(key + " ")) remaining = remaining.substring(key.length() + 1);
                var end = BRANCH_WORD_END.matcher(remaining);
                while (end.find()) {
                    if (branchLabel(remaining.substring(0, end.end()))) return false;
                }
            }
            return true;
        } catch (IllegalArgumentException invalidBranch) {
            return false;
        }
    }

    private static Card cardFields(Photo photo, Located name, Proposal proposal, String captionRegion) {
        var column = new java.util.ArrayList<Line>();
        for (var line : photo.lines()) {
            var box = Box.of(line);
            if (box.left >= name.box.right || box.right <= name.box.left) continue;
            boolean duplicate = false;
            for (var previous : column) {
                var other = Box.of(previous);
                if (box.top >= other.bottom || box.bottom <= other.top
                        || box.left >= other.right || box.right <= other.left) continue;
                if (!previous.text().strip().equals(line.text().strip())) return null;
                duplicate = true;
            }
            if (!duplicate) column.add(line);
        }
        column.sort(Comparator.comparingInt(line -> Box.of(line).top));
        int start = -1;
        for (int i = 0; i < column.size(); i++) {
            if (agreesWithLine(photo, proposal.placeName(), column.get(i))) { start = i; break; }
        }
        if (start < 0 || start + 2 >= column.size()) return null;
        var menu = column.get(start + 1);
        var address = column.get(start + 2);
        if (!MENU_LINE.matcher(menu.text().strip()).matches()
                || start + 3 < column.size() && ADDRESS_LINE.matcher(column.get(start + 3).text().strip()).matches())
            return null;
        var menuBox = Box.of(menu);
        var addressBox = Box.of(address);
        if (Math.max(name.box.left, Math.max(menuBox.left, addressBox.left))
                >= Math.min(name.box.right, Math.min(menuBox.right, addressBox.right))) return null;
        if (sharedWithAnotherHeading(photo, name.box, menuBox) || sharedWithAnotherHeading(photo, name.box, addressBox))
            return null;
        var marked = ADDRESS_LINE.matcher(address.text().strip());
        if (!marked.matches()) return null;
        String text = marked.group(1).strip();
        var suffix = trailingAddressBranch(text);
        String branch = suffix == null ? null : suffix.branch();
        if (suffix != null) text = suffix.address();
        var building = NaverBuildingAddress.parseAnnotated(text);
        if (building.isEmpty() || !building.get().road() || !agreesWithLine(photo, proposal.addressHint(), address)
                || !agreesWithLine(photo, proposal.regionHint(), address)) return null;
        var explicit = locate(photo, proposal.branchHint());
        if (proposal.branchHint() != null) {
            if (explicit == null || branch != null && !branch.equals(value(explicit))
                    || !agreesWithLine(photo, proposal.branchHint(), address) && !belongs(explicit, name, null, photo)) return null;
            branch = value(explicit);
        }
        if (!compatibleAddressBranches(branch, text)) return null;
        String region = administrative(text);
        if (region == null || conflict(region, captionRegion)) return null;
        return new Card(text, region, branch);
    }

    // Each label has its own ownership boundary; a second column may start between menu and address.
    private static boolean sharedWithAnotherHeading(Photo photo, Box owner, Box label) {
        for (var line : photo.lines()) {
            var heading = Box.of(line);
            if (heading.top >= label.bottom || heading.overlapsHorizontally(owner) || !heading.overlapsHorizontally(label)
                    || MENU_LINE.matcher(line.text().strip()).matches() || ADDRESS_LINE.matcher(line.text().strip()).matches())
                continue;
            boolean alreadyClosed = photo.lines().stream()
                    .filter(candidate -> ADDRESS_LINE.matcher(candidate.text().strip()).matches())
                    .map(Box::of).anyMatch(end -> end.top >= heading.bottom && end.bottom <= label.top
                            && end.overlapsHorizontally(heading));
            if (!alreadyClosed) return true;
        }
        return false;
    }

    private static boolean agreesWithLine(Photo photo, Quote quote, Line expected) {
        if (quote == null) return true;
        var located = locate(photo, quote);
        if (located == null || !located.line().text().strip().equals(expected.text().strip())) return false;
        var box = Box.of(expected);
        return located.box().top < box.bottom && located.box().bottom > box.top
                && located.box().left < box.right && located.box().right > box.left;
    }

    private static String fullName(Located name, Located branch, boolean instagramNamedSearch) {
        String line = LIST_MARKER.matcher(name.line().text().strip()).replaceFirst("");
        String expected = name.quote().text().strip();
        if (instagramNamedSearch && line.startsWith("#")) {
            if (line.length() == 1 || Character.isWhitespace(line.charAt(1)) || line.indexOf('#', 1) >= 0) return null;
            line = line.substring(1);
            if (expected.startsWith("#")) expected = expected.substring(1);
        }
        if (!expected.isEmpty() && (line.equals(expected) || branch != null && name.line() == branch.line()
                && line.equals(expected + " " + branch.quote().text().strip()))) return expected;
        return null;
    }

    static String collectionLookupArea(CollectionLookupArea proposed, String caption) {
        if (proposed == null || caption == null) return null;
        String value = proposed.value();
        String quote = proposed.quote();
        if (!validLookupArea(value)
                || quote == null || quote.isBlank() || quote.getBytes(StandardCharsets.UTF_8).length > 128
                || addressToken(quote)
                || quote.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)
                || wholeOccurrences(caption, quote, true) != 1 || hasCompetingAreaTag(caption, value)) return null;

        String taggedArea = "#" + value;
        if (wholeOccurrences(quote, value, false) == 1
                || quote.startsWith(taggedArea) && AREA_TAG_SUFFIX.matcher(quote.substring(taggedArea.length())).matches()) {
            return value;
        }
        return null;
    }

    private static boolean validLookupArea(String value) {
        return value != null && value.length() >= 2 && value.length() <= 24 && LOOKUP_AREA.matcher(value).matches()
                && !GENERIC_AREA_WORDS.contains(value) && value.codePoints().anyMatch(c -> c >= '가' && c <= '힣');
    }

    private static boolean hasCompetingAreaTag(String caption, String value) {
        var tags = AREA_TAG.matcher(caption);
        while (tags.find()) {
            String area = tags.group(1);
            if (!value.equals(area) && !GENERIC_AREA_WORDS.contains(area)
                    && area.codePoints().anyMatch(c -> c >= '가' && c <= '힣')
                    && validCaptionBoundary(caption, tags.start(), tags.end())) return true;
        }
        return false;
    }

    private static int wholeOccurrences(String text, String part, boolean captionQuote) {
        int count = 0;
        for (int start = text.indexOf(part); start >= 0; start = text.indexOf(part, start + 1)) {
            int end = start + part.length();
            if (start > 0 && wordCharacter(text.codePointBefore(start))) continue;
            if (end < text.length() && wordCharacter(text.codePointAt(end))) continue;
            if (captionQuote && !validCaptionBoundary(text, start, end)) continue;
            if (++count > 1) break;
        }
        return count;
    }

    private static boolean wordCharacter(int codePoint) {
        return Character.isLetterOrDigit(codePoint) || codePoint == '_';
    }

    private static boolean validCaptionBoundary(String text, int start, int end) {
        return (start == 0 || !hiddenBoundaryCharacter(text.codePointBefore(start)))
                && (end == text.length() || !hiddenBoundaryCharacter(text.codePointAt(end)))
                && !insideAddressToken(text, start, end);
    }

    private static boolean hiddenBoundaryCharacter(int codePoint) {
        return Character.getType(codePoint) == Character.FORMAT
                || Character.isISOControl(codePoint) && !Character.isWhitespace(codePoint);
    }

    private static boolean insideAddressToken(String text, int start, int end) {
        while (start > 0 && !Character.isWhitespace(text.charAt(start - 1))
                && !Character.isSpaceChar(text.charAt(start - 1))) start--;
        while (end < text.length() && !Character.isWhitespace(text.charAt(end))
                && !Character.isSpaceChar(text.charAt(end))) end++;
        return addressToken(text.substring(start, end));
    }

    private static boolean addressToken(String text) {
        return text.indexOf('@') >= 0 || text.contains("://") || text.toLowerCase(Locale.ROOT).contains("www.")
                || BARE_URL.matcher(text).find();
    }

    private static boolean branchLabel(Line line) {
        return branchLabel(line.text().strip());
    }

    private static boolean branchLabel(String text) {
        return BRANCH.matcher(text).matches() && !NUMERIC_RATING.matcher(text).find();
    }

    private static boolean belongs(Located field, Located name, Located branch, Photo photo) {
        if (field.line() == name.line()) return true;
        if (!adjacent(field.box(), name.box()) || Math.abs(field.quote().line() - name.quote().line()) > 2) return false;
        int first = Math.min(field.quote().line(), name.quote().line());
        int last = Math.max(field.quote().line(), name.quote().line());
        for (int i = 0; i < photo.lines().size(); i++) {
            var line = photo.lines().get(i);
            if (line == name.line() || line == field.line() || branch != null && line == branch.line()
                    || !possibleNameLine(line)) continue;
            var other = Box.of(line);
            boolean between = i + 1 > first && i + 1 < last && adjacent(other, name.box());
            if (adjacent(other, field.box()) && (between || field.box().gap(other) <= field.box().gap(name.box())))
                return false;
        }
        return true;
    }

    private static boolean possibleNameLine(Line line) {
        String text = line.text().strip();
        String region = administrative(text);
        return (region == null || !region.equals(text))
                && !NaverBuildingAddress.addressOnly(text) && !FUSED_FLOOR.matcher(text).find();
    }

    private static boolean supportsLocation(Located field, Located name, Located branch, Photo photo) {
        return field != null && !field.overlaps(name) && (branch == null || !field.overlaps(branch))
                && belongs(field, name, branch, photo);
    }

    private static boolean adjacent(Box field, Box name) {
        return field.left() < name.right() && name.left() < field.right()
                && field.gap(name) <= 2 * Math.min(field.height(), name.height());
    }

    private static boolean searchable(Located location) {
        String text = location.quote().text();
        if (text.length() > 200) return false;
        try {
            NaverEntryDiscoveryService.ocrNameKey(text);
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static String value(Located location) {
        return location == null ? null : location.quote().text().strip();
    }

    private static String locationArea(Located location) {
        if (location == null) return null;
        String quoteArea = administrative(location.quote().text());
        if (quoteArea == null) return null;
        String wholeLine = administrative(location.line().text());
        String suffix = administrative(location.line().text().substring(location.start()));
        if (conflict(wholeLine, quoteArea) || conflict(suffix, quoteArea)) return quoteArea;
        return NaverAddressEvidence.collectionAndEntry(
                NaverAddressEvidence.collectionAndEntry(wholeLine, suffix), quoteArea);
    }

    private static String administrative(String text) {
        String prefix = NaverNamedQueryPlan.administrativePrefix(text, null);
        var observed = NaverAddressEvidence.parse(text, false);
        String town = observed == null ? null : observed.town();
        if (prefix.isEmpty()) return town;
        return town == null || prefix.equals(town) ? prefix : prefix + " " + town;
    }

    static boolean conflict(String a, String b) {
        return conflict(a, b, true);
    }

    private static boolean conflict(String a, String b, boolean compareTowns) {
        if (a == null || b == null) return false;
        var first = NaverAddressEvidence.parse(a, false);
        var second = NaverAddressEvidence.parse(b, false);
        return NaverNamedQueryPlan.sourceAdministrativeConflict(a, b, a, b)
                || NaverRegionComparison.compare(first, second, false) == NaverRegionComparison.Match.CONFLICTED
                || compareTowns && first != null && second != null && first.town() != null && second.town() != null
                    && !first.town().equals(second.town());
    }

    private static Located locate(Photo photo, Quote quote) {
        if (quote == null || quote.text() == null || quote.text().isBlank()
                || quote.line() < 1 || quote.line() > photo.lines().size()) return null;
        var line = photo.lines().get(quote.line() - 1);
        int index = line.text().indexOf(quote.text());
        if (index < 0 || line.text().indexOf(quote.text(), index + 1) >= 0) return null;
        int end = index + quote.text().length();
        if (index > 0 && Character.isLetterOrDigit(line.text().codePointBefore(index))
                && Character.isLetterOrDigit(quote.text().codePointAt(0))
                || end < line.text().length() && Character.isLetterOrDigit(line.text().codePointAt(end))
                    && Character.isLetterOrDigit(quote.text().codePointBefore(quote.text().length()))) return null;
        return new Located(quote, line, Box.of(line), index, end);
    }

    private record Located(Quote quote, Line line, Box box, int start, int end) {
        boolean overlaps(Located other) {
            return line == other.line && start < other.end && other.start < end;
        }
    }
    private record Box(int left, int right, int top, int bottom) {
        static Box of(Line line) {
            var points = line.polygon();
            return new Box(points.stream().mapToInt(Point::x).min().orElseThrow(),
                    points.stream().mapToInt(Point::x).max().orElseThrow(),
                    points.stream().mapToInt(Point::y).min().orElseThrow(),
                    points.stream().mapToInt(Point::y).max().orElseThrow());
        }

        boolean overlapsHorizontally(Box other) { return left < other.right && right > other.left; }
        int gap(Box other) { return Math.max(0, Math.max(other.top - bottom, top - other.bottom)); }
        int height() { return Math.max(1, bottom - top); }
    }
}
