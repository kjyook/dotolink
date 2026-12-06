package com.pinpop.myhome.domain;

import java.util.List;

/** Server-generated pseudonyms from closed word lists; never derived from account or provider identity. */
public final class PlaygroundDisplayNames {
    public static final String ANONYMOUS = "익명 다람쥐";
    static final List<String> ADJECTIVES = List.of("졸린", "용감한", "느긋한", "부지런한", "수줍은", "씩씩한", "명랑한", "다정한",
        "엉뚱한", "꼼꼼한", "날쌘", "포근한", "반짝이는", "호기심 많은", "조용한", "신난");
    static final List<String> ANIMALS = List.of("다람쥐", "토끼", "고슴도치", "부엉이", "너구리", "수달", "여우", "곰",
        "펭귄", "참새", "햄스터", "거북이");
    public static final int MAX_LENGTH = 24;

    private PlaygroundDisplayNames() {}

    /** {@code adjective} in [0,16), {@code animal} in [0,12), {@code number} in [0,10000). */
    public static String name(int adjective, int animal, int number) {
        if (number < 0 || number > 9999) throw new IllegalArgumentException("number outside [0,10000)");
        String value = ADJECTIVES.get(adjective) + " " + ANIMALS.get(animal) + " #" + String.format("%04d", number);
        if (value.codePointCount(0, value.length()) > MAX_LENGTH) throw new IllegalStateException("display name too long");
        return value;
    }
}
