package com.pinpop.extraction.infrastructure.youtube;

import com.pinpop.extraction.application.port.out.YoutubeAskExchange.Kind;
import com.pinpop.extraction.application.port.out.YoutubeAskExchange.Parsed;
import com.pinpop.extraction.application.port.out.YoutubeAskExchange.ReadPlaces;
import com.pinpop.extraction.application.port.out.YoutubeAskExchange.Row;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class YoutubeAskPlaceReader implements ReadPlaces {
    private static final int MAX_READ_ROWS = 20;
    private static final int MAX_PRESENTED_ROWS = 10;
    private static final int MAX_TEXT = 64 * 1024;
    private static final Pattern URL = Pattern.compile("(?i)https?://|www\\.|youtu\\.be/");
    private static final Pattern BRANCH = Pattern.compile("(?<=\\s)([\\p{L}\\p{N}]+점)$");
    private static final Pattern ITEM = Pattern.compile("(?m)(?:^\\h*(\\d{1,2})[.)]\\h+|([①-⑳])\\h*)");
    private static final List<String> KOREAN_COUNTS =
            List.of("한", "두", "세", "네", "다섯", "여섯", "일곱", "여덟", "아홉");
    private static final String KOREAN_UNITS = String.join("|", KOREAN_COUNTS);
    private static final Pattern COUNT = Pattern.compile(
            "(?<![\\p{L}\\p{N}])([0-9]+|하나|" + KOREAN_UNITS
                    + "|(?:열|스무|스물|서른|마흔|쉰|예순|일흔|여든|아흔)(?:\\h*(?:" + KOREAN_UNITS + "))?"
                    + "|[일이삼사오육칠팔구십백천만]+(?:\\h+(?:" + KOREAN_UNITS + "))?)"
                    + "\\h*곳(?:입니다|이었습니다|을 소개합니다)?[.:：]?\\s*$");
    private static final Pattern NO_PLACES = Pattern.compile(
            "(?:영상에서 |영상에 |이 영상에서 |이 영상에 )?(?:언급된 |방문한 )?(?:대상 업소|장소|음식점·카페·빵집)(?:가|이|는) 없(?:습니다|었습니다)[.!]?");
    private static final Pattern CONCLUSION = Pattern.compile(
            "(?:이상입니다|이상이 전부입니다|위 목록이 전부입니다)\\.?\\s*\\z");
    private static final Pattern FIELD = Pattern.compile("(?m)(?:^|[;|])\\h*(지역|주소|지점|키워드|소개|언급)\\h*[:：]");
    private static final Pattern DESCRIPTION_SEPARATOR = Pattern.compile("\\h+[-–—]\\h+");
    private static final Pattern DESCRIPTION = Pattern.compile("\\S+\\h+.*(?:입니다|이에요|예요|습니다)[.!。]?");
    private static final Set<String> VISIT_TYPES = Set.of("CURRENT", "PAST_MENTION", "UNSPECIFIED");

    @Override
    public Parsed read(String answer) {
        if (answer == null || answer.length() > MAX_TEXT) return incomplete();
        String text = answer.strip();
        if (text.startsWith("{") || text.startsWith("```")) {
            JsonPlaces parsed = jsonRows(text);
            return parsed == null ? incomplete() : toPlaces(parsed.rows(), parsed.truncated());
        }
        if (NO_PLACES.matcher(text).matches()) return new Parsed(Kind.NO_PLACES, List.of());
        return URL.matcher(text).find() || naturalRows(text).isEmpty()
                ? incomplete() : new Parsed(Kind.NEEDS_NORMALIZATION, List.of());
    }

    @Override
    public Parsed readNormalized(String original, String json) {
        List<String> sourceRows = naturalRows(original);
        JsonPlaces parsed = jsonRows(json);
        if (sourceRows.isEmpty() || parsed == null || parsed.truncated()
                || parsed.rows().size() != Math.min(sourceRows.size(), MAX_READ_ROWS)) {
            return incomplete();
        }
        List<Row> proposed = parsed.rows();
        var verified = new ArrayList<Row>(proposed.size());
        for (int i = 0; i < proposed.size(); i++) {
            Row row = proposed.get(i);
            String source = sourceRows.get(i);
            Matcher fields = FIELD.matcher(source);
            String name = (fields.find() ? source.substring(0, fields.start()) : source).strip();
            if (!matchesName(row.name(), name) && !matchesDescribedName(row.name(), name)) {
                return incomplete();
            }
            String branch = literalField(source, "지점", row.branchHint());
            String observedKeywords = fieldValue(source, "키워드");
            List<String> originalKeywords = observedKeywords == null ? List.of()
                    : java.util.Arrays.stream(observedKeywords.split("[,、]")).map(String::strip).toList();
            List<String> keywords = row.keywords().stream().filter(originalKeywords::contains).toList();
            String visitType = "UNSPECIFIED";
            if ("PAST_MENTION".equals(row.visitType()) && literalField(source, "언급", "과거") != null) {
                visitType = "PAST_MENTION";
            }
            if ("CURRENT".equals(row.visitType()) && literalField(source, "언급", "현재 방문") != null) {
                visitType = "CURRENT";
            }
            verified.add(new Row(row.name(), branch == null ? branchSuffix(row.name()) : branch,
                    literalField(source, "지역", row.region()), literalField(source, "주소", row.addressHint()),
                    keywords, literalField(source, "소개", row.summary()), visitType));
        }
        return toPlaces(verified, sourceRows.size() > MAX_READ_ROWS);
    }

    private static boolean matchesName(String proposed, String observed) {
        return proposed.equals(observed) || proposed.equals(observed.replaceFirst("^\\*\\*(.+)\\*\\*$", "$1"));
    }

    private static boolean matchesDescribedName(String proposed, String observed) {
        Matcher separator = DESCRIPTION_SEPARATOR.matcher(observed);
        int nameEnd = -1;
        int descriptionStart = -1;
        while (separator.find()) {
            nameEnd = separator.start();
            descriptionStart = separator.end();
        }
        return nameEnd >= 0 && matchesName(proposed, observed.substring(0, nameEnd))
                && DESCRIPTION.matcher(observed.substring(descriptionStart)).matches();
    }

    private static String literalField(String source, String label, String candidate) {
        if (candidate == null) return null;
        return candidate.equals(fieldValue(source, label)) ? candidate : null;
    }

    private static String fieldValue(String source, String label) {
        Matcher matcher = Pattern.compile("(?m)(?:^|[;|])\\h*" + label + "\\h*[:：]\\h*([^;|\\r\\n]*)")
                .matcher(source);
        return matcher.find() ? matcher.group(1).strip() : null;
    }

    private static List<String> naturalRows(String answer) {
        if (answer == null || answer.length() > MAX_TEXT) return List.of();
        Matcher items = ITEM.matcher(answer);
        if (!items.find()) return List.of();
        Matcher count = COUNT.matcher(answer.substring(0, items.start()).strip());
        int expected = count.find() ? declaredCount(count.group(1)) : 0;
        if (expected < 0) return List.of();
        Matcher conclusion = CONCLUSION.matcher(answer);
        int end = conclusion.find() ? conclusion.start() : answer.length();
        if (expected == 0 && end == answer.length()) return List.of();

        var rows = new ArrayList<String>();
        int previousEnd;
        do {
            int ordinal = items.group(1) == null ? items.group(2).charAt(0) - '①' + 1
                    : Integer.parseInt(items.group(1));
            if (ordinal != rows.size() + 1 || items.end() >= end) return List.of();
            previousEnd = items.end();
            boolean next = items.find() && items.start() < end;
            String row = answer.substring(previousEnd, next ? items.start() : end).strip();
            if (row.isEmpty() || row.contains("...") || row.contains("…")) return List.of();
            rows.add(row);
            if (!next) break;
        } while (true);
        return expected == 0 || expected == rows.size() ? rows : List.of();
    }

    private static int declaredCount(String value) {
        if (value.matches("[1-9][0-9]?")) return Integer.parseInt(value);
        if (value.equals("하나")) return 1;
        if (value.equals("열")) return 10;
        if (value.equals("스무")) return 20;
        if (value.startsWith("열")) {
            int ones = KOREAN_COUNTS.indexOf(value.substring(1).strip());
            return ones >= 0 ? 11 + ones : -1;
        }
        int index = KOREAN_COUNTS.indexOf(value);
        return index >= 0 ? index + 1 : -1;
    }

    private static JsonPlaces jsonRows(String text) {
        if (text == null || text.length() > MAX_TEXT) return null;
        String body = text.strip();
        if (body.startsWith("```")) {
            int newline = body.indexOf('\n');
            if (newline < 0 || !Set.of("```", "```json").contains(body.substring(0, newline).strip())
                    || !body.endsWith("\n```")) return null;
            body = body.substring(newline + 1, body.length() - 4).strip();
        }
        try {
            JsonNode root = YoutubeAskHttpExchange.JSON.readTree(body);
            if (root == null || !root.isObject() || root.size() != 1) return null;
            JsonNode places = root.path("places");
            if (!places.isArray()) return null;
            int limit = Math.min(places.size(), MAX_READ_ROWS);
            var rows = new ArrayList<Row>(limit);
            for (int i = 0; i < limit; i++) {
                JsonNode item = places.get(i);
                String name = text(item.path("name"), 150);
                if (name == null) return null;
                String branch = text(item.path("branch_hint"), 150);
                String namedBranch = branchSuffix(name);
                if (branch != null && namedBranch != null && !fold(branch).equals(fold(namedBranch))) {
                    return null;
                }
                if (branch == null) branch = namedBranch;
                String visit = item.path("visit_type").asText();
                rows.add(new Row(name, branch, text(item.path("region"), 200),
                        text(item.path("address_hint"), 500), keywords(item.path("keywords")),
                        text(item.path("summary"), 1500), VISIT_TYPES.contains(visit) ? visit : "UNSPECIFIED"));
            }
            return new JsonPlaces(rows, places.size() > MAX_READ_ROWS);
        } catch (JacksonException exception) {
            return null;
        }
    }

    private static List<String> keywords(JsonNode values) {
        if (!values.isArray()) return List.of();
        var keywords = new ArrayList<String>();
        for (JsonNode value : values) {
            String keyword = text(value, 80);
            if (keyword != null) keywords.add(keyword);
            if (keywords.size() == 8) break;
        }
        return keywords;
    }

    private static String text(JsonNode value, int max) {
        if (!value.isString()) return null;
        String text = value.asText().strip();
        return !text.isBlank() && text.codePointCount(0, text.length()) <= max
                && text.codePoints().noneMatch(Character::isISOControl) ? text : null;
    }

    private static String branchSuffix(String name) {
        Matcher suffix = BRANCH.matcher(name);
        return suffix.find() ? suffix.group(1) : null;
    }

    private static Parsed toPlaces(List<Row> rows, boolean alreadyPartial) {
        if (rows.isEmpty()) return new Parsed(Kind.NO_PLACES, List.of());
        var presented = new ArrayList<Row>();
        var identities = new HashSet<Identity>();
        boolean partial = alreadyPartial;
        for (Row row : rows) {
            var key = new Identity(fold(row.name()), fold(row.branchHint()), fold(row.region()), fold(row.addressHint()));
            if (!identities.add(key)) continue;
            if (presented.size() == MAX_PRESENTED_ROWS) {
                partial = true;
                break;
            }
            presented.add(row);
        }
        return new Parsed(partial ? Kind.PARTIAL : Kind.PLACES, presented);
    }

    private static String fold(String text) {
        return text == null ? null : Normalizer.normalize(text, Normalizer.Form.NFC)
                .replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static Parsed incomplete() { return new Parsed(Kind.INCOMPLETE, List.of()); }

    private record JsonPlaces(List<Row> rows, boolean truncated) { }

    private record Identity(String name, String branch, String region, String address) { }
}
