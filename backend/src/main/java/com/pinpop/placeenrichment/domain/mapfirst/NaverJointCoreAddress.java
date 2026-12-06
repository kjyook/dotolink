package com.pinpop.placeenrichment.domain.mapfirst;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** V3 acquisition binding only. This is never a public-place or reward identity key. */
public final class NaverJointCoreAddress {
    // A building number ends a token; 지번 names such as 태평로1가 are not road-number pairs.
    private static final Pattern ROAD = Pattern.compile("(?<![가-힣a-z0-9])([가-힣a-z0-9·.]+?(?:대로|로|길)(?:\\s*[0-9]+(?:번)?길)?)\\s*([0-9]{1,6})(?:\\s*-\\s*([0-9]{1,6}))?(?![0-9-])(?=$|[^\\p{L}\\p{N}]|층|호|번지)");
    private NaverJointCoreAddress() { }
    public record Core(String road, int mainNumber, int subNumber) {
        @Override public String toString() { return "CoreAddress[<redacted>]"; }
    }
    public static Optional<Core> read(String address) {
        if (address == null || address.length() > 1024) return Optional.empty();
        var matcher = ROAD.matcher(normalize(address));
        if (!matcher.find()) return Optional.empty();
        Core core = new Core(matcher.group(1).replace(" ", ""), Integer.parseInt(matcher.group(2)),
            matcher.group(3) == null ? 0 : Integer.parseInt(matcher.group(3)));
        return matcher.find() ? Optional.empty() : Optional.of(core);
    }
    public static boolean same(String a, String b) {
        var left = read(a); return left.isPresent() && left.equals(read(b));
    }
    public static String normalize(String value) {
        String input = Normalizer.normalize(Objects.toString(value, ""), Normalizer.Form.NFKC)
            .replaceAll("(?i)</?(?:mark|b)>", "").toLowerCase(Locale.ROOT);
        StringBuilder result = new StringBuilder(); boolean space = false;
        for (int point : input.codePoints().toArray()) {
            if (Character.getType(point) == Character.FORMAT) continue;
            if (Character.isWhitespace(point) || Character.isSpaceChar(point)) space = true;
            else { if (space && !result.isEmpty()) result.append(' '); result.appendCodePoint(point); space = false; }
        }
        return result.toString();
    }
    public static double nameSimilarity(String a, String b) {
        int[] left = normalize(a).replaceAll("[^\\p{L}\\p{N}]", "").codePoints().toArray();
        int[] right = normalize(b).replaceAll("[^\\p{L}\\p{N}]", "").codePoints().toArray();
        int[] previous = new int[right.length + 1]; for (int j = 0; j < previous.length; j++) previous[j] = j;
        for (int i = 1; i <= left.length; i++) {
            int[] next = new int[right.length + 1]; next[0] = i;
            for (int j = 1; j <= right.length; j++) next[j] = Math.min(Math.min(next[j - 1] + 1, previous[j] + 1),
                previous[j - 1] + (left[i - 1] == right[j - 1] ? 0 : 1));
            previous = next;
        }
        return 1d - previous[right.length] / (double) Math.max(1, Math.max(left.length, right.length));
    }
}
