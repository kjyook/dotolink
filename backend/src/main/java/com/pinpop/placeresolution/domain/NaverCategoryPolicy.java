package com.pinpop.placeresolution.domain;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Bounded provider projection; query category hints never become observed categories. */
public final class NaverCategoryPolicy {
    public static final String VERSION = "saved-place-library-category.v2";
    public enum Category { CAFE, FOOD, EXHIBITION, POPUP, OTHER }
    public record Projection(String providerCategoryRaw, Category libraryCategory, String categoryPolicyVersion, String label) {}
    private static final List<Set<String>> TOKENS = List.of(
        Set.of("팝업스토어"), Set.of("전시관","미술관","박물관","갤러리"),
        Set.of("카페","디저트카페","테마카페","디저트","베이커리"),
        Set.of("음식점","한식","일식","중식","양식","분식","뷔페","패스트푸드","치킨","피자","술집","주점","호프","요리주점","이자카야","와인바","칵테일바","포장마차"));
    private static final List<Category> CATEGORIES = List.of(Category.POPUP,Category.EXHIBITION,Category.CAFE,Category.FOOD);
    private static final Set<String> ADDRESS_VENUE_GROUPS = Set.of("숙박", "스포츠,오락", "여행,명소");
    private static final Set<String> HOTEL_LABELS = Set.of("호텔", "관광호텔", "비즈니스호텔");
    private static final Pattern ENTITY = Pattern.compile("&(#(?:[xX][0-9a-fA-F]+|[0-9]+)|amp|lt|gt|quot|apos|nbsp);");
    private NaverCategoryPolicy() {}
    public static Projection project(Object value) {
        if (!(value instanceof String raw) || !valid(raw)) return absent();
        String decoded = trimCategory(Normalizer.normalize(decodeOnce(raw), Normalizer.Form.NFC));
        if (!valid(decoded) || decoded.isBlank()) return absent();
        var tokens = java.util.Arrays.stream(decoded.split("[>,]",-1)).map(NaverCategoryPolicy::trimCategory).filter(s->!s.isEmpty()).toList();
        Category category=Category.OTHER;
        for (int i=0;i<TOKENS.size();i++) if (tokens.stream().anyMatch(TOKENS.get(i)::contains)) { category=CATEGORIES.get(i); break; }
        var hierarchy = java.util.Arrays.stream(decoded.split(">",-1)).map(NaverCategoryPolicy::trimCategory).filter(s->!s.isEmpty()).toList();
        return new Projection(decoded, category, VERSION, hierarchy.isEmpty()?"기타":hierarchy.getLast());
    }
    private enum SourceAddressCategory { FOOD_OR_CAFE, LEISURE_OR_LODGING, EXHIBITION_OR_POPUP, UNSUPPORTED }

    public static boolean isSourceAddressCategory(String localCategory) {
        return sourceAddressCategory(localCategory) != SourceAddressCategory.UNSUPPORTED;
    }

    public static boolean isSourceAddressAutoSaveCategory(String localCategory) {
        var category = sourceAddressCategory(localCategory);
        return category == SourceAddressCategory.EXHIBITION_OR_POPUP || category == SourceAddressCategory.LEISURE_OR_LODGING;
    }

    private static SourceAddressCategory sourceAddressCategory(String localCategory) {
        // Match the candidate projection, including its length bound. Local already decoded entities.
        var projection = project(localCategory == null ? null : localCategory.replace("&", "&amp;"));
        return switch (projection.libraryCategory()) {
            case CAFE, FOOD -> SourceAddressCategory.FOOD_OR_CAFE;
            case EXHIBITION, POPUP -> SourceAddressCategory.EXHIBITION_OR_POPUP;
            case OTHER -> {
                String raw = projection.providerCategoryRaw();
                boolean supported = raw != null && java.util.Arrays.stream(raw.split(">", -1))
                        .map(NaverCategoryPolicy::trimCategory)
                        .anyMatch(ADDRESS_VENUE_GROUPS::contains);
                yield supported || HOTEL_LABELS.contains(projection.label())
                        ? SourceAddressCategory.LEISURE_OR_LODGING : SourceAddressCategory.UNSUPPORTED;
            }
        };
    }
    private static String trimCategory(String value) {
        return value.replaceAll("^[\\s\\p{Zs}\\x{2028}\\x{2029}\\x{FEFF}]+|[\\s\\p{Zs}\\x{2028}\\x{2029}\\x{FEFF}]+$", "");
    }
    private static Projection absent() { return new Projection(null,Category.OTHER,VERSION,"기타"); }
    static boolean valid(String text) {
        if (text.getBytes(StandardCharsets.UTF_8).length>1024) return false;
        for (int i=0;i<text.length();i++) {
            char c=text.charAt(i);
            if (Character.isHighSurrogate(c)) { if (++i>=text.length() || !Character.isLowSurrogate(text.charAt(i))) return false; }
            else if (Character.isLowSurrogate(c) || c<=0x1f || (c>=0x7f && c<=0x9f)) return false;
        }
        return true;
    }
    public static String decodeOnce(String raw) {
        var m=ENTITY.matcher(raw); var out=new StringBuilder();
        while(m.find()) {
            String token=m.group(1); String replacement=switch(token) {
                case "amp" -> "&"; case "lt" -> "<"; case "gt" -> ">"; case "quot" -> "\"";
                case "apos" -> "'"; case "nbsp" -> " "; default -> numericEntity(token);
            };
            m.appendReplacement(out,java.util.regex.Matcher.quoteReplacement(replacement));
        }
        return m.appendTail(out).toString();
    }
    private static String numericEntity(String token) {
        try {
            int cp=token.matches("#[xX].*")?Integer.parseInt(token.substring(2),16):Integer.parseInt(token.substring(1));
            return Character.isValidCodePoint(cp) && !(cp>=0xd800 && cp<=0xdfff)?new String(Character.toChars(cp)):"\u0000";
        } catch(NumberFormatException invalid) { return "\u0000"; }
    }
}
