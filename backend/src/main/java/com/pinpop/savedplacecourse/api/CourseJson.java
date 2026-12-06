package com.pinpop.savedplacecourse.api;

import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Bounded callers provide bytes. Duplicate decoded names and noncanonical numbers fail closed. */
final class CourseJson {
    static final ObjectMapper MAPPER = JsonMapper.builder(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).build();
    private CourseJson() { }
    static String utf8(byte[] bytes) {
        try {
            String value = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            if (value.startsWith("\ufeff")) throw new IllegalArgumentException("unexpected BOM");
            return value;
        } catch (java.nio.charset.CharacterCodingException failure) { throw new IllegalArgumentException("invalid UTF-8"); }
    }
    static JsonNode read(byte[] bytes) {
        String text = utf8(bytes);
        try (JsonParser parser = MAPPER.tokenStreamFactory().createParser(text)) {
            JsonToken token;
            while ((token = parser.nextToken()) != null) {
                if ((token == JsonToken.VALUE_NUMBER_INT || token == JsonToken.VALUE_NUMBER_FLOAT)
                        && (!parser.getText().matches("0|[1-9][0-9]*")
                        || parser.getText().length() > 16
                        || Long.parseLong(parser.getText()) > 9_007_199_254_740_991L))
                    throw new IllegalArgumentException("invalid JSON integer");
            }
        }
        try (JsonParser parser = MAPPER.tokenStreamFactory().createParser(text)) {
            if (parser.nextToken() == null) throw new IllegalArgumentException("empty JSON");
            JsonNode node = MAPPER.readTree(parser);
            if (parser.nextToken() != null) throw new IllegalArgumentException("trailing JSON");
            return node;
        }
    }
}
