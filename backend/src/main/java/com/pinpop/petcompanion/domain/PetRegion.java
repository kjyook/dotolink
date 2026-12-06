package com.pinpop.petcompanion.domain;

/** {@code SPAN} offsets are UTF-16 code units of the normalized question, start inclusive and end exclusive. */
public sealed interface PetRegion {
    enum Kind { NEARBY, SPAN }

    Kind kind();

    record Nearby() implements PetRegion {
        @Override public Kind kind() { return Kind.NEARBY; }
    }

    record Span(int start, int end) implements PetRegion {
        public Span {
            if (start < 0 || end <= start || end > PetQuestionText.MAX_UTF16_UNITS)
                throw new IllegalArgumentException("invalid pet region span");
        }
        @Override public Kind kind() { return Kind.SPAN; }
    }
}
